package com.pulsepointlabs.sarahmonitor.vitals

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsepointlabs.sarahmonitor.core.MonitorHub
import com.pulsepointlabs.sarahmonitor.ui.ChoiceChip
import com.pulsepointlabs.sarahmonitor.ui.ChoiceRow
import com.pulsepointlabs.sarahmonitor.ui.MonitorColors
import com.pulsepointlabs.sarahmonitor.ui.RefLine
import com.pulsepointlabs.sarahmonitor.ui.Series
import com.pulsepointlabs.sarahmonitor.ui.TrendChart

val SpO2Color = Color(0xFF60A5FA)
val BodyColor = Color(0xFFA3E635)

private enum class HealthPage(val label: String) { Body("Body"), HeadToToe("Head to toe"), SpO2("SpO2"), Sleep("Sleep") }

@Composable
private fun Panel(title: String, color: Color, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.background(MonitorColors.panel, RoundedCornerShape(12.dp)).border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(12.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // The title gets its own width first; buttons on the right share what's left. (Giving the title the weight
        // let a full-width chip row squeeze it to one letter wide: "Trend" and "Weight" ran down the edge on DeX.)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = color, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, softWrap = false)
            androidx.compose.foundation.layout.Spacer(Modifier.width(12.dp))
            androidx.compose.foundation.layout.Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { trailing() }
        }
        content()
    }
}

/** Health: body composition (scale), SpO2 and sleep, each with trends. */
@Composable
fun HealthScreen(onCsvImport: () -> Unit, onHealthConnect: () -> Unit, modifier: Modifier = Modifier, sleep: @Composable (Modifier) -> Unit = {}) {
    var page by remember { mutableStateOf(HealthPage.Body) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoiceRow { HealthPage.entries.forEach { p -> ChoiceChip(p.label, p == page, BodyColor) { page = p } } }
        when (page) {
            HealthPage.Body -> BodyPage(onHealthConnect, Modifier.fillMaxSize())
            HealthPage.HeadToToe -> com.pulsepointlabs.sarahmonitor.response.BodyAtlasPage(Modifier.fillMaxSize())
            HealthPage.SpO2 -> SpO2Page(onCsvImport, onHealthConnect, Modifier.fillMaxSize())
            HealthPage.Sleep -> sleep(Modifier.fillMaxSize())
        }
    }
}

private enum class Range(val label: String, val days: Int) { M1("30 d", 30), M3("90 d", 90), Y1("1 yr", 365), All("All", 100_000) }

/** One body number: how to read it from an entry, and how to say where it sits ([band]). */
private data class BodyMetric(
    val label: String, val unit: String, val decimals: Int, val value: (BodyEntry) -> Double?, val goodDown: Boolean? = null,
    val color: Color = BodyColor, val band: ((Double) -> BodyBand?)? = null
)

private fun bodyMetrics(male: Boolean, age: Int?, heightCm: Double?): List<BodyMetric> = listOf(
    BodyMetric("Weight", BodyProfile.massUnit, 1, { BodyProfile.massValue(it.weightKg) }, true, BodyColor),
    BodyMetric("Body fat", "%", 1, { it.bodyFatPct }, true, Color(0xFFFB923C)) { BodyStatus.bodyFat(it, male) },
    BodyMetric("Muscle mass", BodyProfile.massUnit, 1, { it.muscleMassKg?.let(BodyProfile::massValue) }, false, Color(0xFFF472B6)),
    BodyMetric("Skeletal muscle", "%", 1, { it.skeletalMusclePct }, false, Color(0xFFF472B6)) { BodyStatus.skeletalMuscle(it, male) },
    BodyMetric("Lean mass", BodyProfile.massUnit, 1, { it.leanMassKg?.let(BodyProfile::massValue) }, false, MonitorColors.sdnn),
    BodyMetric("Body water", "%", 1, { it.bodyWaterPct }, null, Color(0xFF38BDF8)) { BodyStatus.water(it, male) },
    BodyMetric("BMI", "", 1, { it.bmi ?: BodyStatus.bmiFrom(it.weightKg, heightCm) }, true, MonitorColors.rmssd) { BodyStatus.bmi(it) },
    BodyMetric("Visceral fat", "", 0, { it.visceralFat?.toDouble() }, true, Color(0xFFFB923C)) { BodyStatus.visceral(it.toInt()) },
    BodyMetric("Subcutaneous fat", "%", 1, { it.subcutaneousFatPct }, true, Color(0xFFFB923C)) { BodyStatus.subcutaneous(it, male) },
    BodyMetric("Bone mass", BodyProfile.massUnit, 1, { it.boneMassKg?.let(BodyProfile::massValue) }, null, Color(0xFFE5E7EB)),
    BodyMetric("Protein", "%", 1, { it.proteinPct }, false, MonitorColors.good) { BodyStatus.protein(it) },
    BodyMetric("BMR", "kcal", 0, { it.bmrKcal?.toDouble() }, null, MonitorColors.load),
    BodyMetric("Metabolic age", "yr", 0, { it.metabolicAge?.toDouble() }, true, MonitorColors.pnn50) { BodyStatus.metabolicAge(it.toInt(), age) }
)

