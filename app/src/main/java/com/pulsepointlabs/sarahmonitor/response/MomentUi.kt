package com.pulsepointlabs.sarahmonitor.response

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pulsepointlabs.sarahmonitor.core.ReadingTrend
import com.pulsepointlabs.sarahmonitor.overlay.StateWord
import com.pulsepointlabs.sarahmonitor.overlay.StateWords
import com.pulsepointlabs.sarahmonitor.overlay.levelColor
import com.pulsepointlabs.sarahmonitor.review.ChartMarker
import com.pulsepointlabs.sarahmonitor.review.ReviewChart
import com.pulsepointlabs.sarahmonitor.review.ReviewSeries
import com.pulsepointlabs.sarahmonitor.review.SeriesStyle
import com.pulsepointlabs.sarahmonitor.review.Viewport
import com.pulsepointlabs.sarahmonitor.ui.MonitorColors
import com.pulsepointlabs.sarahmonitor.ui.TrendArrows
import com.pulsepointlabs.sarahmonitor.ui.trendColor
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One reading in the strip: the same name / number + arrows / state word the overlays use. */
data class VitalChip(val name: String, val value: String, val trend: Double, val invert: Boolean, val word: StateWord?)

object MomentChips {
    /** The chips for a moment, in the overlays' order; only what was reading. Pure; unit-tested. */
    fun of(v: MomentVitals): List<VitalChip> = buildList {
        v.hr?.let { add(VitalChip("HR", "$it", v.hrTrend, false, StateWords.heartRate(it))) }
        v.stress?.let { add(VitalChip("Stress", "$it", v.stressTrend, false, StateWords.stress(it, v.aroused))) }
        v.rmssd?.let { add(VitalChip("HRV", "%.0f ms".format(Locale.US, it), v.rmssdTrend, true, StateWords.rmssd(it))) }
        v.pelvic?.let { add(VitalChip("Pelvic", "%.0f mmHg".format(Locale.US, it), 0.0, false, null)) }
        if (v.moving) add(VitalChip("Moving", "", 0.0, false, StateWord("Moving", 1)))
    }
}

/**
 * 0.70: under each chat bubble, where his readings were when it was said, in the overlays' look: name, the number in its
 * trend color with its arrows, the state word in its colored label. Tap for the full picture at that moment.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VitalsStrip(l: SarahMemory.Line, mine: Boolean, onOpen: () -> Unit) {
    val v by produceState(l.vitals, l.t, l.vitals) {
        if (value == null) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { MomentVitals.forLine(l) }
    }
    val chips = v?.let(MomentChips::of).orEmpty()
    if (chips.isEmpty()) return
    // One quiet line (wraps only when it must): no boxes, just the overlays' colors, arrows and words.
    FlowRow(
        Modifier.padding(top = 3.dp, start = if (mine) 0.dp else 40.dp)
            .clip(RoundedCornerShape(8.dp)).clickable(onClick = onOpen)
            .background(MonitorColors.panel.copy(alpha = 0.55f), RoundedCornerShape(8.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, if (mine) Alignment.End else Alignment.Start),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) { chips.forEach { Chip(it) } }
}

@Composable
private fun Chip(c: VitalChip) {
    // Moving is a small walking figure in the strip (the word pushed the line onto a second row on a phone).
    if (c.name == "Moving") {
        Icon(Icons.AutoMirrored.Filled.DirectionsWalk, "Moving", tint = levelColor(1), modifier = Modifier.size(16.dp))
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        if (c.value.isNotEmpty()) {
            Text(c.name, color = MonitorColors.dim, fontSize = 13.sp)
            Text(c.value, color = trendColor(if (c.invert) -c.trend else c.trend), fontSize = 13.sp, fontWeight = FontWeight.Bold)
            if (kotlin.math.abs(c.trend) >= 0.15) TrendArrows(c.trend, Modifier.size(width = 8.dp, height = 12.dp), invert = c.invert)
        }
        c.word?.let { w ->
            val col = levelColor(w.level)
            Text(w.text, color = col, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.background(col.copy(alpha = 0.14f), RoundedCornerShape(50)).padding(horizontal = 4.dp))
        }
    }
}

/** The strap's record around a moment, as chart series. Pure; unit-tested. */
object MomentSeries {
    data class Set(val hr: ReviewSeries, val hrLow: ReviewSeries, val hrHigh: ReviewSeries, val stress: ReviewSeries, val rmssd: ReviewSeries, val breath: ReviewSeries, val motion: ReviewSeries)

    fun of(m: List<ReadingTrend.Minute>): Set {
        val t = LongArray(m.size) { m[it].t + 30_000L }
        fun s(label: String, color: Color, style: SeriesStyle = SeriesStyle.Line, f: (ReadingTrend.Minute) -> Double?) =
            ReviewSeries(label, color, t, DoubleArray(m.size) { f(m[it]) ?: Double.NaN }, style, gapMs = 90_000L)
        return Set(
            s("Heart rate", Color(0xFFF87171)) { it.bpm },
            s("Low", Color(0xFFF87171).copy(alpha = 0.45f)) { it.low.toDouble() },
            s("High", Color(0xFFF87171).copy(alpha = 0.45f)) { it.high.toDouble() },
            s("Stress", Color(0xFFFACC15), SeriesStyle.Area) { it.stress },
            s("HRV", Color(0xFF38BDF8)) { it.rmssd },
            s("Breathing", Color(0xFF2DD4BF)) { it.breaths },
            s("Movement", Color(0xFFA78BFA), SeriesStyle.Area) { it.motionMg }
        )
    }
}

