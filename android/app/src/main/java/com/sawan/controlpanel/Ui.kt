package com.sawan.controlpanel

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

// iOS dark system palette + brand accent.
internal val Bg = Color.Black
internal val Grouped = Color(0xFF1C1C1E)
internal val Fill = Color(0xFF2C2C2E)
internal val Fill2 = Color(0xFF3A3A3C)
internal val Label = Color.White
internal val Label2 = Color(0xFF8E8E93)
internal val Accent = Color(0xFF00ABC5)
internal val Red = Color(0xFFFF453A)

private const val ADD_ID = "__add"
private val SECTIONS = listOf("Tasks", "Open", "Recent", "Quick")
private const val TASKS = 0
private const val OPEN = 1
private const val RECENT = 2
private const val QUICK = 3

internal fun style(size: Int, color: Color = Label, weight: FontWeight = FontWeight.Normal) =
    TextStyle(color = color, fontSize = size.sp, fontWeight = weight)

/** Bounds (in root coordinates) of the focused text field; a touch anywhere else dismisses the keyboard. */
private var focusedField: Rect? = null

@Composable
fun App(c: Controller) {
    val focus = LocalFocusManager.current
    Box(
        Modifier.fillMaxSize().background(Bg).pointerInput(Unit) {
            // Initial pass: observe every touch before children handle it, without consuming it.
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val f = focusedField
                if (f != null && !f.contains(down.position)) focus.clearFocus()
            }
        },
    ) {
        if (c.paired) DeckScreen(c) else SetupScreen(c)
        c.message?.let { msg ->
            LaunchedEffect(msg) { delay(3500); c.message = null }
            Row(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 20.dp)
                    .clip(RoundedCornerShape(50)).background(Grouped).padding(horizontal = 18.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(Red))
                Spacer(Modifier.width(10.dp))
                Txt(msg, style(14))
            }
        }
    }
}

// ---------------- Motion ----------------

internal fun haptic(view: View, kind: Int = HapticFeedbackConstants.KEYBOARD_TAP) {
    @Suppress("DEPRECATION")
    view.performHapticFeedback(kind, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING)
}

/**
 * iOS-style press: springs down and dims on touch, bounces back with a little overshoot on release.
 * Haptic fires on touch-down so the tap feels instant.
 */
@Composable
internal fun Modifier.bouncy(
    key: Any?,
    pressedScale: Float = 0.86f,
    onLongPress: (() -> Unit)? = null,
    onTap: () -> Unit,
): Modifier {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val scale = remember { Animatable(1f) }
    val tap by rememberUpdatedState(onTap)
    val long by rememberUpdatedState(onLongPress)
    val hasLong = onLongPress != null
    return this
        .graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
            // Dim in step with the squeeze, like a pressed iOS icon.
            alpha = 0.55f + 0.45f * ((scale.value - pressedScale) / (1f - pressedScale)).coerceIn(0f, 1f)
        }
        .pointerInput(key, hasLong) {
            detectTapGestures(
                onPress = {
                    haptic(view)
                    scope.launch { scale.animateTo(pressedScale, spring(dampingRatio = 1f, stiffness = Spring.StiffnessHigh)) }
                    tryAwaitRelease()
                    scope.launch { scale.animateTo(1f, spring(dampingRatio = 0.42f, stiffness = 520f)) }
                },
                onLongPress = if (hasLong) { _ -> haptic(view, HapticFeedbackConstants.LONG_PRESS); long?.invoke() } else null,
                onTap = { tap() },
            )
        }
}

/** Horizontal "wrong passcode" shake whenever [trigger] changes to a new non-null value. */
@Composable
internal fun Modifier.shakeOn(trigger: Long?): Modifier {
    val x = remember { Animatable(0f) }
    val view = LocalView.current
    LaunchedEffect(trigger) {
        if (trigger == null) return@LaunchedEffect
        haptic(view, HapticFeedbackConstants.LONG_PRESS)
        for (v in listOf(-12f, 10f, -8f, 6f, -3f, 0f)) x.animateTo(v, tween(45))
    }
    return graphicsLayer { translationX = x.value * density }
}