/** A band's color: standard / excellent green, acceptable yellow, low or high orange, very high red. */
private fun bandColor(b: BodyBand): Color = when (b) {
    BodyBand.Standard -> MonitorColors.good
    BodyBand.Excellent -> MonitorColors.sdnn
    BodyBand.Acceptable -> MonitorColors.rmssd
    BodyBand.Low, BodyBand.High -> MonitorColors.load
    BodyBand.VeryHigh -> MonitorColors.alarm
}

@Composable
private fun BodyPage(onHealthConnect: () -> Unit, modifier: Modifier) {
    val all by MonitorHub.body.items.collectAsState()
    val lb by BodyProfile.pounds.collectAsState()
    val male by BodyProfile.male.collectAsState()
    val height by BodyProfile.heightCm.collectAsState()
    val birth by BodyProfile.birthYear.collectAsState()
    val status by MonitorHub.scale.status.collectAsState()
    val busy by MonitorHub.scale.busy.collectAsState()
    var range by remember { mutableStateOf(Range.M3) }
    var selected by remember { mutableStateOf("Weight") }
    val now = System.currentTimeMillis()
    val items = all.filter { now - it.timestampMs <= range.days * 86_400_000L }
    val latest = all.lastOrNull()
    val metrics = remember(lb, male, height, birth) { bodyMetrics(male, BodyProfile.age(), height) }
    BoxWithConstraints(modifier) {
        val wide = maxWidth >= 1000.dp
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Side by side (same height) only when wide; on a phone the weigh-in sizes itself, so its buttons never get squeezed flat.
            // Matched by measuring both and giving each the taller height (intrinsic sizing can't measure the tile grids).
            if (wide) {
                val density = androidx.compose.ui.platform.LocalDensity.current
                // 0.58: the trend sits under the weigh-in and stretches to Composition's height, so both columns end
                // together and the whole top fits on the DeX screen (it was pushed below the fold).
                var hWeigh by remember { mutableStateOf(0) }
                var hComp by remember { mutableStateOf(0) }
                var hChrome by remember { mutableStateOf(0) }
                val gapPx = with(density) { 10.dp.roundToPx() }
                val minChart = with(density) { 110.dp.roundToPx() }
                val chartPx = if (hWeigh > 0 && hComp > 0 && hChrome > 0) maxOf(minChart, hComp - hWeigh - gapPx - hChrome) else with(density) { 160.dp.roundToPx() }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        WeighIn(all, latest, status, busy, onHealthConnect, recentRows = 0, modifier = Modifier.fillMaxWidth().onSizeChanged { hWeigh = it.height })
                        TrendPanel(selected, range, { range = it }, metrics, items, with(density) { chartPx.toDp() }, Modifier.onSizeChanged { hChrome = it.height - chartPx })
                    }
                    com.pulsepointlabs.sarahmonitor.ui.TitledPanel("Composition", BodyColor, Modifier.weight(1.3f).onSizeChanged { hComp = it.height }) { Composition(latest, metrics, onHealthConnect) }
                }
            } else WeighIn(all, latest, status, busy, onHealthConnect, recentRows = 0, modifier = Modifier.fillMaxWidth())
            if (!wide) com.pulsepointlabs.sarahmonitor.ui.TitledPanel("Composition", BodyColor) { Composition(latest, metrics, onHealthConnect) }
            if (!wide) TrendPanel(selected, range, { range = it }, metrics, items, 200.dp)
            // Every metric as a tile: value, where it sits, change over the range, its trend. Tap to chart it above.
            val shown = metrics.filter { m -> m.label == "Weight" || all.any { m.value(it) != null } }
            com.pulsepointlabs.sarahmonitor.ui.TileGrid(shown.size, minTileDp = if (wide) 170f else 150f) { i, mod ->
                val m = shown[i]
                val series = items.mapNotNull { e -> m.value(e)?.let { e.timestampMs to it } }
                MetricTile(m, series, m.label == selected, if (range == Range.All) "all readings" else range.label, mod) { selected = m.label }
            }
            if (shown.size < metrics.size) Text(
                "${metrics.size - shown.size} more appear once a reading includes body composition (see Composition above).",
                color = MonitorColors.label, fontSize = 13.sp
            )
            ProfilePanel()
        }
    }
}

