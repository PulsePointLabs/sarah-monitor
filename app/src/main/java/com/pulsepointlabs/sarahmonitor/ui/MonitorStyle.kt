package com.pulsepointlabs.sarahmonitor.ui

import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.text.drawText
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.animation.togetherWith
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Bedside-monitor palette from the SarahVS telemetry monitor, plus pressure, BP and glucose colors. */
object MonitorColors {
    val background = Color(0xFF02060B)
    val panel = Color(0xFF07111A)
    val panelBorder = Color(0xFF16283A)
    val gridMinor = Color(0xFF0B1E17)
    val gridMajor = Color(0xFF123526)
    val trendGrid = Color(0xFF13202E)
    val label = Color(0xFF8CA3B8)
    val dim = Color(0xFF5B6E80)
    val text = Color(0xFFE6EEF5)
    val hr = Color(0xFF34E37E)
    val ecg = Color(0xFF3CFF8F)
    val rmssd = Color(0xFFFFD43B)
    val sdnn = Color(0xFF38C8FF)
    val pnn50 = Color(0xFFE38BFF)
    val load = Color(0xFFFF9F43)
    val pelvic = Color(0xFF55E4CE)
    val bp = Color(0xFFFF6B8B)
    val bpDia = Color(0xFFFFA8BA)
    val glucose = Color(0xFFB794FF)
    val alarm = Color(0xFFFF4D5E)
    val warn = Color(0xFFFFC53D)
    val good = Color(0xFF4ADE80)
}

/** Text never gets smaller than this, however small a card is made. */
val MinTextSp = 11f

/**
 * How much bigger than its "design size" a card currently is. Text and spacing follow it, so a card that is
 * made larger fills the space with bigger readings, and a small card stays compact but readable.
 */
data class CardScale(val factor: Float, val widthDp: Float, val heightDp: Float) {
    fun sp(base: Float): TextUnit = max(MinTextSp, base * factor).sp
    fun dp(base: Float): Dp = (base * factor.coerceIn(0.6f, 2.2f)).dp
    val compact: Boolean get() = heightDp < 150f || widthDp < 220f
    val roomy: Boolean get() = heightDp >= 260f && widthDp >= 300f
}

val LocalCardScale = compositionLocalOf { CardScale(1f, 300f, 200f) }

/** Measures the space a card has and provides a [CardScale] for its content. */
@Composable
fun ScaledCard(
    designWidthDp: Float,
    designHeightDp: Float,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    BoxWithConstraints(modifier) {
        val w = maxWidth.value
        val h = maxHeight.value
        val factor = sqrt((w / designWidthDp) * (h / designHeightDp)).coerceIn(0.55f, 3.2f)
        // Don't let one long axis blow text past what the short axis can hold.
        val bounded = min(factor, min(w / designWidthDp, h / designHeightDp) * 1.35f).coerceAtLeast(0.55f)
        CompositionLocalProvider(LocalCardScale provides CardScale(bounded, w, h)) { content() }
    }
}

/** Panel chrome: identity-tinted gradient, thin border, tight padding. */
@Composable
fun MonitorPanel(
    identity: Color,
    modifier: Modifier = Modifier,
    alarm: Boolean = false,
    content: @Composable () -> Unit
) {
    val shape = RoundedCornerShape(10.dp)
    // Overlays can make the card background see-through while the readings stay solid.
    val a = LocalPanelAlpha.current
    Box(
        modifier
            // Solid base first, so 100% opacity is truly opaque; the identity tint sits on top.
            .background(MonitorColors.background.copy(alpha = a), shape)
            .background(
                androidx.compose.ui.graphics.Brush.verticalGradient(
                    listOf(
                        if (alarm) MonitorColors.alarm.copy(alpha = 0.28f * a) else identity.copy(alpha = 0.10f * a),
                        MonitorColors.panel.copy(alpha = a)
                    )
                ),
                shape
            )
            .border(if (alarm) 2.dp else 1.dp, if (alarm) MonitorColors.alarm else identity.copy(alpha = 0.35f * maxOf(a, 0.4f)), shape)
    ) { content() }
}

/** Card background opacity (1 = solid). Set by overlays. */
val LocalPanelAlpha = compositionLocalOf { 1f }