/** Home-screen edit-mode jiggle; slightly different speed per tile so they don't move in sync. */
@Composable
private fun Modifier.jiggle(active: Boolean, seed: String): Modifier {
    if (!active) return this
    val period = 115 + seed.hashCode().mod(40)
    val rot by rememberInfiniteTransition(label = "jiggle").animateFloat(
        -1.8f, 1.8f, infiniteRepeatable(tween(period, easing = LinearEasing), RepeatMode.Reverse), label = "rot",
    )
    return graphicsLayer { rotationZ = rot }
}

// ---------------- Setup ----------------

@Composable
private fun SetupScreen(c: Controller) {
    var host by remember { mutableStateOf(c.host ?: "") }
    var pin by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(c.discovered.size) { if (host.isEmpty()) c.discovered.values.firstOrNull()?.let { host = it } }

    Row(Modifier.fillMaxSize().padding(32.dp), horizontalArrangement = Arrangement.spacedBy(40.dp)) {
        Column(Modifier.weight(1f)) {
            Txt("Control Panel", style(30, weight = FontWeight.Bold))
            Spacer(Modifier.height(6.dp))
            Txt("Connect to the Mac agent on your Wi-Fi.", style(15, Label2))
            Spacer(Modifier.height(24.dp))
            Txt(if (c.discovered.isEmpty()) "SEARCHING…" else "FOUND ON WI-FI", style(12, Label2, FontWeight.Medium))
            Spacer(Modifier.height(8.dp))
            Column(Modifier.clip(RoundedCornerShape(12.dp)).background(Grouped)) {
                for ((name, ip) in c.discovered) {
                    Row(
                        Modifier.fillMaxWidth().bouncy(ip, 0.97f) { host = ip }.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Txt(name, style(16), Modifier.weight(1f))
                        Txt(if (ip == host) "✓" else ip, style(14, if (ip == host) Accent else Label2))
                    }
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Field(host, { host = it }, "Mac IP (e.g. 192.168.1.20)", KeyboardType.Uri)
            Field(pin, { pin = it.filter(Char::isDigit).take(6) }, "6-digit PIN", KeyboardType.NumberPassword, secret = true)
            Txt("PIN: run  ~/Library/Application\\ Support/ControlPanel/controlpanel pin  on the Mac", style(12, Label2))
            Btn(if (busy) "Connecting…" else "Connect", Modifier.fillMaxWidth(), filled = true) {
                if (busy || host.isBlank() || pin.length != 6) return@Btn
                busy = true
                error = null
                scope.launch { error = c.pair(host, pin); busy = false }
            }
            error?.let { Txt(it, style(14, Red)) }
        }
    }
}

// ---------------- Deck ----------------

@Composable
private fun DeckScreen(c: Controller) {
    var editing by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<String?>(null) }
    var picker by remember { mutableStateOf(false) }
    val pager = rememberPagerState { SECTIONS.size }
    val scope = rememberCoroutineScope()

    val focus = LocalFocusManager.current
    LaunchedEffect(pager.currentPage) {
        focus.clearFocus()
        if (pager.currentPage != QUICK) { editing = false; selected = null }
    }
    BackHandler(editing || picker) {
        if (picker) picker = false else { editing = false; selected = null }
    }

    Column(Modifier.fillMaxSize()) {
        if (c.lockSync && !c.adminActive) {
            val ctx = LocalContext.current
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp))
                    .background(Grouped).padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Txt("🔒  Let the phone screen lock and wake with your Mac", style(14), Modifier.weight(1f))
                Btn("Not now", tint = Label2) { c.updateLockSync(false) }
                Spacer(Modifier.width(8.dp))
                Btn("Allow", filled = true) { ctx.startActivity(c.screen.adminIntent()) }
            }
        }
        TopBar(c, pager, editing, onSection = { i ->
            scope.launch { pager.animateScrollToPage(i, animationSpec = spring(dampingRatio = 0.9f, stiffness = 380f)) }
        }) { editing = !editing; selected = null }

        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val gap = 10.dp
            val cols = ((maxWidth - 28.dp) / 104.dp).toInt().coerceAtLeast(1)
            val rows = ((maxHeight - 8.dp) / 112.dp).toInt().coerceAtLeast(1)
            val rowHeight = (maxHeight - 8.dp - gap * (rows - 1)) / rows

            HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 3) { page ->
                when (page) {
                    OPEN -> if (c.running.isEmpty()) Empty("No apps open") else
                        TileGrid(c.running, { it }, cols, rowHeight, gap) { id ->
                            AppTile(
                                icon = { AppIcon(c, id) }, label = c.appName(id),
                                dot = if (id == c.front) Accent else null, error = c.errors["app:$id"],
                                onLongPress = { c.openSheet(id) },
                            ) { c.activate(id, "app:$id") }
                        }

                    RECENT -> if (c.recent.isEmpty()) Empty("No recent apps") else
                        TileGrid(c.recent, { it }, cols, rowHeight, gap) { id ->
                            AppTile(icon = { AppIcon(c, id) }, label = c.appName(id), dot = null, error = c.errors["app:$id"]) {
                                c.launch(id, "app:$id")
                            }
                        }

                    TASKS -> TasksPage(c)

                    else -> {
                        val items = if (editing) c.tiles + Tile(ADD_ID, "add") else c.tiles.toList()
                        TileGrid(items, { it.id }, cols, rowHeight, gap) { t ->
                            if (t.id == ADD_ID) AddTile { picker = true }
                            else QuickTile(c, t, editing, selected == t.id) {
                                when {
                                    editing -> selected = if (selected == t.id) null else t.id
                                    t.action == "tasks_today" -> scope.launch {
                                        pager.animateScrollToPage(TASKS, animationSpec = spring(dampingRatio = 0.9f, stiffness = 380f))
                                    }
                                    else -> c.run(t)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (editing) EditBar(c, selected, onRemoved = { selected = null }, onAdd = { picker = true })
    }
    if (picker) Picker(c) { picker = false }
    c.sheet?.let { s -> key(s.appId) { WindowSheetView(c, s) } }
}

@Composable
private fun <T> TileGrid(
    items: List<T>, key: (T) -> Any, cols: Int, rowHeight: Dp, gap: Dp,
    content: @Composable (T) -> Unit,
) {
    LazyVerticalGrid(
        GridCells.Fixed(cols), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(gap),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(items, key = key) { Box(Modifier.height(rowHeight)) { content(it) } }
    }
}

@Composable
private fun Empty(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Txt(text, style(15, Label2)) }
}

@Composable
private fun TopBar(c: Controller, pager: PagerState, editing: Boolean, onSection: (Int) -> Unit, onEdit: () -> Unit) {
    val time by produceState("") {
        val fmt = SimpleDateFormat("h:mm", Locale.getDefault())
        while (true) { value = fmt.format(Date()); delay(5_000) }
    }
    Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (c.connected) Accent else Red))
            Spacer(Modifier.width(8.dp))
            Txt(
                when {
                    !c.connected -> "Reconnecting…"
                    c.macLocked -> "🔒 Locked"
                    else -> c.macName.ifEmpty { "Mac" }
                },
                style(13, if (c.connected) Label2 else Red), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Segmented(SECTIONS, pager, onSection)
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            if (pager.currentPage == QUICK) {
                Txt(
                    if (editing) "Done" else "Edit", style(15, Accent, if (editing) FontWeight.SemiBold else FontWeight.Normal),
                    Modifier.bouncy("edit", 0.9f, onTap = onEdit).padding(horizontal = 10.dp, vertical = 6.dp),
                )
                Spacer(Modifier.width(8.dp))
            }
            Txt(time, style(15, Label, FontWeight.SemiBold))
        }
    }
}