@Composable
private fun TrendPanel(selected: String, range: Range, onRange: (Range) -> Unit, metrics: List<BodyMetric>, items: List<BodyEntry>, chartHeight: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) {
            com.pulsepointlabs.sarahmonitor.ui.TitledPanel("Trend · $selected", BodyColor, modifier, trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Range.entries.forEach { r -> com.pulsepointlabs.sarahmonitor.ui.ActionButton(r.label, com.pulsepointlabs.sarahmonitor.ui.Intent.Quiet, filled = r == range) { onRange(r) } }
                }
            }) {
                val m = metrics.first { it.label == selected }
                val pts = items.mapNotNull { e -> m.value(e)?.let { e.timestampMs to it } }
                if (pts.size < 2) Text(
                    if (pts.isEmpty()) "No ${m.label.lowercase()} readings in this range yet." else "One reading so far. The trend appears from the second.",
                    color = MonitorColors.label, fontSize = 14.sp
                )
                else TrendChart(
                    listOf(Series(m.label, m.color, pts.map { it.first to it.second as Double? })),
                    pts.first().first, maxOf(pts.last().first, pts.first().first + 86_400_000L),
                    Modifier.fillMaxWidth().height(chartHeight), minSpan = 1.0, gapMs = Long.MAX_VALUE, decimals = m.decimals, dots = true
                )
            }
}