@Composable
fun CardTitle(label: String, color: Color, unit: String = "", modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    val s = LocalCardScale.current
    if (LocalOverlayMode.current) {
        // Overlays: one bold label in the reading's live color (glowing slightly), unit as a small tag, room
        // on the right for the close button.
        val shown by androidx.compose.animation.animateColorAsState(color, androidx.compose.animation.core.tween(400), label = "title-color")
        Row(modifier.padding(end = 40.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(width = 4.dp, height = s.dp(16f)).background(shown, RoundedCornerShape(2.dp)))
            Text(
                label.uppercase(),
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                style = TextStyle(
                    color = shown, fontSize = min(16f, max(12f, 11f * s.factor)).sp, fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 1.2.sp, shadow = Shadow(shown.copy(alpha = 0.55f), Offset.Zero, blurRadius = 10f)
                )
            )
            // 0.60: whole or not at all. A narrow card (picture-in-picture) chopped "mmHg" down to one letter.
            if (unit.isNotBlank()) Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { FitOrHide { UnitTag(unit, shown) } }
        }
        return
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(width = 4.dp, height = s.dp(15f)).background(color, RoundedCornerShape(2.dp)))
        // The title always gets its full width; status text on the right gives way (ellipsis) instead.
        Text(label, color = color, fontSize = s.sp(14f), fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
        // Status on the right is shown whole or not at all: never a chopped "Conn…".
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            FitOrHide {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CompositionLocalProvider(androidx.compose.material3.LocalTextStyle provides androidx.compose.material3.LocalTextStyle.current.copy(textAlign = androidx.compose.ui.text.style.TextAlign.End)) { trailing() }
                }
            }
        }
        if (unit.isNotBlank()) UnitTag(unit, color)
    }
}

@Composable
fun UnitTag(unit: String, color: Color) {
    val s = LocalCardScale.current
    Text(
        unit,
        color = color,
        fontSize = s.sp(11f),
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        modifier = Modifier
            .background(color.copy(alpha = 0.14f), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 1.dp)
    )
}

@Composable
fun StatChip(
    label: String, value: String, accent: Color = MonitorColors.text, tint: Color? = null, trend: Double? = null,
    /** The widest value this chip can show: its slot is always this wide, so the chip never changes size. */
    reserve: String = "000"
) {
    val s = LocalCardScale.current
    // tint: the chip's background takes the value's color (green low → red high).
    val bg by androidx.compose.animation.animateColorAsState(tint?.copy(alpha = 0.26f) ?: Color(0x1FFFFFFF), androidx.compose.animation.core.tween(500), label = "chip-bg")
    val chrome = Modifier
        .background(bg, RoundedCornerShape(6.dp))
        .border(1.dp, tint?.copy(alpha = 0.6f) ?: Color(0x1AFFFFFF), RoundedCornerShape(6.dp))
    val labelColor = if (tint != null) MonitorColors.text.copy(alpha = 0.75f) else MonitorColors.label
    val valueColor = if (tint != null) MonitorColors.text else accent
    // Never shrink text to fit: narrow chips put the label above the value instead (see ChipGrid).
    // The value and its arrows sit in a slot sized for [reserve] (monospace, so that's the widest it gets) and the
    // arrow slot is always there when the chip has a trend: "--", a short number or a long one never resizes it.
    // The arrows are as tall as the value's digits and sit right after them, centered on the same line.
    val valueSize = s.sp(13f)
    val valueStyle = TextStyle(fontSize = valueSize, lineHeight = valueSize, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
    val arrowH = with(LocalDensity.current) { (valueSize * 0.78f).toDp() }
    val arrowMod = Modifier.padding(start = 2.dp).size(arrowH * 0.6f, arrowH)
    val slot: @Composable () -> Unit = {
        Box(contentAlignment = Alignment.Center) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (reserve.length >= value.length) reserve else value, color = Color.Transparent, maxLines = 1, softWrap = false, style = valueStyle)
                if (trend != null) Spacer(arrowMod)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(value, color = valueColor, maxLines = 1, softWrap = false, style = valueStyle)
                if (trend != null) TrendArrows(trend, arrowMod)
            }
        }
    }
    if (LocalChipStacked.current) {
        androidx.compose.foundation.layout.Column(
            chrome.padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(label, color = labelColor, fontSize = s.sp(11f), maxLines = 1, softWrap = false, lineHeight = s.sp(12f))
            slot()
        }
    } else {
        Row(
            chrome.padding(horizontal = s.dp(6f), vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)
        ) {
            Text(label, color = labelColor, fontSize = s.sp(11f), maxLines = 1, softWrap = false)
            slot()
        }
    }
}

/**
 * Blue → green → yellow → red for a trend from -1 (falling) through 0 (steady) to +1 (rising).
 */
