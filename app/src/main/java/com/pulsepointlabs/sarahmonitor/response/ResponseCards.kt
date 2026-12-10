package com.pulsepointlabs.sarahmonitor.response

import androidx.compose.foundation.layout.size

import androidx.compose.foundation.layout.fillMaxHeight

import androidx.compose.ui.draw.clipToBounds

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.filled.RecordVoiceOver
import com.pulsepointlabs.sarahmonitor.core.MonitorHub
import com.pulsepointlabs.sarahmonitor.review.markerColor
import com.pulsepointlabs.sarahmonitor.session.MarkerTypes
import com.pulsepointlabs.sarahmonitor.ui.BigReading
import com.pulsepointlabs.sarahmonitor.ui.CardTitle
import com.pulsepointlabs.sarahmonitor.ui.LocalCardScale
import com.pulsepointlabs.sarahmonitor.ui.MonitorColors
import com.pulsepointlabs.sarahmonitor.ui.StatChip
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

val ClimaxPink = Color(0xFFFF7AB6)

/** Color for an approach level: building → plateau → near → threshold. */
fun approachColor(a: Int): Color = when {
    a >= 90 -> ClimaxPink
    a >= 75 -> MonitorColors.alarm
    a >= 45 -> MonitorColors.load
    a >= 25 -> MonitorColors.rmssd
    else -> MonitorColors.good
}

/**
 * The current near-climax build against the last one ("Build 3 · peak 82 (last build 74)"), or how many there have
 * been so far; null before the first. Pure.
 */
fun buildLine(st: ResponseState): String? {
    val eased = st.builds.filter { it.ended == "eased off" }
    val cur = st.currentBuild
    return when {
        cur != null -> "Build ${cur.number} · peak ${cur.peakApproach}" + (eased.lastOrNull()?.let { " (last build ${it.peakApproach})" } ?: "")
        eased.isNotEmpty() -> "${eased.size} build${if (eased.size == 1) "" else "s"} · last peak ${eased.last().peakApproach}"
        else -> null
    }
}

/** True when the Response board should flash: near climax, or a climax happening. */
fun ResponseState.urgent(): Boolean =
    ResponseSettings.context.value != SessionContext.Exploration && (approach >= 75 || phase == ResponsePhase.Climax)

private fun mmss(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

@Composable
private fun Stat(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    val s = LocalCardScale.current
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, color = MonitorColors.label, fontSize = s.sp(11f), maxLines = 1)
        Text(value, color = color, fontSize = s.sp(17f), fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
    }
}

/** Exploration sessions read as a response, not a climax approach (the Phase card and its overlay). */
internal fun explorationState(s: ResponseState): Pair<String, Color> = when {
    (s.hrDelta ?: 0) >= 20 || (s.load ?: 0) >= 70 -> "Strong response" to MonitorColors.alarm
    (s.hrDelta ?: 0) >= 8 || (s.load ?: 0) >= 55 -> "Responding" to MonitorColors.load
    s.dropFromPeak >= 8 -> "Settling" to MonitorColors.pelvic
    else -> "Calm" to MonitorColors.good
}