/** iOS segmented control whose thumb tracks the pager position while swiping. */
@Composable
private fun Segmented(labels: List<String>, pager: PagerState, onSelect: (Int) -> Unit) {
    val segW = 78.dp
    Box(Modifier.clip(RoundedCornerShape(9.dp)).background(Grouped).padding(2.dp)) {
        Box(
            Modifier
                .offset { IntOffset(((pager.currentPage + pager.currentPageOffsetFraction) * segW.toPx()).roundToInt(), 0) }
                .width(segW).height(30.dp).clip(RoundedCornerShape(7.dp)).background(Fill2),
        )
        Row {
            labels.forEachIndexed { i, l ->
                Box(
                    Modifier.width(segW).height(30.dp)
                        .clickable(remember { MutableInteractionSource() }, indication = null) { onSelect(i) },
                    contentAlignment = Alignment.Center,
                ) {
                    Txt(l, style(13, if (i == pager.currentPage) Label else Label2, FontWeight.SemiBold))
                }
            }
        }
    }
}

// ---------------- Tiles ----------------

@Composable
private fun AppTile(
    icon: @Composable () -> Unit, label: String, dot: Color?, error: Long?,
    onLongPress: (() -> Unit)? = null, onTap: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().shakeOn(error).bouncy(label, onLongPress = onLongPress, onTap = onTap).padding(top = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.weight(1f).aspectRatio(1f, matchHeightConstraintsFirst = true), contentAlignment = Alignment.Center) { icon() }
        Spacer(Modifier.height(4.dp))
        Txt(label, style(12, Label), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(3.dp))
        Box(Modifier.size(4.dp).clip(CircleShape).background(dot ?: Color.Transparent))
    }
}