fun trendColor(trend: Double): Color {
    val stops = listOf(
        -1.0 to Color(0xFF38BDF8),
        -0.5 to Color(0xFF2DD4BF),
        0.0 to Color(0xFF4ADE80),
        0.5 to Color(0xFFFACC15),
        1.0 to Color(0xFFF87171)
    )
    val t = trend.coerceIn(-1.0, 1.0)
    for (i in 0 until stops.size - 1) {
        val (a, ca) = stops[i]
        val (b, cb) = stops[i + 1]
        if (t <= b) return androidx.compose.ui.graphics.lerp(ca, cb, ((t - a) / (b - a)).toFloat())
    }
    return stops.last().second
}

/**
 * The big glowing reading, fitted to the space it has and centred. Its size comes from [maxChars] (the widest
 * value this metric can show), not the current text, and the trend line always has its slot reserved — so
 * nothing jumps or shifts when digits change or the trend appears.
 */
@Composable
fun BigReading(
    value: String,
    color: Color,
    modifier: Modifier = Modifier,
    maxChars: Int = value.length,
    trend: List<Double>? = null,
    trendColor: Color = color,
    /** -1…+1 trend strength for the arrow stack (null = no arrows, no slot). */
    trendStrength: Double? = null,
    leading: (@Composable (sizeDp: Float) -> Unit)? = null,
    maxSizeDp: Float = 260f,
    /** Color for a value on the trend line (the metric's own bands), so rises and falls show at a glance. */
    band: ((Double) -> Color)? = null
) {
    // One rule on every card and overlay: a live number with a trend takes the trend's color (blue falling, green
    // steady, yellow then red rising), the way the heart-rate overlay does. Placeholders ("--") stay dim.
    val color = if (trendStrength != null && value.any { it.isDigit() }) com.pulsepointlabs.sarahmonitor.ui.trendColor(trendStrength) else color
    // Overlays always use the chart layout (an empty grid until there's history) so nothing re-lays out when the
    // trend fills in or drops out.
    if (LocalOverlayMode.current && trend != null) {
        OverlayReading(value, color, modifier, maxChars, trend, trendColor, trendStrength, leading, maxSizeDp, band)
        return
    }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val chars = max(maxChars, value.length).coerceAtLeast(2)
        val leadingEm = if (leading != null) 0.8f else 0f
        val arrowEm = if (trendStrength != null) 0.5f else 0f
        val textEm = chars * 0.6f + 0.1f
        // Two ways to place the trend line: beside the number, or underneath it. Use whichever lets the
        // number be bigger. The choice depends only on the box size, so it doesn't flip as values change.
        val besideSize = min(maxWidth.value / (textEm + leadingEm + arrowEm + (if (trend != null) 1.2f else 0f) + 0.05f), maxHeight.value * 0.9f)
        val belowSize = if (trend == null) 0f else min(maxWidth.value / (textEm + leadingEm + arrowEm + 0.05f), maxHeight.value * 0.9f / 1.4f)
        val below = trend != null && belowSize > besideSize * 1.15f
        // Never bigger than the box (it would spill onto the chips), never below readable unless the box is.
        // Capped by the card's width too, so one tall card doesn't get a giant number next to its neighbors.
        val cap = min(maxSizeDp, LocalCardScale.current.widthDp * 0.3f)
        val sizeDp = min(if (below) belowSize else besideSize, cap).coerceAtLeast(min(MinTextSp + 6f, maxHeight.value * 0.9f))
        val fontSize = with(LocalDensity.current) { sizeDp.dp.toSp() }
        val shown by androidx.compose.animation.animateColorAsState(color, androidx.compose.animation.core.tween(400), label = "reading-color")
        val number: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (leading != null) {
                    Box(Modifier.size((sizeDp * leadingEm).dp, sizeDp.dp), contentAlignment = Alignment.Center) { leading(sizeDp * 0.62f) }
                }
                // Fixed-width slot; new values cross-fade in place so nothing jumps.
                androidx.compose.animation.AnimatedContent(
                    targetState = value,
                    transitionSpec = {
                        (androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(180)) togetherWith
                            androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(180)))
                            .using(androidx.compose.animation.SizeTransform(clip = false))
                    },
                    modifier = Modifier.width((sizeDp * textEm).dp),
                    contentAlignment = Alignment.Center,
                    label = "reading"
                ) { v ->
                    Text(
                        v,
                        color = shown,
                        maxLines = 1,
                        softWrap = false,
                        // Let the glow spill past the glyph box instead of being cut off square.
                        overflow = androidx.compose.ui.text.style.TextOverflow.Visible,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.width((sizeDp * textEm).dp),
                        style = TextStyle(
                            fontSize = fontSize,
                            lineHeight = fontSize,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            shadow = Shadow(shown.copy(alpha = 0.7f), Offset.Zero, blurRadius = 26f)
                        )
                    )
                }
                if (trendStrength != null) {
                    TrendArrows(trendStrength, Modifier.padding(start = (sizeDp * 0.08f).dp).size((sizeDp * arrowEm).dp, (sizeDp * 0.82f).dp))
                }
            }
        }
        if (below) {
            androidx.compose.foundation.layout.Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { number() }
                TrendLine(trend!!, trendColor, Modifier.fillMaxWidth().weight(1f).padding(top = (sizeDp * 0.06f).dp), band)
            }
        } else if (trend != null) {
            // Number on the left, the trend taking all the room to its right.
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                number()
                TrendLine(trend, trendColor, Modifier.weight(1f).fillMaxHeight(0.86f).padding(start = (sizeDp * 0.15f).dp), band)
            }
        } else {
            number()
        }
    }
}