/** The latest weigh-in: the weight, its change over a week and a month, when and where it came from, a trend. */
@Composable
private fun WeighIn(all: List<BodyEntry>, latest: BodyEntry?, status: String, busy: Boolean, onHealthConnect: () -> Unit, recentRows: Int, modifier: Modifier) {
    val now = System.currentTimeMillis()
    val height by BodyProfile.heightCm.collectAsState()
    com.pulsepointlabs.sarahmonitor.ui.TitledPanel("Weigh in", BodyColor, modifier, trailing = {
        latest?.let { com.pulsepointlabs.sarahmonitor.ui.Badge(com.pulsepointlabs.sarahmonitor.ui.agoLabel(it.timestampMs), MonitorColors.label) }
    }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(latest?.let { "%.1f".format(BodyProfile.massValue(it.weightKg)) } ?: "--", color = BodyColor, fontSize = 34.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                Text(" ${BodyProfile.massUnit}", color = MonitorColors.label, fontSize = 15.sp, modifier = Modifier.padding(bottom = 5.dp))
            }
            androidx.compose.foundation.layout.FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                fun delta(days: Int): Double? {
                    val l = latest ?: return null
                    val ref = all.lastOrNull { now - it.timestampMs >= days * 86_400_000L } ?: return null
                    return BodyProfile.massValue(l.weightKg) - BodyProfile.massValue(ref.weightKg)
                }
                listOf(7, 30).forEach { days ->
                    delta(days)?.let { d ->
                        com.pulsepointlabs.sarahmonitor.ui.Badge("%+.1f %s vs %d d".format(d, BodyProfile.massUnit, days), if (kotlin.math.abs(d) < 0.25) MonitorColors.label else if (d < 0) MonitorColors.good else MonitorColors.load)
                    }
                }
                latest?.let { l ->
                    (l.bmi ?: BodyStatus.bmiFrom(l.weightKg, height))?.let { b -> com.pulsepointlabs.sarahmonitor.ui.Badge("BMI %.1f · %s".format(b, BodyStatus.bmi(b).label), bandColor(BodyStatus.bmi(b))) }
                    if (l.source.isNotBlank()) com.pulsepointlabs.sarahmonitor.ui.Badge(l.source, MonitorColors.dim)
                }
            }
        }
        val recent = all.takeLast(30).map { BodyProfile.massValue(it.weightKg) }
        if (recent.size >= 2) com.pulsepointlabs.sarahmonitor.ui.Sparkline(recent, BodyColor, Modifier.fillMaxWidth().height(36.dp))
        // 0.58: the scale's state as a pill, like every other status.
        com.pulsepointlabs.sarahmonitor.ui.Badge(status, if (busy) MonitorColors.warn else MonitorColors.label)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            com.pulsepointlabs.sarahmonitor.ui.ActionButton(if (busy) "Cancel reading" else "Read the scale", if (busy) com.pulsepointlabs.sarahmonitor.ui.Intent.Caution else com.pulsepointlabs.sarahmonitor.ui.Intent.Go, Modifier.weight(1f), filled = !busy) {
                if (busy) MonitorHub.scale.cancel() else MonitorHub.scale.measure()
            }
            com.pulsepointlabs.sarahmonitor.ui.ActionButton("Sync Health Connect", com.pulsepointlabs.sarahmonitor.ui.Intent.Primary, Modifier.weight(1f)) { onHealthConnect() }
        }
        // Wide screens: the last few weigh-ins with the change from the one before, beside the composition card.
        val recentList = all.takeLast(recentRows + 1)
        if (recentRows > 0 && recentList.size >= 2) {
            Text("Recent weigh-ins", color = MonitorColors.label, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
            recentList.zipWithNext().reversed().forEach { (before, e) ->
                val d = BodyProfile.massValue(e.weightKg) - BodyProfile.massValue(before.weightKg)
                Row(
                    Modifier.fillMaxWidth().background(MonitorColors.panelBorder.copy(alpha = 0.25f), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    com.pulsepointlabs.sarahmonitor.ui.Badge(java.time.Instant.ofEpochMilli(e.timestampMs).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("EEE MMM d")), BodyColor)
                    Text("%.1f %s".format(BodyProfile.massValue(e.weightKg), BodyProfile.massUnit), color = MonitorColors.text, fontSize = 15.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                    e.bodyFatPct?.let { Text("fat %.1f%%".format(it), color = MonitorColors.label, fontSize = 13.sp) }
                    com.pulsepointlabs.sarahmonitor.ui.Badge("%+.1f".format(d), if (kotlin.math.abs(d) < 0.25) MonitorColors.label else if (d < 0) MonitorColors.good else MonitorColors.load)
                }
            }
        }
    }
}

@Composable
private fun MetricTile(m: BodyMetric, series: List<Pair<Long, Double>>, selected: Boolean, rangeLabel: String, modifier: Modifier, onClick: () -> Unit) {
    val last = series.lastOrNull()?.second
    val first = series.firstOrNull()?.second
    val change = if (last != null && first != null && series.size >= 2) last - first else null
    val tone = when {
        change == null || m.goodDown == null || kotlin.math.abs(change) < 1e-6 -> MonitorColors.label
        (change < 0) == m.goodDown -> MonitorColors.good
        else -> MonitorColors.load
    }
    val band = last?.let { m.band?.invoke(it) }
    com.pulsepointlabs.sarahmonitor.ui.StatTile(
        m.label, last?.let { "%.${m.decimals}f".format(it) } ?: "--", m.color, modifier, unit = m.unit,
        status = band?.let { it.label to bandColor(it) },
        sub = change?.let { c ->
            val shown = "%.${m.decimals}f".format(kotlin.math.abs(c))
            (if (kotlin.math.abs(c) < 0.5 * Math.pow(10.0, -m.decimals.toDouble())) "Steady over $rangeLabel" else "${if (c > 0) "▲" else "▼"} $shown${if (m.unit.isNotBlank() && m.unit != "yr") " ${m.unit}" else ""} over $rangeLabel") to tone
        },
        trend = series.map { it.second }, selected = selected, onClick = onClick
    )
}

