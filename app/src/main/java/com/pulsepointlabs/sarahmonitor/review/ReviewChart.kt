package com.pulsepointlabs.sarahmonitor.review

import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsepointlabs.sarahmonitor.ui.MonitorColors
import com.pulsepointlabs.sarahmonitor.ui.drawLabel
import com.pulsepointlabs.sarahmonitor.ui.niceTicks
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class SeriesStyle { Line, Area, Dots }

/** When the session started, for "+1:02:15" in the review tooltips. */
val LocalSessionStart = compositionLocalOf<Long?> { null }

/** A series as parallel arrays (fast for 10 Hz pressure); NaN = no value. */
class ReviewSeries(
    val label: String,
    val color: Color,
    val timestamps: LongArray,
    val values: DoubleArray,
    val style: SeriesStyle = SeriesStyle.Line,
    val gapMs: Long = 5_000L
) {
    fun valueAt(t: Long, maxDistanceMs: Long): Double? {
        if (timestamps.isEmpty()) return null
        var i = timestamps.binarySearch(t)
        if (i < 0) i = -i - 1
        val candidates = listOf(i - 1, i).filter { it in timestamps.indices && !values[it].isNaN() }
        val best = candidates.minByOrNull { abs(timestamps[it] - t) } ?: return null
        return if (abs(timestamps[best] - t) <= maxDistanceMs) values[best] else null
    }
}

/** An event on the graphs: a soft vertical band (its duration, or a thin one for a moment) that can be tapped. */
data class ChartMarker(
    val timestampMs: Long, val color: Color, val selected: Boolean,
    val id: String? = null, val endMs: Long? = null, val label: String = ""
)

/** A shaded time range on a graph (automatic flags, response episodes). [key] says what it is when tapped. */
data class ChartBand(
    val startMs: Long, val endMs: Long, val color: Color, val selected: Boolean = false,
    val key: Any? = null, val label: String = ""
)

/** One line of a graph's tooltip: a reading ([value] + [unit], with its change) or a note about the moment. */
data class TipLine(
    val label: String, val color: Color, val value: String? = null, val unit: String = "",
    val change: String? = null, val changeColor: Color = MonitorColors.label
)

/** Shared view of the session timeline: what's visible and where the cursor is. */
data class Viewport(val startMs: Long, val endMs: Long) {
    val spanMs: Long get() = (endMs - startMs).coerceAtLeast(1L)

    fun zoomed(factor: Double, anchorMs: Long, fullStart: Long, fullEnd: Long): Viewport {
        val fullSpan = (fullEnd - fullStart).coerceAtLeast(1L)
        val span = (spanMs * factor).toLong().coerceIn(10_000L.coerceAtMost(fullSpan), fullSpan)
        val ratio = (anchorMs - startMs).toDouble() / spanMs
        val start = (anchorMs - span * ratio).toLong()
        return Viewport(start, start + span).clampTo(fullStart, fullEnd)
    }

    fun centeredOn(t: Long, spanMs: Long, fullStart: Long, fullEnd: Long): Viewport {
        val span = spanMs.coerceAtMost((fullEnd - fullStart).coerceAtLeast(1L))
        return Viewport(t - span / 2, t + span / 2).clampTo(fullStart, fullEnd)
    }

    fun clampTo(fullStart: Long, fullEnd: Long): Viewport {
        val span = spanMs.coerceAtMost((fullEnd - fullStart).coerceAtLeast(1L))
        val start = startMs.coerceIn(fullStart, (fullEnd - span).coerceAtLeast(fullStart))
        return Viewport(start, start + span)
    }

    /** Whether [a, b] (a moment when equal) is at least partly on screen. */
    fun shows(a: Long, b: Long = a): Boolean = b >= startMs && a <= endMs