/**
 * Up to three stacked chevrons: more appear (fading in one by one) the stronger and more sustained the
 * rise or fall, colored on the same blue→red spectrum. Always occupies its slot, so nothing shifts.
 */
@Composable
fun TrendArrows(strength: Double, modifier: Modifier, invert: Boolean = false) {
    val s by androidx.compose.animation.core.animateFloatAsState(strength.toFloat().coerceIn(-1f, 1f), androidx.compose.animation.core.tween(600), label = "trend")
    // [invert]: for a reading where falling is the strained way (HRV), falling arrows warm and rising ones cool.
    androidx.compose.foundation.Canvas(modifier) {
        val mag = kotlin.math.abs(s)
        val up = s > 0
        val w = size.width
        val h = size.height
        val step = h / 3.6f
        val stroke = (w * 0.16f).coerceAtLeast(2f)
        val thresholds = floatArrayOf(0.12f, 0.4f, 0.7f)
        // A chevron is either clearly there or not drawn: one fading in at 10% read as a ghost arrow beside "14".
        val alphas = FloatArray(3) { i -> if (mag < thresholds[i]) 0f else (0.6f + 0.4f * ((mag - thresholds[i]) / 0.15f)).coerceIn(0.6f, 1f) }
        // The visible group (one, two or three chevrons, fading in) is centered on the number's middle line.
        val shown = alphas.sum()
        val span = (shown - 1f).coerceAtLeast(0f) * step
        // Steady: nothing. (A flat dash beside a number reads as a minus sign: "119-".)
        for (i in 0 until 3) {
            val a = alphas[i]
            if (a <= 0f) continue
            // Rising chevrons stack upward, falling ones downward.
            val cy = if (up) h / 2f + span / 2f - i * step else h / 2f - span / 2f + i * step
            val dy = step * 0.42f * (if (up) -1f else 1f)
            val path = androidx.compose.ui.graphics.Path().apply {
                moveTo(w * 0.1f, cy - dy / 2)
                lineTo(w * 0.5f, cy + dy / 2)
                lineTo(w * 0.9f, cy - dy / 2)
            }
            // 0.64: each chevron a step further along the gradient (a mild rise reads yellow, a hard one red at the tip).
            val c = trendColor((if (invert) -s.toDouble() else s.toDouble()) * (0.45 + 0.275 * i))
            drawPath(path, c.copy(alpha = a), style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
        }
    }
}

/** True inside floating overlays: cards drop chrome and padding so the readings use all the space. */
val LocalOverlayMode = compositionLocalOf { false }

/** Small trend line (last ~2 minutes). Draws nothing until there are a few points, but always keeps its space. */
@Composable
fun TrendLine(values: List<Double>, color: Color, modifier: Modifier, band: ((Double) -> Color)? = null) {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    androidx.compose.foundation.Canvas(modifier) {
        // Faint grid always (so an empty graph still reads as a graph): 3 rows, 4 columns.
        val grid = Color.White.copy(alpha = 0.07f)
        for (k in 1..3) { val y = size.height * k / 4f; drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f) }
        for (k in 1..4) { val x = size.width * k / 5f; drawLine(grid, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f) }
        if (values.size < 3) return@Canvas
        val lo = values.min()
        val hi = values.max()
        val span = if (hi - lo < 1e-6) 1.0 else hi - lo
        val pad = size.height * 0.12f
        fun yOf(v: Double) = size.height - pad - ((v - lo) / span).toFloat() * (size.height - 2 * pad)
        drawSmoothTrend(values, 0f, size.width, ::yOf, color, band, lo - span * 0.12, hi + span * 0.12, fill = true)
        // Top and bottom values, when the graph is tall enough to read them.
        if (size.height > 44 * density && size.width > 90 * density) {
            val style = TextStyle(color = MonitorColors.label, fontSize = (11f).sp, fontFamily = FontFamily.Monospace)
            fun label(v: Double) = if (span < 10) "%.1f".format(v) else "%.0f".format(v)
            drawText(measurer, label(hi), Offset(2f, 0f), style)
            val lowText = measurer.measure(label(lo), style)
            drawText(lowText, topLeft = Offset(2f, size.height - lowText.size.height))
        }
    }
}