@Composable
private fun QuickTile(c: Controller, t: Tile, editing: Boolean, selected: Boolean, onTap: () -> Unit) {
    val lift by animateFloatAsState(if (selected) 1.1f else 1f, spring(dampingRatio = 0.5f, stiffness = 400f), label = "lift")
    Box(Modifier.fillMaxSize().jiggle(editing, t.id).graphicsLayer { scaleX = lift; scaleY = lift }) {
        AppTile(
            icon = { if (t.type == "app" && t.app != null) AppIcon(c, t.app) else ActionIcon(ACTIONS[t.action]?.glyph ?: "?") },
            label = t.title,
            dot = if (t.app != null && t.app in c.running) Label2 else null,
            error = c.errors[t.id],
            onTap = onTap,
        )
        val badge = if (t.action == "tasks_today") c.todayTasks().size else 0
        if (badge > 0 && !editing) {
            Txt(
                "$badge", style(13, Label, FontWeight.SemiBold).copy(textAlign = TextAlign.Center),
                Modifier.align(Alignment.TopEnd).padding(end = 10.dp).clip(RoundedCornerShape(50)).background(Red)
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            )
        }
        if (editing) {
            Box(
                Modifier.align(Alignment.TopStart).padding(start = 6.dp).size(24.dp).clip(CircleShape).background(Fill2)
                    .bouncy("rm" + t.id, 0.8f) { c.removeTile(t.id) },
                contentAlignment = Alignment.Center,
            ) { Txt("−", style(18, Label, FontWeight.Bold)) }
        }
    }
}

@Composable
private fun AddTile(onClick: () -> Unit) {
    AppTile(icon = { ActionIcon("+", dim = true) }, label = "Add", dot = null, error = null, onTap = onClick)
}

/** Control-Center style squircle sized to match a macOS app icon's visible area. */
@Composable
private fun ActionIcon(glyph: String, dim: Boolean = false) {
    BoxWithConstraints(
        Modifier.fillMaxSize(0.82f).clip(RoundedCornerShape(23)).background(Brush.verticalGradient(listOf(Fill2, Fill))),
        contentAlignment = Alignment.Center,
    ) {
        Txt(glyph, TextStyle(color = if (dim) Label2 else Label, fontSize = (maxHeight.value * 0.46f).sp, textAlign = TextAlign.Center))
    }
}

@Composable
private fun AppIcon(c: Controller, appId: String, modifier: Modifier = Modifier.fillMaxSize()) {
    val bmp: ImageBitmap? by produceState(c.cachedIcon(appId), appId, c.connected) {
        if (value == null) value = c.icon(appId)
    }
    bmp?.let { Image(it, null, modifier) }
}

