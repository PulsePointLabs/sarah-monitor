package com.pulsepointlabs.sarahmonitor.review

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsepointlabs.sarahmonitor.core.PelvicSignal
import com.pulsepointlabs.sarahmonitor.core.Pressure
import com.pulsepointlabs.sarahmonitor.response.ClimaxPink
import com.pulsepointlabs.sarahmonitor.session.EnemaRound
import com.pulsepointlabs.sarahmonitor.session.ProcedureLog
import com.pulsepointlabs.sarahmonitor.session.ProcedureReport
import com.pulsepointlabs.sarahmonitor.session.ProcedureTrends
import com.pulsepointlabs.sarahmonitor.session.SessionData
import com.pulsepointlabs.sarahmonitor.session.StimSegment
import com.pulsepointlabs.sarahmonitor.session.UsUnits
import com.pulsepointlabs.sarahmonitor.ui.MonitorColors
import kotlin.math.max
import kotlin.math.roundToInt

// The Procedure and Trends tabs of the session report (body exploration and hybrid sessions).

private fun span(s: Int): String = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
private fun mins(s: Int): String = if (s >= 3600) "%d h %d min".format(s / 3600, s / 60 % 60) else "${(s / 60.0).roundToInt()} min"
private fun cap(s: String) = s.replaceFirstChar { it.uppercase() }
private fun signed(v: Double, digits: Int = 0) = (if (v >= 0) "+" else "−") + (if (digits == 0) "${kotlin.math.abs(v).roundToInt()}" else "%.${digits}f".format(kotlin.math.abs(v)))
private fun resistanceColor(r: Int?) = when {
    r == null -> MonitorColors.label
    r >= 7 -> MonitorColors.alarm
    r >= 4 -> MonitorColors.warn
    else -> MonitorColors.good
}

private val METHOD_COLORS = mapOf(
    "hand" to Color(0xFF38C8FF), "silicone sleeve" to ClimaxPink, "vibrator" to Color(0xFFB794FF),
    "prostate toy" to Color(0xFFFF9F43), "e-stim" to Color(0xFFFFD43B)
)
private fun methodColor(m: String) = METHOD_COLORS[m] ?: MonitorColors.pelvic

@Composable
private fun PCard(title: String, modifier: Modifier = Modifier, color: Color = MonitorColors.text, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier.fillMaxWidth().background(MonitorColors.panel, shape).border(1.dp, MonitorColors.panelBorder, shape).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(title, color = color, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        content()
    }
}

