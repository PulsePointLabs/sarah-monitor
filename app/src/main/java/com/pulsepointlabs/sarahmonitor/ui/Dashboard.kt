package com.pulsepointlabs.sarahmonitor.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.VectorConverter
import androidx.compose.ui.layout.onPlaced
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.gestures.drag as dragPointer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val GAP_DP = 6f

/** Two-finger touchpad swipes arrive as scroll steps; this many dp of movement per step. */
private const val SCROLL_STEP_DP = 48f

/**
 * Free-form monitor board. On wide screens (DeX, tablets) cards sit on a 24-column grid that fills the screen.
 *
 * Arrange mode (top-bar button, or press-and-hold any card): grab a card anywhere — mouse hold-drag, touch
 * drag, or two-finger touchpad swipe — and it lifts and follows the pointer while a translucent placeholder
 * shows where it will land and the other cards slide aside to make room. Drag the corner grip to resize.
 * On a phone the same cards stack in one column in layout order.
 */
@Composable
fun Dashboard(
    slots: List<CardSlot>,
    arranging: Boolean,
    onArrangingChange: (Boolean) -> Unit,
    onChange: (List<CardSlot>) -> Unit,
    modifier: Modifier = Modifier,
    /** Phone layout (portrait or landscape): fit-to-screen rows instead of the tiled board. */
    compact: Boolean = false,
    /** The wide board's tiles (DeX, tablets) and where changes to them go. */
    board: Tile? = null,
    onBoardChange: (Tile?) -> Unit = {}
) {
    if (!compact) {
        BoardDashboard(board, arranging, onArrangingChange, onBoardChange, modifier)
        return
    }
    // A sensor that isn't in use has no card (it comes back the moment it connects). Saved places are kept.
    val inUse by com.pulsepointlabs.sarahmonitor.core.MonitorHub.sensorsInUse.collectAsState()
    val hidden = CardType.entries.filter { t -> t.sensor != null && t.sensor !in inUse }.toSet()
    val shown = if (hidden.isEmpty()) GridLayoutEngine.settle(slots) else GridLayoutEngine.settle(slots.map { if (it.type in hidden) it.copy(visible = false) else it }, floatUp = false)
    val keep: (List<CardSlot>) -> Unit = { new -> onChange(if (hidden.isEmpty()) new else GridLayoutEngine.parkHidden(new, slots, hidden)) }
    BoxWithConstraints(modifier) {
        FitDashboard(shown, maxWidth.value, maxHeight.value, keep)
    }
}

/** True for phone-sized windows (portrait or landscape), which use the fit-to-screen layout and their own card set. */
@Composable
fun isCompactWindow(): Boolean {
    val c = androidx.compose.ui.platform.LocalConfiguration.current
    return c.screenWidthDp < 600 || c.screenHeightDp < 480
}

@Composable
private fun ArrangeBanner(canUndo: Boolean, onUndo: () -> Unit, onDone: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .background(MonitorColors.pelvic.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
            .border(1.dp, MonitorColors.pelvic.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            "Drag a card onto the side of another card to put it there, onto its middle to swap. Drag the handles between cards to resize.",
            color = MonitorColors.text, fontSize = 13.sp, maxLines = 2, modifier = Modifier.weight(1f)
        )
        Text(
            "↶ Undo",
            color = if (canUndo) MonitorColors.text else MonitorColors.label.copy(alpha = 0.5f),
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .border(1.dp, (if (canUndo) MonitorColors.pelvic else MonitorColors.label).copy(alpha = if (canUndo) 0.8f else 0.3f), RoundedCornerShape(6.dp))
                .clickable(enabled = canUndo, onClick = onUndo)
                .padding(horizontal = 14.dp, vertical = 6.dp)
        )
        Text(
            "Done",
            color = MonitorColors.background,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .background(MonitorColors.pelvic, RoundedCornerShape(6.dp))
                .clickable(onClick = onDone)
                .padding(horizontal = 16.dp, vertical = 6.dp)
        )
    }
}

/**
 * Every visible card on one screen: rows share the height, cards in a row share the width by their span, so there
 * is never empty space. Editing on the phone (like home-screen widgets):
 * - press and hold a card: it's selected, with a round handle on each bottom corner;
 * - drag either corner handle outward to grow (the left one grows to the left, the right one to the right), inward
 *   to shrink, down or up for height. A card against the right edge can still grow from its left corner;
 * - drag the selected card's middle (or any card with two fingers) to move it: the others slide aside;
 * - tap another card, Done, or empty space: finished.
 * Other cards glide to their new places (no jumps), and a change that would squash any row below a readable height
 * is refused. One touch handler for the whole board (cards move between rows mid-drag, so per-card handlers would be
 * torn down), working in the board's own coordinates.
 */
@OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)
@Composable
private fun FitDashboard(slots: List<CardSlot>, widthDp: Float, heightDp: Float, onChange: (List<CardSlot>) -> Unit) {
    // One state for the life of the board. (Keying it on [slots] made a fresh one after every save while the touch
    // handler kept writing to the old one, so only the first move or resize after opening did anything.)
    val workingState = remember { mutableStateOf(slots) }
    var working by workingState
    LaunchedEffect(slots) { working = slots }
    var selected by remember { mutableStateOf<CardType?>(null) }
    var moving by remember { mutableStateOf<CardType?>(null) }
    /** The card the moving one will swap with if released now (lit up while dragging). */
    var dropOn by remember { mutableStateOf<CardType?>(null) }
    var finger by remember { mutableStateOf(Offset.Zero) }
    var grab by remember { mutableStateOf(Offset.Zero) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var boardHeightPx by remember { mutableStateOf(0) }

    val bounds = remember { androidx.compose.runtime.mutableStateMapOf<CardType, androidx.compose.ui.geometry.Rect>() }
    // Read live. (rememberUpdatedState only refreshed on the next redraw, so a save right after a swap stored the
    // layout from one move earlier, and that stale save then undid the next move.)
    val current by workingState
    val onChangeNow by rememberUpdatedState(onChange)
    val visible = working.filter { it.visible }.sortedWith(compareBy({ it.y }, { it.x }))
    // Units freeze while editing so the grid doesn't change under your finger.
    var frozenUnits by remember { mutableStateOf<Int?>(null) }
    val units = frozenUnits ?: FitLayout.bestUnitsFor(visible, widthDp, heightDp)
    val unitsNow by rememberUpdatedState(units)
    val rows = FitLayout.slotRows(visible, units)
    val density = LocalDensity.current
    val handlePx = with(density) { CORNER_HANDLE_HIT_DP.dp.toPx() }
    val gapPx = with(density) { GAP_DP.dp.toPx() }
    val editing = selected != null || moving != null
    if (!editing && frozenUnits != null) frozenUnits = null

    fun reorder(type: CardType, before: CardType) {
        val order = current.filter { it.visible }.sortedWith(compareBy({ it.y }, { it.x })).map { it.type }.toMutableList()
        val from = order.indexOf(type); val to = order.indexOf(before)
        if (from < 0 || to < 0 || from == to) return
        // Swap: the two cards trade places; nothing else moves.
        order[from] = before; order[to] = type
        working = current.map { s -> order.indexOf(s.type).takeIf { it >= 0 }?.let { s.copy(x = 0, y = it) } ?: s.copy(y = order.size + s.y) }
    }
    /** 0.59: a card dragged past the last card (or above the first) goes to the end (or the start). */
    fun moveToEdge(type: CardType, toEnd: Boolean) {
        val order = current.filter { it.visible }.sortedWith(compareBy({ it.y }, { it.x })).map { it.type }.toMutableList()
        if (!order.remove(type)) return
        if (toEnd) order.add(type) else order.add(0, type)
        working = current.map { s -> order.indexOf(s.type).takeIf { it >= 0 }?.let { s.copy(x = 0, y = it) } ?: s.copy(y = order.size + s.y) }
    }
    /**
     * Applies a resize. The board never scrolls, so when a card grows the tallest other cards give up room
     * ([FitLayout.makeRoom]); if even that would squeeze a row below a readable height ([FitLayout.MIN_ROW_DP]) the
     * card stops growing. A change that doesn't make things worse always works.
     */
    fun tryResize(type: CardType, change: (CardSlot) -> CardSlot) {
        val candidate = current.map { if (it.type == type) change(it) else it }
        if (candidate == current) return
        val boardDp = with(density) { boardHeightPx.toDp().value }
        if (boardDp <= 0f) { working = candidate; return }
        val gap = GAP_DP.toFloat()
        fun shown(c: List<CardSlot>) = c.filter { it.visible }.sortedWith(compareBy({ it.y }, { it.x }))
        val before = FitLayout.shortestRowDp(shown(current), unitsNow, boardDp, gap)
        val roomy = FitLayout.makeRoom(shown(candidate), type, unitsNow, boardDp, gap).associateBy { it.type }
        val made = candidate.map { roomy[it.type] ?: it }
        if (FitLayout.resizeAllowed(before, FitLayout.shortestRowDp(shown(made), unitsNow, boardDp, gap))) working = made
    }
    fun save() { onChangeNow(current) }
    fun cardAt(p: Offset): CardType? = bounds.entries.firstOrNull { it.value.contains(p) }?.key

    Box(
        Modifier.fillMaxSize()
            .onGloballyPositioned { origin = it.boundsInRoot().topLeft }
            .pointerInput(Unit) {
                val slop = viewConfiguration.touchSlop
                val longPress = viewConfiguration.longPressTimeoutMillis
                val initial = androidx.compose.ui.input.pointer.PointerEventPass.Initial
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = initial)
                    val p0 = down.position + origin
                    val hit = cardAt(p0)
                    val sel = selected
                    val selBounds = sel?.let { bounds[it] }
                    // 1) A corner handle of the selected card: resize. The handles sit on the bottom corners and reach
                    //    a little outside the card, so a fingertip on the corner always catches one.
                    if (sel != null && selBounds != null) {
                        val nearBottom = p0.y in (selBounds.bottom - handlePx)..(selBounds.bottom + handlePx * 0.5f)
                        val leftHandle = nearBottom && p0.x in (selBounds.left - handlePx * 0.5f)..(selBounds.left + handlePx)
                        val rightHandle = nearBottom && p0.x in (selBounds.right - handlePx)..(selBounds.right + handlePx * 0.5f)
                        if (leftHandle || rightHandle) {
                            down.consume()
                            val slot0 = current.first { it.type == sel }
                            val span0 = FitLayout.span(slot0, unitsNow)
                            val f0 = FitLayout.heightFactor(slot0)
                            val w0 = selBounds.width; val h0 = selBounds.height
                            val unitW = (w0 + gapPx) / span0
                            while (true) {
                                val ev = awaitPointerEvent(initial)
                                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!ch.pressed) { ch.consume(); break }
                                ch.consume()
                                val d = ch.position - down.position
                                // Outward is wider: right for the right handle, left for the left one.
                                val outward = if (rightHandle) d.x else -d.x
                                val span = (span0 + (outward / unitW).roundToInt()).coerceIn(1, unitsNow)
                                val q = if (h0 > 0f) (Math.round(((h0 + d.y) / h0 * f0).coerceIn(0.5f, 3f) * 4) / 4f * 100).roundToInt() else (f0 * 100).roundToInt()
                                tryResize(sel) { it.copy(fitSpan = span, fitHeight = q) }
                            }
                            save()
                            return@awaitEachGesture
                        }
                    }
                    if (hit == null) return@awaitEachGesture
                    // While a card is selected, it's a handle: its own buttons don't react.
                    // While editing, every card is a handle (its own buttons don't react).
                    if (sel != null) down.consume()
                    val t0 = System.currentTimeMillis()
                    var mode = 0 // 0 undecided, 1 moving, 2 just selected by holding
                    fun begin(centroid: Offset) {
                        mode = 1; moving = hit; frozenUnits = unitsNow
                        val b = bounds[hit] ?: return
                        grab = centroid - b.topLeft; finger = centroid
                    }
                    while (true) {
                        val remaining = (longPress - (System.currentTimeMillis() - t0)).coerceAtLeast(1L)
                        val ev = if (mode == 0) withTimeoutOrNull(remaining) { awaitPointerEvent(initial) } else awaitPointerEvent(initial)
                        if (ev == null) { // held still: select this card
                            if (mode == 0) { mode = 2; selected = hit; frozenUnits = unitsNow }
                            continue
                        }
                        val pressed = ev.changes.filter { it.pressed }
                        if (pressed.isEmpty()) {
                            // A quick tap on another card while editing: finished.
                            // A quick tap on another card while editing selects that one.
                            if (mode == 0 && sel != null && hit != sel) { selected = hit; save() }
                            if (mode == 2 || sel != null) ev.changes.forEach { it.consume() }
                            break
                        }
                        val centroid = Offset(pressed.map { it.position.x }.average().toFloat(), pressed.map { it.position.y }.average().toFloat()) + origin
                        val traveled = ((pressed.firstOrNull { it.id == down.id }?.position ?: pressed.first().position) - down.position).getDistance()
                        when {
                            mode == 0 && pressed.size >= 2 -> begin(centroid)
                            // While editing, dragging any card moves it; otherwise it's an ordinary scroll.
                            mode == 0 && traveled > slop -> if (sel != null) begin(centroid) else break
                            mode == 2 && traveled > slop -> begin(centroid)
                        }
                        if (mode != 0 || sel != null) ev.changes.forEach { it.consume() }
                        if (mode == 1) {
                            finger = centroid
                            // The card under the finger lights up; letting go swaps the two. Swapping on release (not
                            // while passing over) means a long drag doesn't shuffle every card it crosses.
                            dropOn = bounds.entries.firstOrNull { (t, r) -> t != hit && r.contains(finger) }?.key
                        }
                    }
                    if (mode == 1) {
                        val drop = dropOn
                        if (drop != null) reorder(hit, drop)
                        else if (bounds.isNotEmpty() && finger.y > bounds.values.maxOf { it.bottom }) moveToEdge(hit, toEnd = true)
                        else if (bounds.isNotEmpty() && finger.y < bounds.values.minOf { it.top }) moveToEdge(hit, toEnd = false)
                        dropOn = null; moving = null; selected = hit; save()
                    }
                }
            }
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(GAP_DP.dp)) {
            // While editing: one strip with how it works and Done (kept off the cards themselves).
            if (editing) Row(
                Modifier.fillMaxWidth().background(MonitorColors.pelvic.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
                    .border(1.dp, MonitorColors.pelvic.copy(alpha = 0.5f), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Drag a card to move it · drag a corner to resize", color = MonitorColors.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text(
                    "Done", color = MonitorColors.background, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.background(MonitorColors.pelvic, RoundedCornerShape(6.dp)).clickable { selected = null; save() }.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }
            // Cards glide to their new size and place (lookahead animation) instead of jumping when the board reflows.
            Box(Modifier.fillMaxWidth().weight(1f)) { run {
                // Rows share the screen by what their cards need. The whole board is always on screen: it never
                // scrolls, in portrait or landscape (resizes that would squash a row are refused instead).
                val needs = rows.map { r -> r.maxOf { FitLayout.rowNeed(it.type) * FitLayout.heightFactor(it) } }
                var content by remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
                Column(
                    Modifier.fillMaxSize().onSizeChanged { boardHeightPx = it.height }
                        .onPlaced { content = it },
                    verticalArrangement = Arrangement.spacedBy(GAP_DP.dp)
                ) {
                    rows.forEachIndexed { i, row ->
                        val need = needs[i]
                        val rowModifier = Modifier.fillMaxWidth().weight(need)
                        Row(rowModifier, horizontalArrangement = Arrangement.spacedBy(GAP_DP.dp)) {
                            row.forEach { slot ->
                                key(slot.type) {
                                    val type = slot.type
                                    val isMoving = moving == type
                                    Box(
                                        Modifier
                                            .weight(FitLayout.span(slot, units).toFloat())
                                            .fillMaxHeight()
                                            // Measured before the glide: where the card is going, not mid-animation.
                                            .onGloballyPositioned { bounds[type] = it.boundsInRoot() }
                                            .glide(type) { content }
                                    ) {
                                        if (isMoving) {
                                            // Where it will land; the card itself follows the finger above everything.
                                            Box(
                                                Modifier.fillMaxSize()
                                                    .background(MonitorColors.pelvic.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
                                                    .border(2.dp, MonitorColors.pelvic.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                                            )
                                        } else {
                                            MonitorCard(type, Modifier.fillMaxSize())
                                            if (selected == type) FitEditOverlay(showHandles = true)
                                            if (dropOn == type) Box(
                                                Modifier.fillMaxSize()
                                                    .background(MonitorColors.pelvic.copy(alpha = 0.18f), RoundedCornerShape(10.dp))
                                                    .border(3.dp, MonitorColors.pelvic, RoundedCornerShape(10.dp))
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } }
        }
        // The card being moved, drawn above every other card at the finger (it used to slide under the rows below).
        val m = moving
        val mb = m?.let { bounds[it] }
        if (m != null && mb != null) {
            Box(
                Modifier
                    .offset { IntOffset((finger.x - grab.x - origin.x).roundToInt(), (finger.y - grab.y - origin.y).roundToInt()) }
                    .size(with(density) { mb.width.toDp() }, with(density) { mb.height.toDp() })
                    .zIndex(10f)
                    .graphicsLayer { scaleX = 1.03f; scaleY = 1.03f; alpha = 0.94f; shadowElevation = 24f * density.density; shape = RoundedCornerShape(10.dp); clip = false }
            ) {
                MonitorCard(m, Modifier.fillMaxSize())
                FitEditOverlay(showHandles = false)
            }
        }
    }
}

/**
 * When the board reflows, a card slides from where it was to its new place instead of jumping. Drawing only (a
 * translation that eases back to zero): layout and touch use the real place. (The lookahead animation this replaces
 * crashed with the cards' own measuring.)
 */
@Composable
private fun Modifier.glide(key: Any, board: () -> androidx.compose.ui.layout.LayoutCoordinates?): Modifier {
    val shift = remember(key) { androidx.compose.animation.core.Animatable(Offset.Zero, Offset.VectorConverter) }
    val last = remember(key) { arrayOfNulls<Offset>(1) }
    val scope = rememberCoroutineScope()
    return this
        .onPlaced { c ->
            val b = board()?.takeIf { it.isAttached } ?: return@onPlaced
            if (!c.isAttached) return@onPlaced
            val now = b.localPositionOf(c, Offset.Zero)
            val before = last[0]
            last[0] = now
            if (before != null && (before - now).getDistance() > 1f) scope.launch {
                shift.snapTo(shift.value + (before - now))
                shift.animateTo(Offset.Zero, spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow))
            }
        }
        .graphicsLayer { translationX = shift.value.x; translationY = shift.value.y }
}

/** The selected card's outline and its two corner handles (the board's touch handler does the work). */
@Composable
private fun FitEditOverlay(showHandles: Boolean) {
    val c = MonitorColors.pelvic
    Box(Modifier.fillMaxSize().background(c.copy(alpha = 0.06f), RoundedCornerShape(10.dp)).border(2.dp, c, RoundedCornerShape(10.dp))) {
        if (showHandles) {
            CornerHandle(Modifier.align(Alignment.BottomStart), mirrored = true)
            CornerHandle(Modifier.align(Alignment.BottomEnd), mirrored = false)
        }
    }
}

/** A round corner handle with a diagonal double arrow, like a widget's resize handle. */
@Composable
private fun CornerHandle(modifier: Modifier, mirrored: Boolean) {
    val pad = with(LocalDensity.current) { ((CORNER_HANDLE_HIT_DP - CORNER_HANDLE_DP) / 2 + 4).dp.toPx() }
    Canvas(
        modifier.size(CORNER_HANDLE_DP.dp)
            // A handle at the screen's edge sits where Android's back swipe starts; claim it (and the touch area around
            // it) so dragging the handle resizes instead of closing the app.
            .systemGestureExclusion { c -> androidx.compose.ui.geometry.Rect(-pad, -pad, c.size.width + pad, c.size.height + pad) }
            .padding(3.dp)
    ) {
        val c = MonitorColors.pelvic
        val r = size.minDimension / 2f
        drawCircle(c, radius = r)
        drawCircle(Color.White.copy(alpha = 0.35f), radius = r, style = Stroke(width = 1.5f * density))
        // Diagonal double arrow toward the corner it grows (down-left or down-right).
        val k = r * 0.5f
        val s = if (mirrored) -1f else 1f
        val a = Offset(center.x - s * k, center.y - k); val b = Offset(center.x + s * k, center.y + k)
        val dark = MonitorColors.background
        val w = 2.4f * density
        drawLine(dark, a, b, strokeWidth = w, cap = StrokeCap.Round)
        val h = k * 0.75f
        drawLine(dark, b, Offset(b.x - s * h, b.y), strokeWidth = w, cap = StrokeCap.Round)
        drawLine(dark, b, Offset(b.x, b.y - h), strokeWidth = w, cap = StrokeCap.Round)
        drawLine(dark, a, Offset(a.x + s * h, a.y), strokeWidth = w, cap = StrokeCap.Round)
        drawLine(dark, a, Offset(a.x, a.y + h), strokeWidth = w, cap = StrokeCap.Round)
    }
}

/** Size of the corner handles, and how far around them a touch still catches one. */
private const val CORNER_HANDLE_DP = 40
private const val CORNER_HANDLE_HIT_DP = 52

private fun Modifier.onGloballyPositionedCompat(block: (androidx.compose.ui.geometry.Rect) -> Unit): Modifier =
    this.onGloballyPositioned { block(it.boundsInRoot()) }

private fun Modifier.onSizeChangedCompat(block: (androidx.compose.ui.unit.IntSize) -> Unit): Modifier = this.onSizeChanged(block)

/** How many changes Undo can take back while arranging. */
private const val UNDO_STEPS = 40

/** A drag on the wide board: a card being moved, or a line between cards being moved. */
private sealed class BoardDrag {
    /** [grab]: where on the card it was picked up; [zone]: where it goes if let go now (null: back where it was). */
    data class Move(val type: CardType, val grab: Offset, val pointer: Offset, val zone: DropZone?) : BoardDrag()
    data class Line(val divider: Divider, val start: Tile, val delta: Float) : BoardDrag()
}

/**
 * The wide board (DeX, tablets, big windows): cards tile the whole screen ([BoardTree]), so there are never gaps,
 * nothing is ever below the screen, and nothing overlaps.
 * - Arranging (top-bar button, or press and hold a card): drag a card onto another card's edge and it goes beside
 *   that card (joining its row or column at its neighbors' size), onto a card's middle and the two swap, onto the
 *   board's outer edge for a full-height column or full-width row. The board shows the result live, with the landing
 *   spot outlined, before you let go. Let go where it started and nothing changes.
 * - Drag the line between two cards (a handle sits on each) to make one bigger and the other smaller.
 * - Undo takes back the last change. The scroll wheel does nothing while arranging.
 */
@Composable
private fun BoardDashboard(
    board: Tile?,
    arranging: Boolean,
    onArrangingChange: (Boolean) -> Unit,
    onChange: (Tile?) -> Unit,
    modifier: Modifier
) {
    val inUse by com.pulsepointlabs.sarahmonitor.core.MonitorHub.sensorsInUse.collectAsState()
    val shown: (CardType) -> Boolean = { t -> t.sensor == null || t.sensor in inUse }
    val history = remember { androidx.compose.runtime.mutableStateListOf<Tile?>() }
    val boardNow by rememberUpdatedState(board)
    val onChangeNow by rememberUpdatedState(onChange)
    val change: (Tile?) -> Unit = { n ->
        if (n != boardNow) {
            history.add(boardNow)
            if (history.size > UNDO_STEPS) history.removeAt(0)
            onChangeNow(n)
        }
    }
    Column(modifier) {
        if (arranging) ArrangeBanner(
            canUndo = history.isNotEmpty(),
            onUndo = { if (history.isNotEmpty()) onChangeNow(history.removeAt(history.lastIndex)) },
            onDone = { onArrangingChange(false) }
        )
        BoxWithConstraints(Modifier.fillMaxSize()) {
            BoardSurface(board, arranging, onArrangingChange, change, shown, constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        }
    }
}

@Composable
private fun BoardSurface(
    saved: Tile?,
    arranging: Boolean,
    onArrangingChange: (Boolean) -> Unit,
    change: (Tile?) -> Unit,
    shown: (CardType) -> Boolean,
    w: Float,
    h: Float
) {
    val density = LocalDensity.current
    val gap = with(density) { GAP_DP.dp.toPx() }
    // Every card at least its minimum size on this screen, as far as the board allows (an old layout may have had
    // cards squeezed below it). Moves and resizes start from this, so what's saved is what's shown.
    val sensorKey = CardType.entries.filter { it.sensor != null }.map { shown(it) }
    val board = remember(saved, w, h, sensorKey) { BoardTree.fit(saved, w, h, gap, shown) }
    val grip = with(density) { LINE_GRIP_DP.dp.toPx() }
    val edge = with(density) { BOARD_EDGE_DP.dp.toPx() }
    var drag by remember { mutableStateOf<BoardDrag?>(null) }
    val boardNow by rememberUpdatedState(board)
    val arrangingNow by rememberUpdatedState(arranging)
    val shownNow by rememberUpdatedState(shown)
    val changeNow by rememberUpdatedState(change)
    val size by rememberUpdatedState(androidx.compose.ui.geometry.Size(w, h))
    fun Float.dp(): Dp = with(density) { this@dp.toDp() }

    if (board == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("No cards on this board. Turn some on in Cards (top bar).", color = MonitorColors.label, fontSize = 15.sp)
        }
        return
    }

    // Worked out once per drop spot, not on every pixel the pointer moves.
    val dropCache = remember { mutableMapOf<Any, Tile?>() }
    fun dropped(tree: Tile, m: BoardDrag.Move, zone: DropZone): Tile? {
        if (dropCache.size > 120) dropCache.clear()
        return dropCache.getOrPut(listOf(tree, m.type, zone, w, h, shown(CardType.Pelvic), shown(CardType.Emg), shown(CardType.BloodPressure), shown(CardType.Howl))) {
            val was = BoardTree.layout(tree, w, h, gap, shown)[m.type]
            BoardTree.drop(tree, m.type, zone, w, h, gap, shown, was)
        }
    }

    val d = drag
    val result: Tile? = when (d) {
        is BoardDrag.Move -> d.zone?.let { dropped(board, d, it) }
        is BoardDrag.Line -> BoardTree.resize(d.start, d.divider, d.delta, w, h, gap, shown)
        null -> null
    }
    val noRoom = d is BoardDrag.Move && d.zone != null && result == null
    val showing = result ?: board
    val areas = BoardTree.layout(showing, w, h, gap, shown)
    val original = BoardTree.layout(board, w, h, gap, shown)
    val live = d is BoardDrag.Line

    Box(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            // While arranging, the scroll wheel does nothing (a stray wheel turn used to move a card).
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        if (e.type == PointerEventType.Scroll && arrangingNow) e.changes.forEach { it.consume() }
                    }
                }
            }
            .pointerInput(Unit) {
                val slop = viewConfiguration.touchSlop
                val longPress = viewConfiguration.longPressTimeoutMillis
                val initial = androidx.compose.ui.input.pointer.PointerEventPass.Initial
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = initial)
                    val p0 = down.position
                    val tree = boardNow ?: return@awaitEachGesture
                    val bw = size.width; val bh = size.height
                    val vis = shownNow
                    if (arrangingNow) {
                        // On (or near) a line between cards: move that line.
                        val line = BoardTree.dividers(tree, bw, bh, gap, vis)
                            .filter { it.area.grow(grip).contains(p0.x, p0.y) }
                            .minByOrNull { if (it.across) kotlin.math.abs(p0.x - (it.area.l + it.area.r) / 2) else kotlin.math.abs(p0.y - (it.area.t + it.area.b) / 2) }
                        if (line != null) {
                            down.consume()
                            drag = BoardDrag.Line(line, tree, 0f)
                            while (true) {
                                val ev = awaitPointerEvent(initial)
                                val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!c.pressed) { c.consume(); break }
                                c.consume()
                                val moved = c.position - p0
                                drag = BoardDrag.Line(line, tree, if (line.across) moved.x else moved.y)
                            }
                            val l = drag as? BoardDrag.Line
                            drag = null
                            if (l != null) changeNow(BoardTree.resize(tree, line, l.delta, bw, bh, gap, vis))
                            return@awaitEachGesture
                        }
                        down.consume()
                    } else {
                        // Not arranging: the card works normally unless it's held still for a long press.
                        val released = withTimeoutOrNull(longPress) {
                            while (true) {
                                val ev = awaitPointerEvent(initial)
                                val c = ev.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull true
                                if (!c.pressed || (c.position - p0).getDistance() > slop) return@withTimeoutOrNull true
                            }
                            @Suppress("UNREACHABLE_CODE") true
                        }
                        if (released != null) return@awaitEachGesture
                        onArrangingChange(true)
                    }
                    val now = BoardTree.layout(tree, bw, bh, gap, vis)
                    val (type, area) = now.entries.lastOrNull { it.value.contains(p0.x, p0.y) }?.toPair() ?: return@awaitEachGesture
                    // Drop spots are judged on the board without the card, which is exactly where it would land.
                    val without = BoardTree.layout(BoardTree.remove(tree, type), bw, bh, gap, vis)
                    val grab = Offset(p0.x - area.l, p0.y - area.t)
                    var started = false
                    while (true) {
                        val ev = awaitPointerEvent(initial)
                        val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) { c.consume(); break }
                        c.consume()
                        if (!started && (c.position - p0).getDistance() < slop) continue
                        started = true
                        val p = c.position
                        val zone = if (area.contains(p.x, p.y)) null else BoardTree.zoneAt(without, p.x, p.y, bw, bh, edge)
                        drag = BoardDrag.Move(type, grab, p, zone)
                    }
                    val m = drag as? BoardDrag.Move
                    drag = null
                    val z = m?.zone
                    if (started && z != null) BoardTree.drop(tree, type, z, bw, bh, gap, vis, area)?.let { changeNow(it) }
                }
            }
    ) {
        val springPos = spring<IntOffset>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
        val springSize = spring<androidx.compose.ui.unit.IntSize>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
        areas.forEach { (type, a) ->
            key(type) {
                val m = d as? BoardDrag.Move
                val active = m?.type == type
                val pos by animateIntOffsetAsState(IntOffset(a.l.roundToInt(), a.t.roundToInt()), if (live) androidx.compose.animation.core.snap() else springPos, label = "pos-$type")
                val sz by androidx.compose.animation.core.animateIntSizeAsState(androidx.compose.ui.unit.IntSize(a.w.roundToInt(), a.h.roundToInt()), if (live) androidx.compose.animation.core.snap() else springSize, label = "size-$type")
                val from = original[type] ?: a
                val offset = if (active && m != null) IntOffset((m.pointer.x - m.grab.x).roundToInt(), (m.pointer.y - m.grab.y).roundToInt()) else pos
                val cw = if (active) from.w else sz.width.toFloat()
                val ch = if (active) from.h else sz.height.toFloat()
                Box(
                    Modifier
                        .zIndex(if (active) 5f else 1f)
                        .offset { offset }
                        .size(cw.dp(), ch.dp())
                        .graphicsLayer {
                            if (active) {
                                scaleX = 0.97f; scaleY = 0.97f; alpha = 0.85f
                                shadowElevation = 24f * density.density
                                shape = RoundedCornerShape(10.dp); clip = false
                            }
                        }
                        .pointerHoverIcon(PointerIcon(if (arranging) android.view.PointerIcon.TYPE_GRAB else android.view.PointerIcon.TYPE_ARROW))
                ) {
                    MonitorCard(type, Modifier.fillMaxSize())
                    if (arranging) Box(
                        Modifier.matchParentSize()
                            .background(if (active) Color.Transparent else Color(0x0FFFFFFF), RoundedCornerShape(10.dp))
                            .border(if (active) 2.dp else 1.dp, MonitorColors.pelvic.copy(alpha = if (active) 0.9f else 0.45f), RoundedCornerShape(10.dp))
                    )
                }
            }
        }
        // Where the card lands (at the size it will have), or red where there isn't room for it.
        val m = d as? BoardDrag.Move
        val z = m?.zone
        if (m != null && z != null) {
            val landing = if (noRoom) zoneArea(board, m.type, z, w, h, gap, shown, edge) else areas[m.type]
            if (landing != null) {
                val c = if (noRoom) MonitorColors.alarm else MonitorColors.pelvic
                Box(
                    Modifier.zIndex(4f)
                        .offset { IntOffset(landing.l.roundToInt(), landing.t.roundToInt()) }
                        .size(landing.w.dp(), landing.h.dp())
                        .background(c.copy(alpha = 0.22f), RoundedCornerShape(10.dp))
                        .border(3.dp, c, RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        if (noRoom) "No room here" else if (z.side == Side.Center) "Swap with ${z.target?.title ?: ""}" else m.type.title,
                        color = c, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                        modifier = Modifier.background(MonitorColors.background.copy(alpha = 0.85f), RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }
        // A handle on every line between cards: drag it to resize the cards on both sides.
        if (arranging && m == null) {
            val activeLine = (d as? BoardDrag.Line)?.divider
            BoardTree.dividers(showing, w, h, gap, shown).forEach { line ->
                val held = activeLine != null && activeLine.path == line.path && activeLine.a == line.a
                val hit = line.area.grow(grip)
                Box(
                    Modifier.zIndex(4f)
                        .offset { IntOffset(hit.l.roundToInt(), hit.t.roundToInt()) }
                        .size(hit.w.dp(), hit.h.dp())
                        .pointerHoverIcon(PointerIcon(if (line.across) android.view.PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW else android.view.PointerIcon.TYPE_VERTICAL_DOUBLE_ARROW)),
                    contentAlignment = Alignment.Center
                ) {
                    val c = MonitorColors.pelvic
                    if (held) Box(
                        Modifier.then(if (line.across) Modifier.fillMaxHeight().width(4.dp) else Modifier.fillMaxWidth().height(4.dp))
                            .background(c, RoundedCornerShape(2.dp))
                    )
                    Box(
                        Modifier.size(if (line.across) 10.dp else 48.dp, if (line.across) 48.dp else 10.dp)
                            .background(c, RoundedCornerShape(5.dp))
                            .border(1.dp, Color.White.copy(alpha = 0.5f), RoundedCornerShape(5.dp))
                    )
                }
            }
        }
    }
}

/** The part of the board a drop zone points at (for the "No room here" outline). */
private fun zoneArea(board: Tile, moving: CardType, z: DropZone, w: Float, h: Float, gap: Float, shown: (CardType) -> Boolean, edge: Float): Area? {
    if (z.target == null) return when (z.side) {
        Side.Left -> Area(0f, 0f, w / 4, h); Side.Right -> Area(w * 3 / 4, 0f, w, h)
        Side.Top -> Area(0f, 0f, w, h / 4); else -> Area(0f, h * 3 / 4, w, h)
    }
    val a = BoardTree.layout(BoardTree.remove(board, moving), w, h, gap, shown)[z.target] ?: return null
    return when (z.side) {
        Side.Left -> a.copy(r = a.l + a.w / 2); Side.Right -> a.copy(l = a.l + a.w / 2)
        Side.Top -> a.copy(b = a.t + a.h / 2); Side.Bottom -> a.copy(t = a.t + a.h / 2)
        Side.Center -> a
    }
}

/** How far either side of a line between cards a press still grabs the line. */
private const val LINE_GRIP_DP = 14
/** The band along the board's outer edge that makes a full-height column or full-width row. */
private const val BOARD_EDGE_DP = 22

@Composable
private fun kotlinx.coroutines.flow.StateFlow<com.pulsepointlabs.sarahmonitor.howl.HowlState>.collectAsStateCompat(): Boolean {
    val s by this.collectAsState()
    return s.connected
}

