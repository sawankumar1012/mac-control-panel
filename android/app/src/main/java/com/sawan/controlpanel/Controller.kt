package com.sawan.controlpanel

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.wifi.WifiManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URL

/** All app state + networking. State is only mutated on the main thread. */
class Controller(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("controlpanel", Context.MODE_PRIVATE)
    private val scope = MainScope()

    var host by mutableStateOf(prefs.getString("host", null))
        private set
    var pin by mutableStateOf(prefs.getString("pin", null))
        private set
    val paired get() = host != null && pin != null

    var macName by mutableStateOf(prefs.getString("name", "") ?: "")
        private set
    var connected by mutableStateOf(false)
        private set
    val tiles = mutableStateListOf<Tile>()
    var apps by mutableStateOf<List<AppEntry>>(emptyList())
        private set
    /** Running apps, most recently used first. */
    var running by mutableStateOf<List<String>>(emptyList())
        private set
    var front by mutableStateOf("")
        private set
    /** Recently used apps that are closed, newest first. */
    var recent by mutableStateOf<List<String>>(emptyList())
        private set
    private val names = mutableStateMapOf<String, String>()
    /** Tile key -> time of last failed tap; the UI shakes the tile when it changes. */
    val errors = mutableStateMapOf<String, Long>()
    // TickTick (via the Mac agent)
    var tasksConfigured by mutableStateOf(false)
        private set
    var tasksConnected by mutableStateOf(false)
        private set
    var taskLists by mutableStateOf<List<TaskList>>(emptyList())
        private set
    var tasks by mutableStateOf<List<TaskItem>>(emptyList())
        private set

    /** Window chooser for an open app; null when closed. */
    var sheet by mutableStateOf<WindowSheet?>(null)
        private set
    var message by mutableStateOf<String?>(null)
    /** Macs seen via mDNS: name -> ip. */
    val discovered = mutableStateMapOf<String, String>()

    var macLocked by mutableStateOf(false)
        private set
    /** Mirror the Mac's lock state: phone screen off when Mac locks, on when it unlocks. */
    var lockSync by mutableStateOf(prefs.getBoolean("lockSync", true))
        private set
    val screen = ScreenControl(ctx)
    /** Device admin granted (refreshed on resume; the user grants it in a system screen). */
    var adminActive by mutableStateOf(screen.isAdmin)
        private set
    /** Bumped when the Mac unlocks and we woke the phone; MainActivity then dismisses the keyguard. */
    var wakeSignal by mutableStateOf(0L)
        private set
    /** Activity is on screen (set by MainActivity onStart/onStop). */
    var visible = false
    private var lockedByUs = false

    private val discovery = Discovery(ctx) { name, ip -> onDiscovered(name, ip) }
    // Keeps Wi-Fi out of power-save while visible, cutting tap latency on many phones.
    private val wifiLock = ctx.applicationContext.getSystemService(WifiManager::class.java)
        .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "controlpanel").apply { setReferenceCounted(false) }

    private var streamJob: Job? = null
    @Volatile private var streamConn: HttpURLConnection? = null
    private val icons = HashMap<String, ImageBitmap>()
    private val iconDir = File(ctx.filesDir, "icons").apply { mkdirs() }

    init {
        prefs.getString("tiles", null)?.let { cached ->
            runCatching { tiles.addAll(parseTiles(JSONArray(cached))) }
        }
    }

    // ---- lifecycle ----

    fun onResume() {
        adminActive = screen.isAdmin
        wifiLock.acquire()
        discovery.start()
        startScanLoop()
        startStream(force = false)
        if (lockSync) startLinkService()
    }

    /** Called by LinkService after a process restart, when no activity exists yet. */
    fun ensureRunning() {
        startScanLoop()
        startStream(force = false)
    }

    // ---- lock sync ----

    fun updateLockSync(on: Boolean) {
        lockSync = on
        prefs.edit().putBoolean("lockSync", on).apply()
        if (on) {
            startLinkService()
        } else {
            ctx.stopService(Intent(ctx, LinkService::class.java))
            screen.removeAdmin()
            adminActive = false
        }
    }

    private fun startLinkService() = ctx.startForegroundService(Intent(ctx, LinkService::class.java))

    private fun applyMacLock(locked: Boolean) {
        if (locked == macLocked) return
        macLocked = locked
        if (!lockSync) return
        if (locked) {
            // Only blank the phone if the panel is what's on screen.
            if (!visible) return
            if (screen.lock()) lockedByUs = true
            else message = "Tap Allow at the top so the phone can follow your Mac's lock"
        } else if (lockedByUs) {
            lockedByUs = false
            screen.wake()
            wakeSignal = System.nanoTime()
        }
    }

    fun onPause() {
        // With lock sync on, LinkService keeps the link alive while the screen is off.
        if (lockSync) return
        stopStream()
        scanJob?.cancel()
        discovery.stop()
        if (wifiLock.isHeld) wifiLock.release()
    }

    // ---- subnet scan (fallback for routers that drop mDNS multicast) ----

    private var scanJob: Job? = null

    private fun startScanLoop() {
        if (scanJob?.isActive == true) return
        scanJob = scope.launch {
            while (isActive) {
                if (!connected) scanOnce()
                delay(if (connected) 15_000 else 4_000)
            }
        }
    }

    private suspend fun scanOnce() {
        val prefix = localPrefix() ?: return
        val io = Dispatchers.IO.limitedParallelism(64)
        coroutineScope {
            for (i in 1..254) launch(io) {
                val ip = "$prefix.$i"
                probe(ip)?.let { name -> withContext(Dispatchers.Main) { onDiscovered(name, ip) } }
            }
        }
    }

    /** Returns the agent's Mac name if [ip] runs the agent. */
    private fun probe(ip: String): String? = runCatching {
        Socket().use { it.connect(InetSocketAddress(ip, PORT), 800) }
        val c = open("GET", "/api/ping", ip, "", readTimeout = 1500)
        try {
            if (c.responseCode != 200) null
            else JSONObject(c.inputStream.bufferedReader().readText()).optString("name").ifEmpty { null }
        } finally { c.disconnect() }
    }.getOrNull()

    private fun localPrefix(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback && it.name.startsWith("wlan") }
            .flatMap { it.inetAddresses.asSequence() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull()?.hostAddress?.substringBeforeLast('.')
    }.getOrNull()

    private fun onDiscovered(name: String, ip: String) {
        discovered[name] = ip
        // Mac's IP changed (DHCP): follow it if it is the Mac we are paired with.
        if (paired && !connected && ip != host && (macName.isEmpty() || name == macName)) {
            host = ip
            prefs.edit().putString("host", ip).apply()
            startStream()
        }
    }

    // ---- pairing ----

    suspend fun pair(newHost: String, newPin: String): String? {
        val h = newHost.trim()
        val p = newPin.trim()
        val res = withContext(Dispatchers.IO) {
            runCatching { http("GET", "/api/state", null, h, p) }
        }
        val (code, body) = res.getOrElse { return "Can't reach $h:$PORT — same Wi-Fi? agent running?" }
        if (code == 401) return "Wrong PIN"
        if (code != 200) return "Mac replied $code"
        host = h
        pin = p
        prefs.edit().putString("host", h).putString("pin", p).apply()
        applyState(JSONObject(body))
        startStream()
        return null
    }

    fun unpair() {
        stopStream()
        pin = null
        connected = false
        prefs.edit().remove("pin").apply()
    }

    // ---- live connection ----

    private fun startStream(force: Boolean = true) {
        if (!paired) return
        if (!force && streamJob?.isActive == true) return
        stopStream()
        streamJob = scope.launch {
            var backoff = 300L
            while (isActive) {
                try {
                    loadState()
                    backoff = 300L
                    withContext(Dispatchers.IO) { readEvents() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is AuthException) { unpair(); message = "PIN rejected — pair again"; return@launch }
                }
                connected = false
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(3000)
            }
        }
    }

    private fun stopStream() {
        streamJob?.cancel()
        streamJob = null
        streamConn?.disconnect()
        streamConn = null
    }

    private suspend fun loadState() {
        val (code, body) = withContext(Dispatchers.IO) { http("GET", "/api/state", null) }
        if (code == 401) throw AuthException()
        if (code != 200) throw IOException("state $code")
        applyState(JSONObject(body))
        connected = true
    }

    /** Blocks on the SSE stream until it breaks. Mac pings every 5s; 12s silence = dead link. */
    private fun readEvents() {
        val c = open("GET", "/api/events", host!!, pin!!, readTimeout = 12_000)
        streamConn = c
        try {
            if (c.responseCode == 401) throw AuthException()
            if (c.responseCode != 200) throw IOException("events ${c.responseCode}")
            val reader = c.inputStream.bufferedReader()
            var event = ""
            while (true) {
                val line = reader.readLine() ?: throw IOException("stream closed")
                when {
                    line.startsWith("event:") -> event = line.substring(6).trim()
                    line.startsWith("data:") -> {
                        val data = line.substring(5).trim()
                        val ev = event
                        scope.launch { onEvent(ev, data) }
                    }
                }
            }
        } finally {
            c.disconnect()
        }
    }

    private fun onEvent(event: String, data: String) {
        connected = true
        when (event) {
            "running" -> applyRunning(JSONObject(data))
            "recent" -> recent = JSONArray(data).strings()
            "tasks" -> applyTasks(JSONObject(data))
            "tiles" -> setTiles(parseTiles(JSONArray(data)))
            "locked" -> applyMacLock(JSONObject(data).optBoolean("locked"))
        }
    }

    private fun applyState(o: JSONObject) {
        macName = o.optString("name", macName)
        setTiles(parseTiles(o.getJSONArray("tiles")))
        val a = o.getJSONArray("apps")
        apps = (0 until a.length()).map { a.getJSONObject(it).let { j -> AppEntry(j.getString("id"), j.getString("name")) } }
        apps.forEach { names[it.id] = it.name }
        running = o.getJSONArray("running").strings()
        front = o.optString("front")
        recent = o.optJSONArray("recent")?.strings() ?: emptyList()
        o.optJSONObject("tasks")?.let(::applyTasks)
        applyMacLock(o.optBoolean("locked"))
        prefs.edit().putString("name", macName).apply()
    }

    private fun applyRunning(o: JSONObject) {
        running = o.getJSONArray("apps").strings()
        front = o.optString("front")
        o.optJSONObject("names")?.let { n -> n.keys().forEach { names[it] = n.getString(it) } }
    }

    private fun applyTasks(o: JSONObject) {
        tasksConfigured = o.optBoolean("configured")
        tasksConnected = o.optBoolean("connected")
        val l = o.optJSONArray("lists") ?: JSONArray()
        taskLists = (0 until l.length()).map { l.getJSONObject(it).let { j -> TaskList(j.optString("id"), j.optString("name"), j.optString("color")) } }
        val t = o.optJSONArray("tasks") ?: JSONArray()
        tasks = (0 until t.length()).map {
            t.getJSONObject(it).let { j ->
                TaskItem(
                    j.optString("id"), j.optString("projectId"), j.optString("title"), j.optInt("priority"),
                    j.optBoolean("allDay", true), if (j.has("due")) j.getLong("due") else null,
                )
            }
        }
    }

    /** Tasks due today or overdue. */
    fun todayTasks(): List<TaskItem> {
        val end = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
            add(java.util.Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis
        return tasks.filter { it.due != null && it.due < end }
    }

    fun completeTask(id: String) {
        tasks = tasks.filter { it.id != id }  // optimistic; the Mac broadcasts the real list
        command("task:$id", "/api/tasks/complete", JSONObject().put("id", id))
    }

    fun deleteTask(id: String) {
        tasks = tasks.filter { it.id != id }
        command("task:$id", "/api/tasks/delete", JSONObject().put("id", id))
    }

    fun rescheduleTask(id: String, to: String) =
        command("task:$id", "/api/tasks/reschedule", JSONObject().put("id", id).put("to", to))

    fun addTask(title: String, projectId: String?, due: String) =
        command("task:add", "/api/tasks/add", JSONObject().put("title", title).put("projectId", projectId ?: "").put("due", due))

    fun connectTickTick() = command("task:connect", "/api/tasks/connect", JSONObject()) {
        message = "Finish signing in to TickTick in your Mac's browser"
    }

    fun refreshTasks() = command("task:refresh", "/api/tasks/refresh", JSONObject())

    fun appName(id: String) = names[id] ?: id.substringAfterLast('.')

    private fun JSONArray.strings() = (0 until length()).map { getString(it) }

    private fun setTiles(list: List<Tile>) {
        tiles.clear()
        tiles.addAll(list)
        prefs.edit().putString("tiles", JSONArray(list.map { it.toJson().put("name", it.name) }).toString()).apply()
    }

    private fun parseTiles(a: JSONArray) = (0 until a.length()).map { Tile.from(a.getJSONObject(it)) }

    // ---- commands ----

    fun run(t: Tile) = command(t.id, "/api/run", JSONObject().put("tile", t.id), retry = t.type == "app")

    /** Open (or focus) an app by bundle id. */
    fun launch(appId: String, key: String) = command(key, "/api/run", JSONObject().put("app", appId), retry = true)

    /** Tap on an open app: Mac focuses it, or returns its windows when there are several. */
    fun activate(appId: String, key: String) = command(key, "/api/activate", JSONObject().put("app", appId), retry = true) { res ->
        res.optJSONArray("windows")?.let { sheet = WindowSheet(appId, parseWindows(it)) }
    }

    fun openSheet(appId: String) {
        sheet = WindowSheet(appId, null)
        scope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { http("GET", "/api/windows?app=$appId", null) } }
            val wins = res.getOrNull()?.second?.let { runCatching { JSONObject(it).getJSONArray("windows") }.getOrNull() }
            if (sheet?.appId == appId) sheet = WindowSheet(appId, wins?.let(::parseWindows) ?: emptyList())
        }
    }

    fun closeSheet() { sheet = null }

    fun focusWindow(appId: String, windowId: Long) {
        command("app:$appId", "/api/window", JSONObject().put("app", appId).put("window", windowId), retry = true)
    }

    /** Close one window (its red close button); the sheet updates with what's left. */
    fun closeWindow(appId: String, windowId: Long) {
        sheet?.takeIf { it.appId == appId }?.let { s -> sheet = s.copy(windows = s.windows?.filter { it.id != windowId }) }
        command("win:$windowId", "/api/window", JSONObject().put("app", appId).put("window", windowId).put("op", "close")) { res ->
            val left = res.optJSONArray("windows") ?: return@command
            if (sheet?.appId == appId) sheet = WindowSheet(appId, parseWindows(left))
        }
    }

    /** Open the TickTick Mac app on this task. */
    fun openTask(id: String) = command("task:$id", "/api/tasks/open", JSONObject().put("id", id))

    fun appOp(appId: String, op: String) {
        command("app:$appId", "/api/app-op", JSONObject().put("app", appId).put("op", op))
    }

    suspend fun preview(windowId: Long): ImageBitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val c = open("GET", "/api/preview/$windowId.jpg", host!!, pin!!, readTimeout = 5000)
            try {
                if (c.responseCode == 200) c.inputStream.use { BitmapFactory.decodeStream(it) }?.asImageBitmap() else null
            } finally { c.disconnect() }
        }.getOrNull()
    }

    private fun parseWindows(a: JSONArray) = (0 until a.length()).map {
        a.getJSONObject(it).let { w -> MacWindow(w.getLong("id"), w.optString("title"), w.optBoolean("minimized")) }
    }

    /**
     * POSTs [body] to [path]. On failure marks [key] as errored (tile shakes) and shows the message.
     * [retry]: safe to resend once (idempotent), covers a stale keep-alive socket.
     */
    private fun command(
        key: String, path: String, body: JSONObject, retry: Boolean = false,
        onOk: (JSONObject) -> Unit = {},
    ) {
        scope.launch {
            val text = body.toString()
            val res = withContext(Dispatchers.IO) {
                runCatching { http("POST", path, text) }
                    .recoverCatching { if (retry) http("POST", path, text) else throw it }
            }
            val json = res.getOrNull()?.second?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (json?.optBoolean("ok") == true) {
                onOk(json)
            } else {
                errors[key] = System.nanoTime()
                message = json?.optString("error")?.takeIf { it.isNotEmpty() } ?: "Mac not reachable"
            }
        }
    }

    /** Optimistic local update, then persist on the Mac. */
    fun updateTiles(list: List<Tile>) {
        setTiles(list)
        scope.launch {
            val body = JSONObject().put("tiles", JSONArray(list.map { it.toJson() })).toString()
            val res = withContext(Dispatchers.IO) { runCatching { http("PUT", "/api/tiles", body) } }
            if (res.getOrNull()?.first != 200) message = "Couldn't save layout on Mac"
        }
    }

    fun addTile(t: Tile) = updateTiles(tiles + t)

    fun removeTile(id: String) = updateTiles(tiles.filter { it.id != id })

    fun moveTile(id: String, by: Int) {
        val list = tiles.toMutableList()
        val i = list.indexOfFirst { it.id == id }
        val j = i + by
        if (i < 0 || j !in list.indices) return
        list.add(j, list.removeAt(i))
        updateTiles(list)
    }

    // ---- icons ----

    fun cachedIcon(appId: String): ImageBitmap? = icons[appId]

    suspend fun icon(appId: String): ImageBitmap? {
        icons[appId]?.let { return it }
        val bmp = withContext(Dispatchers.IO) {
            val f = File(iconDir, appId.replace('/', '_') + ".png")
            if (!f.exists()) {
                runCatching {
                    val c = open("GET", "/api/icon/$appId.png", host ?: return@withContext null, pin ?: "")
                    try {
                        if (c.responseCode == 200) {
                            val tmp = File(iconDir, f.name + ".tmp")
                            c.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                            tmp.renameTo(f)
                        }
                    } finally { c.disconnect() }
                }
            }
            if (f.exists()) BitmapFactory.decodeFile(f.path)?.asImageBitmap() else null
        }
        bmp?.let { icons[appId] = it }
        return bmp
    }

    // ---- http ----

    private fun open(method: String, path: String, h: String, p: String, readTimeout: Int = 4000): HttpURLConnection =
        (URL("http://$h:$PORT$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 2000
            this.readTimeout = readTimeout
            setRequestProperty("X-Token", p)
        }

    private fun http(method: String, path: String, body: String?, h: String = host!!, p: String = pin!!): Pair<Int, String> {
        // No disconnect() after reading: lets HttpURLConnection reuse the keep-alive socket for the next tap.
        val c = open(method, path, h, p)
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        return code to text
    }

    private class AuthException : IOException("unauthorized")

    companion object {
        const val PORT = 8765

        // One Controller per process so activity re-creation or a service restart shares the live link.
        @Volatile private var instance: Controller? = null

        fun get(ctx: Context): Controller =
            instance ?: synchronized(this) { instance ?: Controller(ctx.applicationContext).also { instance = it } }
    }
}