/** Big-number tiles in an even grid (as many 150 dp columns as fit). */
@Composable
private fun PTiles(tiles: List<Triple<String, String, Color>>) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cols = (maxWidth.value / 150f).toInt().coerceIn(1, 6)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            tiles.chunked(cols).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { (raw, value, c) ->
                        val (label, n) = SampleCount.split(raw)
                        Column(
                            Modifier.weight(1f).background(c.copy(alpha = 0.10f), RoundedCornerShape(10.dp)).border(1.dp, c.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(label, color = MonitorColors.label, fontSize = 13.sp, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
                                n?.let { NBadge(it) }
                            }
                            Text(value, color = c, fontSize = if (value.length > 11) 18.sp else 26.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 2)
                        }
                    }
                    repeat(cols - row.size) { Box(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun PChip(text: String, c: Color) {
    val (label, n) = SampleCount.split(text)
    Row(
        Modifier.background(c.copy(alpha = 0.12f), RoundedCornerShape(8.dp)).border(1.dp, c.copy(alpha = 0.5f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(label, color = c, fontSize = 13.sp)
        n?.let { NBadge(it) }
    }
}

/** 0.58: how many it's based on, as a small gray badge (was "(n=2)" inside every pill). */
@Composable
private fun NBadge(n: Int) {
    Text(
        "$n", color = MonitorColors.label, fontSize = 13.sp, lineHeight = 13.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.background(MonitorColors.label.copy(alpha = 0.16f), RoundedCornerShape(50)).padding(horizontal = 6.dp, vertical = 1.dp)
            .semantics { contentDescription = "based on $n" }
    )
}


/** "HR rise +12 (n=3)" → "HR rise +12" and 3. Pure; unit-tested. */
object SampleCount {
    private val N = Regex("\\s*\\(n=(\\d+)\\)")
    fun split(text: String): Pair<String, Int?> = N.find(text)?.let { m -> text.removeRange(m.range).trim() to m.groupValues[1].toInt() } ?: (text to null)
}

// ---- Procedure ---------------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProcedureTab(p: ProcedureReport, d: SessionData, trends: ProcedureTrends?, onJump: (Long) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (p.empty) {
            PCard("Procedure") {
                Text(
                    "Nothing procedural was logged. Landmarks, resistance, dilator sizes, enema amounts and stimulation changes show up here when you " +
                        "say them: \"through the sphincter\", \"hitch at the bulb, four out of ten\", \"another two fifty in\", \"switching to the sleeve\".",
                    color = MonitorColors.label, fontSize = 15.sp, lineHeight = 21.sp
                )
            }
            return@Column
        }
        PCard("Procedure") {
            PTiles(listOfNotNull(
                p.deepest?.let { Triple("Deepest landmark", cap(it), MonitorColors.pelvic) },
                p.maxResistance?.let { Triple("Max resistance", "$it/10", resistanceColor(it)) },
                p.indwellingS?.let { Triple(if (p.indwellingOpen) "Catheter in (still)" else "Catheter in", mins(it), MonitorColors.sdnn) },
                p.hegar.maxOfOrNull { it.sizeMm }?.let { Triple("Largest dilator", "$it mm", MonitorColors.pnn50) },
                p.enema.takeIf { it.isNotEmpty() }?.let { Triple("Enema", UsUnits.volume(p.enemaTotalMl), MonitorColors.glucose) },
                p.enema.takeIf { it.isNotEmpty() }?.let { Triple("Rounds", "${it.size}", MonitorColors.glucose) },
                p.stimulation.takeIf { it.isNotEmpty() }?.let { s -> Triple("Stimulation", s.map { it.method }.distinct().size.let { n -> if (n == 1) cap(s.first().method) else "$n methods" }, MonitorColors.load) }
            ))
        }
        if (p.landmarks.isNotEmpty()) PCard("Landmarks") {
            LandmarkLadder(p, d, Modifier.fillMaxWidth().height(220.dp))
            val hist = trends?.landmarks?.associateBy { it.name }
            p.landmarks.forEach { l ->
                Column(
                    Modifier.fillMaxWidth().clickable { onJump(l.atMs) }.background(MonitorColors.background, RoundedCornerShape(8.dp)).padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("${clockLabel(l.atMs)} · ${cap(l.name)}", color = MonitorColors.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        l.timeToPassS?.let { PChip("${span(it)} to get here", MonitorColors.text) }
                        l.resistance?.let { PChip("resistance $it/10", resistanceColor(it)) }
                        l.tonePeak?.let { PChip("tone peak ${Pressure.withUnit(it)}" + (l.toneReleaseS?.let { s -> ", half-down in $s s" } ?: ""), MonitorColors.pelvic) }
                        l.hrChange?.let { PChip("HR ${signed(it)}", MonitorColors.hr) }
                        l.rmssdChange?.let { PChip("RMSSD ${signed(it, 1)} ms", MonitorColors.rmssd) }
                        l.ehs?.let { PChip("erection $it/4", ClimaxPink) }
                        hist?.get(l.name)?.takeIf { it.resistanceN > 0 }?.let { h -> PChip("your usual ${"%.1f".format(h.resistance)}/10 (n=${h.resistanceN})", MonitorColors.label) }
                    }
                }
            }
        }
        if (p.hegar.isNotEmpty()) PCard("Dilator sizes") {
            HegarLadder(p, Modifier.fillMaxWidth().height(170.dp))
            p.hegar.forEach { h ->
                FlowRow(Modifier.clickable { onJump(h.atMs) }, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${h.sizeMm} mm", color = MonitorColors.pnn50, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(64.dp))
                    h.heldS?.let { PChip("held ${span(it)}", MonitorColors.text) }
                    h.depthCm?.let { PChip("depth ${UsUnits.depth(it)}", MonitorColors.sdnn) }
                    h.resistance?.let { PChip("resistance $it/10", resistanceColor(it)) }
                    h.tonePeak?.let { PChip("tone ${Pressure.withUnit(it)}", MonitorColors.pelvic) }
                    h.ehs?.let { PChip("erection $it/4", ClimaxPink) }
                }
            }
        }
        if (p.enema.isNotEmpty()) PCard("Enema · ${UsUnits.volume(p.enemaTotalMl)} in ${p.enema.size} round${if (p.enema.size == 1) "" else "s"}", color = MonitorColors.glucose) {
            p.enema.forEach { EnemaRoundView(it, onJump) }
        }
        if (p.stimulation.isNotEmpty()) PCard("Stimulation timeline") {
            StimTimeline(p.stimulation, d, Modifier.fillMaxWidth().height(120.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                p.stimulation.map { it.method }.distinct().forEach { m ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.width(12.dp).height(12.dp).background(methodColor(m), RoundedCornerShape(3.dp)))
                        Text(cap(m), color = MonitorColors.label, fontSize = 13.sp)
                    }
                }
            }
            p.stimulation.forEach { StimRow(it, onJump) }
        }
    }
}

/** Landmarks against time: depth steps down the page as he goes deeper, dots colored by resistance, tone underneath. */
@Composable
private fun LandmarkLadder(p: ProcedureReport, d: SessionData, modifier: Modifier) {
    val names = ProcedureLog.LANDMARKS.map { it.first }
    val reached = p.landmarks.map { names.indexOf(it.name) }
    val rows = names.indices.filter { it <= (reached.maxOrNull() ?: 0) }
    val from = (p.landmarks.first().atMs - 60_000L)
    val to = max(p.landmarks.last().atMs + 90_000L, from + 120_000L)
    val usable = d.pelvic.indices.filter { d.pelvic[it].timestampMs in from..to && d.pelvicQuality[it].usable && d.pelvic[it].aboveRestKpa != null }
    val tT = usable.map { d.pelvic[it].timestampMs }.toLongArray()
    val tone = if (tT.size > 10) PelvicSignal.tone(tT, usable.map { d.pelvic[it].aboveRestKpa!! }.toDoubleArray()) else DoubleArray(0)
    val labelPx = with(LocalDensity.current) { 13.sp.toPx() }
    Canvas(modifier) {
        val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = labelPx; color = MonitorColors.label.toArgb() }
        val left = rows.maxOf { paint.measureText(cap(names[it])) } + 12f
        val toneH = if (tone.isNotEmpty()) size.height * 0.25f else 0f
        val h = size.height - toneH - labelPx
        fun x(t: Long) = left + ((t - from).toFloat() / (to - from)) * (size.width - left - 8f)
        fun y(i: Int) = labelPx + (rows.indexOf(i).toFloat() / max(1, rows.size - 1)) * (h - labelPx * 2.2f)
        rows.forEach { i ->
            drawLine(MonitorColors.trendGrid, Offset(left, y(i)), Offset(size.width, y(i)), 1f)
            drawContext.canvas.nativeCanvas.drawText(cap(names[i]), 0f, y(i) + labelPx / 3, paint)
        }
        val path = Path()
        p.landmarks.forEachIndexed { k, l ->
            val px = x(l.atMs); val py = y(names.indexOf(l.name))
            if (k == 0) path.moveTo(px, py) else { path.lineTo(px, y(names.indexOf(p.landmarks[k - 1].name))); path.lineTo(px, py) }
        }
        path.lineTo(x(to), y(names.indexOf(p.landmarks.last().name)))
        drawPath(path, MonitorColors.pelvic, style = Stroke(4f))
        p.landmarks.forEach { l ->
            val c = resistanceColor(l.resistance)
            drawCircle(c, 8f + (l.resistance ?: 0) * 1.4f, Offset(x(l.atMs), y(names.indexOf(l.name))))
        }
        if (tone.isNotEmpty()) {
            val top = size.height - toneH
            val hi = max(tone.max(), 0.3)
            val tp = Path()
            tT.indices.forEach { i -> val px = x(tT[i]); val py = size.height - (tone[i] / hi).toFloat().coerceIn(0f, 1f) * (toneH - 4f); if (i == 0) tp.moveTo(px, py) else tp.lineTo(px, py) }
            drawLine(MonitorColors.trendGrid, Offset(left, size.height), Offset(size.width, size.height), 1f)
            drawPath(tp, MonitorColors.pelvic.copy(alpha = 0.7f), style = Stroke(2.5f))
            drawContext.canvas.nativeCanvas.drawText("Tone", 0f, top + toneH / 2 + labelPx / 3, paint)
        }
    }
}