    companion object {
        /**
         * The view for a dragged selection between [a] and [b]: at least 20 s wide, inside the session. Null for a
         * selection too small to mean anything (under 5 s, a slip of the finger). Pure; unit-tested.
         */
        fun selection(a: Long, b: Long, fullStart: Long, fullEnd: Long): Viewport? {
            val lo = minOf(a, b); val hi = maxOf(a, b)
            if (hi - lo < 5_000L) return null
            val span = maxOf(hi - lo, 20_000L)
            val mid = (lo + hi) / 2
            return Viewport(mid - span / 2, mid + span / 2).clampTo(fullStart, fullEnd)
        }

        /** The view that isolates an event or interval: it fills the middle third (at least 2 min). Pure; unit-tested. */
        fun isolate(a: Long, b: Long, fullStart: Long, fullEnd: Long): Viewport {
            val lo = minOf(a, b); val hi = maxOf(a, b)
            val span = maxOf((hi - lo) * 3, 2 * 60_000L).coerceAtMost((fullEnd - fullStart).coerceAtLeast(1L))
            val mid = (lo + hi) / 2
            return Viewport(mid - span / 2, mid + span / 2).clampTo(fullStart, fullEnd)
        }
    }
}

private val clockFmt = DateTimeFormatter.ofPattern("h:mm a")
private val clockSecFmt = DateTimeFormatter.ofPattern("h:mm:ss")

fun clockLabel(ms: Long, seconds: Boolean = false): String =
    Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(if (seconds) clockSecFmt else clockFmt)

/** The time part of a review graph's tooltip header ("+1:02:15" into the session). */
private fun elapsedLabel(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "+%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) else "+%d:%02d".format(s / 60, s % 60)
}

/**
 * One review graph. Every graph uses the same time scale, event bands and cursor, so stacked graphs line up exactly.
 *  - Tap: moves the cursor (every graph follows); on an event or a shaded interval it picks that instead.
 *  - Drag sideways (touch): moves the cursor. With a mouse, drag selects a stretch to zoom into.
 *  - Long-press then drag (touch): selects a stretch to zoom into. Two fingers: pinch to zoom. Mouse wheel zooms.
 *  - Double-tap: back out (to the view before, then the whole session).
 * The tooltip shows each reading with its change over the minute before and what's happening at that moment; its ✕
 * closes every graph's tooltip at once.
 */
