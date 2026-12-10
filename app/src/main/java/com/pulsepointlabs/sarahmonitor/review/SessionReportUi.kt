package com.pulsepointlabs.sarahmonitor.review

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsepointlabs.sarahmonitor.core.Pressure
import com.pulsepointlabs.sarahmonitor.response.ClimaxPink
import com.pulsepointlabs.sarahmonitor.response.NearClimaxBuild
import com.pulsepointlabs.sarahmonitor.response.phaseColor
import com.pulsepointlabs.sarahmonitor.session.ClimaxReport
import com.pulsepointlabs.sarahmonitor.session.PhaseSpan
import com.pulsepointlabs.sarahmonitor.session.ProcedureReport
import com.pulsepointlabs.sarahmonitor.session.ReportWords
import com.pulsepointlabs.sarahmonitor.session.SessionData
import com.pulsepointlabs.sarahmonitor.session.SessionReport
import com.pulsepointlabs.sarahmonitor.session.SessionReports
import com.pulsepointlabs.sarahmonitor.session.SessionStory
import com.pulsepointlabs.sarahmonitor.ui.ActionButton
import com.pulsepointlabs.sarahmonitor.ui.Badge
import com.pulsepointlabs.sarahmonitor.ui.Intent
import com.pulsepointlabs.sarahmonitor.ui.MonitorColors
import com.pulsepointlabs.sarahmonitor.ui.StatTile
import com.pulsepointlabs.sarahmonitor.ui.TileGrid
import com.pulsepointlabs.sarahmonitor.ui.TitledPanel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import com.pulsepointlabs.sarahmonitor.ui.drawSmoothTrend
import kotlin.math.max
import kotlin.math.roundToInt

/** The tabs of the masturbation / sexual-session report. Telemetry is the full synced charts. */
enum class ReportTab(val label: String) {
    Summary("Summary"), Builds("Builds"), Climax("Climax"), Procedure("Procedure"), Moments("Moments"), Trends("Trends"), Telemetry("Telemetry");

    companion object {
        /** Climax tabs only when a masturbation / sex activity is part of it; Procedure for a real procedure (or nothing else). */
        fun forSession(climaxLogic: Boolean, procedure: Boolean): List<ReportTab> = buildList {
            if (climaxLogic) addAll(listOf(Summary, Builds, Climax))
            if (procedure || !climaxLogic) add(Procedure)
            addAll(listOf(Moments, Trends, Telemetry))
        }
    }
}

/**
 * Tabs down the left on a wide screen (DeX), and on a phone in even rows that fill the width (two rows once there are
 * more than four), so every tab shows whole: nothing scrolls off the edge.
 */
@Composable
fun ReportTabs(selected: ReportTab, wide: Boolean, tabs: List<ReportTab> = ReportTab.entries, onSelect: (ReportTab) -> Unit) {
    @Composable
    fun tab(t: ReportTab, m: Modifier) {
        val on = t == selected
        Text(
            t.label, color = if (on) MonitorColors.background else MonitorColors.text, fontSize = if (wide) 16.sp else 14.sp,
            fontWeight = if (on) FontWeight.Bold else FontWeight.Normal, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = m.background(if (on) ClimaxPink else MonitorColors.panel, RoundedCornerShape(10.dp))
                .border(1.dp, if (on) ClimaxPink else MonitorColors.panelBorder, RoundedCornerShape(10.dp))
                .clickable { onSelect(t) }.padding(horizontal = if (wide) 14.dp else 4.dp, vertical = if (wide) 8.dp else 9.dp)
        )
    }
    if (wide) Column(Modifier.width(150.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) { tabs.forEach { tab(it, Modifier.fillMaxWidth()) } }
    else {
        val rows = if (tabs.size > 4) 2 else 1
        val perRow = (tabs.size + rows - 1) / rows
        Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            tabs.chunked(perRow).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { tab(it, Modifier.weight(1f)) }
                    repeat(perRow - row.size) { Box(Modifier.weight(1f)) }
                }
            }
        }
    }
}

private fun clockS(ms: Long) = ReportWords.clockS(ms)
private fun clock(ms: Long) = ReportWords.clock(ms)
private fun dur(ms: Long, tenths: Boolean = false) = ReportWords.dur(ms, tenths)
private fun cap(s: String) = s.replaceFirstChar { it.uppercase() }

private val stageColors = mapOf(
    "Plateau" to MonitorColors.rmssd, "Point of no return / emission" to MonitorColors.warn, "Expulsion" to ClimaxPink,
    "Aftershocks" to MonitorColors.pnn50, "Resolution" to MonitorColors.good, "Peak" to MonitorColors.alarm
)
private fun stageColor(name: String) = stageColors[name] ?: MonitorColors.label
private fun ribbonColor(p: PhaseSpan) = if (p.ready) MonitorColors.dim else phaseColor(p.phase)

/** A number tile for the report grids. */
private data class Stat(val label: String, val value: String, val color: Color, val unit: String = "", val sub: String? = null)

@Composable
private fun Stats(items: List<Stat>, minTileDp: Float = 150f) {
    TileGrid(items.size, minTileDp = minTileDp) { i, m ->
        val s = items[i]
        StatTile(s.label, s.value, s.color, m, unit = s.unit, sub = s.sub?.let { it to MonitorColors.label })
    }
}

/**
 * The phase ribbon: the session in phase colors ("Getting ready" in gray until stimulation starts), near-climax builds
 * B1…Bn and the climax labeled above it (labels never overlap: a second lane, then left out), events as pins below, and
 * a time axis. Tap to jump to that moment in Telemetry.
 */