/** Each size held: bar height is how long it was held, colored by resistance. */
@Composable
private fun HegarLadder(p: ProcedureReport, modifier: Modifier) {
    val labelPx = with(LocalDensity.current) { 13.sp.toPx() }
    Canvas(modifier) {
        val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = labelPx; color = MonitorColors.text.toArgb(); textAlign = android.graphics.Paint.Align.CENTER }
        val hi = max(p.hegar.maxOf { it.heldS ?: 0 }, 60).toFloat()
        val w = size.width / p.hegar.size
        val h = size.height - labelPx * 2.4f
        p.hegar.forEachIndexed { i, s ->
            val bh = ((s.heldS ?: 0) / hi) * h
            val c = resistanceColor(s.resistance).takeIf { s.resistance != null } ?: MonitorColors.pnn50
            drawRect(c.copy(alpha = 0.85f), Offset(i * w + w * 0.2f, labelPx * 1.2f + h - bh), Size(w * 0.6f, bh.coerceAtLeast(2f)))
            s.heldS?.let { drawContext.canvas.nativeCanvas.drawText(span(it), i * w + w / 2, labelPx * 1.2f + h - bh - 6f, paint) }
            drawContext.canvas.nativeCanvas.drawText("${s.sizeMm} mm", i * w + w / 2, size.height - 4f, paint)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EnemaRoundView(r: EnemaRound, onJump: (Long) -> Unit) {
    Column(
        Modifier.fillMaxWidth().clickable { onJump(r.startMs) }.background(MonitorColors.background, RoundedCornerShape(8.dp)).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Round ${r.number} · ${clockLabel(r.startMs)}", color = MonitorColors.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        PTiles(listOfNotNull(
            Triple("In", UsUnits.volume(r.totalMl), MonitorColors.glucose),
            r.retentionS?.let { Triple("Held", span(it), MonitorColors.sdnn) },
            r.urges.maxOfOrNull { it.second }?.let { Triple("Peak urge", "$it/10", MonitorColors.warn) },
            Triple("Cramps", "${r.cramps.size}", if (r.cramps.isEmpty()) MonitorColors.label else MonitorColors.alarm)
        ))
        if (r.urges.isNotEmpty()) UrgeChart(r, Modifier.fillMaxWidth().height(90.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            r.cramps.forEach { (t, site) -> PChip("cramp ${clockLabel(t)}" + (site?.let { " · $it" } ?: ""), MonitorColors.alarm) }
            r.releasedAtMs?.let { PChip("released ${clockLabel(it)}", MonitorColors.text) } ?: PChip("not released yet", MonitorColors.label)
        }
    }
}

/** Urge 0–10 over the round, cramps as red ticks. */
@Composable
private fun UrgeChart(r: EnemaRound, modifier: Modifier) {
    val labelPx = with(LocalDensity.current) { 13.sp.toPx() }
    Canvas(modifier) {
        val from = r.startMs; val to = max(r.releasedAtMs ?: (r.urges.last().first + 60_000L), from + 60_000L)
        val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = labelPx; color = MonitorColors.label.toArgb() }
        val left = paint.measureText("10") + 8f
        fun x(t: Long) = left + ((t - from).toFloat() / (to - from)) * (size.width - left)
        fun y(v: Int) = size.height - (v / 10f) * (size.height - 4f)
        listOf(0, 5, 10).forEach { v ->
            drawLine(MonitorColors.trendGrid, Offset(left, y(v)), Offset(size.width, y(v)), 1f)
            drawContext.canvas.nativeCanvas.drawText("$v", 0f, y(v) + labelPx / 3, paint)
        }
        val path = Path(); path.moveTo(x(from), y(0))
        var last = 0
        r.urges.forEach { (t, u) -> path.lineTo(x(t), y(last)); path.lineTo(x(t), y(u)); last = u }
        path.lineTo(x(to), y(last))
        drawPath(path, MonitorColors.warn, style = Stroke(3f))
        r.cramps.forEach { (t, _) -> drawLine(MonitorColors.alarm, Offset(x(t), 0f), Offset(x(t), size.height), 3f) }
    }
}