@Composable
fun PhaseCard() {
    val st by MonitorHub.response.collectAsState()
    val ctx by ResponseSettings.context.collectAsState()
    val s = LocalCardScale.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1_000L); now = System.currentTimeMillis() } }
    val exploring = ctx == SessionContext.Exploration
    val (label, base) = if (exploring) explorationState(st) else st.phase.label to phaseColor(st.phase)
    val color by animateColorAsState(base, tween(600), label = "phaseColor")
    val session by MonitorHub.recorder.active.collectAsState()
    val capturing by MonitorHub.restCapture.collectAsState()
    val captured by MonitorHub.restCaptured.collectAsState()
    val restBpm by MonitorHub.restCapturedBpm.collectAsState()
    val restNote by MonitorHub.restCaptureNote.collectAsState()
    // Overlays are display-only (they can't be tapped), so they never show the Capture button.
    val overlay = com.pulsepointlabs.sarahmonitor.ui.LocalOverlayMode.current
    com.pulsepointlabs.sarahmonitor.ui.FitColumn(Modifier.fillMaxSize()) {
        fixed { CardTitle(if (exploring) "Response" else "Phase", color) {
            st.phaseSinceMs?.let { Text(mmss(now - it), color = MonitorColors.label, fontSize = s.sp(11f), fontFamily = FontFamily.Monospace) }
        } }
        // The phase name sized to the space it has (big on a big card), never cut off.
        flex(minDp = 34f) { androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val byWidth = maxWidth.value / (label.length.coerceAtLeast(6) * 0.62f)
            val sizeDp = minOf(byWidth, maxHeight.value * 0.62f, 64f).coerceAtLeast(14f)
            Text(label, color = color, fontSize = with(androidx.compose.ui.platform.LocalDensity.current) { sizeDp.dp.toSp() }, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false, textAlign = TextAlign.Center)
        } }
        // What's behind the word: heart rate against rest, and which way it's going.
        fixed(drop = 3) {
            val delta = st.hrDelta
            val way = when { st.hrSlope >= 1.0 -> "rising"; st.hrSlope <= -1.0 -> "falling"; else -> "steady" }
            val rest = st.baselineHr?.let { " over rest $it" + if (restBpm != null || captured) " ✓" else "" } ?: ""
            Text(
                if (delta == null) "Learning your baseline…" else "HR ${"%+d".format(delta)}$rest · $way",
                color = if (delta == null) MonitorColors.label else (com.pulsepointlabs.sarahmonitor.ui.percentBandColor(delta * 100 / 35) ?: MonitorColors.label),
                fontSize = s.sp(13f), fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
                modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center
            )
        }
        // The last ten minutes of phases as a color ribbon (oldest left, now right).
        if (st.timeline.size >= 2) fixed(drop = 2) {
            Canvas(Modifier.fillMaxWidth().height(8.dp)) {
                val pts = st.timeline.takeLast(120)
                val wSeg = size.width / pts.size
                pts.forEachIndexed { i, p -> drawRect(phaseColor(p.phase).copy(alpha = 0.85f), Offset(i * wSeg, 0f), Size(wSeg + 0.5f, size.height)) }
            }
        }
        // His resting HR, offered early in a session (skippable): arousal is measured from it instead of from
        // whatever the session started at.
        val early = st.sessionStartMs?.let { now - it < 20 * 60_000L } ?: true
        if (!overlay && restNote != null) fixed {
            Text(restNote!!, color = MonitorColors.warn, fontSize = s.sp(13f), maxLines = 2, modifier = Modifier.fillMaxWidth())
        }
        if (!overlay && session != null && !captured && (capturing != null || (early && st.phase in setOf(ResponsePhase.Baseline, ResponsePhase.Warming)))) {
            fixed { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    capturing?.let { "Lie still… ${it}s left" } ?: "Resting HR (45 s, lie still)",
                    color = if (capturing != null) MonitorColors.hr else MonitorColors.label, fontSize = s.sp(14f),
                    fontWeight = if (capturing != null) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.weight(1f), maxLines = 1
                )
                if (capturing == null) Pill("Capture", MonitorColors.hr, true) { MonitorHub.captureRest() }
            } }
        }
        st.candidate?.takeIf { !exploring && st.climaxLogic }?.let { c ->
            fixed { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Climax?", color = ClimaxPink, fontSize = s.sp(14f), fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Pill("Yes", ClimaxPink, true) { MonitorHub.confirmClimax() }
                Pill("No", MonitorColors.label, false) { MonitorHub.dismissClimax() }
            } }
        }
        fixed(drop = 1) { com.pulsepointlabs.sarahmonitor.ui.ChipGrid(Modifier.fillMaxWidth()) {
            if (exploring) {
                StatChip("HR change", st.hrDelta?.let { "%+d".format(it) } ?: "--", MonitorColors.hr, reserve = "+00")
                StatChip("Peak", st.peakHr?.roundToInt()?.toString() ?: "--", MonitorColors.hr)
                StatChip("Load", st.load?.toString() ?: "--", MonitorColors.load)
            } else {
                // Near-climax episodes so far, and the one climax (when, not a count).
                StatChip("Near-climax", "${st.nearClimaxBuilds}", MonitorColors.pnn50)
                StatChip("Climax", com.pulsepointlabs.sarahmonitor.overlay.climaxText(st), ClimaxPink, reserve = "just now")
                StatChip("Build", if (st.buildSeconds > 0) mmss(st.buildSeconds * 1000L) else "--", MonitorColors.good, reserve = "00:00")
                StatChip("Plateau", if (st.plateauSeconds > 0) mmss(st.plateauSeconds * 1000L) else "--", MonitorColors.rmssd, reserve = "00:00")
            }
        } }
    }
}

/** A pill showing the current choice ("Session: Masturbation ▾"); tap for the list. */
@Composable
private fun MenuPill(title: String, current: String, options: List<String>, modifier: Modifier = Modifier, onPick: (Int) -> Unit) {
    val s = LocalCardScale.current
    var open by remember { androidx.compose.runtime.mutableStateOf(false) }
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth().border(1.dp, ClimaxPink, RoundedCornerShape(14.dp)).clickable { open = true }.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (title.isNotBlank()) Text(title, color = MonitorColors.label, fontSize = s.sp(11f), maxLines = 1, softWrap = false)
            Text(current, color = ClimaxPink, fontSize = s.sp(13f), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text("▾", color = ClimaxPink, fontSize = s.sp(13f))
        }
        androidx.compose.material3.DropdownMenu(open, { open = false }, containerColor = MonitorColors.panel) {
            options.forEachIndexed { i, o ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(o, color = if (o == current) ClimaxPink else MonitorColors.text, fontWeight = if (o == current) FontWeight.Bold else FontWeight.Normal) },
                    onClick = { open = false; onPick(i) }
                )
            }
        }
    }
}