@Composable
fun PhaseRibbon(r: SessionReport, d: SessionData, onTap: (Long) -> Unit, modifier: Modifier = Modifier) {
    val start = d.session.startTimeMs
    val end = max(d.endMs, start + 60_000L)
    val labelPx = with(LocalDensity.current) { 13.sp.toPx() }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Canvas(Modifier.fillMaxWidth().height(96.dp).pointerInput(start, end) {
            detectTapGestures { o -> onTap(start + ((o.x / size.width) * (end - start)).toLong()) }
        }) {
            fun x(t: Long) = ((t - start).toFloat() / (end - start)) * size.width
            val lane = labelPx + 6f
            val top = lane * 2 + 2f
            val axis = labelPx + 10f
            val pin = 12f * density
            val h = size.height - top - axis - pin
            r.phases.forEach { p -> drawRect(ribbonColor(p), Offset(x(p.startMs), top), Size((x(p.endMs) - x(p.startMs)).coerceAtLeast(1f), h)) }
            val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = labelPx; typeface = android.graphics.Typeface.DEFAULT_BOLD }
            // The climax gets its label first; builds fill in around it.
            val tags = listOfNotNull(r.climax?.let { Triple("Climax", it.atMs, ClimaxPink) }) +
                r.nearClimaxBuilds.map { Triple("B${it.number}", it.peakMs, MonitorColors.text) }
            val placed = List(2) { mutableListOf<ClosedFloatingPointRange<Float>>() }
            tags.forEach { (text, t, c) ->
                val cx = x(t)
                drawLine(c, Offset(cx, top - 2f), Offset(cx, top + h), if (text == "Climax") 4f * density / 2f + 2f else 2f)
                val w = paint.measureText(text)
                val left = (cx - w / 2).coerceIn(0f, size.width - w)
                val span = (left - 4f)..(left + w + 4f)
                val ln = (0..1).firstOrNull { l -> placed[l].none { it.start < span.endInclusive && span.start < it.endInclusive } } ?: return@forEach
                placed[ln] += span
                paint.color = c.toArgb()
                drawContext.canvas.nativeCanvas.drawText(text, left, lane * (ln + 1) - 2f, paint)
            }
            d.markers.forEach { m ->
                val mx = x(m.timestampMs)
                val y0 = top + h + 2f
                val tri = Path().apply { moveTo(mx, y0); lineTo(mx - 5f * density / 2f - 3f, y0 + pin - 2f); lineTo(mx + 5f * density / 2f + 3f, y0 + pin - 2f); close() }
                drawPath(tri, markerColor(m.types))
            }
            // Time axis: minutes into the session.
            val totalMin = (end - start) / 60_000.0
            val step = listOf(1, 2, 5, 10, 15, 20, 30, 60, 120).firstOrNull { totalMin / it <= 6 } ?: 120
            paint.color = MonitorColors.label.toArgb(); paint.typeface = android.graphics.Typeface.DEFAULT
            var m = 0
            while (m <= totalMin) {
                val tx = x(start + m * 60_000L)
                drawLine(MonitorColors.label.copy(alpha = 0.5f), Offset(tx, size.height - axis), Offset(tx, size.height - axis + 4f), 1.5f)
                val text = if (m == 0) "0" else "$m min"
                val w = paint.measureText(text)
                drawContext.canvas.nativeCanvas.drawText(text, (tx - w / 2).coerceIn(0f, size.width - w), size.height - 2f, paint)
                m += step
            }
        }
        // Legend: each phase with the time spent in it.
        ChipRow {
            r.phases.groupBy { it.label }.forEach { (label, spans) ->
                val c = ribbonColor(spans.first())
                Row(
                    Modifier.background(c.copy(alpha = 0.12f), RoundedCornerShape(8.dp)).border(1.dp, c.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(Modifier.width(10.dp).height(10.dp).background(c, RoundedCornerShape(3.dp)))
                    Text(label, color = MonitorColors.text, fontSize = 13.sp, maxLines = 1)
                    Text(dur(spans.sumOf { it.durationMs }), color = c, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }
    }
}

// ---- Summary ---------------------------------------------------------------------------------------------------

@Composable
fun SummaryTab(r: SessionReport, d: SessionData, procedure: ProcedureReport?, onJump: (Long) -> Unit, onSaved: () -> Unit) {
    var methods by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // 0.58: the numbers first, on screen; Sarah's write-up below them.
        TitledPanel("Session at a glance", MonitorColors.text) {
            PhaseRibbon(r, d, onJump)
            val c = r.climax
            val ready = r.phases.firstOrNull { it.ready }
            val stim = SessionReports.stimulationStart(d, d.markers)
            Stats(listOfNotNull(
                Stat("Length", dur(r.lengthMs), MonitorColors.text),
                ready?.let { Stat("Getting ready", dur(it.durationMs), MonitorColors.label) },
                Stat("Near-climax builds", "${r.nearClimaxBuilds.size}", MonitorColors.load),
                c?.let { cl -> stim?.takeIf { cl.atMs > it }?.let { Stat("Stimulation to climax", dur(cl.atMs - it), ClimaxPink) } },
                c?.let { Stat("Climax", clock(it.atMs), ClimaxPink) },
                c?.expulsionDurationS?.let { Stat("Expulsion", ReportWords.durS(it, tenths = true), ClimaxPink, sub = "${c.pulses.size} contractions") },
                (c?.hrPeak ?: r.hrPeak)?.let { Stat("Peak heart rate", "${it.roundToInt()}", MonitorColors.hr, "bpm", c?.hrRise?.let { rise -> "+${rise.roundToInt()} from rest" }) },
                r.rmssdLow?.let { Stat("Lowest RMSSD", "%.1f".format(it), MonitorColors.rmssd, "ms") },
                d.pelvicSummary.usableFraction?.takeIf { d.pelvic.isNotEmpty() }?.let { Stat("Pressure usable", "${(it * 100).roundToInt()}", if (it >= 0.9) MonitorColors.good else MonitorColors.warn, "%") }
            ))
            r.ejaculate?.let { e -> ChipRow { e.split(" · ").forEach { part -> FactChip("Ejaculate", part, MonitorColors.text) } } }
        }
        SarahSummaryCard(r, d, procedure, onSaved)
        Text(
            if (methods) "About these numbers ▴" else "About these numbers ▾", color = MonitorColors.label, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.clickable { methods = !methods }.padding(vertical = 4.dp)
        )
        if (methods) Text(
            "Phases follow Masters and Johnson's response cycle, with orgasm split into emission and expulsion. \"Getting ready\" is everything before " +
                "stimulation started (sensor in, lube, settling). Pelvic contractions are compared with Bohlen, Held and Sanderson's anal-probe pattern " +
                "(Arch Sex Behav, 1980): contractions about 0.6 s apart at first, the gaps widening. RMSSD per the 1996 HRV Task Force standards, as a percentage " +
                "of your own rest. Pressure force is approximate (the CIVET samples at about 10 Hz). Detector reads are research estimates.",
            color = MonitorColors.label, fontSize = 13.sp, lineHeight = 18.sp
        )
    }
}

/**
 * Sarah's session summary: titled sections she writes from everything the tabs compute, saved with the session,
 * read aloud in her voice (one section at a time, so Stop is immediate).
 */
@Composable
private fun SarahSummaryCard(r: SessionReport, d: SessionData, procedure: ProcedureReport?, onSaved: () -> Unit) {
    val savedDetail = d.sensorEvents.lastOrNull { it.device == "report" && it.kind == SessionStory.SAVED_KIND }?.detail
    val sections = remember(savedDetail) { SessionStory.fromSaved(savedDetail) }
    val oldRead = d.sensorEvents.lastOrNull { it.device == "report" && it.kind == "sarah_read" }?.detail
    var working by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var reading by remember { mutableIntStateOf(-1) }
    var job by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    fun stop() { job?.cancel(); job = null; reading = -1; runCatching { com.pulsepointlabs.sarahmonitor.core.MonitorHub.audio.hush() } }
    fun readFrom(i: Int) {
        val s = sections ?: return
        stop()
        job = scope.launch {
            for (k in i until s.size) {
                reading = k
                com.pulsepointlabs.sarahmonitor.core.MonitorHub.audio.say(SessionStory.spoken(s[k]), urgent = true)
            }
            reading = -1
        }
    }
    DisposableEffect(Unit) { onDispose { job?.cancel() } }
    TitledPanel("Sarah's session summary", ClimaxPink, trailing = {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (sections != null) {
                if (reading >= 0) ActionButton("■ Stop", Intent.Caution) { stop() }
                else ActionButton("▶ Read aloud", Intent.Primary, filled = true) { readFrom(0) }
            }
        }
    }) {
        when {
            sections != null -> sections.forEachIndexed { i, s ->
                val on = i == reading
                Column(
                    Modifier.fillMaxWidth().background(if (on) ClimaxPink.copy(alpha = 0.08f) else Color.Transparent, RoundedCornerShape(8.dp))
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(s.title, color = ClimaxPink, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Text(if (on) "speaking…" else "▶", color = if (on) ClimaxPink else MonitorColors.label, fontSize = 13.sp,
                            modifier = Modifier.clickable { if (on) stop() else readFrom(i) }.padding(horizontal = 8.dp, vertical = 2.dp))
                    }
                    s.text.split("\n\n").forEach { para -> Text(para, color = MonitorColors.text, fontSize = 15.sp, lineHeight = 22.sp) }
                }
            }
            oldRead != null -> Text(oldRead, color = MonitorColors.text, fontSize = 15.sp, lineHeight = 22.sp)
            else -> Text(
                "Not written yet. Sarah reads what every tab computed (never the raw data) plus what you said, and walks you through the session.",
                color = MonitorColors.label, fontSize = 15.sp, lineHeight = 22.sp
            )
        }
        problem?.let { Text(it, color = MonitorColors.warn, fontSize = 13.sp) }
        ActionButton(
            if (working) "Writing…" else if (sections == null) "Write the summary" else "Rewrite", if (sections == null) Intent.Primary else Intent.Quiet,
            filled = sections == null, enabled = !working
        ) {
            working = true; problem = null
            scope.launch {
                val facts = withContext(Dispatchers.Default) { SessionStory.facts(r, d, procedure).toString() }
                val reply = com.pulsepointlabs.sarahmonitor.core.ClaudeText.ask(
                    SessionStory.PROMPT, facts, 4_000L, com.pulsepointlabs.sarahmonitor.response.ResponseSettings.model.value.id
                )
                val got = SessionStory.parse(reply)
                if (got == null) problem = "Couldn't get a summary (${com.pulsepointlabs.sarahmonitor.core.ClaudeText.lastProblem ?: "the reply wasn't readable"})."
                else withContext(Dispatchers.IO) {
                    com.pulsepointlabs.sarahmonitor.core.MonitorHub.recorder.dao.insertSensorEvents(listOf(
                        com.pulsepointlabs.sarahmonitor.session.SensorEventEntity(
                            sessionId = d.session.id, timestampMs = System.currentTimeMillis(), device = "report", kind = SessionStory.SAVED_KIND, detail = SessionStory.toSaved(got)
                        )
                    ))
                }
                working = false
                if (got != null) onSaved()
            }
        }
    }
}