/** The session with each stimulation stretch as a colored band and heart rate over it. */
@Composable
private fun StimTimeline(segs: List<StimSegment>, d: SessionData, modifier: Modifier) {
    val start = d.session.startTimeMs
    val end = max(d.endMs, start + 60_000L)
    Canvas(modifier) {
        fun x(t: Long) = ((t - start).toFloat() / (end - start)) * size.width
        val bandTop = size.height - 26f
        segs.forEach { s -> drawRect(methodColor(s.method), Offset(x(s.startMs), bandTop), Size((x(s.endMs) - x(s.startMs)).coerceAtLeast(2f), 22f)) }
        val hr = d.hr
        if (hr.size > 1) {
            val lo = hr.minOf { it.bpm }.toFloat(); val hi = max(hr.maxOf { it.bpm }.toFloat(), lo + 10f)
            val path = Path()
            hr.forEachIndexed { i, s -> val py = (bandTop - 6f) - ((s.bpm - lo) / (hi - lo)) * (bandTop - 10f); if (i == 0) path.moveTo(x(s.timestampMs), py) else path.lineTo(x(s.timestampMs), py) }
            drawPath(path, MonitorColors.hr, style = Stroke(2.5f))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StimRow(s: StimSegment, onJump: (Long) -> Unit) {
    val c = methodColor(s.method)
    Column(Modifier.fillMaxWidth().clickable { onJump(s.startMs) }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("${clockLabel(s.startMs)} · ${cap(s.method)}" + (s.site?.let { " · $it" } ?: ""), color = c, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PChip(span(s.durationS), MonitorColors.text)
            s.hrMean?.let { PChip("HR avg ${it.roundToInt()}", MonitorColors.hr) }
            s.hrRise?.let { PChip("HR rise ${signed(it)}", MonitorColors.hr) }
            s.rmssdMean?.let { PChip("RMSSD %.1f ms".format(it), MonitorColors.rmssd) }
            s.strokesPerMin?.let { PChip("${it.roundToInt()} strokes/min", MonitorColors.load) }
            if (s.nearClimaxNotes > 0) PChip("near climax ×${s.nearClimaxNotes}", ClimaxPink)
            if (s.climaxes > 0) PChip("climax", ClimaxPink)
        }
    }
}

// ---- Trends ------------------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TrendsTab(t: ProcedureTrends?) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (t == null) { Text("Working out trends across your sessions…", color = MonitorColors.label, fontSize = 15.sp); return@Column }
        PCard("Across your last ${t.sessions} session${if (t.sessions == 1) "" else "s"}") {
            // 0.58: said once, here (it repeated under every block).
            Text(
                "The small gray number on each item is how many it's based on." +
                    (if (t.sessions < ProcedureTrends.SMALL_N) " With ${t.sessions} so far, these are trends to watch, not proof." else ""),
                color = MonitorColors.label, fontSize = 15.sp, lineHeight = 21.sp
            )
        }
        if (t.methods.isNotEmpty()) PCard("How you stimulate") {
            MethodBars(t, Modifier.fillMaxWidth().height((44 * t.methods.size + 20).dp))
            t.methods.forEach { m ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(cap(m.method), color = methodColor(m.method), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        PChip("${m.segments} stretch${if (m.segments == 1) "" else "es"} in ${m.sessions} session${if (m.sessions == 1) "" else "s"}", MonitorColors.text)
                        PChip("${mins((m.minutes * 60).toInt())} total", MonitorColors.text)
                        m.hrRise?.let { PChip("HR rise ${signed(it)} (n=${m.hrRiseN})", MonitorColors.hr) }
                        m.nearPer10Min?.let { PChip("near climax %.1f per 10 min (n=${m.segments})".format(it), ClimaxPink) }
                        PChip("climaxes ${m.climaxes} (n=${m.segments})", ClimaxPink)
                    }
                }
            }
        }
        if (t.combos.isNotEmpty()) PCard("With and without") {
            t.combos.chunked(2).forEach { pair ->
                Text(pair.joinToString(" vs ") { it.label }, color = MonitorColors.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                pair.forEach { c ->
                    PTiles(listOf(
                        Triple("Climaxed (n=${c.sessions})", "${c.climaxes} of ${c.sessions}", ClimaxPink),
                        Triple("Time to climax (n=${c.timeToClimaxN})", c.timeToClimaxMin?.let { "${it.roundToInt()} min" } ?: "--", ClimaxPink),
                        Triple("HR peak (n=${c.hrPeakN})", c.hrPeak?.let { "${it.roundToInt()}" } ?: "--", MonitorColors.hr),
                        Triple("Near-climax notes (n=${c.sessions})", c.nearPerSession?.let { "%.1f".format(it) } ?: "--", MonitorColors.load)
                    ))
                }
            }
        }
        if (t.landmarks.isNotEmpty()) PCard("Landmarks: this time vs before") {
            t.landmarks.forEach { l ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(cap(l.name), color = MonitorColors.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        l.now?.resistance?.let { PChip("resistance now $it/10", resistanceColor(it)) }
                        l.resistance?.let { PChip("before %.1f/10 (n=${l.resistanceN})".format(it), MonitorColors.label) }
                        l.now?.timeToPassS?.let { PChip("got here in ${span(it)}", MonitorColors.text) }
                        l.timeToPassS?.let { PChip("usually ${span(it.toInt())} (n=${l.timeN})", MonitorColors.label) }
                        if (l.now == null) PChip("not reached this time", MonitorColors.dim)
                        if (l.resistanceN == 0 && l.timeN == 0) PChip("first time logged", MonitorColors.dim)
                    }
                }
            }
        }
        if (t.methods.isEmpty() && t.combos.isEmpty() && t.landmarks.isEmpty())
            PCard("Nothing to compare yet") { Text("Trends fill in as you log methods (\"switching to the sleeve\") and landmarks across sessions.", color = MonitorColors.label, fontSize = 15.sp) }
    }
}