/** Where the weight is (fat, muscle, bone, the rest) as one bar, then each composition number with where it sits. */
@Composable
private fun Composition(e: BodyEntry?, metrics: List<BodyMetric>, onHealthConnect: () -> Unit) {
    val height by BodyProfile.heightCm.collectAsState()
    val birth by BodyProfile.birthYear.collectAsState()
    if (e?.bodyFatPct == null) {
        Text(
            if (e == null) "No weigh-in yet." else "The last reading was weight only, so there's no body composition yet.",
            color = MonitorColors.text, fontSize = 14.sp
        )
        val steps = buildList {
            if (height == null || birth == null) add("Add your height and birth year in Body profile below (the scale's math needs them).")
            add("Step on barefoot so the scale can measure body impedance, then tap Read the scale.")
            add("Or sync from the VeSync app through Health Connect, which brings its full composition.")
        }
        steps.forEachIndexed { i, t ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                com.pulsepointlabs.sarahmonitor.ui.Badge("${i + 1}", BodyColor, strong = true)
                Text(t, color = MonitorColors.label, fontSize = 14.sp, lineHeight = 19.sp)
            }
        }
        com.pulsepointlabs.sarahmonitor.ui.ActionButton("Sync Health Connect", com.pulsepointlabs.sarahmonitor.ui.Intent.Primary) { onHealthConnect() }
        return
    }
    val fatKg = e.weightKg * e.bodyFatPct / 100
    val muscle = e.muscleMassKg ?: ((e.leanMassKg ?: (e.weightKg - fatKg)) - (e.boneMassKg ?: 0.0))
    val bone = e.boneMassKg ?: 0.0
    val other = (e.weightKg - fatKg - muscle - bone).coerceAtLeast(0.0)
    val parts = listOf(
        Triple("Fat", fatKg, Color(0xFFFB923C)), Triple("Muscle", muscle, Color(0xFFF472B6)),
        Triple("Bone", bone, Color(0xFFE5E7EB)), Triple("Other", other, MonitorColors.dim)
    ).filter { it.second > 0.01 }
    Canvas(Modifier.fillMaxWidth().height(22.dp)) {
        var x = 0f
        parts.forEach { (_, kg, c) ->
            val w = (kg / e.weightKg).toFloat() * size.width
            drawRoundRect(c, Offset(x, 0f), Size((w - 2f).coerceAtLeast(1f), size.height), CornerRadius(6f))
            x += w
        }
    }
    com.pulsepointlabs.sarahmonitor.ui.TileGrid(parts.size, minTileDp = 90f, gap = 6.dp) { i, mod ->
        val (l, kg, c) = parts[i]
        com.pulsepointlabs.sarahmonitor.ui.StatTile(l, "%.1f".format(BodyProfile.massValue(kg)), c, mod, unit = BodyProfile.massUnit,
            sub = "${(kg / e.weightKg * 100).toInt()}% of weight" to MonitorColors.label)
    }
    // The composition numbers with a band (like the scale app's Standard / Excellent labels).
    val rated = metrics.filter { it.band != null && it.label != "BMI" }.mapNotNull { m -> m.value(e)?.let { v -> m to v } }
    com.pulsepointlabs.sarahmonitor.ui.TileGrid(rated.size, minTileDp = 130f, gap = 6.dp) { i, mod ->
        val (m, v) = rated[i]
        val b = m.band?.invoke(v)
        com.pulsepointlabs.sarahmonitor.ui.StatTile(m.label, "%.${m.decimals}f".format(v), m.color, mod, unit = m.unit, status = b?.let { it.label to bandColor(it) })
    }
    e.bmrKcal?.let { com.pulsepointlabs.sarahmonitor.ui.Badge("BMR $it kcal / day", MonitorColors.load) }
}

