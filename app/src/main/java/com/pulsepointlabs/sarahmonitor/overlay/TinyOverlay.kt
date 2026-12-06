package com.pulsepointlabs.sarahmonitor.overlay

import com.pulsepointlabs.sarahmonitor.core.duringSession
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsepointlabs.sarahmonitor.core.Metric
import com.pulsepointlabs.sarahmonitor.core.MonitorHub
import com.pulsepointlabs.sarahmonitor.core.Pressure
import com.pulsepointlabs.sarahmonitor.response.ResponsePhase
import com.pulsepointlabs.sarahmonitor.response.phaseColor
import com.pulsepointlabs.sarahmonitor.ui.LocalPanelAlpha
import com.pulsepointlabs.sarahmonitor.ui.MonitorColors
import com.pulsepointlabs.sarahmonitor.ui.TrendArrows
import com.pulsepointlabs.sarahmonitor.ui.bpColor
import com.pulsepointlabs.sarahmonitor.ui.drawSmoothTrend
import com.pulsepointlabs.sarahmonitor.ui.fmt
import com.pulsepointlabs.sarahmonitor.ui.loadColor
import com.pulsepointlabs.sarahmonitor.ui.metricBand
import com.pulsepointlabs.sarahmonitor.ui.percentBandColor
import com.pulsepointlabs.sarahmonitor.ui.trendColor
import kotlin.math.min
import kotlin.math.roundToInt

/** Below this size (dp) an overlay card switches to the compact strip. */
object TinyOverlaySize {
    const val MAX_WIDTH = 170
    const val MAX_HEIGHT = 112

    /**
     * These overlays are the strip at every size (it grows to show more: bigger number, more readings, a bigger
     * trend), so every overlay looks like one family. The others switch to their full card when made big.
     */
    val ALWAYS = setOf(OverlayKind.BloodPressure, OverlayKind.Phase, OverlayKind.NearClimax, OverlayKind.Respiration)
}

/**
 * A minimized overlay as a pill, tight to what it says: the name, the number in its live color with its rise/fall
 * arrows right beside it, what the number is (bpm, RMSSD ms, 0–100), a second reading where one belongs (SDNN beside
 * RMSSD), and on the right the reading in a word ("Calm", "Elevated", "Normal"). The whole pill is tinted with the
 * reading's color, so a glance at the corner says how things are. The pill measures itself (it can be wider than its
 * window for a moment) and reports the width so the window fits it. Tap to bring the card back.
 */