/** HR rise per method, bars labelled with n. */
@Composable
private fun MethodBars(t: ProcedureTrends, modifier: Modifier) {
    val labelPx = with(LocalDensity.current) { 13.sp.toPx() }
    Canvas(modifier) {
        val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = labelPx; color = MonitorColors.label.toArgb() }
        val left = t.methods.maxOf { paint.measureText(cap(it.method)) } + 12f
        val hi = max(t.methods.mapNotNull { it.hrRise }.maxOrNull() ?: 0.0, 10.0).toFloat()
        val rowH = (size.height - 20f) / t.methods.size
        fun label(m: com.pulsepointlabs.sarahmonitor.session.MethodTrend) = (m.hrRise?.let { "HR ${signed(it)}" } ?: "HR --") + "  (${m.hrRiseN})"
        val room = t.methods.maxOf { paint.measureText(label(it)) } + 16f
        t.methods.forEachIndexed { i, m ->
            val y = i * rowH + rowH / 2
            drawContext.canvas.nativeCanvas.drawText(cap(m.method), 0f, y + labelPx / 3, paint)
            val w = ((m.hrRise ?: 0.0).toFloat() / hi) * (size.width - left - room).coerceAtLeast(10f)
            drawRect(methodColor(m.method), Offset(left, y - rowH * 0.3f), Size(w.coerceAtLeast(2f), rowH * 0.6f))
            val txt = label(m)
            paint.color = MonitorColors.text.toArgb()
            drawContext.canvas.nativeCanvas.drawText(txt, left + w + 8f, y + labelPx / 3, paint)
            paint.color = MonitorColors.label.toArgb()
        }
    }
}