// ---- Shared chart pieces ------------------------------------------------------------------------------------------

private val buildColors = listOf(MonitorColors.rmssd, MonitorColors.sdnn, MonitorColors.load, MonitorColors.warn, MonitorColors.alarm, MonitorColors.pnn50)
private fun buildColor(i: Int) = buildColors[i % buildColors.size]

/** Pelvic pressure for the report graphs: usable samples only (no sensor placement or faults), raw and tone. */
private class PelvicLines(d: SessionData) {
    private val idx = d.pelvic.indices.filter { d.pelvicQuality[it].usable && d.pelvic[it].aboveRestKpa != null }
    val t: LongArray = idx.map { d.pelvic[it].timestampMs }.toLongArray()
    private val kpa = idx.map { d.pelvic[it].aboveRestKpa!! }.toDoubleArray()
    val raw = ReviewSeries("Pressure", MonitorColors.pelvic, t, DoubleArray(kpa.size) { Pressure.value(kpa[it]) }, SeriesStyle.Area, gapMs = 1_000L)
    val tone = if (t.isEmpty()) ReviewSeries("Tone", MonitorColors.warn, t, DoubleArray(0), gapMs = 1_000L)
        else com.pulsepointlabs.sarahmonitor.core.PelvicSignal.tone(t, kpa).let { tn -> ReviewSeries("Tone", MonitorColors.warn, t, DoubleArray(tn.size) { Pressure.value(tn[it]) }, gapMs = 1_000L) }
    val present: Boolean get() = t.size > 20
}

private fun eventMarkers(d: SessionData) = d.markers.map { ChartMarker(it.timestampMs, markerColor(it.types), false, it.id, it.endTimeMs, it.label) }

private fun eventTips(d: SessionData, t: Long, spanMs: Long): List<TipLine> =
    d.markers.filter { abs(it.timestampMs - t) <= maxOf(5_000L, spanMs / 80) || (it.endTimeMs != null && t in it.timestampMs..it.endTimeMs) }.take(2)
        .map { m -> TipLine(m.label + if (m.note.isNotBlank()) ": " + m.note.take(60) else "", markerColor(m.types)) }

