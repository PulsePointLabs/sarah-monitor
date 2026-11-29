package com.pulsepointlabs.sarahmonitor.review

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsepointlabs.sarahmonitor.core.Pressure
import com.pulsepointlabs.sarahmonitor.response.ClimaxPink
import com.pulsepointlabs.sarahmonitor.response.NearClimaxBuild
import com.pulsepointlabs.sarahmonitor.response.phaseColor
import com.pulsepointlabs.sarahmonitor.session.ClimaxReport
import com.pulsepointlabs.sarahmonitor.session.SessionAnalysis
import com.pulsepointlabs.sarahmonitor.session.SessionData
import com.pulsepointlabs.sarahmonitor.session.SessionReport
import com.pulsepointlabs.sarahmonitor.session.SessionReports
import com.pulsepointlabs.sarahmonitor.ui.MonitorColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** The tabs of the masturbation / sexual-session report. Telemetry is the full synced charts. */
enum class ReportTab(val label: String) {
    Summary("Summary"), Builds("Builds"), Climax("Climax"), Procedure("Procedure"), Moments("Moments"), Trends("Trends"), Telemetry("Telemetry");

    companion object {
        /** Climax tabs only when a masturbation / sex activity is part of it; Procedure when there's a procedure (or nothing else). */
        fun forSession(climaxLogic: Boolean, procedure: Boolean): List<ReportTab> = buildList {
            if (climaxLogic) addAll(listOf(Summary, Builds, Climax))
            if (procedure || !climaxLogic) add(Procedure)
            addAll(listOf(Moments, Trends, Telemetry))
        }
    }
}

/** Tabs down the left on a wide screen (DeX), across the top on a phone. */
@Composable
fun ReportTabs(selected: ReportTab, wide: Boolean, tabs: List<ReportTab> = ReportTab.entries, onSelect: (ReportTab) -> Unit) {
    @Composable
    fun tab(t: ReportTab, m: Modifier) {
        val on = t == selected
        Text(
            t.label, color = if (on) MonitorColors.background else MonitorColors.text, fontSize = 16.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
            modifier = m.background(if (on) ClimaxPink else MonitorColors.panel, RoundedCornerShape(10.dp))
                .border(1.dp, if (on) ClimaxPink else MonitorColors.panelBorder, RoundedCornerShape(10.dp))
                .clickable { onSelect(t) }.padding(horizontal = 14.dp, vertical = if (wide) 8.dp else 10.dp)
        )
    }
    // The rail scrolls if the window is short (phone landscape), so no tab is ever cut off.
    if (wide) Column(Modifier.width(150.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) { tabs.forEach { tab(it, Modifier.fillMaxWidth()) } }
    else Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        tabs.forEach { tab(it, Modifier) }
    }
}

private fun clock(ms: Long) = clockLabel(ms)
private fun mmss(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

/**
 * The phase ribbon: the session in phase colors, near-climax builds numbered B1…Bn, the climax marked, his events as
 * pins underneath. Tap to jump to that moment in Telemetry.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhaseRibbon(r: SessionReport, d: SessionData, onTap: (Long) -> Unit, modifier: Modifier = Modifier) {
    val start = d.session.startTimeMs
    val end = max(d.endMs, start + 60_000L)
    val labelPx = with(androidx.compose.ui.platform.LocalDensity.current) { 13.sp.toPx() }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(Modifier.fillMaxWidth().height(64.dp).pointerInput(start, end) {
            detectTapGestures { o -> onTap(start + ((o.x / size.width) * (end - start)).toLong()) }
        }) {
            fun x(t: Long) = ((t - start).toFloat() / (end - start)) * size.width
            val top = labelPx + 6f
            val h = size.height - top - 12f
            r.phases.forEach { p -> drawRect(phaseColor(p.phase), Offset(x(p.startMs), top), Size((x(p.endMs) - x(p.startMs)).coerceAtLeast(1f), h)) }
            val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = labelPx; typeface = android.graphics.Typeface.DEFAULT_BOLD }
            r.nearClimaxBuilds.forEach { b ->
                paint.color = MonitorColors.text.toArgb()
                val bx = x(b.peakMs)
                drawLine(MonitorColors.text, Offset(bx, top), Offset(bx, top + h), 2f)
                drawContext.canvas.nativeCanvas.drawText("B${b.number}", (bx - paint.measureText("B${b.number}") / 2).coerceIn(0f, size.width - 30f), labelPx, paint)
            }
            r.climax?.let { c ->
                paint.color = ClimaxPink.toArgb()
                val cx = x(c.atMs)
                drawLine(ClimaxPink, Offset(cx, top - 2f), Offset(cx, top + h + 2f), 5f)
                drawContext.canvas.nativeCanvas.drawText("Climax", (cx - paint.measureText("Climax") / 2).coerceIn(0f, size.width - paint.measureText("Climax")), labelPx, paint)
            }
            d.markers.forEach { m ->
                val mx = x(m.timestampMs)
                val tri = Path().apply { moveTo(mx, top + h + 1f); lineTo(mx - 6f, top + h + 11f); lineTo(mx + 6f, top + h + 11f); close() }
                drawPath(tri, markerColor(m.types))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            r.phases.map { it.phase }.distinct().forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.width(12.dp).height(12.dp).background(phaseColor(p), RoundedCornerShape(3.dp)))
                    Text(p.label, color = MonitorColors.label, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun Card(title: String, modifier: Modifier = Modifier, color: Color = MonitorColors.text, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier.fillMaxWidth().background(MonitorColors.panel, shape).border(1.dp, MonitorColors.panelBorder, shape).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(title, color = color, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        content()
    }
}

/** Number tiles in an even grid that fills the width (as many columns as fit at 150 dp each). */
@Composable
private fun Tiles(tiles: List<Triple<String, String, Color>>) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cols = (maxWidth.value / 150f).toInt().coerceIn(1, 6)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            tiles.chunked(cols).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { (label, value, c) ->
                        Column(
                            Modifier.weight(1f).background(c.copy(alpha = 0.10f), RoundedCornerShape(10.dp)).border(1.dp, c.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Text(label, color = MonitorColors.label, fontSize = 13.sp, maxLines = 1)
                            Text(value, color = c, fontSize = if (value.length > 12) 18.sp else 26.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 2)
                        }
                    }
                    repeat(cols - row.size) { Box(Modifier.weight(1f)) }
                }
            }
        }
    }
}

