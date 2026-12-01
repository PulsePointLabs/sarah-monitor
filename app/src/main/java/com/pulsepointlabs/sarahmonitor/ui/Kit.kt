package com.pulsepointlabs.sarahmonitor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * The app's small shared pieces, so every screen looks like one app: count pills, status badges, stat tiles with an
 * optional trend, segmented tabs (a rich dropdown on narrow screens) and buttons colored by what they do.
 */

/** A small rounded count ("13") in its color: next to a tab label, a section title, a filter. */
@Composable
fun CountPill(n: Int, color: Color, filled: Boolean = false) {
    Text(
        "$n", color = if (filled) MonitorColors.background else color, fontSize = 13.sp, fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.Monospace, maxLines = 1,
        modifier = Modifier.background(if (filled) color else color.copy(alpha = 0.16f), RoundedCornerShape(10.dp))
            .padding(horizontal = 7.dp, vertical = 1.dp)
    )
}

/** A label like "Standard", "Excellent", "2 min", "Tue Dec 1": colored, rounded, never plain text. */
@Composable
fun Badge(text: String, color: Color, modifier: Modifier = Modifier, strong: Boolean = false) {
    Text(
        text, color = if (strong) MonitorColors.background else color, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.background(if (strong) color else color.copy(alpha = 0.15f), RoundedCornerShape(6.dp))
            .border(1.dp, color.copy(alpha = if (strong) 1f else 0.35f), RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 2.dp)
    )
}

/** What a button does, which sets its color (so a button always looks like a button, and like what it does). */
enum class Intent(val color: Color) {
    Primary(MonitorColors.pelvic), Go(MonitorColors.good), Caution(MonitorColors.warn), Danger(MonitorColors.alarm), Quiet(MonitorColors.label)
}

/** A button: filled for the main action, outlined for the rest, in the color of what it does. */
@Composable
fun ActionButton(label: String, intent: Intent = Intent.Primary, modifier: Modifier = Modifier, filled: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val c = if (enabled) intent.color else MonitorColors.dim
    Text(
        label, color = if (filled) MonitorColors.background else c, fontSize = 14.sp, fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center, maxLines = 1, softWrap = false,
        modifier = modifier.heightIn(min = 36.dp)
            .background(if (filled) c else c.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
            .border(1.dp, c.copy(alpha = if (filled) 1f else 0.7f), RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
    )
}

/**
 * A reading as a tile: the label on top, the value centered and big in its color with its unit, an optional status
 * badge or change line, and a small trend when there are at least two points.
 */
@Composable
fun StatTile(
    label: String, value: String, color: Color, modifier: Modifier = Modifier, unit: String = "",
    status: Pair<String, Color>? = null, sub: Pair<String, Color>? = null, trend: List<Double> = emptyList(),
    selected: Boolean = false, onClick: (() -> Unit)? = null
) {
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier
            .background(color.copy(alpha = if (selected) 0.16f else 0.07f), shape)
            .border(1.dp, color.copy(alpha = if (selected) 0.9f else 0.28f), shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(label, color = MonitorColors.label, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, color = color, fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
            if (unit.isNotBlank()) Text(" $unit", color = MonitorColors.label, fontSize = 13.sp, maxLines = 1, modifier = Modifier.padding(bottom = 2.dp))
        }
        status?.let { (t, c) -> Badge(t, c) }
        sub?.let { (t, c) -> Text(t, color = c, fontSize = 13.sp, maxLines = 1, textAlign = TextAlign.Center) }
        if (trend.size >= 2) Sparkline(trend, color, Modifier.fillMaxWidth().height(26.dp))
    }
}

/** A tiny smooth trend line, scaled to its own range. */
@Composable
fun Sparkline(values: List<Double>, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        if (values.size < 2) return@Canvas
        val lo = values.min(); val hi = values.max()
        val span = (hi - lo).takeIf { it > 1e-9 } ?: 1.0
        val p = Path()
        values.forEachIndexed { i, v ->
            val x = i.toFloat() / (values.size - 1) * size.width
            val y = size.height - 2f - ((v - lo) / span).toFloat() * (size.height - 4f)
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        drawPath(p, color, style = Stroke(1.8f * density, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val last = values.last()
        drawCircle(color, 2.6f * density, androidx.compose.ui.geometry.Offset(size.width, size.height - 2f - ((last - lo) / span).toFloat() * (size.height - 4f)))
    }
}

/** One choice in [SegmentTabs]. */
data class Segment(val key: String, val label: String, val color: Color, val count: Int? = null)

/**
 * Tabs with a count pill each. Wide: one row of tabs filling the width. Narrow: a dropdown that shows the current
 * choice (color, label, count) and opens to the full list, so nothing is crushed.
 */
@Composable
fun SegmentTabs(segments: List<Segment>, selected: String, modifier: Modifier = Modifier, onSelect: (String) -> Unit) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // Each tab gets room for its own label and count (so "Sarah heard" isn't cut to "Sarah hea…"); a dropdown only
        // when they can't all fit on one line.
        val need = segments.map { tabWidthDp(it) }
        if (need.sum() + 6f * (segments.size - 1) <= maxWidth.value) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            segments.forEachIndexed { i, s -> SegmentTab(s, s.key == selected, Modifier.weight(need[i])) { onSelect(s.key) } }
        } else {
            var open by remember { mutableStateOf(false) }
            val cur = segments.firstOrNull { it.key == selected } ?: segments.first()
            Box {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 40.dp)
                        .background(cur.color.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                        .border(1.dp, cur.color.copy(alpha = 0.8f), RoundedCornerShape(10.dp))
                        .clickable { open = true }.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(Modifier.size(10.dp).background(cur.color, CircleShape))
                    Text(cur.label, color = cur.color, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1)
                    cur.count?.let { CountPill(it, cur.color) }
                    Text("▾", color = cur.color, fontSize = 15.sp)
                }
                DropdownMenu(open, { open = false }, containerColor = MonitorColors.panel) {
                    segments.forEach { s ->
                        DropdownMenuItem(
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Box(Modifier.size(10.dp).background(s.color, CircleShape))
                                    Text(s.label, color = if (s.key == selected) s.color else MonitorColors.text, fontSize = 15.sp,
                                        fontWeight = if (s.key == selected) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.width(150.dp))
                                    s.count?.let { CountPill(it, s.color) }
                                }
                            },
                            onClick = { open = false; onSelect(s.key) }
                        )
                    }
                }
            }
        }
    }
}