@Composable
private fun EditBar(c: Controller, selected: String?, onRemoved: () -> Unit, onAdd: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Grouped).padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected == null) {
            Txt("Tap a tile to move it  ·  − to remove", style(13, Label2), Modifier.weight(1f))
        } else {
            Btn("◀  Move") { c.moveTile(selected, -1) }
            Btn("Move  ▶") { c.moveTile(selected, 1) }
            Btn("Remove", tint = Red) { c.removeTile(selected); onRemoved() }
            Spacer(Modifier.weight(1f))
        }
        val ctx = LocalContext.current
        Btn(if (c.lockSync) "Lock sync: On" else "Lock sync: Off", tint = if (c.lockSync) Accent else Label) {
            if (c.lockSync) {
                c.updateLockSync(false)
            } else {
                if (!c.screen.isAdmin) ctx.startActivity(c.screen.adminIntent())
                c.updateLockSync(true)
            }
        }
        Btn("Add", filled = true, onClick = onAdd)
        Btn("Unpair", tint = Label2) { c.unpair() }
    }
}

// ---------------- Window sheet ----------------

@Composable
private fun WindowSheetView(c: Controller, s: WindowSheet) {
    val scope = rememberCoroutineScope()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val hidden = with(LocalDensity.current) { maxHeight.toPx() }
        val offset = remember { Animatable(hidden) }
        LaunchedEffect(Unit) { offset.animateTo(0f, spring(dampingRatio = 0.86f, stiffness = 380f)) }
        fun dismiss() {
            scope.launch { offset.animateTo(hidden, tween(220)); c.closeSheet() }
        }
        BackHandler { dismiss() }

        val shown = (1f - offset.value / hidden).coerceIn(0f, 1f)
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f * shown)).pointerInput(Unit) { detectTapGestures { dismiss() } })

        Column(
            Modifier.align(Alignment.BottomCenter).widthIn(max = 820.dp).fillMaxWidth().fillMaxHeight(0.84f)
                .offset { IntOffset(0, offset.value.roundToInt()) }
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).background(Grouped)
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragEnd = {
                            if (offset.value > 110.dp.toPx()) dismiss()
                            else scope.launch { offset.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = 500f)) }
                        },
                    ) { change, dy ->
                        change.consume()
                        scope.launch { offset.snapTo((offset.value + dy).coerceAtLeast(0f)) }
                    }
                }
                .padding(horizontal = 22.dp),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp, bottom = 10.dp).size(36.dp, 5.dp).clip(CircleShape).background(Fill2))
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(c, s.appId, Modifier.size(44.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Txt(c.appName(s.appId), style(20, Label, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Txt(
                        when (val n = s.windows?.size) { null -> "Loading…"; 1 -> "1 window"; else -> "$n windows  ·  swipe one up to close it" },
                        style(13, Label2),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn("New Window", tint = Accent) { c.appOp(s.appId, "new_window"); dismiss() }
                    Btn("Hide") { c.appOp(s.appId, "hide"); dismiss() }
                    Btn("Quit App", tint = Red) { c.appOp(s.appId, "quit"); dismiss() }
                }
            }
            Spacer(Modifier.height(16.dp))
            val wins = s.windows
            when {
                wins == null -> Unit
                wins.isEmpty() -> Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Txt("No windows on this Space", style(15, Label2))
                    Spacer(Modifier.height(12.dp))
                    Btn("Bring to Front", filled = true) { c.launch(s.appId, "app:${s.appId}"); dismiss() }
                }
                else -> LazyRow(
                    Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    items(wins, key = { it.id }) { w ->
                        WindowCard(c, s.appId, w, Modifier.animateItem(), onClose = { c.closeWindow(s.appId, w.id) }) {
                            c.focusWindow(s.appId, w.id); dismiss()
                        }
                    }
                }
            }
        }
    }
}

/**
 * Window card in the sheet. Tap to bring the window forward; swipe it up (or tap ×) to close just
 * that window, like the iOS app switcher. Downward drags fall through to the sheet (drag to dismiss).
 */