private fun bodyRows(series: ReviewSeriesSet, pelvic: PelvicLines?, pressureFirst: Boolean): List<ReportChartRow> {
    val press = pelvic?.takeIf { it.present }?.let {
        ReportChartRow("Pelvic pressure", "${Pressure.label} above rest", listOf(it.raw, it.tone), 150.dp, minSpan = Pressure.value(1.0), decimals = 1, unitFor = { Pressure.label })
    }
    val heart = ReportChartRow("Heart rate", "bpm", listOf(series.hr), 130.dp, minSpan = 20.0)
    val hrv = if (series.hasHrv) ReportChartRow("HRV (rolling 2 min)", "ms", listOf(series.rmssd), 110.dp, minSpan = 10.0, decimals = 1) else null
    val breath = if (series.hasBreaths) ReportChartRow("Breathing", "/min", listOf(series.breaths), 90.dp, minSpan = 6.0) else null
    return if (pressureFirst) listOfNotNull(press, heart, hrv, breath) else listOfNotNull(heart, hrv, press, breath)
}

// ---- Builds ----------------------------------------------------------------------------------------------------

@Composable
fun BuildsTab(r: SessionReport, d: SessionData, procedure: ProcedureReport?, onOpenTelemetry: (Long) -> Unit) {
    val builds = r.nearClimaxBuilds
    val series = remember(d) { ReviewSeriesSet(d) }
    val pelvic = remember(d) { PelvicLines(d) }
    val stretches = procedure?.stimulation.orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // The whole stimulation stretch, zoomable, with each build and the climax as bands.
        val stim = SessionReports.stimulationStart(d, d.markers)
        val from = listOfNotNull(stim, builds.firstOrNull()?.startMs, stretches.firstOrNull()?.startMs).minOrNull()?.minus(60_000L) ?: d.session.startTimeMs
        val to = listOfNotNull(r.climax?.atMs?.plus(90_000L), builds.lastOrNull()?.let { (it.endMs ?: it.peakMs) + 60_000L }).maxOrNull() ?: d.endMs
        val bands = builds.mapIndexed { i, b -> ChartBand(b.startMs, b.endMs ?: b.peakMs, buildColor(i), key = "B${b.number}", label = "Build ${b.number}") } +
            listOfNotNull(r.climax?.let { c -> ChartBand(c.stages.firstOrNull { it.name == "Expulsion" }?.startMs ?: c.atMs, c.stages.firstOrNull { it.name == "Expulsion" }?.endMs ?: (c.atMs + 5_000L), ClimaxPink, key = "climax", label = "Climax") })
        TitledPanel("Through the session", MonitorColors.load) {
            ReportChartStack(
                "builds", bodyRows(series, pelvic, pressureFirst = false), d.session.startTimeMs, d.endMs,
                Viewport(from, max(to, from + 60_000L)), eventMarkers(d), bands,
                describe = { t ->
                    builds.mapIndexedNotNull { i, b -> if (t in b.startMs..(b.endMs ?: b.peakMs)) TipLine("Build ${b.number}", buildColor(i), "closeness ${b.peakApproach}") else null } +
                        listOfNotNull(r.climax?.takeIf { abs(it.atMs - t) <= 15_000L }?.let { TipLine("Climax", ClimaxPink, clockS(it.atMs)) }) +
                        eventTips(d, t, 60_000L)
                },
                onOpenTelemetry = onOpenTelemetry
            )
        }
        if (stretches.isNotEmpty()) TitledPanel("What you were doing", MonitorColors.sdnn, count = stretches.size) {
            stretches.forEach { g ->
                Column(
                    Modifier.fillMaxWidth().background(MonitorColors.sdnn.copy(alpha = 0.06f), RoundedCornerShape(8.dp)).padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(cap(g.method) + (g.site?.let { " · $it" } ?: ""), color = MonitorColors.sdnn, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Badge(clock(g.startMs), MonitorColors.label)
                    }
                    ChipRow {
                        FactChip("Lasted", dur(g.durationS * 1000L), MonitorColors.text)
                        g.hrRise?.let { FactChip("Heart rate", "+${it.roundToInt()} bpm", MonitorColors.hr) }
                        g.hrMax?.let { FactChip("Peak", "$it bpm", MonitorColors.hr) }
                        g.strokesPerMin?.let { FactChip("Strokes", "${it.roundToInt()}/min", MonitorColors.load) }
                        if (g.nearClimaxNotes > 0) FactChip("Said near", "${g.nearClimaxNotes}", MonitorColors.load)
                        if (g.climaxes > 0) FactChip(null, "Climax", ClimaxPink)
                    }
                }
            }
        }
        if (builds.isEmpty()) TitledPanel("Near-climax builds", MonitorColors.load) {
            Text("No near-climax builds this time.", color = MonitorColors.label, fontSize = 15.sp)
        }
        if (builds.size >= 2) {
            TitledPanel("Stacking", MonitorColors.load) {
                StackingChart(builds, r.climax, Modifier.fillMaxWidth().height(220.dp))
                r.stackingVerdict()?.let { Text(it, color = MonitorColors.text, fontSize = 15.sp, lineHeight = 21.sp) }
                ChipRow {
                    FactChip("Bars", "how close (0–100)", MonitorColors.label)
                    FactChip("Line", "heart-rate rise", MonitorColors.hr)
                }
            }
            TitledPanel("Builds on top of each other", MonitorColors.load) {
                Text("Each build lined up on its own peak, from 3 minutes before to 2 minutes after.", color = MonitorColors.label, fontSize = 13.sp)
                val peaks = builds.map { it.peakMs } + listOfNotNull(r.climax?.atMs)
                val cl = r.climax != null
                Overlay("Heart rate", "bpm", peaks, d.hr.map { it.timestampMs to it.bpm.toDouble() }, climaxLast = cl)
                Overlay("RMSSD", "ms", peaks, d.hr.mapNotNull { h -> h.rmssdMs?.let { h.timestampMs to it } }, climaxLast = cl)
                if (pelvic.present) Overlay("Pelvic tone", Pressure.label, peaks, pelvic.t.indices.map { pelvic.t[it] to pelvic.tone.values[it] }, climaxLast = cl)
                ChipRow {
                    peaks.forEachIndexed { i, _ -> FactChip(null, if (i < builds.size) "B${builds[i].number}" else "Climax", if (i < builds.size) buildColor(i) else ClimaxPink) }
                }
            }
        }
        builds.forEachIndexed { i, b -> BuildCard(b, builds.getOrNull(i - 1), buildColor(i)) }
    }
}