@Composable
fun MiniOverlay(kind: OverlayKind, modifier: Modifier = Modifier, onWidth: (Int) -> Unit) {
    val strip = strip(kind)
    val alpha = LocalPanelAlpha.current
    val color = strip?.let { s -> if (s.fallingIsStrain) trendColor(-(s.trendStrength ?: 0.0)) else s.color } ?: MonitorColors.text
    val tint by androidx.compose.animation.animateColorAsState(color, androidx.compose.animation.core.tween(800), label = "pill")
    val shape = RoundedCornerShape(20.dp)
    Box(modifier) {
        Row(
            Modifier.align(Alignment.CenterEnd)
                .wrapContentWidth(align = Alignment.End, unbounded = true)
                .fillMaxHeight()
                .onSizeChanged { onWidth(it.width) }
                .background(MonitorColors.panel.copy(alpha = MonitorColors.panel.alpha * alpha), shape)
                .background(tint.copy(alpha = 0.24f * alpha), shape)
                .border(1.dp, tint.copy(alpha = 0.75f * alpha), shape)
                .padding(start = 12.dp, end = if (strip?.miniWord != null) 5.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(strip?.label ?: kind.label, color = MonitorColors.text, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
            if (strip != null) {
                Spacer(Modifier.width(7.dp))
                Text(strip.value, color = tint, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                // The arrows' slot is always there for a reading that has them, so the pill doesn't jump.
                if (strip.trendStrength != null) TrendArrows(strip.trendStrength, Modifier.padding(start = 2.dp).size(9.dp, 18.dp), invert = strip.fallingIsStrain)
                if (strip.unit.isNotBlank()) Text(" " + strip.unit, color = MonitorColors.label, fontSize = 13.sp, maxLines = 1, softWrap = false)
                strip.second?.let { e ->
                    Text("  ·  ", color = MonitorColors.dim, fontSize = 13.sp, maxLines = 1, softWrap = false)
                    Text(e.value, color = e.color ?: MonitorColors.text, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                    Text(" " + e.label, color = MonitorColors.label, fontSize = 13.sp, maxLines = 1, softWrap = false)
                }
                strip.miniWord?.let { (word, c) ->
                    Spacer(Modifier.width(8.dp))
                    Text(
                        word, color = c, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
                        modifier = Modifier.background(c.copy(alpha = 0.2f * alpha), RoundedCornerShape(14.dp))
                            .border(1.dp, c.copy(alpha = 0.5f * alpha), RoundedCornerShape(14.dp)).padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        }
    }
}

/** The reading in a word, for the right end of a minimized pill, on the same bands as its color. Pure; unit-tested. */
object MiniWords {
    fun heartRate(bpm: Int?): String? = when {
        bpm == null -> null
        bpm < 55 -> "Slow"
        bpm < 100 -> "Normal"
        bpm < 120 -> "Up"
        bpm < 140 -> "High"
        else -> "Very high"
    }

    /** RMSSD in ms: low HRV is the strained end. */
    fun rmssd(ms: Double?): String? = when {
        ms == null -> null
        ms < 15 -> "Very low"
        ms < 25 -> "Low"
        ms < 40 -> "Fair"
        else -> "Good"
    }
}

/** One small reading beside the big number; [color] shifts with its value (null = plain). */
private data class Extra(val label: String, val value: String, val color: Color? = null)

private fun List<Pair<String, String>>.plain() = map { Extra(it.first, it.second) }

/** What the strip shows for one overlay. [status] sits beside the label ("Building · 2:15", "4 min ago"). */
private data class Strip(
    val label: String, val unit: String, val value: String, val maxChars: Int, val color: Color,
    val trend: List<Double>, val trendStrength: Double?, val band: ((Double) -> Color)?,
    val extras: List<Extra>, val status: String? = null,
    /** Minimized pill only: a second reading beside the number, and the reading in a word with its color. */
    val second: Extra? = null, val word: Pair<String, Color>? = null,
    /** Pill only: falling is the strained way (HRV), so the tint and arrows warm as it drops. */
    val fallingIsStrain: Boolean = false
) {
    /** The word at the right end of the pill: the reading's word, else its status ("4 min ago"). */
    val miniWord: Pair<String, Color>? get() = word ?: status?.let { it to color }
}

/**
 * An overlay as a vital-signs strip: the label, one big number in its live color, the rise/fall arrows, small extra
 * readings (each in its own color) and a trend along the bottom. Sized from the window it's in: readable from about
 * 76×44 dp, and as it's made bigger everything scales up and more readings and a taller trend appear.
 */
@Composable
fun TinyOverlay(kind: OverlayKind, modifier: Modifier = Modifier) {
    val strip = strip(kind) ?: return
    val alpha = LocalPanelAlpha.current
    val shape = RoundedCornerShape(10.dp)
    BoxWithConstraints(
        modifier
            .background(MonitorColors.panel.copy(alpha = MonitorColors.panel.alpha * alpha), shape)
            .border(1.dp, strip.color.copy(alpha = 0.45f * alpha), shape)
    ) {
        val w = maxWidth.value
        val h = maxHeight.value
        // 1 at the strip's usual size, up to about 2.4 on a big overlay: text and spacing grow with it.
        val k = min(w / 170f, h / 112f).coerceIn(1f, 2.4f)
        // The trend's slot depends only on the overlay's size (it draws once there are two points), so the
        // number doesn't jump when history fills in or drops out.
        val chart = h >= 58f
        val chartH = if (chart) (h * 0.3f).coerceIn(14f, 30f * k * 1.4f) else 0f
        val headH = 15f * k
        val topH = h - chartH - 4f
        val numH = topH - headH
        val rowH = 19f * k
        val showExtras = strip.extras.isNotEmpty() && w >= 140f && topH >= 38f
        val extraRows = if (showExtras) ((topH - 4f) / rowH).toInt().coerceIn(1, 6) else 0
        // Two columns of readings when it's wide and they don't fit in one.
        val extraCols = if (showExtras && strip.extras.size > extraRows && w >= 330f) 2 else 1
        val extrasW = if (showExtras) min(88f * k * extraCols, w * (if (extraCols == 2) 0.58f else 0.45f)) else 0f
        val arrowW = if (strip.trendStrength != null) 9f * k else 0f
        val numW = w - extrasW - arrowW - 14f
        val sizeDp = min(numH * 0.86f, numW / (strip.maxChars * 0.62f + 0.1f)).coerceAtLeast(12f)
        val density = LocalDensity.current
        val fs = with(density) { sizeDp.dp.toSp() }
        fun sp(v: Float) = (v * k).sp
        if (chart) {
            Canvas(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(chartH.dp).padding(horizontal = 6.dp, vertical = 3.dp)) {
                val v = strip.trend
                if (v.size < 2) return@Canvas
                val lo = v.min(); val hi = v.max()
                val span = if (hi - lo < 1e-6) 1.0 else hi - lo
                fun yOf(x: Double) = size.height - ((x - lo) / span).toFloat() * size.height
                drawSmoothTrend(v, 0f, size.width, ::yOf, strip.color, strip.band, lo, hi, fill = true)
            }
        }
        Row(Modifier.fillMaxWidth().height(topH.dp).padding(start = 6.dp, end = 6.dp, top = 3.dp)) {
            Column(Modifier.weight(1f)) {
                // Always says what it is, even at the smallest size.
                Row(Modifier.height(headH.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(strip.label, color = strip.color, fontSize = sp(10f), lineHeight = sp(12f), fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                    if (w >= 100f && strip.unit.isNotBlank()) Text(" " + strip.unit, color = MonitorColors.label, fontSize = sp(9f), lineHeight = sp(12f), maxLines = 1, softWrap = false)
                    if (strip.status != null && w >= 150f) Text(
                        "  " + strip.status, color = strip.color.copy(alpha = 0.85f), fontSize = sp(9f), lineHeight = sp(12f),
                        fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                    )
                }
                Row(Modifier.fillMaxWidth().height(numH.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    Text(
                        strip.value, color = strip.color, maxLines = 1, softWrap = false,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Visible,
                        style = TextStyle(fontSize = fs, lineHeight = fs, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, shadow = Shadow(strip.color.copy(alpha = 0.6f), Offset.Zero, 18f))
                    )
                    if (strip.trendStrength != null) TrendArrows(strip.trendStrength, Modifier.padding(start = 2.dp).size(arrowW.dp, (sizeDp * 0.8f).coerceAtLeast(12f).dp))
                }
            }
            if (showExtras) {
                val shown = strip.extras.take(extraRows * extraCols)
                Row(Modifier.width(extrasW.dp).height(topH.dp).padding(start = 6.dp), horizontalArrangement = Arrangement.spacedBy((6f * k).dp)) {
                    shown.chunked(extraRows).forEach { col ->
                        Column(Modifier.weight(1f).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)) {
                            col.forEach { e ->
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(e.label, color = MonitorColors.label, fontSize = sp(9f), lineHeight = sp(12f), maxLines = 1, softWrap = false, modifier = Modifier.weight(1f))
                                    Text(
                                        e.value, color = e.color ?: MonitorColors.text, fontSize = sp(11f), lineHeight = sp(13f),
                                        fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Short names for the small strip (the full card has room for the long ones). */
private fun short(label: String) = when (label.lowercase()) {
    "breathing" -> "Breath"
    "activity" -> "Doing"
    "tension", "pelvic floor" -> "Pelvic"
    else -> label.take(7)
}

private fun mmss(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "%d:%02d".format(s / 60, s % 60) }

/** Keeps the last few minutes of a value while the overlay is showing (for readings with no history of their own). */
@Composable
private fun rememberSeries(key: String, value: Double?, windowMs: Long = 300_000L): List<Double> {
    val history = remember(key) { ArrayDeque<Pair<Long, Double>>() }
    val now = System.currentTimeMillis()
    if (value != null && value.isFinite() && (history.isEmpty() || now - history.last().first >= 2_000L)) {
        history.addLast(now to value)
        while (history.isNotEmpty() && now - history.first().first > windowMs) history.removeFirst()
    }
    return history.map { it.second }
}

/** Color for "how high" on a 0–100 scale, never null. */
private fun pct(p: Int?) = percentBandColor(p) ?: MonitorColors.dim

@Composable
private fun strip(kind: OverlayKind): Strip? {
    val recent by MonitorHub.recent.collectAsState()
    return when (kind) {
        OverlayKind.HeartRate -> {
            val heart by MonitorHub.heart.collectAsState()
            val fresh = heart.updatedAtMs?.let { System.currentTimeMillis() - it < 5_000L } == true
            val bpm = heart.heartRate.takeIf { fresh }
            Strip(
                "HR", "bpm", bpm?.toString() ?: "--", 3, trendColor(recent.trend(Metric.Hr)),
                recent.values(Metric.Hr), recent.trend(Metric.Hr), metricBand(Metric.Hr),
                listOf("RMSSD" to fmt(heart.rmssdMs), "load" to (heart.load.score?.toString() ?: "--"), "avg" to fmt(heart.averageHr)).plain(),
                word = bpm?.let { b -> MiniWords.heartRate(b)!! to (com.pulsepointlabs.sarahmonitor.ui.hrBandColor(b.toDouble()) ?: MonitorColors.good) }
            )
        }
        OverlayKind.Hrv -> {
            val heart by MonitorHub.heart.collectAsState()
            Strip(
                "HRV", "RMSSD ms", fmt(heart.rmssdMs), 3, trendColor(recent.trend(Metric.Rmssd)),
                recent.values(Metric.Rmssd), recent.trend(Metric.Rmssd), metricBand(Metric.Rmssd),
                listOf("SDNN" to fmt(heart.sdnnMs), "pNN50" to fmt(heart.pnn50Percent)).plain(),
                second = Extra("SDNN", fmt(heart.sdnnMs), heart.sdnnMs?.let { metricBand(Metric.Sdnn)(it) }),
                word = heart.rmssdMs?.let { r -> MiniWords.rmssd(r)!! to metricBand(Metric.Rmssd)(r) },
                fallingIsStrain = true
            )
        }
        OverlayKind.Load -> {
            val heart by MonitorHub.heart.collectAsState()
            val l = heart.load
            Strip(
                "Load", "0–100", l.score?.toString() ?: "--", 3, loadColor(l.score),
                recent.values(Metric.Load), recent.trend(Metric.Load), metricBand(Metric.Load),
                listOf("HR" to (l.hrLoadPercent?.let { "$it%" } ?: "--"), "HRV" to (l.hrvSuppressionPercent?.let { "$it%" } ?: "--")).plain(),
                word = l.score?.let { com.pulsepointlabs.sarahmonitor.ui.loadLabel(it) to loadColor(it) }
            )
        }
        OverlayKind.Stress -> {
            val st by MonitorHub.stress.collectAsState()
            Strip(
                "Stress", "0–100", st.score?.toString() ?: "--", 3, st.score?.let { percentBandColor(it) } ?: MonitorColors.dim,
                recent.values(Metric.Stress), recent.trend(Metric.Stress), metricBand(Metric.Stress),
                // Fixed slots (HRV, heart, breathing): a missing reading shows "--" instead of reshuffling the strip.
                com.pulsepointlabs.sarahmonitor.core.StressComponent.slots(st.components, com.pulsepointlabs.sarahmonitor.ui.tensionInUse()).take(3)
                    .map { Extra(short(it.label), it.score?.toString() ?: "--", it.score?.let(::pct)) },
                word = st.score?.let { s -> (st.level ?: com.pulsepointlabs.sarahmonitor.core.StressEstimator.level(s)).label to pct(s) }
            )
        }
        OverlayKind.Pelvic -> {
            val p by MonitorHub.pelvic.collectAsState()
            val fresh = p.trace.lastOrNull()?.let { System.currentTimeMillis() - it.timestampMs < 2_000L } == true
            Strip(
                "Pelvic", Pressure.label, if (fresh) Pressure.fmt(p.aboveRestKpa) else "--", 4,
                if (p.quality.usable) trendColor(recent.trend(Metric.Pelvic)) else MonitorColors.label,
                recent.values(Metric.Pelvic).map(Pressure::value), recent.trend(Metric.Pelvic), metricBand(Metric.Pelvic),
                listOf("pulse/m" to "${p.pulsesLastMinute}", "max" to Pressure.fmt(p.sessionMax)).plain()
            )
        }
        OverlayKind.BloodPressure -> {
            val all by MonitorHub.bp.items.collectAsState()
            val session by MonitorHub.session.collectAsState()
            val inSession = all.duringSession(session?.startTimeMs)
            val last = inSession.lastOrNull()
            // The trend: this session's readings, or the last day's when the session has fewer than two.
            val now = System.currentTimeMillis()
            val history = (if (inSession.size >= 2) inSession else all.filter { now - it.timestampMs < 86_400_000L }).sortedBy { it.timestampMs }
            val ago = last?.let { ((now - it.timestampMs) / 60_000L).toInt() }
            Strip(
                "BP", "mmHg", last?.let { "${it.systolic}/${it.diastolic}" } ?: "--/--", 7,
                last?.let { bpColor(it.systolic, it.diastolic) } ?: MonitorColors.dim,
                history.map { it.systolic.toDouble() }, null, { v -> bpColor(v.roundToInt(), 70) },
                listOf(
                    Extra("pulse", last?.pulse?.toString() ?: "--", last?.pulse?.let { com.pulsepointlabs.sarahmonitor.ui.hrBandColor(it.toDouble()) }),
                    Extra("MAP", last?.let { fmt(it.meanArterial) } ?: "--"),
                    Extra("readings", "${inSession.size}"),
                    Extra("vs first", history.firstOrNull()?.takeIf { history.size >= 2 && last != null }?.let { f -> "%+d".format(last!!.systolic - f.systolic) } ?: "--")
                ),
                status = ago?.let { if (it < 1) "just now" else if (it < 120) "$it min ago" else "${it / 60} h ago" }
            )
        }
        OverlayKind.Phase -> {
            val r by MonitorHub.response.collectAsState()
            val now = System.currentTimeMillis()
            val color = phaseColor(r.phase)
            Strip(
                "Phase", "", if (r.climaxLogic) r.phase.label else if (r.phase == ResponsePhase.Warming) "HR up" else "Resting", 9, color,
                r.timeline.takeLast(120).map { it.arousal.toDouble() }, com.pulsepointlabs.sarahmonitor.ui.rememberTrend("ov-arousal", r.arousal.toDouble(), 12.0) ?: 0.0,
                { v -> pct(v.roundToInt()) },
                listOfNotNull(
                    Extra("arousal", "${r.arousal}", pct(r.arousal)),
                    Extra("HR", r.hrDelta?.let { "%+d".format(it) } ?: "--", r.hrDelta?.let { pct(it * 100 / 35) }),
                    if (r.climaxLogic) Extra("near-climax", "${r.nearClimaxBuilds}", if (r.nearClimaxBuilds > 0) MonitorColors.pnn50 else null) else null,
                    if (r.climaxLogic) Extra("climax", climaxText(r), if (r.climaxes > 0) com.pulsepointlabs.sarahmonitor.response.ClimaxPink else null) else null
                ),
                status = r.phaseSinceMs?.let { mmss(now - it) }
            )
        }
        OverlayKind.NearClimax -> {
            val r by MonitorHub.response.collectAsState()
            val breaths = r.breathsPerMin?.roundToInt()
            Strip(
                "Near climax", "0–100", "${r.approach}", 3, pct(r.approach),
                r.timeline.takeLast(120).map { it.approach.toDouble() }, com.pulsepointlabs.sarahmonitor.ui.rememberTrend("ov-approach", r.approach.toDouble(), 12.0) ?: 0.0,
                { v -> pct(v.roundToInt()) },
                listOfNotNull(
                    Extra("plateau", "${r.plateau}", pct(r.plateau)),
                    Extra("HR", r.hrDelta?.let { "%+d".format(it) } ?: "--", r.hrDelta?.let { pct(it * 100 / 35) }),
                    // Low HRV against rest is the strained end, so it reddens as it drops.
                    Extra("HRV", r.rmssdPctOfRest?.let { "$it%" } ?: "--", r.rmssdPctOfRest?.let { pct(100 - it) }),
                    Extra("breath", breaths?.toString() ?: "--", breaths?.let { pct((it - 12) * 10) }),
                    Extra("near-climax", "${r.nearClimaxBuilds}", if (r.nearClimaxBuilds > 0) MonitorColors.pnn50 else null),
                    Extra("strokes", r.strokesPerMin?.takeIf { r.stroking == true }?.let { "${it.roundToInt()}" } ?: "--")
                ),
                status = r.phase.label.takeIf { r.climaxLogic }
            )
        }
        OverlayKind.Respiration -> {
            val r by MonitorHub.response.collectAsState()
            val mo by MonitorHub.motion.collectAsState()
            val series = rememberSeries("ov-breath-series", r.breathsPerMin)
            Strip(
                "Breathing", "/min", r.breathsPerMin?.let { "%.0f".format(it) } ?: "--", 2, MonitorColors.pelvic,
                series, com.pulsepointlabs.sarahmonitor.ui.rememberTrend("ov-breath", r.breathsPerMin, 4.0) ?: 0.0,
                { v -> pct(((v - 12) * 10).roundToInt()) },
                listOfNotNull(
                    Extra("body", mo?.activity?.label ?: "--", null),
                    Extra("breath", if (r.breathHold) "held" else if (r.breathShallow) "shallow" else "free", if (r.breathHold) MonitorColors.load else null),
                    Extra("strokes", r.strokesPerMin?.let { if (r.stroking == true) "${it.roundToInt()}/m" else "pause" } ?: "--")
                )
            )
        }
        OverlayKind.Emg -> {
            val e by MonitorHub.emg.collectAsState()
            val pct = e.peakPct.takeIf { e.fresh }
            Strip(
                "EMG", "% hold", pct?.let { "%.0f".format(it) } ?: "--", 3, com.pulsepointlabs.sarahmonitor.emg.EmgColor,
                emptyList(), com.pulsepointlabs.sarahmonitor.ui.rememberTrend("ov-emg", pct, 20.0) ?: 0.0, null,
                e.channels.take(2).map { it.name to (it.pct?.let { p -> "%.0f%%".format(p) } ?: "--") }.plain()
            )
        }
        OverlayKind.Ecg -> {
            val heart by MonitorHub.heart.collectAsState()
            Strip(
                "ECG", "bpm", heart.heartRate?.toString() ?: "--", 3, trendColor(recent.trend(Metric.Hr)),
                recent.values(Metric.Hr), recent.trend(Metric.Hr), metricBand(Metric.Hr), emptyList(),
                word = heart.heartRate?.let { b -> MiniWords.heartRate(b)!! to (com.pulsepointlabs.sarahmonitor.ui.hrBandColor(b.toDouble()) ?: MonitorColors.good) }
            )
        }
        OverlayKind.MarkEvent -> null
    }
}

/** One climax per session: "none", "just now" or how long ago (and how many, in the rare case of more). */
internal fun climaxText(r: com.pulsepointlabs.sarahmonitor.response.ResponseState): String = when {
    r.climaxes == 0 -> "none"
    else -> (r.sinceClimaxS?.let { if (it < 60) "just now" else "${it / 60}m ago" } ?: "yes") + if (r.climaxes > 1) " ×${r.climaxes}" else ""
}