@Composable
private fun WindowCard(
    c: Controller, appId: String, w: MacWindow, modifier: Modifier, onClose: () -> Unit, onTap: () -> Unit,
) {
    val img by produceState<ImageBitmap?>(null, w.id) { if (!w.minimized) value = c.preview(w.id) }
    val scope = rememberCoroutineScope()
    val settle = remember { Animatable(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    val close by rememberUpdatedState(onClose)
    Column(
        modifier.width(270.dp).fillMaxHeight()
            .graphicsLayer {
                val y = if (dragging) dragY else settle.value
                translationY = y
                val p = (-y / size.height).coerceIn(0f, 1f)
                alpha = 1f - p
                scaleX = 1f - 0.12f * p
                scaleY = 1f - 0.12f * p
            }
            .pointerInput(w.id) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val drag = awaitVerticalTouchSlopOrCancellation(down.id) { ch, over -> if (over < 0) ch.consume() }
                        ?: return@awaitEachGesture
                    val vt = VelocityTracker().apply { addPosition(drag.uptimeMillis, drag.position) }
                    var raw = 0f
                    dragY = 0f
                    dragging = true
                    verticalDrag(drag.id) { ch ->
                        vt.addPosition(ch.uptimeMillis, ch.position)
                        raw += ch.positionChange().y
                        dragY = if (raw > 0) raw * 0.2f else raw  // resist pulling down
                        ch.consume()
                    }
                    val v = vt.calculateVelocity().y
                    val h = size.height.toFloat()
                    val dismiss = dragY < -h * 0.3f || v < -1400f
                    scope.launch {
                        settle.snapTo(dragY)
                        dragging = false
                        if (dismiss) {
                            settle.animateTo(-h * 1.2f, spring(stiffness = Spring.StiffnessMediumLow), initialVelocity = v)
                            close()
                        } else {
                            settle.animateTo(0f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium), initialVelocity = v)
                        }
                    }
                }
            }
            .bouncy(w.id, 0.96f, onTap = onTap),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 10f).clip(RoundedCornerShape(14.dp)).background(Fill),
            contentAlignment = Alignment.Center,
        ) {
            img?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                ?: AppIcon(c, appId, Modifier.size(56.dp).graphicsLayer { alpha = 0.5f })
            if (w.minimized) {
                Txt(
                    "Minimized", style(11, Label, FontWeight.Medium),
                    Modifier.align(Alignment.TopEnd).padding(8.dp).clip(RoundedCornerShape(50)).background(Fill2)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            Box(
                Modifier.align(Alignment.TopStart).padding(8.dp).size(26.dp).clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f)).bouncy("x" + w.id, 0.8f, onTap = onClose),
                contentAlignment = Alignment.Center,
            ) { Txt("✕", style(12, Label, FontWeight.Bold)) }
        }
        Spacer(Modifier.height(8.dp))
        Txt(w.title.ifEmpty { "Untitled" }, style(13, Label), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

// ---------------- Picker ----------------

@Composable
private fun Picker(c: Controller, onClose: () -> Unit) {
    var tab by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    var argFor by remember { mutableStateOf<String?>(null) }
    val added = c.tiles.mapNotNull { it.app }.toSet()

    Column(Modifier.fillMaxSize().background(Bg).clickable(enabled = false) {}.padding(horizontal = 18.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Btn("Apps", filled = tab == 0) { tab = 0 }
            Btn("Actions", filled = tab == 1) { tab = 1 }
            if (tab == 0) Field(query, { query = it }, "Search apps", modifier = Modifier.weight(1f))
            else Spacer(Modifier.weight(1f))
            Btn("Done", tint = Accent, onClick = onClose)
        }
        Spacer(Modifier.height(10.dp))
        if (tab == 0) {
            val list = c.apps.filter { query.isBlank() || it.name.contains(query, ignoreCase = true) }
            PickGrid {
                items(list, key = { it.id }) { a ->
                    val isAdded = a.id in added
                    Box(Modifier.height(104.dp).graphicsLayer { alpha = if (isAdded) 0.35f else 1f }) {
                        AppTile(icon = { AppIcon(c, a.id) }, label = if (isAdded) "✓ ${a.name}" else a.name, dot = null, error = null) {
                            if (!isAdded) c.addTile(Tile(Tile.newId(), "app", app = a.id, name = a.name))
                        }
                    }
                }
            }
        } else {
            PickGrid {
                items(ACTIONS.entries.toList(), key = { it.key }) { (key, meta) ->
                    Box(Modifier.height(104.dp)) {
                        AppTile(icon = { ActionIcon(meta.glyph) }, label = meta.label, dot = null, error = null) {
                            if (meta.argHint != null) argFor = key else c.addTile(Tile(Tile.newId(), "action", action = key))
                        }
                    }
                }
            }
        }
    }
    argFor?.let { key ->
        ArgDialog(key, onCancel = { argFor = null }) { arg, label ->
            c.addTile(Tile(Tile.newId(), "action", action = key, arg = arg, label = label.ifBlank { null }))
            argFor = null
        }
    }
}

@Composable
private fun PickGrid(content: LazyGridScope.() -> Unit) {
    LazyVerticalGrid(
        GridCells.Adaptive(92.dp), Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content,
    )
}

@Composable
private fun ArgDialog(action: String, onCancel: () -> Unit, onAdd: (String, String) -> Unit) {
    val meta = ACTIONS.getValue(action)
    var arg by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    Box(Modifier.fillMaxSize().background(Color(0x99000000)).clickable(onClick = onCancel), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.padding(top = 24.dp).width(420.dp).clip(RoundedCornerShape(16.dp)).background(Grouped)
                .clickable(enabled = false) {}.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Txt("${meta.glyph}  ${meta.label}", style(18, weight = FontWeight.SemiBold))
            Field(arg, { arg = it }, meta.argHint ?: "")
            Field(label, { label = it }, "Tile label (optional)")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Spacer(Modifier.weight(1f))
                Btn("Cancel", onClick = onCancel)
                Btn("Add", filled = true) { if (arg.isNotBlank()) onAdd(arg.trim(), label.trim()) }
            }
        }
    }
}