@Composable
private fun StackingChart(builds: List<NearClimaxBuild>, climax: ClimaxReport?, modifier: Modifier) {
    val labelPx = with(LocalDensity.current) { 13.sp.toPx() }
    Canvas(modifier) {
        val n = builds.size + if (climax != null) 1 else 0
        val slot = size.width / n
        val bottom = size.height - labelPx - 8f
        val top = labelPx + 10f
        val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = labelPx }
        val rises = builds.mapNotNull { it.hrRise } + listOfNotNull(climax?.hrRise)
        val maxRise = (rises.maxOrNull() ?: 1.0).coerceAtLeast(1.0)
        var prev: Offset? = null
        for (i in 0 until n) {
            val b = builds.getOrNull(i)
            val close = b?.peakApproach ?: 100
            val c = if (b != null) buildColor(i) else ClimaxPink
            val h = (bottom - top) * close / 100f
            drawRoundRect(c.copy(alpha = 0.75f), Offset(i * slot + slot * 0.2f, bottom - h), Size(slot * 0.6f, h), androidx.compose.ui.geometry.CornerRadius(8f))
            paint.color = MonitorColors.text.toArgb()
            val label = if (b != null) "B${b.number}" else "Climax"
            drawContext.canvas.nativeCanvas.drawText(label, i * slot + slot / 2 - paint.measureText(label) / 2, size.height - 4f, paint)
            drawContext.canvas.nativeCanvas.drawText("$close", i * slot + slot / 2 - paint.measureText("$close") / 2, bottom - h - 6f, paint)
        }
        for (i in 0 until n) {
            val rise = builds.getOrNull(i)?.hrRise ?: if (i == builds.size) climax?.hrRise else null
            if (rise == null) continue
            val p = Offset(i * slot + slot / 2, bottom - ((bottom - top) * 0.9f * (rise / maxRise).toFloat()))
            prev?.let { drawLine(MonitorColors.hr, it, p, 4f) }
            drawCircle(MonitorColors.hr, 7f, p)
            prev = p
        }
        // Rise labels last, on a backing, so bars and the line never cover them.
        for (i in 0 until n) {
            val rise = builds.getOrNull(i)?.hrRise ?: if (i == builds.size) climax?.hrRise else null
            if (rise == null) continue
            val p = Offset(i * slot + slot / 2, bottom - ((bottom - top) * 0.9f * (rise / maxRise).toFloat()))
            val txt = "+${rise.roundToInt()}"
            val tw = paint.measureText(txt)
            drawRoundRect(MonitorColors.background.copy(alpha = 0.85f), Offset(p.x + 8f, p.y - labelPx * 0.85f), Size(tw + 10f, labelPx * 1.25f), androidx.compose.ui.geometry.CornerRadius(6f))
            paint.color = MonitorColors.hr.toArgb()
            drawContext.canvas.nativeCanvas.drawText(txt, p.x + 13f, p.y + labelPx / 3, paint)
        }
    }
}

/** One measure for every build, lined up on each build's peak. */
@Composable
private fun Overlay(title: String, unit: String, peaks: List<Long>, series: List<Pair<Long, Double>>, climaxLast: Boolean = true) {
    val before = 180_000L; val after = 120_000L
    val traces = peaks.map { pk -> series.filter { it.first in (pk - before)..(pk + after) }.map { (it.first - pk) to it.second } }
    val all = traces.flatten().map { it.second }
    if (all.isEmpty()) return
    val lo = all.min(); val hi = max(all.max(), lo + 1)
    val labelPx = with(LocalDensity.current) { 13.sp.toPx() }
    SubHeading("$title ($unit)")
    Canvas(Modifier.fillMaxWidth().height(130.dp)) {
        val w = size.width; val h = size.height - labelPx - 6f
        fun x(dt: Long) = ((dt + before).toFloat() / (before + after)) * w
        fun y(v: Double) = h - ((v - lo) / (hi - lo)).toFloat() * h
        listOf(0.25, 0.5, 0.75).forEach { f -> drawLine(MonitorColors.trendGrid, Offset(0f, (h * f).toFloat()), Offset(w, (h * f).toFloat()), 1f) }
        drawLine(MonitorColors.label.copy(alpha = 0.5f), Offset(x(0), 0f), Offset(x(0), h), 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
        traces.forEachIndexed { i, tr ->
            if (tr.size < 2) return@forEachIndexed
            val c = if (climaxLast && i == traces.lastIndex) ClimaxPink else buildColor(i)
            val path = Path(); tr.forEachIndexed { k, (dt, v) -> if (k == 0) path.moveTo(x(dt), y(v)) else path.lineTo(x(dt), y(v)) }
            drawPath(path, c, style = Stroke(if (climaxLast && i == traces.lastIndex) 4f else 3f))
        }
        val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = labelPx; color = MonitorColors.label.toArgb() }
        fun tag(text: String, tx: Float, ty: Float) {
            val tw = paint.measureText(text)
            drawRoundRect(MonitorColors.panel.copy(alpha = 0.85f), Offset(tx - 3f, ty - labelPx), Size(tw + 6f, labelPx + 5f), androidx.compose.ui.geometry.CornerRadius(4f))
            drawContext.canvas.nativeCanvas.drawText(text, tx, ty, paint)
        }
        tag("%.0f".format(hi), 4f, labelPx + 2f)
        tag("%.0f".format(lo), 4f, h - 4f)
        // Time under the plot: minutes from each peak.
        listOf(-180_000L to "−3 min", -120_000L to "−2 min", -60_000L to "−1 min", 0L to "peak", 60_000L to "+1 min", 120_000L to "+2 min").forEach { (dt, label) ->
            val tw = paint.measureText(label)
            drawContext.canvas.nativeCanvas.drawText(label, (x(dt) - tw / 2).coerceIn(0f, w - tw), size.height - 2f, paint)
        }
    }
}