@Composable
fun ReviewChart(
    title: String,
    unit: String,
    series: List<ReviewSeries>,
    viewport: Viewport,
    markers: List<ChartMarker>,
    cursorMs: Long?,
    onCursor: (Long) -> Unit,
    onZoom: (factor: Double, anchorMs: Long) -> Unit,
    height: Dp,
    modifier: Modifier = Modifier,
    minSpan: Double = 10.0,
    decimals: Int = 0,
    fixedBounds: Pair<Double, Double>? = null,
    refLines: List<Pair<Double, String>> = emptyList(),
    showTimeAxis: Boolean = true,
    emptyText: String = "No data in this range",
    bands: List<ChartBand> = emptyList(),
    /** Fill the height the caller gives (a weighted slot) instead of [height]. */
    fillHeight: Boolean = false,
    /** Extra tooltip lines for a moment (the event / flag / episode under it). */
    describe: ((Long) -> List<TipLine>)? = null,
    /** Tooltips are showing (one ✕ hides them on every graph; tapping a graph brings them back). */
    tipsOn: Boolean = true,
    onCloseTips: () -> Unit = {},
    onMarkerTap: ((ChartMarker) -> Unit)? = null,
    onBandTap: ((ChartBand, Long) -> Unit)? = null,
    /** Zoom the shared view to a dragged stretch. */
    onSelectRange: ((Long, Long) -> Unit)? = null,
    /** Double-tap: back out one zoom step. */
    onZoomOut: (() -> Unit)? = null,
    /** The thing under the tooltip can be zoomed to ("Zoom in"); null = nothing to isolate there. */
    isolateAt: ((Long) -> (() -> Unit)?)? = null,
    /** How each series is written in the tooltip (e.g. units on Pelvic); default = the number. */
    unitFor: (ReviewSeries) -> String = { unit.takeIf { u -> u.length <= 6 } ?: "" }
) {
    // Hover (mouse / DeX) shows a tooltip at the pointer; on touch it follows the tapped cursor.
    var hoverX by remember { mutableStateOf<Float?>(null) }
    var selecting by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var lastTap by remember { mutableStateOf(0L to Offset.Zero) }
    val vp by rememberUpdatedState(viewport)
    val cursorCb by rememberUpdatedState(onCursor)
    val zoomCb by rememberUpdatedState(onZoom)
    val markersNow by rememberUpdatedState(markers)
    val bandsNow by rememberUpdatedState(bands)
    val markerCb by rememberUpdatedState(onMarkerTap)
    val bandCb by rememberUpdatedState(onBandTap)
    val selectCb by rememberUpdatedState(onSelectRange)
    val outCb by rememberUpdatedState(onZoomOut)
    val identity = series.firstOrNull()?.color ?: MonitorColors.label
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier
            .fillMaxWidth()
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(identity.copy(alpha = 0.08f), MonitorColors.panel)), shape)
            .border(1.dp, identity.copy(alpha = 0.3f), shape)
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(width = 4.dp, height = 14.dp).background(identity, RoundedCornerShape(2.dp)))
            Text(title, color = identity, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(unit, color = MonitorColors.label, fontSize = 13.sp)
            Box(Modifier.weight(1f))
            if (series.size > 1) series.forEach { s ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(width = 12.dp, height = 3.dp).background(s.color, RoundedCornerShape(2.dp)))
                    Text(" ${s.label}", color = s.color, fontSize = 13.sp)
                }
            }
        }
        val visibleValues = series.flatMap { s ->
            val from = lowerBound(s.timestamps, viewport.startMs)
            val to = lowerBound(s.timestamps, viewport.endMs + 1)
            (from until to).map { s.values[it] }.filter { !it.isNaN() }
        }
        androidx.compose.foundation.layout.BoxWithConstraints(if (fillHeight) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth().height(height)) {
            val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            Canvas(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val e = awaitPointerEvent()
                                when (e.type) {
                                    PointerEventType.Move, PointerEventType.Enter -> if (e.changes.none { it.pressed }) hoverX = e.changes.first().position.x
                                    PointerEventType.Exit -> hoverX = null
                                    PointerEventType.Scroll -> {
                                        val change = e.changes.first()
                                        val dy = change.scrollDelta.y
                                        if (dy != 0f) {
                                            zoomCb(if (dy > 0) 1.25 else 0.8, timeAt(change.position.x, size.width.toFloat(), vp))
                                            change.consume()
                                        }
                                    }
                                    else -> Unit
                                }
                            }
                        }
                    }
                    .pointerInput(Unit) {
                        val w = size.width.toFloat()
                        val near = 14.dp.toPx()
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val mouse = down.type == androidx.compose.ui.input.pointer.PointerType.Mouse
                            val slop = viewConfiguration.touchSlop
                            val longMs = viewConfiguration.longPressTimeoutMillis
                            val startedAt = System.currentTimeMillis()
                            var mode = 0 // 0 undecided, 1 cursor drag, 2 selecting, 3 pinch
                            var lastPinch: Float? = null
                            while (true) {
                                val waitMs = (longMs - (System.currentTimeMillis() - startedAt)).coerceAtLeast(1L)
                                val ev = if (mode == 0 && !mouse) withTimeoutOrNull(waitMs) { awaitPointerEvent() } else awaitPointerEvent()
                                if (ev == null) { mode = 2; selecting = down.position.x to down.position.x; continue }
                                val pressed = ev.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break
                                if (pressed.size >= 2) {
                                    // Two fingers: pinch to zoom around their middle.
                                    val a = pressed[0].position; val b = pressed[1].position
                                    val dist = (a - b).getDistance()
                                    lastPinch?.let { prev -> if (dist > 1f) zoomCb((prev / dist).toDouble().coerceIn(0.5, 2.0), timeAt((a.x + b.x) / 2, w, vp)) }
                                    lastPinch = dist; mode = 3; selecting = null
                                    ev.changes.forEach { it.consume() }
                                    continue
                                }
                                val c = ev.changes.firstOrNull { it.id == down.id } ?: pressed.first()
                                val d = c.position - down.position
                                if (mode == 0 && d.getDistance() > slop) {
                                    // Mostly up/down on a touch screen: that's scrolling the page, not the graph.
                                    if (!mouse && abs(d.y) > abs(d.x)) break
                                    mode = if (mouse) 2 else 1
                                    if (mode == 2) selecting = down.position.x to c.position.x
                                }
                                when (mode) {
                                    1 -> { c.consume(); cursorCb(timeAt(c.position.x, w, vp)) }
                                    2 -> { c.consume(); selecting = down.position.x to c.position.x }
                                }
                            }
                            when (mode) {
                                0 -> {
                                    // A tap (or the second of a double tap).
                                    val now = System.currentTimeMillis()
                                    val (prevAt, prevPos) = lastTap
                                    if (now - prevAt < 320L && (down.position - prevPos).getDistance() < 40.dp.toPx()) {
                                        lastTap = 0L to Offset.Zero
                                        outCb?.invoke()
                                    } else {
                                        lastTap = now to down.position
                                        val t = timeAt(down.position.x, w, vp)
                                        fun xOf(ms: Long) = (ms - vp.startMs).toFloat() / vp.spanMs.toFloat() * w
                                        val m = markersNow.filter { vp.shows(it.timestampMs, it.endMs ?: it.timestampMs) }
                                            .minByOrNull { abs(xOf(it.timestampMs) - down.position.x) }
                                            ?.takeIf { abs(xOf(it.timestampMs) - down.position.x) <= near || (it.endMs != null && t in it.timestampMs..it.endMs) }
                                        val b = bandsNow.filter { it.key != null && t in it.startMs..it.endMs }.minByOrNull { it.endMs - it.startMs }
                                        when {
                                            m != null && markerCb != null -> markerCb!!.invoke(m)
                                            b != null && bandCb != null -> bandCb!!.invoke(b, t)
                                            else -> cursorCb(t)
                                        }
                                    }
                                }
                                2 -> {
                                    val sel = selecting
                                    selecting = null
                                    if (sel != null && abs(sel.second - sel.first) > 8.dp.toPx())
                                        selectCb?.invoke(timeAt(minOf(sel.first, sel.second), w, vp), timeAt(maxOf(sel.first, sel.second), w, vp))
                                }
                                else -> selecting = null
                            }
                        }
                    }
            ) {
                drawChart(series, viewport, markers, cursorMs, visibleValues, minSpan, decimals, fixedBounds, refLines, showTimeAxis, bands, selecting)
            }
            if (visibleValues.isEmpty()) {
                Text(emptyText, color = MonitorColors.dim, fontSize = 13.sp, modifier = Modifier.align(Alignment.Center))
            }
            if (selecting != null) Text(
                "Release to zoom in", color = MonitorColors.text, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp)
                    .background(Color(0xE60B1520), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 2.dp)
            )
            // Tooltip: at the hovered point, else at the cursor.
            val tipT = if (!tipsOn || selecting != null) null
                else hoverX?.let { timeAt(it, widthPx, viewport) } ?: cursorMs?.takeIf { it in viewport.startMs..viewport.endMs }
            if (tipT != null) {
                val readings = series.mapNotNull { s ->
                    val gap = maxOf(s.gapMs, 5_000L)
                    val v = s.valueAt(tipT, gap) ?: return@mapNotNull null
                    val before = s.valueAt(tipT - 60_000L, gap)
                    fun f(x: Double) = if (decimals == 0) "%.0f".format(x) else "%.${decimals}f".format(x)
                    val ch = before?.let { v - it }?.takeIf { abs(it) >= (if (decimals == 0) 1.0 else 0.1) }
                    TipLine(s.label, s.color, f(v), unitFor(s), ch?.let { (if (it > 0) "▲" else "▼") + f(abs(it)) + " 1m" }, MonitorColors.label)
                }
                val avgLine = refLines.firstOrNull { it.second.startsWith("avg") }?.let { (avg, _) ->
                    series.firstOrNull()?.valueAt(tipT, 5_000L)?.let { v -> TipLine("vs session avg", MonitorColors.label, "%+.0f".format(v - avg)) }
                }
                val context = describe?.invoke(tipT).orEmpty()
                val isolate = isolateAt?.invoke(tipT)
                val density = androidx.compose.ui.platform.LocalDensity.current
                val x = hoverX ?: ((tipT - viewport.startMs).toFloat() / viewport.spanMs.toFloat() * widthPx)
                var tipW by remember { mutableStateOf(0) }
                val gap = with(density) { 10.dp.toPx() }
                val left = (if (x + gap + tipW <= widthPx) x + gap else x - gap - tipW).coerceIn(0f, (widthPx - tipW).coerceAtLeast(0f))
                ChartTip(
                    tipT, readings + listOfNotNull(avgLine), context, identity, isolate, onCloseTips,
                    Modifier.align(Alignment.TopStart).offset { androidx.compose.ui.unit.IntOffset(left.toInt(), 4) }.onSizeChanged { tipW = it.width }
                )
            }
        }
    }
}