/** Light smoothing so a trend reads as a curve, not a saw blade (the newest point stays exact). */
fun smoothValues(values: List<Double>, window: Int = 5): List<Double> {
    if (values.size < window) return values
    val half = window / 2
    return values.indices.map { i ->
        if (i == values.lastIndex) values[i]
        else values.subList((i - half).coerceAtLeast(0), (i + half + 1).coerceAtMost(values.size)).average()
    }
}

/**
 * Draws a trend as a smooth curve. With [band], the line (and a soft fill under it) take the metric's own colors by
 * value — a vertical gradient through the band colors, so a climb from green into yellow or red shows exactly where
 * it happens. [topValue]/[bottomValue] are the values at the top and bottom of the drawing area.
 */
fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSmoothTrend(
    raw: List<Double>, left: Float, width: Float, yOf: (Double) -> Float, color: Color, band: ((Double) -> Color)?,
    bottomValue: Double, topValue: Double, fill: Boolean
) {
    val values = smoothValues(raw)
    if (values.size < 2) return
    val pts = values.mapIndexed { i, v -> Offset(left + i.toFloat() / (values.size - 1) * width, yOf(v)) }
    val path = androidx.compose.ui.graphics.Path()
    path.moveTo(pts[0].x, pts[0].y)
    for (i in 1 until pts.size) {
        val p = pts[i - 1]; val q = pts[i]
        val mid = Offset((p.x + q.x) / 2f, (p.y + q.y) / 2f)
        if (i == 1) path.lineTo(mid.x, mid.y) else path.quadraticTo(p.x, p.y, mid.x, mid.y)
    }
    path.lineTo(pts.last().x, pts.last().y)
    val top = yOf(topValue)
    val bottom = yOf(bottomValue)
    val brush: androidx.compose.ui.graphics.Brush? = band?.let { b ->
        val n = 24
        val stops = (0..n).map { k ->
            val f = k / n.toFloat()
            f to b(topValue + (bottomValue - topValue) * f)
        }.toTypedArray()
        androidx.compose.ui.graphics.Brush.verticalGradient(*stops, startY = top, endY = bottom)
    }
    if (fill || band != null) {
        val area = androidx.compose.ui.graphics.Path().apply {
            addPath(path)
            lineTo(pts.last().x, size.height); lineTo(pts.first().x, size.height); close()
        }
        // Same colors as the line above it, fading toward the bottom (the heart-rate overlay's look, everywhere).
        val highest = pts.minOf { it.y }
        if (brush != null) drawPath(area, brush, alpha = 0.22f) else drawPath(area, color.copy(alpha = 0.18f))
        drawPath(area, androidx.compose.ui.graphics.Brush.verticalGradient(
            0f to Color.Transparent, 1f to Color(0xCC050A10), startY = highest, endY = size.height
        ))
    }
    val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.2f * density, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round)
    if (brush != null) drawPath(path, brush, style = stroke) else drawPath(path, color, style = stroke)
    val last = pts.last()
    drawCircle(band?.invoke(raw.last()) ?: color, radius = 3f * density, center = last)
}

/** A heart that pulses once per beat at the current RR interval. */
@Composable
fun BeatingHeart(intervalMs: Long?, color: Color, sizeDp: Float) {
    val scale = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(1f) }
    val interval by androidx.compose.runtime.rememberUpdatedState(intervalMs)
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            val i = interval
            if (i == null) { kotlinx.coroutines.delay(500L); continue }
            scale.animateTo(1.28f, androidx.compose.animation.core.tween(90))
            scale.animateTo(1f, androidx.compose.animation.core.tween(160))
            kotlinx.coroutines.delay((i - 250L).coerceAtLeast(60L))
        }
    }
    Text(
        "♥",
        color = if (intervalMs == null) MonitorColors.dim else color,
        fontSize = with(LocalDensity.current) { sizeDp.dp.toSp() },
        modifier = Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value },
        style = TextStyle(shadow = Shadow(color.copy(alpha = 0.6f), Offset.Zero, blurRadius = 18f))
    )
}

fun fmt(value: Double?, decimals: Int = 0): String = value?.let { "%.${decimals}f".format(it).let { t -> if (t.trimStart('-').all { c -> c == '0' || c == '.' }) t.trimStart('-') else t } } ?: "--"

fun loadColor(score: Int?): Color = when {
    score == null -> MonitorColors.dim
    score < 25 -> MonitorColors.good
    score < 50 -> Color(0xFFA3E635)
    score < 75 -> MonitorColors.warn
    else -> MonitorColors.alarm
}