@Composable
private fun BuildCard(b: NearClimaxBuild, prev: NearClimaxBuild?, color: Color) {
    TitledPanel("Build ${b.number}", color, trailing = { Badge(clock(b.startMs), MonitorColors.label) }) {
        ChipRow {
            FactChip("How close", "${b.peakApproach} of 100", color)
            FactChip("Lasted", dur(b.durationS * 1000L), MonitorColors.text)
            FactChip("Peak at", clockS(b.peakMs), MonitorColors.label)
            if (b.breathHeld) FactChip(null, "Breath held", MonitorColors.pelvic)
        }
        Stats(listOfNotNull(
            b.peakHr?.let { Stat("Peak heart rate", "${it.roundToInt()}", MonitorColors.hr, "bpm", b.hrRise?.let { r -> "+${r.roundToInt()} from rest" }) },
            b.rmssdAtPeak?.let { Stat("RMSSD at peak", "%.1f".format(it), MonitorColors.rmssd, "ms", b.rmssdPctOfRest?.let { p -> "$p% of rest" }) },
            b.tonePeak?.let { Stat("Pelvic tone peak", Pressure.fmt(it), MonitorColors.pelvic, Pressure.label) },
            b.contractionsPerMin.takeIf { it > 0 }?.let { Stat("Contractions", "$it", MonitorColors.pelvic, "/min") },
            b.breathsAtPeak?.let { Stat("Breathing at peak", "%.0f".format(it), MonitorColors.pelvic, "/min") },
            b.recoveryS?.let { Stat("Back down 10 bpm", dur(it * 1000L), MonitorColors.good, sub = "after the peak") }
        ), minTileDp = 140f)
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
            (if (abs(dDur) >= 20) ", ${dur(abs(dDur) * 1000L)} ${if (dDur > 0) "longer" else "shorter"}." else ".")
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

@Composable
fun ClimaxTab(r: SessionReport, d: SessionData, onOpenTelemetry: (Long) -> Unit) {
    val c = r.climax
    val series = remember(d) { ReviewSeriesSet(d) }
    val pelvic = remember(d) { PelvicLines(d) }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (c == null) {
            TitledPanel("Climax", ClimaxPink) { Text("No climax in this recording.", color = MonitorColors.label, fontSize = 15.sp) }
            return@Column
        }
        TitledPanel("Climax", ClimaxPink, trailing = { Badge(clockS(c.atMs), ClimaxPink) }) {
            ChipRow {
                FactChip(
                    when (c.placedBy) { "expulsion" -> "Body's signature"; "hr_peak" -> "Heart-rate peak"; "detected" -> "Pressure pattern"; else -> "Marked" },
                    clockS(c.atMs), ClimaxPink
                )
                c.reportedAtMs?.let { rep ->
                    FactChip("You said it", if (rep >= c.atMs) dur(rep - c.atMs) + " later" else dur(c.atMs - rep) + " earlier", MonitorColors.text)
                }
                if (!c.confirmed) FactChip(null, "Not confirmed", MonitorColors.warn)
                c.pattern?.let { FactChip("Pattern", it, MonitorColors.pelvic) }
            }
            StageBar(c, Modifier.fillMaxWidth())
        }
        // Pressure, heart, HRV and breathing around it, zoomable, with the stages as bands and each pulse as a dot.
        val pulses = c.pulses + c.aftershocks
        val first = c.pulses.firstOrNull()?.peakMs ?: c.atMs
        val last = pulses.lastOrNull()?.peakMs ?: c.atMs
        val stageBands = c.stages.filter { it.name != "Resolution" && it.name != "Plateau" }.map { s -> ChartBand(s.startMs, s.endMs, stageColor(s.name), key = s.name, label = s.name) }
        val pulseMarks = pulses.mapIndexed { i, p -> ChartMarker(p.peakMs, if (i < c.pulses.size) ClimaxPink else MonitorColors.pnn50, false, "pulse$i", null, "Pulse ${i + 1}") }
        TitledPanel("Around the climax", ClimaxPink) {
            ReportChartStack(
                "climax", bodyRows(series, pelvic, pressureFirst = true), d.session.startTimeMs, d.endMs,
                Viewport(first - 45_000L, max(last + 30_000L, first + 60_000L)), pulseMarks + eventMarkers(d), stageBands,
                describe = { t ->
                    val near = pulses.withIndex().filter { abs(it.value.peakMs - t) <= 700L }.minByOrNull { abs(it.value.peakMs - t) }
                    listOfNotNull(near?.let { (i, p) ->
                        TipLine(if (i < c.pulses.size) "Pulse ${i + 1}" else "Aftershock ${i + 1 - c.pulses.size}", ClimaxPink,
                            Pressure.withUnit(p.amplitudeKpa) + (p.intervalS?.let { g -> " · gap ${ReportWords.durS(g, tenths = true)}" } ?: ""))
                    }) + c.stages.filter { t in it.startMs..it.endMs }.take(1).map { s -> TipLine(s.name, stageColor(s.name), ReportWords.durS(s.durationS, tenths = true)) } +
                        eventTips(d, t, 30_000L)
                },
                onOpenTelemetry = onOpenTelemetry
            )
        }
        if (c.pulses.isNotEmpty()) {
            var table by remember { mutableStateOf(false) }
            TitledPanel("Contractions", MonitorColors.pelvic, count = pulses.size) {
                PulseChart(c, Modifier.fillMaxWidth().height(210.dp))
                ChipRow {
                    FactChip("Bars", "pulse height", ClimaxPink)
                    FactChip("Line", "gap to the next", MonitorColors.sdnn)
                    FactChip("Gray", "Bohlen 1980 reference", MonitorColors.label)
                }
                Stats(listOfNotNull(
                    Stat("Regular run", "${c.pulses.size}", ClimaxPink),
                    Stat("Aftershocks", "${c.aftershocks.size}", MonitorColors.pnn50),
                    c.expulsionDurationS?.let { Stat("Expulsion lasted", ReportWords.durS(it, tenths = true), ClimaxPink) },
                    c.pulses.getOrNull(1)?.let { Stat("First gap", dur(it.peakMs - c.pulses[0].peakMs, tenths = true), MonitorColors.sdnn) },
                    if (c.pulses.size >= 2) Stat("Last gap", dur(c.pulses.last().peakMs - c.pulses[c.pulses.size - 2].peakMs, tenths = true), MonitorColors.sdnn) else null,
                    c.forceDecayPct?.let { Stat("Last vs first", "$it", MonitorColors.load, "%") }
                ), minTileDp = 130f)
                if (c.estimDuring) Text("E-stim was running during some pulses: those may be partly driven by it.", color = MonitorColors.warn, fontSize = 13.sp)
                Text(
                    if (table) "Hide the pulse table ▴" else "Show every pulse (${pulses.size}) ▾", color = MonitorColors.pelvic, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable { table = !table }.padding(vertical = 4.dp)
                )
                if (table) PulseTable(c)
            }
        } else TitledPanel("Pelvic pressure", MonitorColors.pelvic) {
            Text(
                if (d.pelvic.isEmpty()) "No pelvic sensor this session, so the climax is placed from the heart." else "The pressure shows no expulsion pattern here, so the climax is placed from the heart and your mark.",
                color = MonitorColors.label, fontSize = 14.sp
            )
        }
        TitledPanel("The body around it", MonitorColors.hr) {
            Stats(listOfNotNull(
                c.hrPeak?.let { Stat("Peak heart rate", "${it.roundToInt()}", MonitorColors.hr, "bpm", c.hrPeakAtMs?.let { t -> clockS(t) }) },
                c.hrRise?.let { Stat("Rise from rest", "+${it.roundToInt()}", MonitorColors.hr, "bpm") },
                c.hrDrop60?.let { Stat("Fall in 1 min", "−${it.roundToInt()}", MonitorColors.good, "bpm") },
                c.rmssdLow?.let { Stat("Lowest RMSSD", "%.1f".format(it), MonitorColors.rmssd, "ms") },
                Stat("Breath hold", if (c.breathHoldAtMs != null) "Yes" else "No", MonitorColors.pelvic, sub = c.breathHoldAtMs?.let { clockS(it) })
            ), minTileDp = 130f)
        }
        val post = com.pulsepointlabs.sarahmonitor.session.SessionDetails.parse(d.session.details).post
        val notes = d.markers.filter { abs(it.timestampMs - c.atMs) <= 120_000L }
        if (post.isNotEmpty() || notes.isNotEmpty()) TitledPanel("What you said", MonitorColors.text) {
            val rows = listOfNotNull(
                post["outcome"]?.let { "Outcome" to it }, post["climax_intensity"]?.let { "Intensity" to "$it/10" },
                post["contractions"]?.let { "Contractions felt" to it }, post["notes"]?.let { "Notes" to it }
            )
            if (rows.isNotEmpty()) LabelValueRows(rows)
            notes.forEach { m ->
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Badge(clockS(m.timestampMs), markerColor(m.types))
                    Text("“${m.note.ifBlank { m.label }}”", color = MonitorColors.text, fontSize = 15.sp, fontStyle = FontStyle.Italic, lineHeight = 21.sp)
                }
            }
        }
        val profile = com.pulsepointlabs.sarahmonitor.response.ResponseSettings.profile.value
        if (profile.samples.size >= 2) TitledPanel("Against your last climaxes", MonitorColors.label) {
            val rises = profile.samples.map { it.hrDelta }.sorted()
            ChipRow {
                FactChip("Your median rise", "+${rises[rises.size / 2].roundToInt()} bpm", MonitorColors.hr)
                FactChip("Climaxes", "${rises.size}", MonitorColors.label)
                c.hrRise?.let { FactChip("This one", "+${it.roundToInt()} bpm", ClimaxPink) }
            }
            if (rises.size < 5) Text("A trend, not proof, while there are only a few.", color = MonitorColors.label, fontSize = 13.sp)
        }
    }
}