@Composable
private fun Pill(label: String, color: Color, filled: Boolean, onClick: () -> Unit) {
    val s = LocalCardScale.current
    Text(
        label, color = if (filled) MonitorColors.background else color, fontSize = s.sp(13f), fontWeight = FontWeight.Bold,
        modifier = Modifier
            .background(if (filled) color else Color.Transparent, RoundedCornerShape(14.dp))
            .border(1.dp, color, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 4.dp)
    )
}

/**
 * Near-climax watch: a big arc gauge with colored zones; at 75+ it flashes "NEAR CLIMAX", at climax "CLIMAX".
 * In body exploration it becomes the HR response (change from baseline).
 */
@Composable
fun NearClimaxCard() {
    val st by MonitorHub.response.collectAsState()
    val ctx by ResponseSettings.context.collectAsState()
    val s = LocalCardScale.current
    val exploring = ctx == SessionContext.Exploration
    val value = if (exploring) ((st.hrDelta ?: 0).coerceAtLeast(0) * 100 / 40).coerceAtMost(100) else st.approach
    val a by animateFloatAsState(value / 100f, tween(700), label = "gauge")
    val color by animateColorAsState(if (exploring) explorationState(st).second else approachColor(value), tween(500), label = "gaugeColor")
    val urgent = !exploring && st.urgent()
    // Only animate while it matters (saves battery the rest of the time).
    val pulse = if (urgent) pulseAlpha() else 1f
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        CardTitle(if (exploring) "HR response" else "Near-climax watch", color, if (exploring) "bpm" else "%")
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.BottomCenter) {
            Canvas(Modifier.fillMaxSize()) {
                val stroke = size.minDimension * 0.13f
                val r = minOf(size.width / 2 - stroke, size.height - stroke * 0.7f)
                val c = Offset(size.width / 2, size.height - stroke * 0.2f)
                val tl = Offset(c.x - r, c.y - r)
                val sz = Size(2 * r, 2 * r)
                val zones = if (exploring) listOf(0f to MonitorColors.good, 0.2f to MonitorColors.load, 0.5f to MonitorColors.alarm, 1f to MonitorColors.alarm)
                else listOf(0f to MonitorColors.good, 0.25f to MonitorColors.rmssd, 0.45f to MonitorColors.load, 0.75f to MonitorColors.alarm, 0.9f to ClimaxPink, 1f to ClimaxPink)
                for (i in 0 until zones.size - 1) drawArc(zones[i].second.copy(alpha = 0.2f), 180f + zones[i].first * 180f, (zones[i + 1].first - zones[i].first) * 180f, false, tl, sz, style = Stroke(stroke))
                drawArc(color.copy(alpha = if (urgent) pulse else 1f), 180f, a * 180f, false, tl, sz, style = Stroke(stroke, cap = StrokeCap.Round))
                if (!exploring) listOf(0.45f, 0.75f, 0.9f).forEach { z ->
                    val ang = PI * (1 + z)
                    drawLine(MonitorColors.background, Offset(c.x + ((r - stroke * 0.6f) * cos(ang)).toFloat(), c.y + ((r - stroke * 0.6f) * sin(ang)).toFloat()),
                        Offset(c.x + ((r + stroke * 0.6f) * cos(ang)).toFloat(), c.y + ((r + stroke * 0.6f) * sin(ang)).toFloat()), strokeWidth = 3f)
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    if (exploring) st.hrDelta?.let { "%+d".format(it) } ?: "--" else "$value",
                    color = MonitorColors.text, fontSize = s.sp(40f), fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace
                )
                Text(
                    when {
                        exploring -> st.hr?.let { "HR $it · baseline ${st.baselineHr ?: "--"}" } ?: ""
                        st.phase == ResponsePhase.Climax -> "CLIMAX"
                        value >= 75 -> "NEAR CLIMAX"
                        value >= 45 -> "BUILDING"
                        else -> ""
                    },
                    color = color.copy(alpha = if (urgent) pulse else 1f), fontSize = s.sp(if (urgent) 20f else 13f), fontWeight = FontWeight.Bold
                )
                // Near-climax builds: this one against the last ("Build 3 · peak 82 (last build 74)").
                if (!exploring) buildLine(st)?.let { Text(it, color = MonitorColors.label, fontSize = s.sp(13f), maxLines = 1) }
            }
        }
        // What's behind the number, each in its own color as it climbs (green → yellow → orange → red).
        if (!exploring) com.pulsepointlabs.sarahmonitor.ui.ChipGrid(Modifier.fillMaxWidth()) {
            fun band(p: Int) = com.pulsepointlabs.sarahmonitor.ui.percentBandColor(p) ?: MonitorColors.label
            StatChip("Plateau", "${st.plateau}", band(st.plateau))
            StatChip("HR", st.hrDelta?.let { "%+d".format(it) } ?: "--", st.hrDelta?.let { band(it * 100 / 35) } ?: MonitorColors.label, reserve = "+00")
            StatChip("HRV", st.rmssdPctOfRest?.let { "$it%" } ?: "--", st.rmssdPctOfRest?.let { band(100 - it) } ?: MonitorColors.label, reserve = "000%")
            StatChip("Breath", st.breathsPerMin?.let { "%.0f".format(it) } ?: "--", st.breathsPerMin?.let { band(((it - 12) * 10).toInt()) } ?: MonitorColors.label)
        }
    }
}

