package com.sawan.controlpanel

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

// Smart lists, in TickTick's sidebar order (before Inbox and user lists).
private const val TODAY = "__today"
private const val TOMORROW = "__tomorrow"
private const val WEEK = "__week"

private val Orange = Color(0xFFFF9F0A)
private val Indigo = Color(0xFF5E5CE6)
private val Blue = Color(0xFF0A84FF)

/** TickTick priority colors: high red, medium yellow/orange, low blue, none gray. */
private fun priorityColor(p: Int) = when (p) {
    5 -> Red
    3 -> Orange
    1 -> Blue
    else -> Label2
}

private fun listColor(hex: String): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(Accent)

private fun startOfDay(offsetDays: Int = 0): Long = Calendar.getInstance().apply {
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    add(Calendar.DAY_OF_MONTH, offsetDays)
}.timeInMillis

/** Past its date (all-day) or its time (timed). */
private fun isLate(t: TaskItem): Boolean {
    val due = t.due ?: return false
    return if (t.allDay) due < startOfDay() else due < System.currentTimeMillis()
}

/** Right-aligned date label, TickTick style: time for today, a day name otherwise. */
private fun dueLabel(t: TaskItem): String? {
    val due = t.due ?: return null
    val time = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(due))
    return when {
        due >= startOfDay() && due < startOfDay(1) -> if (t.allDay) "Today" else time
        due >= startOfDay(-1) && due < startOfDay() -> "Yesterday"
        due >= startOfDay(1) && due < startOfDay(2) -> if (t.allDay) "Tomorrow" else "Tomorrow, $time"
        due >= startOfDay(2) && due < startOfDay(7) -> SimpleDateFormat("EEEE", Locale.getDefault()).format(Date(due))
        else -> SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(due))
    }
}

private fun sorted(list: List<TaskItem>) =
    list.sortedWith(compareBy<TaskItem>({ it.due ?: Long.MAX_VALUE }, { -it.priority }, { it.title.lowercase() }))

/** Section key + order for TickTick's date grouping. [byDay] splits the next 7 days by weekday. */
private fun bucket(t: TaskItem, byDay: Boolean): Pair<Int, String> {
    val due = t.due ?: return 90 to "No Date"
    return when {
        due < startOfDay() -> 0 to "Overdue"
        due < startOfDay(1) -> 1 to "Today"
        due < startOfDay(2) -> 2 to "Tomorrow"
        due < startOfDay(7) -> if (byDay) {
            val d = ((due - startOfDay()) / 86_400_000L).toInt()
            (2 + d) to SimpleDateFormat("EEEE", Locale.getDefault()).format(Date(due))
        } else 10 to "Next 7 Days"
        else -> 20 to "Later"
    }
}

private fun groups(list: List<TaskItem>, byDay: Boolean): List<Pair<String, List<TaskItem>>> =
    list.groupBy { bucket(it, byDay) }.toSortedMap(compareBy { it.first })
        .map { (k, v) -> k.second to sorted(v) }

@Composable
fun TasksPage(c: Controller) {
    when {
        !c.tasksConfigured -> TasksSetup(
            "Connect TickTick",
            "Paste your TickTick API token into ticktick.json on the Mac.",
            null,
        )
        !c.tasksConnected -> TasksSetup(
            "TickTick not connected",
            "The token was rejected or is missing. Paste a fresh one into ticktick.json on the Mac.",
        ) { c.connectTickTick() }
        else -> TasksBoard(c)
    }
}

@Composable
private fun TasksSetup(title: String, body: String, onConnect: (() -> Unit)?) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Txt("☑", style(44))
        Spacer(Modifier.height(10.dp))
        Txt(title, style(22, Label, FontWeight.SemiBold))
        Spacer(Modifier.height(6.dp))
        Txt(body, style(14, Label2))
        if (onConnect != null) {
            Spacer(Modifier.height(18.dp))
            Btn("Sign in on Mac", filled = true, onClick = onConnect)
        }
    }
}