// ---- Summary ---------------------------------------------------------------------------------------------------

@Composable
fun SummaryTab(r: SessionReport, d: SessionData, onJump: (Long) -> Unit, onSaved: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Card("Session") {
            PhaseRibbon(r, d, onJump)
            val c = r.climax
            Tiles(listOfNotNull(
                Triple("Length", SessionAnalysis.durationWords(r.lengthMs), MonitorColors.text),
                Triple("Near-climax builds", "${r.nearClimaxBuilds.size}", MonitorColors.load),
                r.timeToClimaxMs?.let { Triple("Time to climax", mmss(it), ClimaxPink) },
                c?.expulsionDurationS?.let { Triple("Climax (expulsion)", "%.0f s".format(it), ClimaxPink) },
                c?.takeIf { it.pulses.isNotEmpty() }?.let { Triple("Contractions", "${it.pulses.size + it.aftershocks.size}", MonitorColors.pelvic) },
                (c?.hrPeak ?: r.hrPeak)?.let { Triple("HR peak", "${it.roundToInt()}", MonitorColors.hr) },
                c?.hrRise?.let { Triple("HR rise", "+${it.roundToInt()}", MonitorColors.hr) },
                r.rmssdLow?.let { Triple("Lowest RMSSD", "%.1f ms".format(it), MonitorColors.rmssd) },
                r.ejaculate?.let { Triple("Ejaculate", it, MonitorColors.text) }
            ))
        }
        SarahReadCard(r, d, onSaved)
        Text(
            "Methods: phases follow Masters & Johnson's response cycle, with orgasm split into emission and expulsion. Pelvic contractions are compared with " +
                "Bohlen, Held & Sanderson's anal-probe pattern (Arch Sex Behav, 1980): about 0.6 s apart at first, widening. RMSSD per the 1996 HRV Task Force " +
                "standards, as a % of your own rest. Pressure force is approximate (the CIVET samples at about 10 Hz). Detector reads are research estimates.",
            color = MonitorColors.label, fontSize = 13.sp, lineHeight = 18.sp
        )
    }
}