/** What the Load reading is doing right now, in plain words. */
fun loadStatus(r: com.pulsepointlabs.sarahmonitor.hrv.PhysiologicalStressReading): String {
    if (r.score != null) return loadLabel(r.score)
    return when (r.level) {
        com.pulsepointlabs.sarahmonitor.hrv.PhysiologicalStressLevel.EstablishingBaseline ->
            "Learning baseline ${r.baselineWindowsObserved}/${r.baselineWindowsRequired.coerceAtLeast(1)} min"
        com.pulsepointlabs.sarahmonitor.hrv.PhysiologicalStressLevel.Moving -> "Moving · paused"
        com.pulsepointlabs.sarahmonitor.hrv.PhysiologicalStressLevel.PoorSignal -> "Signal too noisy"
        else -> when {
            r.motionSamplesObserved < r.motionSamplesRequired && r.hrSamplesObserved >= r.hrSamplesRequired -> "Waiting for motion data"
            else -> "Collecting (1 min)"
        }
    }
}

/** One-line explanation under the Load reading. */
fun loadDetail(r: com.pulsepointlabs.sarahmonitor.hrv.PhysiologicalStressReading): String = when {
    r.score != null -> "vs your resting baseline · HR ${r.baselineHr?.let { "%.0f".format(it) } ?: "--"}, RMSSD ${r.baselineRmssdMs?.let { "%.0f".format(it) } ?: "--"} ms"
    r.level == com.pulsepointlabs.sarahmonitor.hrv.PhysiologicalStressLevel.EstablishingBaseline -> "Sit still and relaxed for a few minutes; it's saved after that"
    r.level == com.pulsepointlabs.sarahmonitor.hrv.PhysiologicalStressLevel.Moving -> "Load pauses while you're moving"
    r.level == com.pulsepointlabs.sarahmonitor.hrv.PhysiologicalStressLevel.PoorSignal -> "Too many rejected beats; check strap contact"
    r.motionSamplesObserved < r.motionSamplesRequired && r.hrSamplesObserved >= r.hrSamplesRequired -> "H10 motion stream hasn't started"
    else -> "Needs about a minute of H10 data"
}

fun loadLabel(score: Int?): String = when {
    score == null -> "Establishing"
    score < 25 -> "Settled"
    score < 50 -> "Mild"
    score < 75 -> "Elevated"
    else -> "High"
}

/** AHA-style blood pressure category color. */
fun bpColor(systolic: Int, diastolic: Int): Color = when {
    systolic >= 180 || diastolic >= 120 -> MonitorColors.alarm
    systolic >= 140 || diastolic >= 90 -> Color(0xFFFF7A45)
    systolic >= 130 || diastolic >= 80 -> MonitorColors.warn
    systolic >= 120 -> Color(0xFFD9F99D)
    else -> MonitorColors.good
}

fun glucoseColor(mgDl: Double?): Color = when {
    mgDl == null -> MonitorColors.dim
    mgDl < 54 -> MonitorColors.alarm
    mgDl < 70 -> MonitorColors.warn
    mgDl <= 180 -> MonitorColors.glucose
    mgDl <= 250 -> MonitorColors.warn
    else -> MonitorColors.alarm
}

fun agoLabel(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    val s = ((nowMs - timestampMs) / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "just now"
        s < 3600 -> "${s / 60} min ago"
        s < 86_400 -> "${s / 3600} h ${(s % 3600) / 60} min ago"
        else -> "${s / 86_400} d ago"
    }
}


/**
 * Overlay version of [BigReading]: the number gets as much room as it can, and the trend becomes a small chart
 * with a grid and axis numbers (value up the side, last 2 minutes along the bottom), set beside the number on
 * wide overlays and underneath on tall ones — whichever lets the number be bigger.
 */