private val SHORT_FAMILY = mapOf("heart rate" to "HR", "pelvic tone" to "tone", "pelvic pulses" to "pulses", "breathing" to "breath", "stroking" to "strokes")

/** Bars for approach, plateau, recovery and signal agreement (Sarah's threshold load matrix). */
@Composable
fun MatrixCard() {
    val st by MonitorHub.response.collectAsState()
    val ctx by ResponseSettings.context.collectAsState()
    val s = LocalCardScale.current
    val exploring = ctx == SessionContext.Exploration
    val rows = if (exploring) listOf(
        Triple("HR change", ((st.hrDelta ?: 0).coerceAtLeast(0) * 100 / 40).coerceAtMost(100), MonitorColors.hr),
        Triple("Load", st.load ?: 0, MonitorColors.load),
        Triple("HRV tight", st.rmssdRatio?.let { ((1 - it) * 100).roundToInt().coerceIn(0, 100) } ?: 0, MonitorColors.rmssd),
        Triple("Pelvic tension", ((st.pelvicAvg30 ?: 0.0) / 3.0 * 100).roundToInt().coerceIn(0, 100), MonitorColors.pelvic)
    ) else listOf(
        Triple("Approach", st.approach, approachColor(st.approach)),
        Triple("Plateau", st.plateau, MonitorColors.rmssd),
        Triple("Recovery", st.recovery, MonitorColors.pelvic),
        // Signal families voting 50+ out of the ones connected, named in the label ("HR · HRV · tone").
        Triple(
            st.agreeing.joinToString(" · ") { SHORT_FAMILY[it] ?: it }.ifBlank { "Agreement" },
            if (st.votes.isEmpty()) 0 else st.agreeing.size * 100 / st.votes.size, MonitorColors.sdnn
        )
    )
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceEvenly) {
        CardTitle(if (exploring) "Response matrix" else "Threshold matrix", MonitorColors.text)
        rows.forEach { (label, v, c) ->
            val f by animateFloatAsState(v / 100f, tween(600), label = label)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(label, color = MonitorColors.label, fontSize = s.sp(13f), modifier = Modifier.weight(0.34f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Canvas(Modifier.weight(0.52f).height(s.dp(14f))) {
                    drawRoundRect(MonitorColors.panelBorder, size = size, cornerRadius = CornerRadius(size.height / 2))
                    drawRoundRect(c, size = Size(size.width * f.coerceIn(0f, 1f), size.height), cornerRadius = CornerRadius(size.height / 2))
                    if (!exploring) listOf(0.45f, 0.75f).forEach { z -> drawLine(MonitorColors.background, Offset(size.width * z, 0f), Offset(size.width * z, size.height), 2f) }
                }
                Text("$v", color = MonitorColors.text, fontSize = s.sp(15f), fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(0.14f), textAlign = TextAlign.End)
            }
        }
    }
}

