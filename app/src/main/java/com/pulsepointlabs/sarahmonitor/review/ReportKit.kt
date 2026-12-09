package com.pulsepointlabs.sarahmonitor.review

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsepointlabs.sarahmonitor.session.ReportWords
import com.pulsepointlabs.sarahmonitor.ui.ActionButton
import com.pulsepointlabs.sarahmonitor.ui.Intent
import com.pulsepointlabs.sarahmonitor.ui.MonitorColors

/** A label and its value as one chip ("Method · Hand", "HR · 112"): the report's way of showing a fact. */
@Composable
fun FactChip(label: String?, value: String, color: Color, modifier: Modifier = Modifier) {
    Row(
        modifier.background(color.copy(alpha = 0.12f), RoundedCornerShape(8.dp)).border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (!label.isNullOrBlank()) Text("$label  ", color = MonitorColors.label, fontSize = 12.sp, maxLines = 1)
        Text(value, color = color, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Chips that wrap, evenly spaced. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChipRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}

/** Label / value rows in two columns (details, quality): never a run of dot-joined text. */
@Composable
fun LabelValueRows(rows: List<Pair<String, String>>, valueColor: Color = MonitorColors.text) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        rows.forEach { (k, v) ->
            Row(verticalAlignment = Alignment.Top) {
                Text(k, color = MonitorColors.label, fontSize = 13.sp, modifier = Modifier.weight(0.42f))
                Text(v, color = valueColor, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.58f))
            }
        }
    }
}

/** One graph in a [ReportChartStack]. */
class ReportChartRow(
    val title: String,
    val unit: String,
    val series: List<ReviewSeries>,
    val height: Dp = 130.dp,
    val minSpan: Double = 10.0,
    val decimals: Int = 0,
    val fixedBounds: Pair<Double, Double>? = null,
    val refLines: List<Pair<Double, String>> = emptyList(),
    val unitFor: ((ReviewSeries) -> String)? = null
)

/**
 * The report's charts: the same graph as Telemetry ([ReviewChart]), stacked on one shared view, cursor and tooltip.
 * Tap for readings (and what was happening), drag or long-press and drag to zoom into a stretch, pinch, double-tap to
 * step back out. Events are tappable bands; the report's own spans (builds, climax stages) are named bands. The view
 * starts on [initial]; "Whole session" and "Open in Telemetry" go further.
 */
@Composable
fun ReportChartStack(
    key: Any,
    rows: List<ReportChartRow>,
    sessionStart: Long,
    sessionEnd: Long,
    initial: Viewport,
    markers: List<ChartMarker>,
    bands: List<ChartBand> = emptyList(),
    describe: (Long) -> List<TipLine> = { emptyList() },
    onOpenTelemetry: ((Long) -> Unit)? = null
) {
    val fullStart = sessionStart
    val fullEnd = maxOf(sessionEnd, sessionStart + 60_000L)
    val start = initial.clampTo(fullStart, fullEnd)
    var view by remember(key) { mutableStateOf(start) }
    val back = remember(key) { mutableStateListOf<Viewport>() }
    var cursor by remember(key) { mutableStateOf<Long?>(null) }
    var tipsOn by remember(key) { mutableStateOf(true) }
    var picked by remember(key) { mutableStateOf<String?>(null) }
    fun setView(v: Viewport) {
        val nv = v.clampTo(fullStart, fullEnd)
        if (nv != view) { back.add(view); if (back.size > 20) back.removeAt(0) }
        view = nv
        cursor?.let { if (!nv.shows(it)) cursor = null }
    }
    fun stepBack() { view = if (back.isNotEmpty()) back.removeAt(back.lastIndex) else start }
    val shownMarkers = markers.map { it.copy(selected = it.id != null && it.id == picked) }
    val isolateAt: (Long) -> (() -> Unit)? = { t ->
        val m = markers.firstOrNull { kotlin.math.abs(it.timestampMs - t) <= maxOf(3_000L, view.spanMs / 80) || (it.endMs != null && t in it.timestampMs..it.endMs) }
        val b = bands.filter { t in it.startMs..it.endMs }.minByOrNull { it.endMs - it.startMs }
        val range = m?.let { it.timestampMs to (it.endMs ?: it.timestampMs) } ?: b?.let { it.startMs to it.endMs }
        range?.let { (a, z) ->
            val target = Viewport.isolate(a, z, fullStart, fullEnd).let { if (z - a < 20_000L) Viewport.selection(a - 15_000L, z + 15_000L, fullStart, fullEnd) ?: it else it }
            if (kotlin.math.abs(target.spanMs - view.spanMs) < 2_000L && view.shows(a, z)) null else ({ setView(target) })
        }
    }
    CompositionLocalProvider(LocalSessionStart provides sessionStart) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ChipRow {
                FactChip("Showing", ReportWords.dur(view.spanMs), MonitorColors.sdnn)
                FactChip(null, ReportWords.clockS(view.startMs) + " to " + ReportWords.clockS(view.endMs), MonitorColors.label)
            }
            ChipRow {
                if (back.isNotEmpty()) ActionButton("Back", Intent.Quiet) { stepBack() }
                if (view != start) ActionButton("Reset", Intent.Quiet) { back.clear(); view = start }
                if (view.spanMs < fullEnd - fullStart - 1_000L) ActionButton("Whole session", Intent.Quiet) { setView(Viewport(fullStart, fullEnd)) }
                onOpenTelemetry?.let { open -> ActionButton("Open in Telemetry", Intent.Primary) { open(cursor ?: (view.startMs + view.endMs) / 2) } }
            }
            rows.forEach { r ->
                ReviewChart(
                    r.title, r.unit, r.series, view, shownMarkers, cursor,
                    onCursor = { cursor = it; picked = null; tipsOn = true },
                    onZoom = { f, anchor -> view = view.zoomed(f, anchor, fullStart, fullEnd) },
                    height = r.height, minSpan = r.minSpan, decimals = r.decimals, fixedBounds = r.fixedBounds, refLines = r.refLines,
                    bands = bands, describe = describe, tipsOn = tipsOn, onCloseTips = { tipsOn = false },
                    onMarkerTap = { m -> picked = m.id; cursor = m.timestampMs; tipsOn = true },
                    onBandTap = { _, t -> cursor = t; picked = null; tipsOn = true },
                    onSelectRange = { a, b -> Viewport.selection(a, b, fullStart, fullEnd)?.let { setView(it) } },
                    onZoomOut = { stepBack() },
                    isolateAt = isolateAt,
                    unitFor = r.unitFor ?: { _: ReviewSeries -> r.unit.takeIf { u -> u.length <= 6 } ?: "" }
                )
            }
            Text(
                "Tap for readings. Drag sideways (or long-press and drag) over a stretch to zoom in, pinch to zoom, double-tap to step back.",
                color = MonitorColors.dim, fontSize = 12.sp, lineHeight = 16.sp
            )
        }
    }
}

/** A section heading inside a card. */
@Composable
fun SubHeading(text: String, color: Color = MonitorColors.label) {
    Text(text, color = color, fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Default, modifier = Modifier.padding(top = 2.dp))
}