@Composable
private fun TasksBoard(c: Controller) {
    var selected by rememberSaveable { mutableStateOf(TODAY) }
    var sidebar by rememberSaveable { mutableStateOf(true) }
    val sideW by animateDpAsState(if (sidebar) 210.dp else 0.dp, spring(dampingRatio = 0.9f, stiffness = 500f), label = "side")
    val collapsed = remember { mutableStateMapOf<String, Boolean>() }
    val dayEnd = startOfDay(1)

    val today = c.tasks.filter { it.due != null && it.due < dayEnd }
    val tomorrow = c.tasks.filter { it.due != null && it.due >= dayEnd && it.due < startOfDay(2) }
    val week = c.tasks.filter { it.due != null && it.due < startOfDay(7) }
    val list = c.taskLists.firstOrNull { it.id == selected }
    val inboxId = c.taskLists.firstOrNull()?.id

    val (title, color, shown) = when (selected) {
        TODAY -> Triple("Today", Accent, today)
        TOMORROW -> Triple("Tomorrow", Orange, tomorrow)
        WEEK -> Triple("Next 7 Days", Indigo, week)
        else -> Triple(list?.name ?: "Tasks", if (list?.id == inboxId) Blue else listColor(list?.color ?: ""), c.tasks.filter { it.projectId == selected })
    }
    val smart = selected == TODAY || selected == TOMORROW || selected == WEEK
    val names = c.taskLists.associate { it.id to it.name }
    val sections = when (selected) {
        TOMORROW -> listOf("Tomorrow" to sorted(shown))
        else -> groups(shown, byDay = selected == WEEK)
    }

    Row(Modifier.fillMaxSize().padding(start = 14.dp, end = 14.dp, bottom = 10.dp)) {
        // Sidebar: smart lists, then Inbox, then user lists.
        LazyColumn(
            Modifier.width(sideW).fillMaxHeight().clip(RoundedCornerShape(14.dp)).background(Grouped),
            contentPadding = PaddingValues(6.dp),
        ) {
            item { SideRow(Calendar.getInstance().get(Calendar.DAY_OF_MONTH).toString(), "Today", today.size, Accent, selected == TODAY) { selected = TODAY } }
            item { SideRow("☀", "Tomorrow", tomorrow.size, Orange, selected == TOMORROW) { selected = TOMORROW } }
            item { SideRow("7", "Next 7 Days", week.size, Indigo, selected == WEEK) { selected = WEEK } }
            item { Box(Modifier.padding(horizontal = 10.dp, vertical = 6.dp).fillMaxWidth().height(0.5.dp).background(Fill2)) }
            items(c.taskLists, key = { it.id }) { l ->
                val isInbox = l.id == inboxId
                SideRow(if (isInbox) "📥" else null, l.name, c.tasks.count { it.projectId == l.id },
                    if (isInbox) Blue else listColor(l.color), selected == l.id) { selected = l.id }
            }
        }
        Spacer(Modifier.width(sideW * (18f / 210f)))

        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Collapse the lists for a full-width, low-distraction to-do view.
                Txt(
                    "☰", style(20, if (sidebar) Label2 else Accent),
                    Modifier.bouncy("side", 0.8f) { sidebar = !sidebar }.padding(end = 12.dp, top = 6.dp, bottom = 6.dp),
                )
                Txt(title, style(26, Label, FontWeight.Bold), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Txt("↻", style(20, Label2), Modifier.bouncy("refresh", 0.8f) { c.refreshTasks() }.padding(10.dp))
            }
            Spacer(Modifier.height(6.dp))
            AddTaskBar(
                listName = title, accent = color,
                defaultDue = when (selected) { TODAY, WEEK -> "today"; TOMORROW -> "tomorrow"; else -> "none" },
                key = selected,
            ) { text, due -> c.addTask(text, if (smart) null else selected, due) }
            Spacer(Modifier.height(6.dp))

            if (shown.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Txt(if (selected == TODAY) "All done for today 🎉" else "No tasks", style(16, Label2))
                }
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    for ((name, items) in sections) {
                        val key = "$selected/$name"
                        val isCollapsed = collapsed[key] == true
                        item(key = "h:$key") {
                            SectionHeader(name, items.size, isCollapsed,
                                onPostpone = if (name == "Overdue") ({ items.forEach { c.rescheduleTask(it.id, "today") } }) else null,
                            ) { collapsed[key] = !isCollapsed }
                        }
                        if (!isCollapsed) {
                            items(items, key = { it.id }) { t -> TaskRow(c, t, listName = if (smart) names[t.projectId] else null) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SideRow(glyph: String?, name: String, count: Int, color: Color, selected: Boolean, onTap: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (selected) Fill2 else Color.Transparent)
            .bouncy(name, 0.96f, onTap = onTap).padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (glyph == null) Box(Modifier.size(10.dp).clip(CircleShape).background(color))
            else Txt(glyph, style(13, color, FontWeight.Bold).copy(textAlign = TextAlign.Center))
        }
        Spacer(Modifier.width(8.dp))
        Txt(name, style(15, Label), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (count > 0) Txt("$count", style(14, Label2))
    }
}

/** TickTick's always-visible quick-add field: type, press Enter. Due date chip defaults per list. */
@Composable
private fun AddTaskBar(listName: String, accent: Color, defaultDue: String, key: String, onAdd: (String, String) -> Unit) {
    var text by remember(key) { mutableStateOf("") }
    var due by remember(key) { mutableStateOf(defaultDue) }
    val submit = { if (text.isNotBlank()) { onAdd(text.trim(), due); text = "" } }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Field(text, { text = it }, "＋  Add task to \"$listName\"", modifier = Modifier.weight(1f), onDone = submit)
        for ((k, label) in listOf("today" to "Today", "tomorrow" to "Tmrw", "none" to "No date")) {
            Txt(
                label, style(13, if (due == k) accent else Label2, FontWeight.Medium),
                Modifier.clip(RoundedCornerShape(8.dp)).background(if (due == k) accent.copy(alpha = 0.16f) else Color.Transparent)
                    .bouncy("due$k", 0.92f) { due = k }.padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun SectionHeader(name: String, count: Int, collapsed: Boolean, onPostpone: (() -> Unit)?, onToggle: () -> Unit) {
    val rot by animateFloatAsState(if (collapsed) -90f else 0f, spring(stiffness = 500f), label = "chev")
    Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).bouncy("sec$name", 0.98f, onTap = onToggle).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt("⌄", style(14, Label2), Modifier.graphicsLayer { rotationZ = rot })
            Spacer(Modifier.width(8.dp))
            Txt(name, style(14, if (name == "Overdue") Red else Label, FontWeight.SemiBold))
            Spacer(Modifier.width(8.dp))
            Txt("$count", style(13, Label2))
        }
        if (onPostpone != null) {
            Txt("Postpone", style(13, Accent, FontWeight.Medium), Modifier.bouncy("postpone", 0.92f, onTap = onPostpone).padding(8.dp))
        }
    }
}

/**
 * TickTick-style row: priority-colored square checkbox, title, date on the right (red when late).
 * Tap the box to complete; swipe left for Tomorrow / Next Week / Delete. Right swipes are left
 * alone so the pager still works.
 */
@Composable
private fun TaskRow(c: Controller, t: TaskItem, listName: String?) {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val settle = remember { Animatable(0f) }
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    val x = if (dragging) dragX else settle.value
    var done by remember { mutableStateOf(false) }
    val fill by animateFloatAsState(if (done) 1f else 0f, spring(dampingRatio = 0.55f, stiffness = 600f), label = "check")
    val reveal = 300.dp
    fun closeRow() = scope.launch { settle.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)) }
    val box = RoundedCornerShape(5.dp)

    // clipToBounds: the row slides left under its actions without drawing over the sidebar.
    Box(Modifier.fillMaxWidth().clipToBounds().shakeOn(c.errors["task:${t.id}"])) {
        Row(Modifier.align(Alignment.CenterEnd).width(reveal).height(56.dp)) {
            SwipeAction("Tomorrow", Orange) { c.rescheduleTask(t.id, "tomorrow"); closeRow() }
            SwipeAction("Next Week", Indigo) { c.rescheduleTask(t.id, "next_week"); closeRow() }
            SwipeAction("Delete", Red) { c.deleteTask(t.id) }
        }
        Row(
            Modifier.fillMaxWidth().height(56.dp)
                .offset { IntOffset(x.roundToInt(), 0) }
                .background(Bg)
                .pointerInput(t.id) {
                    val max = reveal.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val start = settle.value
                        // Claim only leftward drags (or drags on an open row) so right swipes still turn pages.
                        val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                            if (over < 0 || start < 0) change.consume()
                        } ?: return@awaitEachGesture
                        val vt = VelocityTracker().apply { addPosition(drag.uptimeMillis, drag.position) }
                        var raw = start
                        dragX = start
                        dragging = true
                        horizontalDrag(drag.id) { ch ->
                            vt.addPosition(ch.uptimeMillis, ch.position)
                            raw += ch.positionChange().x
                            // Rubber-band past either end instead of a hard stop.
                            dragX = when {
                                raw > 0 -> raw * 0.2f
                                raw < -max -> -max + (raw + max) * 0.25f
                                else -> raw
                            }
                            ch.consume()
                        }
                        val v = vt.calculateVelocity().x
                        val target = when {
                            v < -900f -> -max
                            v > 900f -> 0f
                            dragX < -max / 2 -> -max
                            else -> 0f
                        }
                        scope.launch {
                            settle.snapTo(dragX)
                            dragging = false
                            settle.animateTo(target, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow), initialVelocity = v)
                        }
                    }
                }
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val pc = priorityColor(t.priority)
            Box(
                Modifier.size(22.dp).bouncy("chk" + t.id, 0.8f) {
                    if (done) return@bouncy
                    done = true
                    haptic(view, android.view.HapticFeedbackConstants.CONTEXT_CLICK)
                    scope.launch { delay(380); c.completeTask(t.id) }
                }.clip(box).border(2.dp, pc, box),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(22.dp).graphicsLayer { scaleX = fill; scaleY = fill }.clip(box).background(pc))
                if (done) Txt("✓", style(13, Color.White, FontWeight.Bold))
            }
            Spacer(Modifier.width(14.dp))
            Row(
                Modifier.weight(1f).fillMaxHeight().bouncy("row" + t.id, 0.98f) {
                    if (settle.value < 0) closeRow()
                    else c.openTask(t.id)
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Txt(t.title, style(16, if (done) Label2 else Label), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (listName != null) Txt(listName, style(12, Label2), maxLines = 1)
                }
                dueLabel(t)?.let {
                    Spacer(Modifier.width(10.dp))
                    Txt(it, style(13, if (isLate(t)) Red else Accent))
                }
            }
        }
        Box(Modifier.align(Alignment.BottomEnd).fillMaxWidth().padding(start = 40.dp).height(0.5.dp).background(Fill))
    }
}

@Composable
private fun SwipeAction(label: String, color: Color, onTap: () -> Unit) {
    Box(
        Modifier.width(100.dp).fillMaxHeight().background(color).bouncy(label, 0.95f, onTap = onTap),
        contentAlignment = Alignment.Center,
    ) { Txt(label, style(14, Color.White, FontWeight.SemiBold)) }
}