private fun DrawScope.series(raw: List<Pair<Long, Double?>>, t0: Long, t1: Long, lo: Double, hi: Double, color: Color, width: Float, top: Float, h: Float, dashed: Boolean = false) {
    val span = (hi - lo).takeIf { it > 1e-6 } ?: 1.0
    // Many more points than pixels turns a line into a solid zig-zag: average into buckets about 3 px wide.
    val buckets = (size.width / (3f * density)).toInt().coerceAtLeast(20)
    val points = if (raw.size <= buckets) raw else {
        val bucketMs = ((t1 - t0) / buckets).coerceAtLeast(1)
        raw.groupBy { (it.first - t0) / bucketMs }.toSortedMap().map { (_, g) ->
            val vs = g.mapNotNull { it.second }
            g.first().first to (if (vs.isEmpty()) null else vs.average())
        }
    }
    val p = Path()
    var started = false
    points.forEach { (t, v) ->
        if (v == null) { started = false; return@forEach }
        val x = (t - t0).toFloat() / (t1 - t0).coerceAtLeast(1) * size.width
        val y = top + h - ((v - lo) / span).toFloat().coerceIn(0f, 1f) * h
        if (!started) { p.moveTo(x, y); started = true } else p.lineTo(x, y)
    }
    drawPath(p, color, style = Stroke(width, cap = StrokeCap.Round, pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(10f, 8f)) else null))
}

/** Phase band with approach, plateau and recovery lines; marked events as ticks. Exploration: HR change + RMSSD. */
@Composable
fun ResponseTimelineCard() {
    val st by MonitorHub.response.collectAsState()
    val ctx by ResponseSettings.context.collectAsState()
    val s = LocalCardScale.current
    val exploring = ctx == SessionContext.Exploration
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        CardTitle(if (exploring) "Procedure response" else "Phase timeline", MonitorColors.text) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (if (exploring) listOf("HR Δ" to MonitorColors.hr, "RMSSD" to MonitorColors.rmssd)
                else listOf("Approach" to MonitorColors.load, "Plateau" to MonitorColors.rmssd, "Recovery" to MonitorColors.pelvic)).forEach { (l, c) ->
                    Text(l, color = c, fontSize = s.sp(11f), fontWeight = FontWeight.Bold)
                }
            }
        }
        val pts = st.timeline
        if (pts.size < 2) WaitingFor(if (exploring) "Procedure response" else "Phase timeline", Modifier.fillMaxWidth().weight(1f))
        else Canvas(Modifier.fillMaxWidth().weight(1f)) {
            val t0 = pts.first().timestampMs
            val t1 = maxOf(pts.last().timestampMs, t0 + 60_000L)
            val band = minOf(size.height * 0.14f, 16.dp.toPx())
            val h = size.height - band - 4f
            fun x(t: Long) = (t - t0).toFloat() / (t1 - t0) * size.width
            // Phase band: the most common phase in each ~3 px slice, so brief flickers don't turn it into noise.
            val slices = (size.width / (3f * density)).toInt().coerceAtLeast(20)
            val sliceMs = ((t1 - t0) / slices).coerceAtLeast(1)
            pts.groupBy { (it.timestampMs - t0) / sliceMs }.forEach { (i, g) ->
                val phase = g.groupingBy { it.phase }.eachCount().maxBy { it.value }.key
                drawRect(phaseColor(phase).copy(alpha = 0.8f), Offset(x(t0 + i * sliceMs), size.height - band), Size(x(t0 + (i + 1) * sliceMs) - x(t0 + i * sliceMs) + 0.5f, band))
            }
            if (exploring) {
                val d = pts.map { p -> p.timestampMs to (if (p.hr != null && p.baseline != null) p.hr - p.baseline else null) }
                series(d, t0, t1, -10.0, 40.0, MonitorColors.hr, 2.4f * density, 0f, h)
                val rm = pts.map { it.timestampMs to it.rmssd }
                val hi = rm.mapNotNull { it.second }.maxOrNull() ?: 50.0
                series(rm, t0, t1, 0.0, hi * 1.1, MonitorColors.rmssd, 1.8f * density, 0f, h)
            } else {
                listOf(45, 75).forEach { lvl -> drawLine(MonitorColors.trendGrid, Offset(0f, h * (1 - lvl / 100f)), Offset(size.width, h * (1 - lvl / 100f)), 1f) }
                series(pts.map { it.timestampMs to it.plateau.toDouble() }, t0, t1, 0.0, 100.0, MonitorColors.rmssd, 1.6f * density, 0f, h)
                series(pts.map { it.timestampMs to it.recovery.toDouble() }, t0, t1, 0.0, 100.0, MonitorColors.pelvic, 1.6f * density, 0f, h)
                series(pts.map { it.timestampMs to it.approach.toDouble() }, t0, t1, 0.0, 100.0, MonitorColors.load, 2.6f * density, 0f, h)
            }
        }
    }
}