@Composable
private fun ProfilePanel() {
    val height by BodyProfile.heightCm.collectAsState()
    val birth by BodyProfile.birthYear.collectAsState()
    val male by BodyProfile.male.collectAsState()
    val lb by BodyProfile.pounds.collectAsState()
    var heightText by remember(height, lb) { mutableStateOf(height?.let { if (lb) "%.1f".format(it / 2.54) else "%.0f".format(it) } ?: "") }
    var birthText by remember(birth) { mutableStateOf(birth?.toString() ?: "") }
    Panel("Body profile (for composition)", BodyColor, Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(heightText, { heightText = it.filter { c -> c.isDigit() || c == '.' } }, label = { Text(if (lb) "Height (in)" else "Height (cm)") }, singleLine = true, modifier = Modifier.width(140.dp))
            OutlinedTextField(birthText, { birthText = it.filter(Char::isDigit).take(4) }, label = { Text("Birth year") }, singleLine = true, modifier = Modifier.width(120.dp))
            com.pulsepointlabs.sarahmonitor.ui.ActionButton("Save", com.pulsepointlabs.sarahmonitor.ui.Intent.Go, filled = true) {
                val h = heightText.toDoubleOrNull()?.let { if (lb) it * 2.54 else it }?.takeIf { it in 100.0..250.0 }
                BodyProfile.save(h, birthText.toIntOrNull()?.takeIf { it in 1920..2015 }, male, lb)
            }
        }
        ChoiceRow {
            ChoiceChip("Male", male, BodyColor) { BodyProfile.save(height, birth, true, lb) }
            ChoiceChip("Female", !male, BodyColor) { BodyProfile.save(height, birth, false, lb) }
            ChoiceChip("lb / in", lb, BodyColor) { BodyProfile.save(height, birth, male, true) }
            ChoiceChip("kg / cm", !lb, BodyColor) { BodyProfile.save(height, birth, male, false) }
        }
    }
}

// ---------------------------------------------------------------- SpO2

@Composable
private fun SpO2Page(onCsvImport: () -> Unit, onHealthConnect: () -> Unit, modifier: Modifier) {
    val all by MonitorHub.spo2.items.collectAsState()
    var range by remember { mutableStateOf(1) }
    val now = System.currentTimeMillis()
    val items = all.filter { now - it.timestampMs <= range * 86_400_000L }
    BoxWithConstraints(modifier) {
        val wide = maxWidth >= 1000.dp
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Panel("SpO2", SpO2Color, Modifier.weight(1f)) {
                    val last = all.lastOrNull()
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text(last?.let { "${it.spo2}%" } ?: "--", color = spo2Color(last?.spo2), fontSize = 40.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        Column {
                            last?.pulse?.let { Text("pulse $it", color = MonitorColors.text, fontSize = 14.sp) }
                            last?.let { Text(com.pulsepointlabs.sarahmonitor.ui.agoLabel(it.timestampMs), color = MonitorColors.label, fontSize = 12.sp) }
                        }
                    }
                    ChoiceRow {
                        ChoiceChip("Import CSV (EMAY etc.)", false, SpO2Color) { onCsvImport() }
                        ChoiceChip("Health Connect", false, SpO2Color) { onHealthConnect() }
                    }
                }
                if (wide) Panel("Time in range", SpO2Color, Modifier.weight(1f)) { Bands(items) }
            }
            if (!wide) Panel("Time in range", SpO2Color, Modifier.fillMaxWidth()) { Bands(items) }
            Panel("Trend", SpO2Color, Modifier.fillMaxWidth(), trailing = {
                ChoiceRow { listOf(1 to "24 h", 7 to "7 d", 30 to "30 d", 365 to "1 yr").forEach { (d, l) -> ChoiceChip(l, d == range, SpO2Color) { range = d } } }
            }) {
                if (items.size < 2) Text("No SpO2 readings in this range.", color = MonitorColors.label, fontSize = 13.sp)
                else {
                    TrendChart(
                        listOf(Series("SpO2", SpO2Color, items.map { it.timestampMs to it.spo2.toDouble() as Double? })),
                        items.first().timestampMs, items.last().timestampMs.coerceAtLeast(items.first().timestampMs + 60_000L),
                        Modifier.fillMaxWidth().height(if (wide) 240.dp else 190.dp), minSpan = 8.0, gapMs = 10 * 60_000L,
                        refLines = listOf(RefLine(90.0, "90%", MonitorColors.warn)), dots = items.size < 200
                    )
                    val pulse = items.filter { it.pulse != null }
                    if (pulse.size >= 2) TrendChart(
                        listOf(Series("Pulse", MonitorColors.hr, pulse.map { it.timestampMs to it.pulse!!.toDouble() as Double? })),
                        items.first().timestampMs, items.last().timestampMs.coerceAtLeast(items.first().timestampMs + 60_000L),
                        Modifier.fillMaxWidth().height(130.dp), minSpan = 20.0, gapMs = 10 * 60_000L
                    )
                }
            }
        }
    }
}