/** Sarah's research read: 3–5 sentences from the computed numbers, saved with the session, with Regenerate. */
@Composable
private fun SarahReadCard(r: SessionReport, d: SessionData, onSaved: () -> Unit) {
    val saved = d.sensorEvents.lastOrNull { it.device == "report" && it.kind == "sarah_read" }
    var working by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Card("Sarah's research read", color = ClimaxPink) {
        Text(
            saved?.detail ?: "Not written yet. Sarah reads the computed numbers (never the raw data) and writes what this session shows.",
            color = if (saved != null) MonitorColors.text else MonitorColors.label, fontSize = 15.sp, lineHeight = 22.sp
        )
        problem?.let { Text(it, color = MonitorColors.warn, fontSize = 13.sp) }
        Text(
            if (working) "Writing…" else if (saved == null) "Write it" else "Regenerate",
            color = MonitorColors.background, fontSize = 15.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.background(if (working) MonitorColors.label else ClimaxPink, RoundedCornerShape(10.dp))
                .clickable(enabled = !working) {
                    working = true; problem = null
                    scope.launch {
                        val text = com.pulsepointlabs.sarahmonitor.core.ClaudeText.ask(
                            SessionReports.READ_PROMPT, SessionReports.metricsJson(r).toString(), 700L,
                            com.pulsepointlabs.sarahmonitor.response.ResponseSettings.model.value.id
                        )?.trim()
                        if (text.isNullOrBlank()) problem = "Couldn't reach Claude (${com.pulsepointlabs.sarahmonitor.core.ClaudeText.lastProblem ?: "no reply"})."
                        else withContext(Dispatchers.IO) {
                            com.pulsepointlabs.sarahmonitor.core.MonitorHub.recorder.dao.insertSensorEvents(listOf(
                                com.pulsepointlabs.sarahmonitor.session.SensorEventEntity(sessionId = d.session.id, timestampMs = System.currentTimeMillis(), device = "report", kind = "sarah_read", detail = text)
                            ))
                        }
                        working = false
                        if (!text.isNullOrBlank()) onSaved()
                    }
                }.padding(horizontal = 16.dp, vertical = 10.dp)
        )
    }
}

// ---- Builds ----------------------------------------------------------------------------------------------------

private val buildColors = listOf(MonitorColors.rmssd, MonitorColors.sdnn, MonitorColors.load, MonitorColors.warn, MonitorColors.alarm, MonitorColors.pnn50)
private fun buildColor(i: Int) = buildColors[i % buildColors.size]