@Composable
private fun StageBar(c: ClimaxReport, modifier: Modifier) {
    val total = c.stages.sumOf { it.durationS.coerceAtLeast(1.0) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().height(22.dp)) {
            c.stages.forEach { s -> Box(Modifier.weight((s.durationS.coerceAtLeast(1.0) / total).toFloat()).height(22.dp).background(stageColor(s.name))) }
        }
        ChipRow {
            c.stages.forEach { s -> FactChip(s.name, ReportWords.durS(s.durationS, tenths = true), stageColor(s.name)) }
        }
    }
}

/**
 * Pulse heights (bars) and the gap to the next one (line), with Bohlen's reference band for the gaps. Everything is
 * clipped to the plot (0.54's band ran off across the screen), and pulse numbers thin out when bars get narrow.
 */
@Composable
private fun PulseChart(c: ClimaxReport, modifier: Modifier) {
    val p = c.pulses
    val labelPx = with(LocalDensity.current) { 13.sp.toPx() }
    Canvas(modifier) {
        val n = p.size
        val slot = size.width / n
        val bottom = size.height - labelPx - 8f
        val top = 4f
        val maxAmp = p.maxOf { it.amplitudeKpa }.coerceAtLeast(0.1)
        val gaps = p.zipWithNext { a, b -> (b.peakMs - a.peakMs) / 1000.0 }
        val maxGap = max(gaps.maxOrNull() ?: 1.0, 3.0)
        fun gy(g: Double) = (bottom - ((bottom - top) * (g / maxGap)).toFloat()).coerceIn(top, bottom)
        clipRect(0f, 0f, size.width, bottom) {
            // Reference band: about 0.6 s apart at first, widening with each contraction.
            if (n >= 2) {
                val band = Path()
                (0 until n - 1).forEach { i -> val xx = i * slot + slot; val yy = gy(0.5 + 0.15 * i); if (i == 0) band.moveTo(xx, yy) else band.lineTo(xx, yy) }
                (n - 2 downTo 0).forEach { i -> band.lineTo(i * slot + slot, gy(0.9 + 0.25 * i)) }
                band.close()
                drawPath(band, MonitorColors.label.copy(alpha = 0.18f))
            }
            p.forEachIndexed { i, pk ->
                val h = (bottom - top) * (pk.amplitudeKpa / maxAmp).toFloat() * 0.9f
                drawRoundRect(if (pk.possiblyEstim) MonitorColors.warn else ClimaxPink, Offset(i * slot + slot * 0.25f, bottom - h), Size(slot * 0.5f, h), androidx.compose.ui.geometry.CornerRadius(6f))
            }
            var prev: Offset? = null
            gaps.forEachIndexed { i, g ->
                val pt = Offset(i * slot + slot, gy(g))
                prev?.let { drawLine(MonitorColors.sdnn, it, pt, 4f) }
                drawCircle(MonitorColors.sdnn, 6f, pt)
                prev = pt
            }
        }
        val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = labelPx; color = MonitorColors.text.toArgb() }
        val every = generateSequence(1) { it + 1 }.first { k -> slot * k >= paint.measureText("${n}") + 8f }
        p.indices.forEach { i ->
            if (i % every != 0 && i != n - 1) return@forEach
            val t = "${i + 1}"
            drawContext.canvas.nativeCanvas.drawText(t, i * slot + slot / 2 - paint.measureText(t) / 2, size.height - 2f, paint)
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
        row(listOf("#", "at", "height", "gap", "width", "area"), bold = true, color = MonitorColors.label)
        (c.pulses + c.aftershocks).forEachIndexed { i, p ->
            row(listOf(
                "${i + 1}${if (i >= c.pulses.size) "a" else ""}", dur(p.peakMs - first, tenths = true), Pressure.fmt(p.amplitudeKpa) + if (p.possiblyEstim) "*" else "",
                p.intervalS?.let { ReportWords.durS(it, tenths = true) } ?: "--", ReportWords.durS(p.durationS, tenths = true), "%.2f".format(p.areaKpaS)
            ), color = if (i >= c.pulses.size) MonitorColors.label else MonitorColors.text)
        }
        Text("Height in ${Pressure.label} (approximate); \"at\" is from the first pulse. a = aftershock; * = e-stim was running.", color = MonitorColors.label, fontSize = 13.sp)
    }
}