/** Roughly how wide a tab needs to be: its label at 14sp bold, its count pill, and padding. */
internal fun tabWidthDp(s: Segment): Float = s.label.length * 8f + (if (s.count != null) 22f + 8f * s.count.toString().length else 0f) + 24f

@Composable
private fun SegmentTab(s: Segment, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.heightIn(min = 38.dp)
            .background(if (on) s.color.copy(alpha = 0.22f) else s.color.copy(alpha = 0.06f), RoundedCornerShape(10.dp))
            .border(1.dp, s.color.copy(alpha = if (on) 0.95f else 0.3f), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
    ) {
        Text(s.label, color = if (on) MonitorColors.text else s.color, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        s.count?.let { CountPill(it, s.color, filled = on) }
    }
}

/** A panel with a colored title bar (accent stripe, title, optional count and right-side content). */
@Composable
fun TitledPanel(
    title: String, color: Color, modifier: Modifier = Modifier, count: Int? = null,
    trailing: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier.fillMaxWidth().background(MonitorColors.panel, shape).border(1.dp, color.copy(alpha = 0.32f), shape).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(width = 4.dp, height = 16.dp).background(color, RoundedCornerShape(2.dp)))
            Text(title, color = color, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
            count?.let { CountPill(it, color) }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { trailing() }
        }
        content()
    }
}

/** Tiles in even rows that fill the width (no tile stranded alone on the last row). */
@Composable
fun TileGrid(count: Int, modifier: Modifier = Modifier, minTileDp: Float = 120f, gap: androidx.compose.ui.unit.Dp = 8.dp, tile: @Composable (index: Int, modifier: Modifier) -> Unit) {
    if (count <= 0) return
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val maxCols = (maxWidth.value / minTileDp).toInt().coerceIn(1, 8)
        val rows = (count + maxCols - 1) / maxCols
        val cols = (count + rows - 1) / rows
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            (0 until count).chunked(cols).forEach { row ->
                Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    // A short last row stretches across: no dead gap at the end of the grid.
                    row.forEach { i -> tile(i, Modifier.weight(1f).fillMaxHeight()) }
                }
            }
        }
    }
}