// ---------------- Small widgets ----------------

/** iOS button: tinted text on a soft fill, or dark text on the accent when [filled]. */
@Composable
internal fun Btn(
    text: String, modifier: Modifier = Modifier, filled: Boolean = false, tint: Color = Label, onClick: () -> Unit,
) {
    val bg = when {
        filled -> Accent
        tint == Label || tint == Label2 -> Fill
        else -> tint.copy(alpha = 0.16f)
    }
    Txt(
        text, style(14, if (filled) Color.Black else tint, FontWeight.SemiBold).copy(textAlign = TextAlign.Center),
        modifier.bouncy(text, 0.94f, onTap = onClick).clip(RoundedCornerShape(12.dp)).background(bg)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

@Composable
internal fun Field(
    value: String, onChange: (String) -> Unit, hint: String,
    keyboard: KeyboardType = KeyboardType.Text, modifier: Modifier = Modifier, secret: Boolean = false,
    onDone: (() -> Unit)? = null,
) {
    val bounds = remember { arrayOf(Rect.Zero) }
    BasicTextField(
        value, onChange,
        modifier.fillMaxWidth()
            .onGloballyPositioned { bounds[0] = it.boundsInRoot() }
            .onFocusChanged { if (it.isFocused) focusedField = bounds[0] else if (focusedField == bounds[0]) focusedField = null },
        singleLine = true,
        textStyle = style(16),
        cursorBrush = SolidColor(Accent),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = if (onDone != null) ImeAction.Done else ImeAction.Default),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        decorationBox = { inner ->
            Box(Modifier.clip(RoundedCornerShape(10.dp)).background(Grouped).padding(horizontal = 14.dp, vertical = 12.dp)) {
                if (value.isEmpty()) Txt(hint, style(16, Label2))
                inner()
            }
        },
    )
}

@Composable
internal fun Txt(
    text: String, style: TextStyle, modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE, overflow: TextOverflow = TextOverflow.Clip,
) = BasicText(text, modifier, style, overflow = overflow, maxLines = maxLines)