/** 0.58: an empty timeline says what it's waiting for instead of being a blank box. */
@Composable
private fun WaitingFor(what: String, modifier: Modifier) {
    val strap = com.pulsepointlabs.sarahmonitor.ui.rememberStrap()
    Box(modifier, contentAlignment = Alignment.Center) {
        Text(
            if (strap != com.pulsepointlabs.sarahmonitor.ui.Strap.Live) "$what fills in once the H10 is sending" else "$what is filling in: first points within a minute",
            color = MonitorColors.label, fontSize = LocalCardScale.current.sp(14f), textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}

/** HR with its baseline (dashed) and RMSSD over the last 10 minutes. */
@Composable
fun CardiacCard() {
    val st by MonitorHub.response.collectAsState()
    val s = LocalCardScale.current
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        CardTitle("Cardiac timeline", MonitorColors.hr) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("HR ${st.hr ?: "--"}", color = MonitorColors.hr, fontSize = s.sp(11f), fontWeight = FontWeight.Bold)
                Text("baseline ${st.baselineHr ?: "--"}", color = MonitorColors.label, fontSize = s.sp(11f))
                Text("RMSSD ${st.rmssd?.roundToInt() ?: "--"}", color = MonitorColors.rmssd, fontSize = s.sp(11f), fontWeight = FontWeight.Bold)
            }
        }
        val pts = st.timeline.filter { (st.timeline.lastOrNull()?.timestampMs ?: 0L) - it.timestampMs <= 600_000L }
        if (pts.size < 2) WaitingFor("Cardiac timeline", Modifier.fillMaxWidth().weight(1f))
        else Canvas(Modifier.fillMaxWidth().weight(1f)) {
            val t0 = pts.first().timestampMs
            val t1 = maxOf(pts.last().timestampMs, t0 + 60_000L)
            val hrs = pts.mapNotNull { it.hr } + pts.mapNotNull { it.baseline }
            val lo = (hrs.minOrNull() ?: 50.0) - 4
            val hi = (hrs.maxOrNull() ?: 120.0) + 4
            val h = size.height * 0.68f
            series(pts.map { it.timestampMs to it.baseline }, t0, t1, lo, hi, MonitorColors.label, 1.4f * density, 0f, h, dashed = true)
            series(pts.map { it.timestampMs to it.hr }, t0, t1, lo, hi, MonitorColors.hr, 2.4f * density, 0f, h)
            val rm = pts.map { it.timestampMs to it.rmssd }
            val rhi = rm.mapNotNull { it.second }.maxOrNull() ?: 50.0
            series(rm, t0, t1, 0.0, rhi * 1.1, MonitorColors.rmssd, 1.8f * density, h + 4f, size.height - h - 4f)
        }
    }
}

@Composable
fun RecoveryCard() {
    val st by MonitorHub.response.collectAsState()
    val ctx by ResponseSettings.context.collectAsState()
    val s = LocalCardScale.current
    val exploring = ctx == SessionContext.Exploration
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        CardTitle(if (exploring) "Below peak" else "Recovery", MonitorColors.pelvic, "bpm")
        BigReading("%.0f".format(st.dropFromPeak.coerceAtLeast(0.0)), if (st.dropFromPeak >= 8) MonitorColors.pelvic else MonitorColors.text, Modifier.fillMaxWidth().weight(1f), maxChars = 3)
        Row(Modifier.fillMaxWidth()) {
            Stat("30 s", st.drop30?.let { "%+.0f".format(-it) } ?: "--", MonitorColors.text, Modifier.weight(1f))
            Stat("60 s", st.drop60?.let { "%+.0f".format(-it) } ?: "--", MonitorColors.text, Modifier.weight(1f))
            Stat("Peak", st.peakHr?.roundToInt()?.toString() ?: "--", MonitorColors.hr, Modifier.weight(1f))
        }
    }
}

@Composable
fun RespirationCard() {
    val st by MonitorHub.response.collectAsState()
    val s = LocalCardScale.current
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        CardTitle("Respiration", MonitorColors.pelvic, "/min")
        BigReading(st.breathsPerMin?.let { "%.0f".format(it) } ?: "--", MonitorColors.pelvic, Modifier.fillMaxWidth().weight(1f), maxChars = 2)
        Row(Modifier.fillMaxWidth()) {
            // What he's doing (Still, Light, Active, Walking), plain: moving isn't a warning.
            val mo by MonitorHub.motion.collectAsState()
            Stat("Activity", mo?.activity?.label ?: "--", MonitorColors.label, Modifier.weight(1f))
            // Stroking rate from the chest strap, and a held breath (always shown; "--" without a reading).
            Stat("Strokes", when (st.stroking) { true -> st.strokesPerMin?.let { "%.0f".format(it) } ?: "--"; false -> "pause"; null -> "--" }, MonitorColors.load, Modifier.weight(1f))
            Stat("Breath", if (st.breathSource == null) "--" else if (st.breathHold) "held" else if (st.breathShallow) "shallow" else "free", if (st.breathHold) ClimaxPink else MonitorColors.pelvic, Modifier.weight(1f))
        }
    }
}