@Composable
fun BuildsTab(r: SessionReport, d: SessionData) {
    val builds = r.nearClimaxBuilds
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (builds.isEmpty()) { Card("Near-climax builds") { Text("No near-climax builds found in this recording.", color = MonitorColors.label, fontSize = 15.sp) }; return@Column }
        Card("Stacking", color = MonitorColors.load) {
            StackingChart(builds, r.climax, Modifier.fillMaxWidth().height(220.dp))
            r.stackingVerdict()?.let { Text(it, color = MonitorColors.text, fontSize = 15.sp) }
            Text("Bars: how close each got (0–100). Line: heart-rate rise. Climax last.", color = MonitorColors.label, fontSize = 13.sp)
        }
        Card("Builds on top of each other") {
            Text("Each build's trace lined up on its own peak (−3 min to +2 min).", color = MonitorColors.label, fontSize = 13.sp)
            val peaks = builds.map { it.peakMs } + listOfNotNull(r.climax?.atMs)
            val cl = r.climax != null
            Overlay("Heart rate", "bpm", peaks, d.hr.map { it.timestampMs to it.bpm.toDouble() }, climaxLast = cl)
            Overlay("RMSSD", "ms", peaks, d.hr.mapNotNull { h -> h.rmssdMs?.let { h.timestampMs to it } }, climaxLast = cl)
            if (d.pelvic.isNotEmpty()) Overlay("Pelvic tone", Pressure.label, peaks, d.pelvic.indices.filter { d.pelvicQuality[it].usable }.mapNotNull { i -> d.pelvic[i].aboveRestKpa?.let { d.pelvic[i].timestampMs to Pressure.value(it) } }, smoothMs = 3_000L, climaxLast = cl)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                peaks.forEachIndexed { i, _ ->
                    Text(if (i < builds.size) "B${builds[i].number}" else "Climax", color = if (i < builds.size) buildColor(i) else ClimaxPink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        builds.forEachIndexed { i, b -> BuildCard(b, builds.getOrNull(i - 1), buildColor(i)) }
    }
}

@Composable
private fun StackingChart(builds: List<NearClimaxBuild>, climax: ClimaxReport?, modifier: Modifier) {
    val labelPx = with(androidx.compose.ui.platform.LocalDensity.current) { 13.sp.toPx() }
    Canvas(modifier) {
        val n = builds.size + if (climax != null) 1 else 0
        val slot = size.width / n
        val bottom = size.height - labelPx - 8f
        val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = labelPx }
        val rises = builds.mapNotNull { it.hrRise } + listOfNotNull(climax?.hrRise)
        val maxRise = (rises.maxOrNull() ?: 1.0).coerceAtLeast(1.0)
        var prev: Offset? = null
        for (i in 0 until n) {
            val b = builds.getOrNull(i)
            val close = b?.peakApproach ?: 100
            val c = if (b != null) buildColor(i) else ClimaxPink
            val h = bottom * close / 100f
            drawRoundRect(c.copy(alpha = 0.75f), Offset(i * slot + slot * 0.2f, bottom - h), Size(slot * 0.6f, h), androidx.compose.ui.geometry.CornerRadius(8f))
            paint.color = MonitorColors.text.toArgb()
            val label = if (b != null) "B${b.number}" else "Climax"
            drawContext.canvas.nativeCanvas.drawText(label, i * slot + slot / 2 - paint.measureText(label) / 2, size.height - 4f, paint)
            drawContext.canvas.nativeCanvas.drawText("$close", i * slot + slot / 2 - paint.measureText("$close") / 2, bottom - h - 6f, paint)
            val rise = b?.hrRise ?: climax?.hrRise
            if (rise != null) {
                val p = Offset(i * slot + slot / 2, bottom - (bottom * 0.9f * (rise / maxRise).toFloat()))
                prev?.let { drawLine(MonitorColors.hr, it, p, 4f) }
                drawCircle(MonitorColors.hr, 7f, p)
                val txt = "+${rise.roundToInt()}"
                val tw = paint.measureText(txt)
                drawRoundRect(MonitorColors.background.copy(alpha = 0.85f), Offset(p.x + 8f, p.y - labelPx * 0.75f), Size(tw + 10f, labelPx * 1.2f), androidx.compose.ui.geometry.CornerRadius(6f))
                paint.color = MonitorColors.hr.toArgb()
                drawContext.canvas.nativeCanvas.drawText(txt, p.x + 13f, p.y + labelPx / 3, paint)
                prev = p
            }
        }
    }
}

/** One measure for every build, lined up on each build's peak. */
@Composable
private fun Overlay(title: String, unit: String, peaks: List<Long>, series: List<Pair<Long, Double>>, smoothMs: Long = 0L, climaxLast: Boolean = true) {
    val before = 180_000L; val after = 120_000L
    val traces = peaks.map { pk -> series.filter { it.first in (pk - before)..(pk + after) }.map { (it.first - pk) to it.second } }
        .map { tr -> if (smoothMs <= 0 || tr.size < 3) tr else tr.map { (t, _) -> t to tr.filter { abs(it.first - t) <= smoothMs / 2 }.map { it.second }.average() } }
    val all = traces.flatten().map { it.second }
    if (all.isEmpty()) return
    val lo = all.min(); val hi = max(all.max(), lo + 1)
    val labelPx = with(androidx.compose.ui.platform.LocalDensity.current) { 13.sp.toPx() }
    Text("$title ($unit)", color = MonitorColors.label, fontSize = 13.sp)
    Canvas(Modifier.fillMaxWidth().height(130.dp)) {
        val w = size.width; val h = size.height - 4f
        fun x(dt: Long) = ((dt + before).toFloat() / (before + after)) * w
        fun y(v: Double) = h - ((v - lo) / (hi - lo)).toFloat() * h
        drawLine(MonitorColors.label.copy(alpha = 0.5f), Offset(x(0), 0f), Offset(x(0), h), 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
        listOf(0.25, 0.5, 0.75).forEach { f -> drawLine(MonitorColors.trendGrid, Offset(0f, (h * f).toFloat()), Offset(w, (h * f).toFloat()), 1f) }
        traces.forEachIndexed { i, tr ->
            if (tr.size < 2) return@forEachIndexed
            val c = if (climaxLast && i == traces.lastIndex) ClimaxPink else buildColor(i)
            val path = Path(); tr.forEachIndexed { k, (dt, v) -> if (k == 0) path.moveTo(x(dt), y(v)) else path.lineTo(x(dt), y(v)) }
            drawPath(path, c, style = Stroke(if (i == traces.lastIndex) 4f else 3f))
        }
        val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = labelPx; color = MonitorColors.label.toArgb() }
        drawContext.canvas.nativeCanvas.drawText("%.0f".format(hi), 4f, labelPx, paint)
        drawContext.canvas.nativeCanvas.drawText("%.0f".format(lo), 4f, h - 4f, paint)
        drawContext.canvas.nativeCanvas.drawText("peak", x(0) + 6f, labelPx, paint)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BuildCard(b: NearClimaxBuild, prev: NearClimaxBuild?, color: Color) {
    Card("Build ${b.number} · ${clock(b.startMs)} · peak ${b.peakApproach}", color = color) {
        Tiles(listOfNotNull(
            Triple("Duration", mmss(b.durationS * 1000L), color),
            b.peakHr?.let { Triple("Peak HR", "${it.roundToInt()}" + (b.hrRise?.let { r -> " (+${r.roundToInt()})" } ?: ""), MonitorColors.hr) },
            b.rmssdAtPeak?.let { Triple("RMSSD at peak", "%.1f".format(it) + (b.rmssdPctOfRest?.let { p -> " · $p% rest" } ?: ""), MonitorColors.rmssd) },
            b.tonePeak?.let { Triple("Tone peak", Pressure.withUnit(it), MonitorColors.pelvic) },
            b.contractionsPerMin.takeIf { it > 0 }?.let { Triple("Contractions", "$it/min", MonitorColors.pelvic) },
            b.breathsAtPeak?.let { Triple("Breathing", "%.0f/min".format(it) + if (b.breathHeld) " · held" else "", MonitorColors.pelvic) },
            b.recoveryS?.let { Triple("Settled −10 bpm", "${it}s", MonitorColors.good) }
        ))
        Text(buildRead(b, prev), color = MonitorColors.text, fontSize = 15.sp, lineHeight = 21.sp)
    }
}

/** A plain one-or-two sentence read of a build against the one before. Pure. */
fun buildRead(b: NearClimaxBuild, prev: NearClimaxBuild?): String {
    val parts = mutableListOf<String>()
    if (prev != null) {
        val dClose = b.peakApproach - prev.peakApproach
        val dRise = (b.hrRise ?: 0.0) - (prev.hrRise ?: 0.0)
        val dDur = b.durationS - prev.durationS
        parts += (if (dClose > 2) "Closer than build ${prev.number} (+$dClose)" else if (dClose < -2) "Not as close as build ${prev.number} ($dClose)" else "About as close as build ${prev.number}") +
            (if (abs(dRise) >= 2) ", heart rate ${if (dRise > 0) "up" else "down"} ${abs(dRise).roundToInt()} bpm more" else "") +
            (if (abs(dDur) >= 20) ", ${mmss(abs(dDur) * 1000L)} ${if (dDur > 0) "longer" else "shorter"}." else ".")
    } else parts += "The first near-climax build."
    when (b.easedWhileStroking) {
        true -> parts += "It eased off while stroking kept going (the body, not a pause)."
        false -> parts += "It eased off with a pause in stroking."
        null -> {}
    }
    if (b.breathHeld) parts += "Breath held near the peak."
    return parts.joinToString(" ")
}

// ---- Climax ----------------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClimaxTab(r: SessionReport, d: SessionData) {
    val c = r.climax
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (c == null) { Card("Climax") { Text("No climax in this recording.", color = MonitorColors.label, fontSize = 15.sp) }; return@Column }
        Card("Climax · ${clock(c.atMs)}", color = ClimaxPink) {
            Text(
                when (c.placedBy) {
                    "expulsion" -> "Placed at the first pulse of the expulsion pattern" + (c.reportedAtMs?.let { " (you said it ${((it - c.atMs) / 1000.0).roundToInt()} s later)" } ?: "") + "."
                    "hr_peak" -> "Placed at the heart-rate peak" + (c.reportedAtMs?.let { " (you said it ${((it - c.atMs) / 1000.0).roundToInt()} s later)" } ?: "") + "."
                    "detected" -> "Found from the pressure pattern; never confirmed."
                    else -> "Placed where you marked it."
                }, color = MonitorColors.label, fontSize = 13.sp
            )
            StageBar(c, Modifier.fillMaxWidth())
        }
        if (c.pulses.isNotEmpty()) {
            Card("Pelvic pressure · tone and pulses", color = MonitorColors.pelvic) {
                ClimaxTrace(c, d, Modifier.fillMaxWidth().height(220.dp))
                Text("Raw pressure at full rate (thin), tone (thick), pulses numbered. Force is approximate at the CIVET's ~10 Hz.", color = MonitorColors.label, fontSize = 13.sp)
            }
            Card("Pulses", color = MonitorColors.pelvic) {
                PulseChart(c, Modifier.fillMaxWidth().height(200.dp))
                Text("Bars: pulse height. Line: gap to the next pulse. Band: the reference pattern (Bohlen 1980: about 0.6 s apart at first, widening).", color = MonitorColors.label, fontSize = 13.sp)
                Tiles(listOfNotNull(
                    Triple("Regular run", "${c.pulses.size}", MonitorColors.pelvic),
                    Triple("Aftershocks", "${c.aftershocks.size}", MonitorColors.sdnn),
                    c.pattern?.let { Triple("Pattern", it, MonitorColors.text) },
                    c.forceDecayPct?.let { Triple("Last vs first", "$it%", MonitorColors.load) },
                    c.expulsionDurationS?.let { Triple("Expulsion", "%.1f s".format(it), ClimaxPink) }
                ))
                if (c.estimDuring) Text("E-stim was running during some pulses: those may be partly driven by it.", color = MonitorColors.warn, fontSize = 13.sp)
                PulseTable(c)
            }
        } else Card("Pelvic pressure") {
            Text("No pelvic sensor this session. From the strap: heart rate peaked at ${c.hrPeak?.roundToInt() ?: "--"}" +
                (c.hrRise?.let { " (+${it.roundToInt()})" } ?: "") + (c.hrDrop60?.let { ", then fell ${it.roundToInt()} bpm in a minute" } ?: "") +
                (c.rmssdLow?.let { "; RMSSD bottomed at ${"%.1f".format(it)} ms" } ?: "") + (if (c.breathHoldAtMs != null) "; breath held at the peak" else "") + ".",
                color = MonitorColors.text, fontSize = 15.sp, lineHeight = 21.sp)
        }
        Card("The body around it") {
            Tiles(listOfNotNull(
                c.hrPeak?.let { Triple("HR peak", "${it.roundToInt()}", MonitorColors.hr) },
                c.hrRise?.let { Triple("Rise", "+${it.roundToInt()}", MonitorColors.hr) },
                c.hrDrop60?.let { Triple("Fall in 60 s", "−${it.roundToInt()}", MonitorColors.good) },
                c.rmssdLow?.let { Triple("RMSSD low", "%.1f ms".format(it), MonitorColors.rmssd) },
                Triple("Breath hold", if (c.breathHoldAtMs != null) "yes" else "--", MonitorColors.pelvic)
            ))
            val from = (c.stages.firstOrNull()?.startMs ?: c.atMs - 60_000L).coerceAtLeast(c.atMs - 120_000L)
            val to = (c.stages.lastOrNull()?.endMs ?: c.atMs + 60_000L).coerceAtMost(c.atMs + 180_000L)
            Aligned("Heart rate", from, to, c.atMs, d.hr.map { it.timestampMs to it.bpm.toDouble() }, MonitorColors.hr)
            Aligned("RMSSD", from, to, c.atMs, d.hr.mapNotNull { h -> h.rmssdMs?.let { h.timestampMs to it } }, MonitorColors.rmssd)
            Aligned("Breathing", from, to, c.atMs, d.hr.mapNotNull { h -> h.breathsPerMin?.let { h.timestampMs to it } }, MonitorColors.pelvic)
            Aligned("Chest motion", from, to, c.atMs, d.hr.mapNotNull { h -> h.motionMg?.let { h.timestampMs to it } }, MonitorColors.load)
            if (d.emg.isNotEmpty()) Aligned("EMG", from, to, c.atMs, d.emg.mapNotNull { e -> (e.pct1 ?: e.ch1).let { e.timestampMs to it } }, MonitorColors.pnn50)
        }
        val post = com.pulsepointlabs.sarahmonitor.session.SessionDetails.parse(d.session.details).post
        val notes = d.markers.filter { abs(it.timestampMs - c.atMs) <= 120_000L }
        if (post.isNotEmpty() || notes.isNotEmpty()) Card("What you said") {
            listOfNotNull(post["outcome"], post["climax_intensity"]?.let { "intensity $it/10" }, post["contractions"]?.let { "$it contractions felt" }, post["notes"]).forEach {
                Text(it, color = MonitorColors.text, fontSize = 15.sp)
            }
            notes.forEach { m -> Text("${clock(m.timestampMs)} · “${m.note.ifBlank { m.label }}”", color = MonitorColors.text, fontSize = 15.sp, fontStyle = FontStyle.Italic) }
        }
        val profile = com.pulsepointlabs.sarahmonitor.response.ResponseSettings.profile.value
        if (profile.samples.size >= 2) Card("Against your last climaxes") {
            val rises = profile.samples.map { it.hrDelta }.sorted()
            Text("Your confirmed climaxes rise a median +${rises[rises.size / 2].roundToInt()} bpm (n = ${rises.size})" +
                (c.hrRise?.let { "; this one +${it.roundToInt()}." } ?: ".") + if (rises.size < 5) " A trend, not proof, while n is small." else "",
                color = MonitorColors.text, fontSize = 15.sp)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StageBar(c: ClimaxReport, modifier: Modifier) {
    val colors = mapOf("Plateau" to MonitorColors.rmssd, "Point of no return / emission" to MonitorColors.warn, "Expulsion" to ClimaxPink, "Aftershocks" to MonitorColors.pnn50, "Resolution" to MonitorColors.good, "Peak" to MonitorColors.alarm)
    val total = c.stages.sumOf { it.durationS.coerceAtLeast(1.0) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().height(22.dp)) {
            c.stages.forEach { s -> Box(Modifier.weight((s.durationS.coerceAtLeast(1.0) / total).toFloat()).fillMaxSize().background(colors[s.name] ?: MonitorColors.label)) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            c.stages.forEach { s ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(Modifier.width(12.dp).height(12.dp).background(colors[s.name] ?: MonitorColors.label, RoundedCornerShape(3.dp)))
                    Text("${s.name} ${if (s.durationS >= 90) mmss((s.durationS * 1000).toLong()) else "${s.durationS.roundToInt()} s"}", color = MonitorColors.text, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun ClimaxTrace(c: ClimaxReport, d: SessionData, modifier: Modifier) {
    val from = c.pulses.first().peakMs - 20_000L
    val to = (c.aftershocks.lastOrNull() ?: c.pulses.last()).peakMs + 10_000L
    val idx = d.pelvic.indices.filter { d.pelvic[it].timestampMs in from..to && d.pelvicQuality[it].usable && d.pelvic[it].aboveRestKpa != null }
    val t = idx.map { d.pelvic[it].timestampMs }.toLongArray()
    val v = idx.map { d.pelvic[it].aboveRestKpa!! }.toDoubleArray()
    if (t.size < 5) return
    val tone = com.pulsepointlabs.sarahmonitor.core.PelvicSignal.tone(t, v)
    val labelPx = with(androidx.compose.ui.platform.LocalDensity.current) { 13.sp.toPx() }
    Canvas(modifier) {
        val w = size.width; val h = size.height - labelPx - 6f
        val hi = max(v.max(), 1.0); val lo = minOf(v.min(), 0.0)
        fun x(ms: Long) = ((ms - from).toFloat() / (to - from)) * w
        fun y(k: Double) = h - ((k - lo) / (hi - lo)).toFloat() * h
        val raw = Path(); t.indices.forEach { i -> if (i == 0) raw.moveTo(x(t[i]), y(v[i])) else raw.lineTo(x(t[i]), y(v[i])) }
        drawPath(raw, MonitorColors.pelvic.copy(alpha = 0.7f), style = Stroke(2f))
        val tp = Path(); t.indices.forEach { i -> if (i == 0) tp.moveTo(x(t[i]), y(tone[i])) else tp.lineTo(x(t[i]), y(tone[i])) }
        drawPath(tp, MonitorColors.warn, style = Stroke(5f))
        val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = labelPx; color = ClimaxPink.toArgb(); typeface = android.graphics.Typeface.DEFAULT_BOLD }
        var lastLabelEnd = Float.NEGATIVE_INFINITY
        (c.pulses + c.aftershocks).forEachIndexed { i, p ->
            val px = x(p.peakMs)
            // On the pressure peak itself (the highest raw sample near it).
            var k = t.binarySearch(p.peakMs); if (k < 0) k = (-k - 1).coerceAtMost(t.size - 1)
            val top = (maxOf(0, k - 2)..minOf(t.size - 1, k + 2)).maxOf { v[it] }
            drawCircle(if (i < c.pulses.size) ClimaxPink else MonitorColors.pnn50, 7f, Offset(px, y(top) - 9f))
            // Numbers only where they don't collide (the first gaps are short).
            val label = "${i + 1}"
            val lw = paint.measureText(label)
            if (i < c.pulses.size && px - lw / 2 > lastLabelEnd + 6f) {
                drawContext.canvas.nativeCanvas.drawText(label, px - lw / 2, size.height - 2f, paint)
                lastLabelEnd = px + lw / 2
            }
        }
    }
}

@Composable
private fun PulseChart(c: ClimaxReport, modifier: Modifier) {
    val p = c.pulses
    val labelPx = with(androidx.compose.ui.platform.LocalDensity.current) { 13.sp.toPx() }
    Canvas(modifier) {
        val n = p.size
        val slot = size.width / n
        val bottom = size.height - labelPx - 6f
        val maxAmp = p.maxOf { it.amplitudeKpa }.coerceAtLeast(0.1)
        val gaps = p.zipWithNext { a, b -> (b.peakMs - a.peakMs) / 1000.0 }
        val maxGap = max(gaps.maxOrNull() ?: 1.0, 3.0)
        // Reference band: starts about 0.6 s and widens with each contraction.
        val band = Path()
        (0 until n - 1).forEach { i -> val xx = i * slot + slot; val yy = bottom - (bottom * ((0.5 + 0.15 * i) / maxGap)).toFloat(); if (i == 0) band.moveTo(xx, yy) else band.lineTo(xx, yy) }
        (n - 2 downTo 0).forEach { i -> band.lineTo(i * slot + slot, bottom - (bottom * ((0.9 + 0.25 * i) / maxGap)).toFloat()) }
        band.close()
        drawPath(band, MonitorColors.label.copy(alpha = 0.18f))
        val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = labelPx; color = MonitorColors.text.toArgb() }
        p.forEachIndexed { i, pk ->
            val h = bottom * (pk.amplitudeKpa / maxAmp).toFloat() * 0.9f
            drawRoundRect(if (pk.possiblyEstim) MonitorColors.warn else ClimaxPink, Offset(i * slot + slot * 0.25f, bottom - h), Size(slot * 0.5f, h), androidx.compose.ui.geometry.CornerRadius(6f))
            drawContext.canvas.nativeCanvas.drawText("${i + 1}", i * slot + slot / 2 - paint.measureText("${i + 1}") / 2, size.height - 2f, paint)
        }
        var prev: Offset? = null
        gaps.forEachIndexed { i, g ->
            val pt = Offset(i * slot + slot, bottom - (bottom * (g / maxGap)).toFloat())
            prev?.let { drawLine(MonitorColors.sdnn, it, pt, 4f) }
            drawCircle(MonitorColors.sdnn, 6f, pt)
            prev = pt
        }
    }
}

@Composable
private fun PulseTable(c: ClimaxReport) {
    val first = c.pulses.first().peakMs
    @Composable fun row(cells: List<String>, bold: Boolean = false, color: Color = MonitorColors.text) {
        Row(Modifier.fillMaxWidth()) { cells.forEachIndexed { i, s -> Text(s, color = color, fontSize = 13.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(if (i == 0) 0.6f else 1f)) } }
    }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        row(listOf("#", "at s", "height", "gap s", "width s", "area"), bold = true, color = MonitorColors.label)
        (c.pulses + c.aftershocks).forEachIndexed { i, p ->
            row(listOf(
                "${i + 1}${if (i >= c.pulses.size) "a" else ""}", "%.1f".format((p.peakMs - first) / 1000.0), Pressure.fmt(p.amplitudeKpa) + if (p.possiblyEstim) "*" else "",
                p.intervalS?.let { "%.1f".format(it) } ?: "--", "%.1f".format(p.durationS), "%.2f".format(p.areaKpaS)
            ), color = if (i >= c.pulses.size) MonitorColors.label else MonitorColors.text)
        }
        Text("Height in ${Pressure.label} (approximate). a = aftershock; * = e-stim was running.", color = MonitorColors.label, fontSize = 13.sp)
    }
}

/** A trace over the climax window, with the climax marked. */
@Composable
private fun Aligned(title: String, from: Long, to: Long, at: Long, series: List<Pair<Long, Double>>, color: Color) {
    val pts = series.filter { it.first in from..to }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, color = MonitorColors.label, fontSize = 13.sp, modifier = Modifier.width(110.dp))
        if (pts.size < 2) Text("--", color = MonitorColors.label, fontSize = 15.sp)
        else Canvas(Modifier.weight(1f).height(56.dp)) {
            val lo = pts.minOf { it.second }; val hi = max(pts.maxOf { it.second }, lo + 1)
            fun x(ms: Long) = ((ms - from).toFloat() / (to - from)) * size.width
            fun y(v: Double) = size.height - ((v - lo) / (hi - lo)).toFloat() * size.height
            drawLine(ClimaxPink.copy(alpha = 0.7f), Offset(x(at), 0f), Offset(x(at), size.height), 3f)
            val path = Path(); pts.forEachIndexed { i, (t, v) -> if (i == 0) path.moveTo(x(t), y(v)) else path.lineTo(x(t), y(v)) }
            drawPath(path, color, style = Stroke(3f))
        }
    }
}

// ---- Moments ---------------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MomentsTab(r: SessionReport, d: SessionData, onJump: (Long) -> Unit, phases: Boolean = true) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (r.moments.isEmpty()) Card("Moments") { Text("Nothing was logged in this session.", color = MonitorColors.label, fontSize = 15.sp) }
        r.moments.forEach { m ->
            Card("${clock(m.marker.timestampMs)} · ${m.marker.label}", color = markerColor(m.marker.types), modifier = Modifier.clickable { onJump(m.marker.timestampMs) }) {
                if (m.words.isNotBlank()) Text("“${m.words}”", color = MonitorColors.text, fontSize = 15.sp, lineHeight = 21.sp, fontStyle = FontStyle.Italic)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    m.phase?.takeIf { phases }?.let { Chip(it.label, phaseColor(it)) }
                    m.fields.forEach { (k, v) -> Chip("$k $v", MonitorColors.sdnn) }
                    m.hrAt?.let { Chip("HR ${it.roundToInt()}" + (m.hrChange60?.let { c -> " (${if (c >= 0) "+" else ""}${c.roundToInt()} next min)" } ?: ""), MonitorColors.hr) }
                    m.toneAt?.let { Chip("tone ${Pressure.withUnit(it)}", MonitorColors.pelvic) }
                }
                Aligned("±60 s HR", m.marker.timestampMs - 60_000L, m.marker.timestampMs + 60_000L, m.marker.timestampMs, d.hr.map { it.timestampMs to it.bpm.toDouble() }, MonitorColors.hr)
            }
        }
    }
}

@Composable
private fun Chip(text: String, c: Color) {
    Text(text, color = c, fontSize = 13.sp, modifier = Modifier.background(c.copy(alpha = 0.12f), RoundedCornerShape(8.dp)).border(1.dp, c.copy(alpha = 0.5f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp))
}