/**
 * The tooltip: time and time into the session on top with a ✕, each reading as label / value / change, then what's
 * happening at that moment (events, flags, episodes) as colored lines, and "Zoom in" when there's something to isolate.
 * Sized to what it holds (no empty box).
 */
@Composable
private fun ChartTip(
    t: Long, readings: List<TipLine>, context: List<TipLine>, accent: Color, isolate: (() -> Unit)?, onClose: () -> Unit, modifier: Modifier
) {
    val sessionStart = com.pulsepointlabs.sarahmonitor.review.LocalSessionStart.current
    Column(
        modifier
            .widthIn(min = 170.dp, max = 290.dp)
            .width(androidx.compose.foundation.layout.IntrinsicSize.Max)
            .background(Color(0xF20A121C), RoundedCornerShape(8.dp))
            .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
            .padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(clockLabel(t, seconds = true), color = MonitorColors.text, fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, maxLines = 1)
            if (sessionStart != null) Text(
                elapsedLabel(t - sessionStart), color = accent, fontSize = 13.sp, maxLines = 1,
                modifier = Modifier.background(accent.copy(alpha = 0.15f), RoundedCornerShape(5.dp)).padding(horizontal = 5.dp)
            )
            Box(Modifier.weight(1f))
            // Zoom sits in the header (not its own row) so the tip stays short enough for a phone in landscape.
            if (isolate != null) Row(
                Modifier.background(accent.copy(alpha = 0.12f), RoundedCornerShape(6.dp)).border(1.dp, accent.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
                    .clickable(onClick = isolate).padding(horizontal = 6.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Default.ZoomIn, contentDescription = null, tint = accent, modifier = Modifier.size(15.dp))
                Text("Zoom", color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
            Text("✕", color = MonitorColors.label, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clickable(onClick = onClose).padding(horizontal = 6.dp, vertical = 2.dp))
        }
        readings.forEach { r ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(7.dp).background(r.color, androidx.compose.foundation.shape.CircleShape))
                Text(r.label, color = MonitorColors.label, fontSize = 13.sp, maxLines = 1, modifier = Modifier.weight(1f))
                r.value?.let { Text(it + if (r.unit.isNotBlank()) " ${r.unit}" else "", color = r.color, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
                r.change?.let { Text(it, color = r.changeColor, fontSize = 13.sp, maxLines = 1) }
            }
        }
        context.forEach { c ->
            Row(
                Modifier.fillMaxWidth().background(c.color.copy(alpha = 0.12f), RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(Modifier.size(width = 3.dp, height = 14.dp).background(c.color, RoundedCornerShape(2.dp)))
                Text(c.label, color = c.color, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, lineHeight = 16.sp,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                c.value?.let { Text(it, color = MonitorColors.text, fontSize = 13.sp, maxLines = 1) }
            }
        }
    }
}

const val GUTTER_DP = 40f

private fun timeAt(x: Float, width: Float, vp: Viewport): Long {
    val frac = (x / width).coerceIn(0f, 1f)
    return vp.startMs + (vp.spanMs * frac).toLong()
}

fun lowerBound(a: LongArray, t: Long): Int {
    var i = a.binarySearch(t)
    if (i < 0) i = -i - 1
    return i
}

private fun DrawScope.drawChart(
    series: List<ReviewSeries>,
    vp: Viewport,
    markers: List<ChartMarker>,
    cursorMs: Long?,
    visibleValues: List<Double>,
    minSpan: Double,
    decimals: Int,
    fixedBounds: Pair<Double, Double>?,
    refLines: List<Pair<Double, String>>,
    showTimeAxis: Boolean,
    bands: List<ChartBand> = emptyList(),
    selecting: Pair<Float, Float>? = null
) {
    val labelSp = 11f
    val labelPx = labelSp * density * fontScale
    val left = 0f
    val right = size.width
    val top = labelPx * 0.6f
    val bottom = size.height - if (showTimeAxis) labelPx * 1.5f else 2f
    if (bottom <= top) return
    val (lo, hi) = fixedBounds ?: run {
        if (visibleValues.isEmpty()) 0.0 to minSpan else {
            var a = visibleValues.min()
            var b = visibleValues.max()
            refLines.forEach { (v, _) -> a = min(a, v); b = max(b, v) }
            if (b - a < minSpan) { val mid = (a + b) / 2; a = mid - minSpan / 2; b = mid + minSpan / 2 }
            val pad = (b - a) * 0.08
            (a - pad) to (b + pad)
        }
    }
    val span = max(1e-9, hi - lo)
    fun xFor(t: Long) = left + (t - vp.startMs).toFloat() / vp.spanMs.toFloat() * (right - left)
    fun yFor(v: Double) = bottom - ((v - lo) / span).toFloat() * (bottom - top)

    // Automatic flags: a soft band over the time range plus a stronger strip along the top.
    bands.forEach { b ->
        if (b.endMs < vp.startMs || b.startMs > vp.endMs) return@forEach
        val x0 = xFor(b.startMs)
        val x1 = max(xFor(b.endMs), x0 + 5f * density)
        drawRect(b.color.copy(alpha = if (b.selected) 0.22f else 0.11f), Offset(x0, top), Size(x1 - x0, bottom - top))
        drawRect(b.color.copy(alpha = if (b.selected) 0.95f else 0.65f), Offset(x0, top), Size(x1 - x0, 3f * density))
    }
    // Grid + y labels (drawn inside the plot so stacked charts share the same x scale exactly).
    // As many ticks as fit without labels touching (about one per 1.8 label heights).
    val tickCount = ((bottom - top) / (labelPx * 1.8f)).toInt().coerceIn(1, 4)
    // Axis and reference labels are drawn last, on a dark backing, so a line never runs through them (0.55).
    val tags = mutableListOf<() -> Unit>()
    val ticks = niceTicks(lo, hi, tickCount)
    val keep = com.pulsepointlabs.sarahmonitor.ui.AxisLabels.keep(ticks.map { yFor(it) - 3f * density }, labelPx * 1.25f, Float.MAX_VALUE)
    ticks.forEachIndexed { i, v ->
        val y = yFor(v)
        drawLine(MonitorColors.trendGrid, Offset(left, y), Offset(right, y), strokeWidth = 1f)
        val text = com.pulsepointlabs.sarahmonitor.session.SessionAnalysis.num(v, if (span < 4 && decimals > 0) 1 else 0)
        if (keep[i]) tags += { drawTag(text, left + 3f * density, y - 3f * density, MonitorColors.label.toArgb(), labelSp) }
    }
    if (showTimeAxis) {
        timeTicks(vp.startMs, vp.endMs).forEach { t ->
            val x = xFor(t)
            drawLine(MonitorColors.trendGrid, Offset(x, top), Offset(x, bottom), strokeWidth = 1f)
            // Labels too close to an edge would be clipped; the grid line still shows.
            if (x > 34f * density && x < size.width - 34f * density) {
                drawLabel(clockLabel(t, seconds = vp.spanMs < 5 * 60_000L), x, size.height - 2f * density, MonitorColors.label.toArgb(), labelSp, center = true)
            }
        }
    }
    refLines.forEach { (v, label) ->
        if (v !in lo..hi) return@forEach
        val y = yFor(v)
        drawLine(MonitorColors.label.copy(alpha = 0.6f), Offset(left, y), Offset(right, y), strokeWidth = 1.2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
        tags += { drawTag(label, right - 4f * density, y - 3f * density, MonitorColors.label.toArgb(), labelSp, alignRight = true) }
    }
    // Events: a soft band (as wide as the event lasted, at least a few dp so it can be seen and tapped), a thin line
    // where it starts and a dot on top. The picked one is stronger.
    markers.forEach { m ->
        val end = m.endMs ?: m.timestampMs
        if (!vp.shows(m.timestampMs, end)) return@forEach
        val x0 = xFor(m.timestampMs)
        val x1 = max(xFor(end), x0)
        val minW = 6f * density
        val bx0 = if (x1 - x0 < minW) x0 - minW / 2 else x0
        val bw = max(x1 - x0, minW)
        drawRect(m.color.copy(alpha = if (m.selected) 0.22f else 0.07f), Offset(bx0, top), Size(bw, bottom - top))
        drawLine(m.color.copy(alpha = if (m.selected) 0.95f else 0.32f), Offset(x0, top), Offset(x0, bottom), strokeWidth = if (m.selected) 2.2f * density else 0.9f * density)
        drawCircle(m.color.copy(alpha = if (m.selected) 1f else 0.85f), radius = (if (m.selected) 5f else 3.2f) * density, center = Offset(x0, top + 3f * density))
    }
    series.forEach { s -> drawSeries(s, vp, ::xFor, ::yFor, bottom, right - left) }
    tags.forEach { it() }
    // A stretch being dragged out to zoom into.
    selecting?.let { (a, b) ->
        val x0 = minOf(a, b); val x1 = maxOf(a, b)
        drawRect(Color.White.copy(alpha = 0.10f), Offset(x0, top), Size(max(x1 - x0, 2f), bottom - top))
        drawRect(Color.White.copy(alpha = 0.75f), Offset(x0, top), Size(max(x1 - x0, 2f), bottom - top), style = Stroke(1.5f * density))
    }
    cursorMs?.takeIf { it in vp.startMs..vp.endMs }?.let { t ->
        val x = xFor(t)
        drawLine(Color.White.copy(alpha = 0.75f), Offset(x, top), Offset(x, bottom), strokeWidth = 1.4f)
        series.forEach { s ->
            s.valueAt(t, max(s.gapMs, vp.spanMs / 200))?.let { v -> drawCircle(s.color, radius = 4f * density, center = Offset(x, yFor(v))) }
        }
    }
}

/** A chart label on a dark rounded backing (drawn over the lines, never under them). */
private fun DrawScope.drawTag(text: String, x: Float, y: Float, color: Int, sizeSp: Float, alignRight: Boolean = false) {
    val paint = android.graphics.Paint().apply {
        isAntiAlias = true; this.color = color; textSize = sizeSp * density * fontScale; typeface = android.graphics.Typeface.MONOSPACE
    }
    val w = paint.measureText(text)
    val x0 = if (alignRight) x - w else x
    val pad = 3f * density
    drawRoundRect(
        MonitorColors.panel.copy(alpha = 0.85f), Offset(x0 - pad, y + paint.ascent() - pad / 2), Size(w + pad * 2, paint.descent() - paint.ascent() + pad),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(4f * density)
    )
    drawContext.canvas.nativeCanvas.drawText(text, x0, y, paint)
}

/** Draws a series, reducing dense data to a min/max envelope per pixel column so long sessions stay fast. */
private fun DrawScope.drawSeries(s: ReviewSeries, vp: Viewport, xFor: (Long) -> Float, yFor: (Double) -> Float, bottom: Float, width: Float) {
    val from = (lowerBound(s.timestamps, vp.startMs) - 1).coerceAtLeast(0)
    val to = (lowerBound(s.timestamps, vp.endMs + 1) + 1).coerceAtMost(s.timestamps.size)
    if (to - from <= 0) return
    if (s.style == SeriesStyle.Dots) {
        for (i in from until to) {
            if (s.values[i].isNaN()) continue
            val c = Offset(xFor(s.timestamps[i]), yFor(s.values[i]))
            drawCircle(s.color, radius = 4.5f * density / 2f + 2f, center = c)
            drawCircle(MonitorColors.panel, radius = 1.6f * density / 2f + 0.5f, center = c)
        }
        return
    }
    val path = Path()
    val fill = Path()
    val dense = (to - from) > width * 2
    var drawing = false
    var lastT = Long.MIN_VALUE
    var segmentStartX = 0f
    var lastX = 0f
    fun closeFill() {
        if (s.style == SeriesStyle.Area && drawing) {
            fill.lineTo(lastX, bottom); fill.lineTo(segmentStartX, bottom); fill.close()
        }
    }
    if (!dense) {
        for (i in from until to) {
            val v = s.values[i]
            val t = s.timestamps[i]
            if (v.isNaN() || (drawing && t - lastT > s.gapMs)) { closeFill(); drawing = false }
            if (v.isNaN()) continue
            val x = xFor(t); val y = yFor(v)
            if (!drawing) { path.moveTo(x, y); if (s.style == SeriesStyle.Area) { fill.moveTo(x, y); segmentStartX = x }; drawing = true }
            else { path.lineTo(x, y); if (s.style == SeriesStyle.Area) fill.lineTo(x, y) }
            lastT = t; lastX = x
        }
    } else {
        // Envelope: per pixel column, line through min and max.
        var col = Int.MIN_VALUE
        var cMin = 0.0; var cMax = 0.0; var cT = 0L
        fun emit() {
            if (col == Int.MIN_VALUE) return
            val x = col.toFloat()
            if (!drawing) { path.moveTo(x, yFor(cMin)); if (s.style == SeriesStyle.Area) { fill.moveTo(x, yFor(cMax)); segmentStartX = x }; drawing = true }
            else path.lineTo(x, yFor(cMin))
            path.lineTo(x, yFor(cMax))
            if (s.style == SeriesStyle.Area) fill.lineTo(x, yFor(cMax))
            lastX = x
        }
        for (i in from until to) {
            val v = s.values[i]
            val t = s.timestamps[i]
            if (v.isNaN() || (lastT != Long.MIN_VALUE && t - lastT > s.gapMs)) { emit(); col = Int.MIN_VALUE; closeFill(); drawing = false }
            if (v.isNaN()) continue
            val c = xFor(t).toInt()
            if (c != col) { emit(); col = c; cMin = v; cMax = v } else { cMin = min(cMin, v); cMax = max(cMax, v) }
            cT = t; lastT = t
        }
        emit()
    }
    closeFill()
    if (s.style == SeriesStyle.Area) drawPath(fill, s.color.copy(alpha = 0.14f))
    drawPath(path, s.color, style = Stroke(width = 2f * density / 2f + 1f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun timeTicks(start: Long, end: Long, maxLines: Int = 6): List<Long> {
    val span = (end - start).coerceAtLeast(1L)
    val steps = longArrayOf(5_000, 10_000, 15_000, 30_000, 60_000, 120_000, 300_000, 600_000, 900_000, 1_800_000, 3_600_000, 7_200_000, 14_400_000)
    val step = steps.firstOrNull { span / it <= maxLines } ?: steps.last()
    val offset = java.util.TimeZone.getDefault().getOffset(start).toLong()
    val first = ((start + offset + step - 1) / step) * step - offset
    return generateSequence(first) { it + step }.takeWhile { it <= end }.toList()
}

/** Whole-session overview with the visible window highlighted; drag it to pan. */
@Composable
fun OverviewStrip(
    series: ReviewSeries?,
    fullStart: Long,
    fullEnd: Long,
    viewport: Viewport,
    markers: List<ChartMarker>,
    onViewport: (Viewport) -> Unit,
    modifier: Modifier = Modifier
) {
    val vp by rememberUpdatedState(viewport)
    val cb by rememberUpdatedState(onViewport)
    val full = Viewport(fullStart, fullEnd)
    Canvas(
        modifier
            .fillMaxWidth()
            .height(44.dp)
            .background(MonitorColors.panel, RoundedCornerShape(8.dp))
            .border(1.dp, MonitorColors.panelBorder, RoundedCornerShape(8.dp))
            .pointerInput(fullStart, fullEnd) {
                detectTapGestures { pos ->
                    val t = fullStart + ((fullEnd - fullStart) * (pos.x / size.width)).toLong()
                    cb(vp.centeredOn(t, vp.spanMs, fullStart, fullEnd))
                }
            }
            .pointerInput(fullStart, fullEnd) {
                detectHorizontalDragGestures { change, dx ->
                    change.consume()
                    val shift = ((fullEnd - fullStart) * (dx / size.width)).toLong()
                    cb(Viewport(vp.startMs + shift, vp.endMs + shift).clampTo(fullStart, fullEnd))
                }
            }
    ) {
        val w = size.width
        val h = size.height
        fun x(t: Long) = (t - fullStart).toFloat() / (fullEnd - fullStart).coerceAtLeast(1L) * w
        series?.let { s ->
            val vals = s.values.filter { !it.isNaN() }
            if (vals.isNotEmpty()) {
                val lo = vals.min(); val hi = max(vals.max(), lo + 1)
                drawSeries(s, full, { x(it) }, { v -> h - 4f - ((v - lo) / (hi - lo)).toFloat() * (h - 8f) }, h, w)
            }
        }
        markers.forEach { m -> drawLine(m.color.copy(alpha = 0.8f), Offset(x(m.timestampMs), 0f), Offset(x(m.timestampMs), h), strokeWidth = 1.5f) }
        val vx0 = x(viewport.startMs)
        val vx1 = max(x(viewport.endMs), vx0 + 4f)
        drawRect(Color.Black.copy(alpha = 0.45f), Offset(0f, 0f), Size(vx0, h))
        drawRect(Color.Black.copy(alpha = 0.45f), Offset(vx1, 0f), Size(w - vx1, h))
        drawRect(Color.White.copy(alpha = 0.8f), Offset(vx0, 1f), Size(vx1 - vx0, h - 2f), style = Stroke(width = 2f))
    }
}