@Composable
fun SarahLiveCard() {
    val on by ResponseSettings.coachOn.collectAsState()
    val mode by ResponseSettings.mode.collectAsState()
    val ctx by ResponseSettings.context.collectAsState()
    val last by MonitorHub.coach.last.collectAsState()
    val status by MonitorHub.coach.status.collectAsState()
    val running = MonitorHub.session.collectAsState().value?.let { com.pulsepointlabs.sarahmonitor.session.SessionCategory.of(it.category) }
    val s = LocalCardScale.current
    // What she's said lately (live feedback, replies, stress check-ins), newest first: the card's main space.
    val earlier = remember(last) {
        com.pulsepointlabs.sarahmonitor.response.SarahMemory.recent(20).filter { it.who == "sarah" && it.text != last }.takeLast(4).reversed()
    }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        val sideBySide = maxWidth >= 300.dp
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            CardTitle("Sarah", ClimaxPink) { Pill(if (on) "On" else "Off", ClimaxPink, on) { ResponseSettings.setCoachOn(!on) } }
            // Session type and how she talks, right under the title (a general recording says so).
            val sessionPill: @Composable (Modifier) -> Unit = { m ->
                if (running != null && !running.sexual) MenuPill("Session", running.label, listOf(running.label), m) { }
                else MenuPill("Session", ctx.label, SessionContext.entries.map { it.label }, m) { i -> ResponseSettings.setContext(SessionContext.entries[i]) }
            }
            if (sideBySide) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                sessionPill(Modifier.weight(1.2f))
                MenuPill("", mode.label, CoachMode.entries.map { it.label }, Modifier.weight(1f)) { i -> ResponseSettings.setMode(CoachMode.entries[i]) }
                Pill("▶ Ask", ClimaxPink, false) { MonitorHub.coach.askNow() }
            } else {
                sessionPill(Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    MenuPill("", mode.label, CoachMode.entries.map { it.label }, Modifier.weight(1f)) { i -> ResponseSettings.setMode(CoachMode.entries[i]) }
                    Pill("▶ Ask", ClimaxPink, false) { MonitorHub.coach.askNow() }
                }
            }
            // Her latest line in a bubble, then what she said before, as much as fits.
            Column(Modifier.fillMaxWidth().weight(1f).androidxClip(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                if (last != null) Text(
                    "“$last”", color = MonitorColors.text, fontSize = s.sp(15f), lineHeight = s.sp(20f), maxLines = 4, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().background(ClimaxPink.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
                        .border(1.dp, ClimaxPink.copy(alpha = 0.4f), RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 6.dp)
                )
                else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(8.dp).background(if (on) MonitorColors.good else MonitorColors.dim, androidx.compose.foundation.shape.CircleShape))
                    Text(if (!on) "Live feedback is off · tap On and she'll talk you through it" else status,
                        color = MonitorColors.label, fontSize = s.sp(13f), lineHeight = s.sp(17f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (earlier.isNotEmpty()) Text("Earlier", color = ClimaxPink.copy(alpha = 0.8f), fontSize = s.sp(13f), fontWeight = FontWeight.Bold)
                earlier.forEach { l ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(com.pulsepointlabs.sarahmonitor.ui.agoLabel(l.t), color = MonitorColors.dim, fontSize = s.sp(13f), maxLines = 1)
                        Text(l.text, color = MonitorColors.label, fontSize = s.sp(13f), lineHeight = s.sp(17f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/**
 * Sarah's live feedback as a pop-up (the top-bar "Sarah live" button on the Response screen opens it): on/off,
 * session type, how she talks, Ask, her latest line and what she said before. It replaced the board card, which
 * got clipped when the board was rearranged.
 */
@Composable
fun SarahLiveDialog(onDismiss: () -> Unit) {
    val screenH = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.widthIn(max = 540.dp).fillMaxWidth()
                .background(MonitorColors.panel, RoundedCornerShape(14.dp))
                .border(1.dp, ClimaxPink.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Room for her lines when she has some; just the controls when she hasn't said anything yet.
            val last by MonitorHub.coach.last.collectAsState()
            val talked = last != null || SarahMemory.recent(20).any { it.who == "sarah" }
            Box(Modifier.fillMaxWidth().height(minOf(if (talked) 330 else 150, (screenH * 0.62f).toInt()).dp)) { SarahLiveCard() }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                com.pulsepointlabs.sarahmonitor.ui.ActionButton("Done", com.pulsepointlabs.sarahmonitor.ui.Intent.Quiet, onClick = onDismiss)
            }
        }
    }
}

/** Top-bar button on the Response screen: Sarah's live feedback, pink when on; tap for its pop-up. */
@Composable
fun SarahLiveButton(labeled: Boolean, height: androidx.compose.ui.unit.Dp) {
    val on by ResponseSettings.coachOn.collectAsState()
    var open by remember { mutableStateOf(false) }
    val c = if (on) ClimaxPink else MonitorColors.label
    Row(
        Modifier.height(height)
            .background(if (on) ClimaxPink.copy(alpha = 0.16f) else androidx.compose.ui.graphics.Color.Transparent, RoundedCornerShape(8.dp))
            .border(1.dp, c.copy(alpha = if (on) 0.9f else 0.5f), RoundedCornerShape(8.dp))
            .clickable { open = true }
            .padding(horizontal = if (labeled) 10.dp else 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        androidx.compose.material3.Icon(
            androidx.compose.material.icons.Icons.Default.RecordVoiceOver,
            contentDescription = "Sarah live feedback: ${if (on) "on" else "off"}", tint = c, modifier = Modifier.size(18.dp)
        )
        if (labeled) Text(if (on) "Sarah live: on" else "Sarah live", color = c, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
    if (open) SarahLiveDialog { open = false }
}

private fun Modifier.androidxClip(): Modifier = this.then(Modifier.clipToBounds())

@Composable
fun QuickMarksCard() {
    val ctx by ResponseSettings.context.collectAsState()
    val session by MonitorHub.session.collectAsState()
    val s = LocalCardScale.current
    // From what the session involves (several activities: their marks together).
    val details by MonitorHub.sessionDetails.collectAsState()
    val activities = com.pulsepointlabs.sarahmonitor.session.Activity.of(session?.let { com.pulsepointlabs.sarahmonitor.session.SessionCategory.of(it.category) }, details)
    val ids = when {
        activities.isNotEmpty() -> com.pulsepointlabs.sarahmonitor.session.Activity.quickMarks(activities)
        ctx == SessionContext.Exploration -> listOf("insert", "resistance", "landmark", "erection", "sensation", "urge", "remove")
        else -> listOf("arousal", "plateau", "near", "orgasm", "ejaculation", "resolution")
    }.mapNotNull { id -> MarkerTypes.all.firstOrNull { it.id == id } }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        CardTitle("Mark", MonitorColors.text) {
            if (session == null) Text("start a recording to mark", color = MonitorColors.dim, fontSize = s.sp(13f), maxLines = 1)
        }
        // The marks as an even grid of big buttons that fills the card (no empty space under a row of pills).
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val cols = (maxWidth.value / 130f).toInt().coerceIn(1, 4).coerceAtMost(ids.size.coerceAtLeast(1))
            val rows = (ids.size + cols - 1) / cols
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ids.chunked(cols).forEach { row ->
                    Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { type ->
                            val color = markerColor(type.id)
                            Box(
                                Modifier.weight(1f).fillMaxHeight().heightIn(min = 34.dp)
                                    .background(color.copy(alpha = if (session != null) 0.14f else 0.05f), RoundedCornerShape(12.dp))
                                    .border(1.dp, color.copy(alpha = if (session != null) 0.75f else 0.25f), RoundedCornerShape(12.dp))
                                    .clickable(enabled = session != null) { MonitorHub.markEvent(System.currentTimeMillis(), setOf(type.id), "") },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(type.label, color = if (session != null) color else color.copy(alpha = 0.4f), fontSize = s.sp(15f), fontWeight = FontWeight.Bold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            }
                        }
                        repeat(cols - row.size) { Box(Modifier.weight(1f)) }
                    }
                }
                if (rows == 0) Unit
            }
        }
    }
}

@Composable
private fun pulseAlpha(): Float {
    val v by rememberInfiniteTransition(label = "pulse").animateFloat(0.35f, 1f, infiniteRepeatable(tween(520), RepeatMode.Reverse), label = "pulseA")
    return v
}

/** Pulsing pink frame around the whole Response board while near climax or at climax. */
@Composable
fun UrgencyFrame(modifier: Modifier = Modifier) {
    val st by MonitorHub.response.collectAsState()
    val ctx by ResponseSettings.context.collectAsState()
    if (ctx == SessionContext.Exploration || !st.urgent()) return
    val pulse by rememberInfiniteTransition(label = "frame").animateFloat(0.15f, 0.85f, infiniteRepeatable(tween(520), RepeatMode.Reverse), label = "frameA")
    val color = if (st.phase == ResponsePhase.Climax || st.approach >= 90) ClimaxPink else MonitorColors.alarm
    Canvas(modifier.fillMaxSize()) {
        val w = 6.dp.toPx()
        drawRoundRect(color.copy(alpha = pulse), Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(14f), style = Stroke(w))
    }
}

@Suppress("unused")
private fun unused(x: Double) = abs(x)