fun spo2Color(v: Int?): Color = when {
    v == null -> MonitorColors.dim
    v >= 95 -> MonitorColors.good
    v >= 90 -> MonitorColors.warn
    else -> MonitorColors.alarm
}

/** Share of readings in each SpO2 band, plus the low points. */
@Composable
private fun Bands(items: List<SpO2Entry>) {
    if (items.isEmpty()) { Text("No readings in this range.", color = MonitorColors.label, fontSize = 13.sp); return }
    val bands = listOf(
        Triple("≥ 95%", items.count { it.spo2 >= 95 }, MonitorColors.good),
        Triple("90–94", items.count { it.spo2 in 90..94 }, MonitorColors.rmssd),
        Triple("85–89", items.count { it.spo2 in 85..89 }, MonitorColors.warn),
        Triple("< 85", items.count { it.spo2 < 85 }, MonitorColors.alarm)
    )
    bands.forEach { (l, n, c) ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(l, color = MonitorColors.text, fontSize = 13.sp, modifier = Modifier.width(56.dp))
            Canvas(Modifier.weight(1f).height(14.dp)) {
                drawRoundRect(MonitorColors.panelBorder, size = size, cornerRadius = CornerRadius(7f))
                drawRoundRect(c, size = Size(size.width * n / items.size, size.height), cornerRadius = CornerRadius(7f))
            }
            Text("${n * 100 / items.size}%", color = MonitorColors.label, fontSize = 12.sp, modifier = Modifier.width(40.dp))
        }
    }
    val low = items.minBy { it.spo2 }
    Text("Lowest ${low.spo2}% · average ${"%.1f".format(items.map { it.spo2 }.average())}% · ${items.size} readings", color = MonitorColors.label, fontSize = 12.sp)
}

// ---------------------------------------------------------------- dashboard cards

@Composable
fun SpO2Card() {
    val all by MonitorHub.spo2.items.collectAsState()
    val last = all.lastOrNull()
    val day = all.filter { System.currentTimeMillis() - it.timestampMs <= 86_400_000L }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        com.pulsepointlabs.sarahmonitor.ui.CardTitle("SpO2", SpO2Color, "%") {
            Text(last?.let { com.pulsepointlabs.sarahmonitor.ui.agoLabel(it.timestampMs) } ?: "", color = MonitorColors.label, fontSize = 11.sp, maxLines = 1)
        }
        com.pulsepointlabs.sarahmonitor.ui.BigReading(last?.spo2?.toString() ?: "--", spo2Color(last?.spo2), Modifier.fillMaxWidth().weight(1f), maxChars = 3)
        Text(
            listOfNotNull(last?.pulse?.let { "pulse $it" }, day.minByOrNull { it.spo2 }?.let { "24h low ${it.spo2}" }).joinToString(" · ").ifBlank { "Import from the oximeter app" },
            color = MonitorColors.label, fontSize = 12.sp, maxLines = 1
        )
    }
}

@Composable
fun BodyCard() {
    val all by MonitorHub.body.items.collectAsState()
    BodyProfile.pounds.collectAsState().value
    val last = all.lastOrNull()
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        com.pulsepointlabs.sarahmonitor.ui.CardTitle("Body", BodyColor, BodyProfile.massUnit) {
            Text(last?.let { com.pulsepointlabs.sarahmonitor.ui.agoLabel(it.timestampMs) } ?: "", color = MonitorColors.label, fontSize = 11.sp, maxLines = 1)
        }
        com.pulsepointlabs.sarahmonitor.ui.BigReading(last?.let { "%.1f".format(BodyProfile.massValue(it.weightKg)) } ?: "--", BodyColor, Modifier.fillMaxWidth().weight(1f), maxChars = 5)
        Text(
            listOfNotNull(last?.bodyFatPct?.let { "fat %.1f%%".format(it) }, last?.muscleMassKg?.let { "muscle %.1f".format(BodyProfile.massValue(it)) }, last?.bodyWaterPct?.let { "water %.0f%%".format(it) })
                .joinToString(" · ").ifBlank { "Read the scale on the Health tab" },
            color = MonitorColors.label, fontSize = 12.sp, maxLines = 1
        )
    }
}