/** The full picture at a moment: the readings then, and the strap's record 20 minutes either side, on the review graphs. */
@Composable
fun MomentDialog(l: SarahMemory.Line, onDismiss: () -> Unit) {
    val span = 20 * 60_000L
    val minutes by produceState<List<ReadingTrend.Minute>?>(null, l.t) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { MomentVitals.minutesAround(l.t, span, span) }
    }
    val vitals = remember(l.t, minutes) { l.vitals ?: minutes?.let { MomentVitals.fromMinutes(l.t, it) } }
    val zone = ZoneId.systemDefault()
    val title = Instant.ofEpochMilli(l.t).atZone(zone).format(DateTimeFormatter.ofPattern("h:mm a · EEEE, MMMM d", Locale.US))
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(MonitorColors.background)) {
            val wide = maxWidth >= 720.dp
            var viewport by remember(l.t) { mutableStateOf(Viewport(l.t - span, l.t + span)) }
            var cursor by remember(l.t) { mutableStateOf<Long?>(null) }
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(title, color = MonitorColors.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text((if (l.who == "ben") "You: " else "Sarah: ") + com.pulsepointlabs.sarahmonitor.session.PlayByPlay.shown(l.text).replace('\n', ' '),
                            color = MonitorColors.label, fontSize = 14.sp, maxLines = 2)
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close", tint = MonitorColors.text) }
                }
                Spacer(Modifier.height(8.dp))
                vitals?.let { v ->
                    @OptIn(ExperimentalLayoutApi::class)
                    val tiles = MomentChips.of(v).filter { it.name != "Moving" } +
                        listOfNotNull(v.breath?.let { VitalChip("Breathing", "%.0f".format(Locale.US, it), 0.0, false, null) })
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        tiles.forEach { Tile(it, Modifier.weight(1f)) }
                    }
                    val note = listOfNotNull("Moving".takeIf { v.moving }, if (v.source == "live") "as it was on screen when this was said" else "from the strap's minute record")
                    Text(note.joinToString(" · ").replaceFirstChar { it.uppercase() } + ". Tap a graph for the readings at any moment.",
                        color = MonitorColors.dim, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                }
                Spacer(Modifier.height(8.dp))
                val m = minutes
                when {
                    m == null -> Text("Loading…", color = MonitorColors.label, fontSize = 15.sp)
                    m.isEmpty() -> Text("The strap wasn't recording around this time.", color = MonitorColors.label, fontSize = 15.sp)
                    else -> {
                        val s = remember(m) { MomentSeries.of(m) }
                        val marker = listOf(ChartMarker(l.t, ClimaxPink, true, label = if (l.who == "ben") "You said this" else "Sarah said this"))
                        val zoom: (Double, Long) -> Unit = { f, a -> viewport = viewport.zoomed(f, a, l.t - span, l.t + span) }
                        val h = if (wide) 150.dp else 130.dp
                        @Composable fun chart(title: String, unit: String, series: List<ReviewSeries>, mod: Modifier, min: Double = 10.0) =
                            ReviewChart(title, unit, series, viewport, marker, cursor, { cursor = it }, zoom, h, mod, minSpan = min,
                                onZoomOut = { viewport = Viewport(l.t - span, l.t + span) }, unitFor = { if (unit.startsWith("0")) "" else unit })
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (wide) {
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    chart("Heart rate", "bpm", listOf(s.hrLow, s.hrHigh, s.hr), Modifier.weight(1f), 20.0)
                                    chart("Stress", "0–100", listOf(s.stress), Modifier.weight(1f))
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    chart("HRV (RMSSD)", "ms", listOf(s.rmssd), Modifier.weight(1f))
                                    chart("Breathing", "/min", listOf(s.breath), Modifier.weight(1f))
                                }
                                chart("Movement", "mg", listOf(s.motion), Modifier.fillMaxWidth(), 30.0)
                            } else {
                                chart("Heart rate", "bpm", listOf(s.hrLow, s.hrHigh, s.hr), Modifier.fillMaxWidth(), 20.0)
                                chart("Stress", "0–100", listOf(s.stress), Modifier.fillMaxWidth())
                                chart("HRV (RMSSD)", "ms", listOf(s.rmssd), Modifier.fillMaxWidth())
                                chart("Breathing", "/min", listOf(s.breath), Modifier.fillMaxWidth())
                                chart("Movement", "mg", listOf(s.motion), Modifier.fillMaxWidth(), 30.0)
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                }
            }
        }
    }
}

/** A bigger chip for the moment view's header. */
@Composable
private fun Tile(c: VitalChip, modifier: Modifier) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier.background(MonitorColors.panel, shape).border(1.dp, MonitorColors.label.copy(alpha = 0.18f), shape).padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        val unit = when (c.name) { "HRV" -> " ms"; "Pelvic" -> " mmHg"; "Breathing" -> " /min"; else -> "" }
        Text(c.name.uppercase() + unit, color = MonitorColors.label, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (c.value.isNotEmpty()) Text(c.value.removeSuffix(" ms").removeSuffix(" mmHg"), color = trendColor(if (c.invert) -c.trend else c.trend), fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            if (kotlin.math.abs(c.trend) >= 0.15) TrendArrows(c.trend, Modifier.size(width = 12.dp, height = 20.dp), invert = c.invert)
        }
        c.word?.let { w ->
            val col = levelColor(w.level)
            Text(w.text, color = col, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.background(col.copy(alpha = 0.16f), RoundedCornerShape(50)).padding(horizontal = 8.dp))
        }
    }
}