/** A trace over a window, with the moment marked. */
@Composable
private fun Aligned(title: String, from: Long, to: Long, at: Long, series: List<Pair<Long, Double>>, color: Color) {
    val pts = series.filter { it.first in from..to }
    // 0.58: the house graph (smooth, colored by value like every other heart-rate graph) with its scale beside it.
    val step = 2_000L
    val even = remember(pts, from, to) {
        var j = 0; var last: Double? = null
        (0..((to - from) / step).toInt()).mapNotNull { k ->
            val t = from + k * step
            while (j < pts.size && pts[j].first <= t) { last = pts[j].second; j++ }
            last
        }
    }
    val band = com.pulsepointlabs.sarahmonitor.ui.metricBand(com.pulsepointlabs.sarahmonitor.core.Metric.Hr)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, color = MonitorColors.label, fontSize = 13.sp, modifier = Modifier.width(96.dp))
        if (pts.size < 2 || even.size < 2) { Text("--", color = MonitorColors.label, fontSize = 15.sp); return@Row }
        val lo = floor(pts.minOf { it.second } - 2); val hi = ceil(max(pts.maxOf { it.second }, lo + 8) + 2)
        Column(Modifier.height(64.dp), verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.End) {
            Text("${hi.roundToInt()}", color = MonitorColors.label, fontSize = 13.sp, lineHeight = 13.sp)
            Text("${lo.roundToInt()}", color = MonitorColors.label, fontSize = 13.sp, lineHeight = 13.sp)
        }
        Canvas(Modifier.weight(1f).height(64.dp)) {
            fun y(v: Double) = size.height - ((v - lo) / (hi - lo)).toFloat() * size.height
            listOf(0f, 0.5f, 1f).forEach { f -> drawLine(MonitorColors.trendGrid, Offset(0f, size.height * f), Offset(size.width, size.height * f), 1f) }
            val leadIn = (pts.first().first - from).coerceAtLeast(0L).toFloat() / (to - from) * size.width
            drawSmoothTrend(even, leadIn, size.width - leadIn, ::y, color, band, lo, hi, fill = true)
            val xa = ((at - from).toFloat() / (to - from)) * size.width
            drawLine(ClimaxPink.copy(alpha = 0.8f), Offset(xa, 0f), Offset(xa, size.height), 2.5f)
        }
    }
}

// ---- Moments ---------------------------------------------------------------------------------------------------

/** Below this the pelvic tone is sensor noise, not worth a chip. */
private const val TONE_CHIP_MIN_KPA = 0.15

/** What he said in a note, as chips: one per fact, one erection chip, long words out of chips. */
private fun momentFacts(fields: List<Pair<String, String>>): Pair<List<Pair<String, String>>, List<Pair<String, String>>> {
    val map = fields.toMap()
    val ehs = map["Erection (EHS 1–4)"]
    val erection = map["Erection"]
    val merged = fields.filter { it.first != "Erection (EHS 1–4)" && it.first != "Erection" }.toMutableList()
    if (ehs != null || erection != null) merged += "Erection" to listOfNotNull(erection?.let(::cap), ehs?.let { "EHS $it" }).joinToString(" · ")
    val pretty = merged.map { (k, v) -> k to (if (v.length <= 28) cap(v) else v) }
    return pretty.partition { it.second.length <= 28 }
}

@Composable
fun MomentsTab(r: SessionReport, d: SessionData, onJump: (Long) -> Unit, phases: Boolean = true) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (r.moments.isEmpty()) TitledPanel("Moments", MonitorColors.label) { Text("Nothing was logged in this session.", color = MonitorColors.label, fontSize = 15.sp) }
        r.moments.forEach { m ->
            val color = markerColor(m.marker.types)
            Column(
                Modifier.fillMaxWidth().background(MonitorColors.panel, RoundedCornerShape(12.dp)).border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                    .clickable { onJump(m.marker.timestampMs) }.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Badge(m.marker.label, color, strong = true)
                    Box(Modifier.weight(1f))
                    Badge(clockS(m.marker.timestampMs), MonitorColors.label)
                    Badge(ReportWords.into(m.marker.timestampMs - d.session.startTimeMs), color)
                }
                if (m.words.isNotBlank()) Text("“${m.words}”", color = MonitorColors.text, fontSize = 15.sp, lineHeight = 21.sp, fontStyle = FontStyle.Italic)
                val (chips, long) = momentFacts(m.fields)
                ChipRow {
                    // His mark is what he felt; the phase is the detector's read. When they differ, say whose is whose.
                    val disagree = com.pulsepointlabs.sarahmonitor.session.MomentPhase.agrees(com.pulsepointlabs.sarahmonitor.session.MarkerTypes.split(m.marker.types), m.phase) == false
                    m.phaseLabel?.takeIf { phases }?.let { FactChip(if (disagree) "Detector read" else "Phase", it, if (disagree) MonitorColors.label else m.phase?.let { p -> if (it == PhaseSpan.READY_LABEL) MonitorColors.label else phaseColor(p) } ?: MonitorColors.label) }
                    chips.forEach { (k, v) -> FactChip(k, v, MonitorColors.sdnn) }
                    m.hrAt?.let { FactChip("HR", "${it.roundToInt()} bpm", MonitorColors.hr) }
                    m.hrChange60?.let { FactChip("Next minute", (if (it >= 0) "+" else "−") + "${abs(it).roundToInt()} bpm", if (it >= 0) MonitorColors.hr else MonitorColors.good) }
                    m.toneAt?.takeIf { it >= TONE_CHIP_MIN_KPA }?.let { FactChip("Tone", Pressure.withUnit(it), MonitorColors.pelvic) }
                }
                if (long.isNotEmpty()) LabelValueRows(long)
                Aligned("Heart ±1 min", m.marker.timestampMs - 60_000L, m.marker.timestampMs + 60_000L, m.marker.timestampMs, d.hr.map { it.timestampMs to it.bpm.toDouble() }, MonitorColors.hr)
            }
        }
    }
}