@Composable
private fun OverlayReading(
    value: String, color: Color, modifier: Modifier, maxChars: Int, trend: List<Double>, trendColor: Color,
    trendStrength: Double?, leading: (@Composable (sizeDp: Float) -> Unit)?, maxSizeDp: Float, band: ((Double) -> Color)?
) {
    BoxWithConstraints(modifier) {
        val chars = max(maxChars, value.length).coerceAtLeast(2)
        val leadingEm = if (leading != null) 0.8f else 0f
        val arrowEm = if (trendStrength != null) 0.42f else 0f
        val textEm = chars * 0.6f + 0.1f
        val numEm = textEm + leadingEm + arrowEm + 0.05f
        val w = maxWidth.value
        val h = maxHeight.value
        // Beside: the number sits at the left using at most 56% of the width (less when the overlay is short);
        // the chart takes everything to its right. Below: the chart takes the bottom 40%.
        val besideSize = min(w * 0.56f / numEm, h * 0.88f)
        val sideChart = w - besideSize * numEm - 8f
        val belowSize = min(w / numEm, h * 0.6f * 0.9f)
        val canBeside = sideChart >= 96f
        val below = !canBeside || belowSize > besideSize * 1.1f
        // Never forced bigger than the space allows (that squeezed the arrows to dots on small overlays).
        val sizeDp = min(if (below) belowSize else besideSize, maxSizeDp).coerceAtLeast(min(MinTextSp + 6f, w / numEm))
        val shown by androidx.compose.animation.animateColorAsState(color, androidx.compose.animation.core.tween(400), label = "ov-reading")
        val number: @Composable (Modifier) -> Unit = { m ->
            Row(m, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = if (below) Arrangement.Center else Arrangement.Start) {
                if (leading != null) Box(Modifier.size((sizeDp * leadingEm).dp, sizeDp.dp), contentAlignment = Alignment.Center) { leading(sizeDp * 0.62f) }
                Text(
                    value, color = shown, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Visible,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.width((sizeDp * textEm).dp),
                    style = TextStyle(
                        fontSize = with(LocalDensity.current) { sizeDp.dp.toSp() }, lineHeight = with(LocalDensity.current) { sizeDp.dp.toSp() },
                        fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, shadow = Shadow(shown.copy(alpha = 0.7f), Offset.Zero, blurRadius = 26f)
                    )
                )
                if (trendStrength != null) TrendArrows(trendStrength, Modifier.size((sizeDp * arrowEm).dp, (sizeDp * 0.82f).dp))
            }
        }
        if (below) {
            androidx.compose.foundation.layout.Column(Modifier.fillMaxSize()) {
                number(Modifier.fillMaxWidth().weight(0.6f))
                TrendAxesChart(trend, trendColor, Modifier.fillMaxWidth().weight(0.4f), band)
            }
        } else {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                number(Modifier.fillMaxHeight().padding(start = 2.dp, end = 6.dp))
                TrendAxesChart(trend, trendColor, Modifier.weight(1f).fillMaxHeight().padding(vertical = 4.dp), band)
            }
        }
    }
}

/** Trend with a light grid: value labels on the left (low / high), time along the bottom (−2m, −1m, now). */
@Composable
fun TrendAxesChart(values: List<Double>, color: Color, modifier: Modifier, band: ((Double) -> Color)? = null) {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val labelStyle = TextStyle(color = MonitorColors.label, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
    androidx.compose.foundation.Canvas(modifier) {
        val showLabels = size.width > 100.dp.toPx() && size.height > 46.dp.toPx()
        val lo0 = values.minOrNull() ?: 0.0
        val hi0 = values.maxOrNull() ?: 1.0
        val pad = max(((hi0 - lo0) * 0.12).toFloat(), 0.5f).toDouble()
        val lo = lo0 - pad
        val hi = hi0 + pad
        val decimals = if (hi - lo < 6) 1 else 0
        val loText = if (values.size < 3) "--" else "%.${decimals}f".format(lo0)
        val hiText = if (values.size < 3) "--" else "%.${decimals}f".format(hi0)
        val left = if (showLabels) max(measurer.measure(loText, labelStyle).size.width, measurer.measure(hiText, labelStyle).size.width) + 6.dp.toPx() else 0f
        val bottom = if (showLabels) measurer.measure("now", labelStyle).size.height + 3.dp.toPx() else 0f
        val pw = size.width - left
        val ph = size.height - bottom
        val grid = MonitorColors.trendGrid
        for (i in 0..2) { val y = ph * i / 2f; drawLine(grid, Offset(left, y), Offset(size.width, y), 1f) }
        for (i in 0..2) { val x = left + pw * i / 2f; drawLine(grid, Offset(x, 0f), Offset(x, ph), 1f) }
        fun yOf(v: Double) = (ph - ((v - lo) / (hi - lo)).toFloat() * ph)
        if (showLabels) {
            drawText(measurer, hiText, Offset(0f, (yOf(hi0) - 7.dp.toPx()).coerceIn(0f, ph - 14.dp.toPx())), labelStyle)
            drawText(measurer, loText, Offset(0f, (yOf(lo0) - 7.dp.toPx()).coerceIn(0f, ph - 14.dp.toPx())), labelStyle)
            listOf("-2m" to 0f, "-1m" to 0.5f, "now" to 1f).forEach { (t, f) ->
                val tw = measurer.measure(t, labelStyle).size.width
                drawText(measurer, t, Offset((left + pw * f - tw * f).coerceAtLeast(left), ph + 3.dp.toPx()), labelStyle)
            }
        }
        if (values.size >= 3) {
            clipRect(left, 0f, size.width, ph) {
                drawSmoothTrend(values, left, pw, ::yOf, color, band, lo, hi, fill = true)
            }
        }
    }
}


/** Color band for a heart rate: blue (low) → green → yellow → orange → red (high). */
fun hrBandColor(bpm: Double?): Color? = when {
    bpm == null -> null
    bpm < 55 -> MonitorColors.sdnn
    bpm < 100 -> MonitorColors.good
    bpm < 120 -> MonitorColors.rmssd
    bpm < 140 -> MonitorColors.load
    else -> MonitorColors.alarm
}

/** Color for a 0–100 % strain-type value: green → yellow → orange → red. */
fun percentBandColor(p: Int?): Color? = when {
    p == null -> null
    p < 35 -> MonitorColors.good
    p < 55 -> MonitorColors.rmssd
    p < 75 -> MonitorColors.load
    else -> MonitorColors.alarm
}

/**
 * Each live metric's color by value, the same bands its number and chips use: heart rate blue (slow) → green →
 * yellow → orange → red; stress and load green → red; HRV the other way (low HRV is the strained end); pelvic
 * pressure (in the display unit, mmHg) teal → yellow → orange → red as it rises.
 */
fun metricBand(metric: com.pulsepointlabs.sarahmonitor.core.Metric): (Double) -> Color = when (metric) {
    com.pulsepointlabs.sarahmonitor.core.Metric.Hr -> { v -> hrBandColor(v) ?: MonitorColors.good }
    com.pulsepointlabs.sarahmonitor.core.Metric.Stress -> { v -> percentBandColor(v.roundToIntSafe()) ?: MonitorColors.good }
    com.pulsepointlabs.sarahmonitor.core.Metric.Load -> { v -> loadColor(v.roundToIntSafe()) }
    com.pulsepointlabs.sarahmonitor.core.Metric.Rmssd -> { v -> when { v < 15 -> MonitorColors.alarm; v < 25 -> MonitorColors.load; v < 40 -> MonitorColors.rmssd; else -> MonitorColors.good } }
    com.pulsepointlabs.sarahmonitor.core.Metric.Sdnn -> { v -> when { v < 20 -> MonitorColors.alarm; v < 35 -> MonitorColors.load; v < 50 -> MonitorColors.rmssd; else -> MonitorColors.good } }
    com.pulsepointlabs.sarahmonitor.core.Metric.Pnn50 -> { v -> when { v < 3 -> MonitorColors.alarm; v < 8 -> MonitorColors.load; v < 20 -> MonitorColors.rmssd; else -> MonitorColors.good } }
    com.pulsepointlabs.sarahmonitor.core.Metric.Pelvic -> { v -> when { v < 5 -> MonitorColors.pelvic; v < 15 -> MonitorColors.rmssd; v < 30 -> MonitorColors.load; else -> MonitorColors.alarm } }
    com.pulsepointlabs.sarahmonitor.core.Metric.Breath -> { v -> com.pulsepointlabs.sarahmonitor.overlay.levelColor(com.pulsepointlabs.sarahmonitor.overlay.StateWords.breathing(v)!!.level) }
    com.pulsepointlabs.sarahmonitor.core.Metric.Approach -> { v -> percentBandColor(v.roundToIntSafe()) ?: MonitorColors.good }
    com.pulsepointlabs.sarahmonitor.core.Metric.Emg -> { v -> percentBandColor(v.roundToIntSafe()) ?: MonitorColors.good }
}

private fun Double.roundToIntSafe(): Int = if (isFinite()) kotlin.math.round(this).toInt() else 0

/**
 * Rising/falling for a value that has no history of its own (a stress component, a load part): remembers the last
 * ~70 s of it while the card is on screen and compares the last 15 s with a minute ago, like the main readings.
 */
@Composable
fun rememberTrend(key: String, value: Double?, fullScale: Double): Double? {
    val history = androidx.compose.runtime.remember(key) { ArrayDeque<com.pulsepointlabs.sarahmonitor.core.TimedValue>() }
    val now = System.currentTimeMillis()
    if (value != null && value.isFinite() && (history.isEmpty() || now - history.last().timestampMs >= 1_000L)) {
        history.addLast(com.pulsepointlabs.sarahmonitor.core.TimedValue(now, value))
        while (history.isNotEmpty() && now - history.first().timestampMs > 75_000L) history.removeFirst()
    }
    if (history.size < 3) return null
    return com.pulsepointlabs.sarahmonitor.core.RecentHistory.trend(history.toList(), fullScale, now)
}