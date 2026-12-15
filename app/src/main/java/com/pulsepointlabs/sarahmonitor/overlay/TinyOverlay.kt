package com.pulsepointlabs.sarahmonitor.overlay

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.pulsepointlabs.sarahmonitor.core.Metric
import com.pulsepointlabs.sarahmonitor.core.MonitorHub
import com.pulsepointlabs.sarahmonitor.core.Pressure
import com.pulsepointlabs.sarahmonitor.core.StressComponent
import com.pulsepointlabs.sarahmonitor.core.duringSession
import com.pulsepointlabs.sarahmonitor.emg.EmgColor
import com.pulsepointlabs.sarahmonitor.response.ClimaxPink
import com.pulsepointlabs.sarahmonitor.response.ResponsePhase
import com.pulsepointlabs.sarahmonitor.response.ResponseSettings
import com.pulsepointlabs.sarahmonitor.response.ResponseState
import com.pulsepointlabs.sarahmonitor.response.SessionContext
import com.pulsepointlabs.sarahmonitor.response.TimelinePoint
import com.pulsepointlabs.sarahmonitor.response.explorationState
import com.pulsepointlabs.sarahmonitor.response.phaseColor
import com.pulsepointlabs.sarahmonitor.ui.EcgSweep
import com.pulsepointlabs.sarahmonitor.ui.LocalPanelAlpha
import com.pulsepointlabs.sarahmonitor.ui.MonitorColors
import com.pulsepointlabs.sarahmonitor.ui.StressColor
import com.pulsepointlabs.sarahmonitor.ui.TrendArrows
import com.pulsepointlabs.sarahmonitor.ui.bpColor
import com.pulsepointlabs.sarahmonitor.ui.drawSmoothTrend
import com.pulsepointlabs.sarahmonitor.ui.fmt
import com.pulsepointlabs.sarahmonitor.ui.hrBandColor
import com.pulsepointlabs.sarahmonitor.ui.loadColor
import com.pulsepointlabs.sarahmonitor.ui.metricBand
import com.pulsepointlabs.sarahmonitor.ui.percentBandColor
import com.pulsepointlabs.sarahmonitor.ui.rememberTrend
import com.pulsepointlabs.sarahmonitor.ui.tensionInUse
import com.pulsepointlabs.sarahmonitor.ui.trendColor
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.max
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.nativeCanvas

/*
 * Every floating overlay, at every size, is one tile with the same four pieces (see TileLayout): a name bar (the
 * overlay's one name, its unit, and the reading in a word), the big reading with its rise/fall arrows, small one-line
 * readings, and a trend along the bottom. Minimized, it's a pill with the same pieces in fixed columns.
 *
 * Colors, the same everywhere: the big number (and its arrows, and a pill's tint) is colored by which way it's going,
 * rising warm, steady green, falling cool; for HRV, where falling is the strained way, the other way round. The state
 * word is colored by the reading's level on one shared scale (StateWords). Small readings are colored by their level.
 */

/** A state word's color: one scale for every overlay. */
fun levelColor(level: Int): Color = when (level) {
    StateWord.LOW -> MonitorColors.sdnn
    0 -> MonitorColors.good
    1 -> MonitorColors.rmssd
    2 -> MonitorColors.load
    3 -> MonitorColors.alarm
    StateWord.AROUSED -> com.pulsepointlabs.sarahmonitor.response.ClimaxPink
    else -> MonitorColors.label
}

private fun StateWord?.color(): Color? = this?.let { levelColor(it.level) }

/** A number's color by its direction: rising warms, falling cools ([invert]: falling warms, for HRV). */
fun directionColor(strength: Double?, invert: Boolean = false): Color =
    strength?.let { trendColor(if (invert) -it else it) } ?: MonitorColors.text

private fun numberColor(has: Boolean, strength: Double?, invert: Boolean = false) =
    if (!has) MonitorColors.dim else directionColor(strength, invert)

/** One small reading's live value, colored by its level (null = plain). */
private data class ChipValue(val value: String, val color: Color? = null)

/** What one overlay shows right now. Its [shape] says what it can show; this is what's in it. */
private class Live(
    val shape: TileShape,
    /** The overlay's own color: its name, tick and border. */
    val id: Color,
    val value: String,
    val valueColor: Color,
    val strength: Double? = null,
    val invert: Boolean = false,
    val unit: String = shape.unit,
    /** Phase only: the short form of a long word ("Approaching" for "Approaching climax"). */
    val short: String? = null,
    val word: StateWord? = null,
    val chips: Map<String, ChipValue> = emptyMap(),
    val series: List<Double> = emptyList(),
    /** 0.75.2: how much time the trend line covers, written on its grid (null: no time label). */
    val span: String? = "2 min",
    val band: ((Double) -> Color)? = null,
    val phases: List<TimelinePoint>? = null,
    val ecg: Boolean = false
)

/** Text styles sized in dp (not sp), so the layout's measurements hold whatever the phone's font size setting. */
private fun tileStyle(font: TileFont, sizeDp: Float, density: Density): TextStyle {
    val sp = with(density) { sizeDp.dp.toSp() }
    val base = TextStyle(fontSize = sp, lineHeight = sp)
    return when (font) {
        TileFont.Name -> base.copy(fontWeight = FontWeight.Black, letterSpacing = 0.06.em)
        TileFont.Plain -> base
        TileFont.Value, TileFont.Hero -> base.copy(fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        TileFont.HeroWord -> base.copy(fontWeight = FontWeight.Black)
        TileFont.Word -> base.copy(fontWeight = FontWeight.Bold)
    }
}

/** Measures overlay text (width in dp) with the real fonts, for the layout. */
@Composable
private fun rememberMeasure(): (String, Float, TileFont) -> Float {
    val measurer = rememberTextMeasurer(cacheSize = 64)
    val density = LocalDensity.current
    return remember(measurer, density) {
        { text: String, size: Float, font: TileFont ->
            if (text.isEmpty()) 0f
            else measurer.measure(text, tileStyle(font, size, density), softWrap = false, maxLines = 1, density = density).size.width / density.density
        }
    }
}

/** What changes an overlay's shape: session kind, climax detection, the tension sensor, EMG channel names. */
@Composable
private fun rememberShapeContext(): ShapeContext {
    val sessionKind by ResponseSettings.context.collectAsState()
    val climaxLogic by remember { MonitorHub.response.map { it.climaxLogic }.distinctUntilChanged() }.collectAsState(MonitorHub.response.value.climaxLogic)
    val names by remember { MonitorHub.emg.map { s -> s.channels.map { it.name } }.distinctUntilChanged() }.collectAsState(emptyList())
    val tension = tensionInUse()
    return remember(sessionKind, climaxLogic, names, tension) {
        ShapeContext(sessionKind == SessionContext.Exploration, climaxLogic, tension, names.ifEmpty { listOf("Sensor 1", "Sensor 2") })
    }
}

private fun Modifier.place(b: TileBox) = this.offset(b.x.dp, b.y.dp).size(b.w.dp, b.h.dp)

/**
 * A floating overlay at any size: readable from about 76×44 dp, and as it's made bigger the same pieces grow and
 * more readings and a bigger trend come in. It never switches to a different-looking card.
 */
@Composable
fun TinyOverlay(kind: OverlayKind, modifier: Modifier = Modifier) {
    val ctx = rememberShapeContext()
    val read = live(kind, ctx) ?: return
    val measure = rememberMeasure()
    val density = LocalDensity.current
    val alpha = LocalPanelAlpha.current
    val id by animateColorAsState(read.id, tween(600), label = "id")
    val valueColor by animateColorAsState(read.valueColor, tween(800), label = "value")
    val corner = RoundedCornerShape(10.dp)
    BoxWithConstraints(
        modifier
            .background(MonitorColors.panel.copy(alpha = MonitorColors.panel.alpha * alpha), corner)
            .background(Brush.verticalGradient(0f to id.copy(alpha = 0.10f * alpha), 0.7f to Color.Transparent), corner)
            // 0.64: the background rises from the bottom in the trend's color, stronger the harder it's moving off
            // its baseline (the same gradient as the number, its arrows and the trend line).
            .background(Brush.verticalGradient(0f to valueColor.copy(alpha = TrendWash.alpha(read.strength) * 0.15f * alpha), 0.45f to valueColor.copy(alpha = TrendWash.alpha(read.strength) * 0.45f * alpha), 1f to valueColor.copy(alpha = TrendWash.alpha(read.strength) * alpha)), corner)
            .border(1.dp, id.copy(alpha = 0.4f * alpha), corner)
    ) {
        val w = maxWidth.value
        val h = maxHeight.value
        val plan = remember(w, h, read.shape, measure) { TileLayout.plan(w, h, read.shape, measure) }
        fun style(font: TileFont, size: Float) = tileStyle(font, size, density)

        // The name bar: tick, NAME, unit, and the reading in a word at the right.
        Row(Modifier.place(plan.head), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(TileLayout.BAR_W.dp, (plan.head.h * 0.9f).dp).background(id, RoundedCornerShape(2.dp)))
            Spacer(Modifier.width(plan.gap.dp))
            Text(read.shape.name, color = id, style = style(TileFont.Name, plan.nameSize), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
            if (plan.showUnit && read.unit.isNotBlank()) {
                Spacer(Modifier.width(plan.gap.dp))
                Text(read.unit, color = MonitorColors.label, style = style(TileFont.Plain, plan.unitSize), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
            }
            Spacer(Modifier.weight(1f))
            if (plan.showWord) read.word?.let { WordChip(it, style(TileFont.Word, plan.wordSize), plan.wordPadX, alpha) }
        }

        // The big reading: the number right-aligned in its widest value's room (so it doesn't shuffle as digits
        // change) with its arrows after it, or, for Phase, the word.
        // 0.75.2: centered in its box (it sat at the left edge with empty room to its right).
        Row(Modifier.place(plan.hero), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            val glow = Shadow(valueColor.copy(alpha = 0.55f), Offset.Zero, 18f)
            if (read.shape.heroIsWord) {
                val text = TileLayout.pickWord(read.value, read.short, plan.heroSize, plan.hero.w, measure)
                Text(text, color = valueColor, style = style(TileFont.HeroWord, plan.heroSize).copy(shadow = glow), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
            } else {
                Text(
                    read.value, Modifier.width(plan.numberW.dp), color = valueColor, textAlign = TextAlign.End,
                    style = style(TileFont.Hero, plan.heroSize).copy(shadow = glow), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible
                )
                if (plan.arrowsW > 0f) {
                    Spacer(Modifier.width((plan.heroSize * TileLayout.ARROWS_GAP_EM).dp))
                    TrendArrows(read.strength ?: 0.0, Modifier.size(plan.arrowsW.dp, (plan.heroSize * 0.8f).dp), invert = read.invert)
                }
            }
        }

        // Small readings, one line each: "Label value".
        plan.chips.forEach { pc ->
            val chip = read.shape.chips[pc.index]
            val v = read.chips[chip.label] ?: ChipValue("--")
            val c = v.color
            val shape = RoundedCornerShape(5.dp)
            Row(
                Modifier.place(pc.box)
                    .background((c ?: Color.White).copy(alpha = (if (c != null) 0.14f else 0.06f) * alpha), shape)
                    .border(1.dp, (c ?: Color.White).copy(alpha = (if (c != null) 0.42f else 0.12f) * alpha), shape)
                    .padding(horizontal = plan.chipPadX.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(chip.label, color = CHIP_LABEL, style = style(TileFont.Plain, plan.chipLabelSize), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
                Text(v.value, color = c ?: MonitorColors.text, style = style(chip.valueFont, plan.chipValueSize), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
            }
        }

        plan.trend?.let { box -> TrendStrip(read, valueColor, Modifier.place(box)) }
    }
}

private val CHIP_LABEL = Color(0xFFAFC2D3)

/** The reading in a word, in its level's color. */
@Composable
private fun WordChip(word: StateWord, style: TextStyle, padX: Float, alpha: Float) {
    val c = levelColor(word.level)
    val shape = RoundedCornerShape(50)
    Text(
        word.text, color = c, style = style, maxLines = 1, softWrap = false, overflow = TextOverflow.Visible,
        modifier = Modifier.background(c.copy(alpha = 0.16f * alpha), shape).border(1.dp, c.copy(alpha = 0.5f * alpha), shape).padding(horizontal = padX.dp, vertical = 1.dp)
    )
}

/**
 * 0.64 minimized pill (every screen): NAME, the number and its arrows, then the state word in its colored label, the
 * same label the full overlay uses. Each piece is only as wide as what it shows right now, so a "1" doesn't sit in a
 * box made for "100" and "Calm" doesn't sit in one made for "Elevated" (the gaps he saw either side of the number).
 * ECG shows a short live trace in place of the word.
 */
@Composable
private fun CompactPill(read: Live, modifier: Modifier, measure: (String, Float, TileFont) -> Float, onWidth: (Int) -> Unit) {
    val density = LocalDensity.current
    val alpha = LocalPanelAlpha.current
    fun style(font: TileFont, size: Float) = tileStyle(font, size, density)
    val word = read.word?.takeIf { !read.ecg }
    // ECG's trace only once there's a signal to draw (the sweep's own "Waiting" was a big word in a small pill).
    val samples by MonitorHub.h10.ecgSamples.collectAsState()
    val wave = read.ecg && samples.size >= 100
    val heroText = if (read.shape.heroIsWord) (read.short ?: read.value) else read.value
    val nameW = measure(read.shape.name, PillLayout.NAME, TileFont.Name)
    val numberW = if (read.shape.heroIsWord) measure(heroText, PillLayout.WORD_HERO, TileFont.HeroWord) else measure(heroText, PillLayout.C_NUMBER, TileFont.Hero)
    val wordW = word?.let { measure(it.text, PillLayout.WORD, TileFont.Word) + 2 * PillLayout.C_WORD_PAD } ?: 0f
    // Arrows take room only while they're drawn (steady draws none; no empty space kept for them).
    val arrows = !read.shape.heroIsWord && read.shape.arrows && kotlin.math.abs(read.strength ?: 0.0) >= PillLayout.ARROWS_SHOWN
    val widthDp = PillLayout.compactWidth(nameW, numberW, arrows, wordW, if (wave) PillLayout.C_WAVE_W else 0f)
    val px = with(density) { widthDp.dp.roundToPx() }
    LaunchedEffect(px) { onWidth(px) }
    val tint by animateColorAsState(read.valueColor, tween(800), label = "pill")
    val id by animateColorAsState(read.id, tween(600), label = "pillId")
    val shape = RoundedCornerShape(PillLayout.C_CORNER.dp)
    val gap = PillLayout.C_GAP.dp
    Box(modifier) {
        Row(
            Modifier.align(Alignment.CenterEnd)
                .wrapContentWidth(align = Alignment.End, unbounded = true)
                .width(widthDp.dp)
                .fillMaxHeight()
                .background(MonitorColors.panel.copy(alpha = MonitorColors.panel.alpha * alpha), shape)
                .background(Brush.horizontalGradient(0f to tint.copy(alpha = TrendWash.alpha(read.strength) * 0.35f * alpha), 1f to tint.copy(alpha = TrendWash.alpha(read.strength) * 1.1f * alpha)), shape)
                .border(1.dp, tint.copy(alpha = 0.6f * alpha), shape)
                .padding(horizontal = PillLayout.C_PAD.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(read.shape.name, color = id, style = style(TileFont.Name, PillLayout.NAME), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
            Spacer(Modifier.width(gap))
            Text(
                heroText, color = tint, maxLines = 1, softWrap = false, overflow = TextOverflow.Visible,
                style = if (read.shape.heroIsWord) style(TileFont.HeroWord, PillLayout.WORD_HERO) else style(TileFont.Hero, PillLayout.C_NUMBER)
            )
            if (arrows) {
                Spacer(Modifier.width(PillLayout.C_ARROWS_GAP.dp))
                TrendArrows(read.strength ?: 0.0, Modifier.size(PillLayout.C_ARROWS_W.dp, 15.dp), invert = read.invert)
            }
            word?.let { w ->
                Spacer(Modifier.width(gap))
                WordChip(w, style(TileFont.Word, PillLayout.WORD), PillLayout.C_WORD_PAD, alpha)
            }
            if (wave) {
                Spacer(Modifier.width(gap))
                EcgSweep(samples, Modifier.size(PillLayout.C_WAVE_W.dp, (PillLayout.C_HEIGHT - 8).dp).clip(RoundedCornerShape(4.dp)))
            }
        }
    }
}

/** Along the bottom: the trend line (in its level colors), Phase's arousal over its phase colors, or the live ECG. */
@Composable
private fun TrendStrip(read: Live, color: Color, modifier: Modifier) {
    when {
        read.ecg -> {
            val samples by MonitorHub.h10.ecgSamples.collectAsState()
            EcgSweep(samples, modifier.clip(RoundedCornerShape(4.dp)))
        }
        read.phases != null -> Canvas(modifier) { drawPhases(read.phases) }
        else -> Canvas(modifier) {
            val v = read.series
            if (v.size < 2) return@Canvas
            val lo = v.min()
            val hi = v.max()
            val span = if (hi - lo < 1e-6) 1.0 else hi - lo
            // Room for the end dot at the top and the right.
            val top = 3.dp.toPx()
            val usable = size.height - top - 1.dp.toPx()
            // 0.75.2: a grid you can read: faint lines at the high, middle and low, quarter marks across the time,
            // the time it covers at the left and the high and low values at the right (on a strip tall enough).
            if (size.height >= 26.dp.toPx()) {
                val grid = Color.White.copy(alpha = 0.08f)
                val stroke = 1.dp.toPx()
                listOf(top, top + usable / 2, top + usable).forEach { y -> drawLine(grid, androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(size.width, y), stroke) }
                (1..3).forEach { q -> val x = size.width * q / 4f; drawLine(grid, androidx.compose.ui.geometry.Offset(x, top), androidx.compose.ui.geometry.Offset(x, top + usable), stroke) }
                val px = (size.height * 0.2f).coerceIn(10.dp.toPx(), 16.dp.toPx())
                val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = px; this.setColor(android.graphics.Color.argb(200, 205, 218, 232)) }
                val nc = drawContext.canvas.nativeCanvas
                read.span?.let { nc.drawText(it, 3.dp.toPx(), top + px, paint) }
                fun f(x: Double) = if (hi < 10) "%.1f".format(x) else x.roundToInt().toString()
                if (hi - lo >= 1e-6 && usable >= 2.6f * px) {
                    paint.textAlign = android.graphics.Paint.Align.RIGHT
                    nc.drawText(f(hi), size.width - 16.dp.toPx(), top + px, paint)
                    nc.drawText(f(lo), size.width - 16.dp.toPx(), top + usable - 2.dp.toPx(), paint)
                }
            }
            fun yOf(x: Double) = top + usable - ((x - lo) / span).toFloat() * usable
            drawSmoothTrend(v, 0f, size.width - 3.dp.toPx(), ::yOf, color, read.band, lo, hi, fill = true)
        }
    }
}

/** The last ten minutes of arousal as a line over its phases' colors, with the phase ribbon along the bottom. */
private fun DrawScope.drawPhases(points: List<TimelinePoint>) {
    val pts = points.takeLast(120)
    if (pts.size < 2) return
    val hi = max(40, pts.maxOf { it.arousal }) * 1.1f
    val wSeg = size.width / pts.size
    val ribbon = 3.dp.toPx()
    val h = size.height - ribbon - 1.dp.toPx()
    fun y(a: Int) = (h * (1f - a / hi)).coerceIn(0f, h)
    pts.forEachIndexed { i, p ->
        val c = phaseColor(p.phase)
        val y = y(p.arousal)
        drawRect(c.copy(alpha = 0.3f), Offset(i * wSeg, y), Size(wSeg + 0.5f, size.height - ribbon - y))
        drawRect(c.copy(alpha = 0.9f), Offset(i * wSeg, size.height - ribbon), Size(wSeg + 0.5f, ribbon))
    }
    val path = Path()
    pts.forEachIndexed { i, p ->
        val x = (i + 0.5f) * wSeg
        if (i == 0) path.moveTo(x, y(p.arousal)) else path.lineTo(x, y(p.arousal))
    }
    drawPath(path, MonitorColors.text.copy(alpha = 0.85f), style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/**
 * A minimized overlay: a pill with the tile's pieces in fixed columns: color tick, NAME, the number with its arrows
 * (and unit), one supporting reading, and the reading in a word. Every pill on a screen shares its columns with the
 * others minimized there ([alignWith]), so a stack of them lines up and none changes width as readings change.
 * [compact] (the phone): name, number and word only. The pill is tinted by its number's color, so a glance at the
 * corner says which way things are going. It reports its width so the window fits it. Tap to bring the tile back.
 */
@Composable
fun MiniOverlay(kind: OverlayKind, compact: Boolean, alignWith: Collection<OverlayKind>, modifier: Modifier = Modifier, onWidth: (Int) -> Unit) {
    val ctx = rememberShapeContext()
    val read = live(kind, ctx) ?: return
    val measure = rememberMeasure()
    val density = LocalDensity.current
    val alpha = LocalPanelAlpha.current
    if (compact) { CompactPill(read, modifier, measure, onWidth); return }
    // Compact (0.63.4): each pill only as wide as its own name, number and longest word (HR no longer carries
    // STRESS's width); it still never changes width as its readings change, and a stack keeps its right edges.
    val shapes = (if (compact) listOf(kind) else (alignWith + kind).distinct()).mapNotNull { TileShapes.of(it, ctx) }
    val cols = remember(shapes, compact, measure) { PillLayout.columns(shapes, compact, measure) }
    val widthDp = cols.width(compact)
    val px = with(density) { widthDp.dp.roundToPx() }
    LaunchedEffect(px) { onWidth(px) }
    val tint by animateColorAsState(read.valueColor, tween(800), label = "pill")
    val id by animateColorAsState(read.id, tween(600), label = "pillId")
    fun style(font: TileFont, size: Float) = tileStyle(font, size, density)
    val shape = if (compact) RoundedCornerShape(PillLayout.C_CORNER.dp) else RoundedCornerShape(50)
    Box(modifier) {
        Row(
            Modifier.align(Alignment.CenterEnd)
                .wrapContentWidth(align = Alignment.End, unbounded = true)
                .width(widthDp.dp)
                .fillMaxHeight()
                .background(MonitorColors.panel.copy(alpha = MonitorColors.panel.alpha * alpha), shape)
                .background(Brush.horizontalGradient(0f to tint.copy(alpha = TrendWash.alpha(read.strength) * 0.35f * alpha), 1f to tint.copy(alpha = TrendWash.alpha(read.strength) * 1.1f * alpha)), shape)
                .border(1.dp, tint.copy(alpha = 0.6f * alpha), shape)
                .padding(start = (if (compact) PillLayout.C_PAD else PillLayout.PAD_L).dp, end = (if (compact) PillLayout.C_PAD else PillLayout.PAD_R).dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val gap = (if (compact) PillLayout.C_GAP else PillLayout.GAP).dp
            if (!compact) {
                Box(Modifier.size(TileLayout.BAR_W.dp, 16.dp).background(id, RoundedCornerShape(2.dp)))
                Spacer(Modifier.width(gap))
            }
            Text(read.shape.name, Modifier.width(cols.name.dp), color = id, style = style(TileFont.Name, PillLayout.NAME), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
            Spacer(Modifier.width(gap))
            Row(Modifier.width(cols.value.dp), verticalAlignment = Alignment.CenterVertically) {
                if (read.shape.heroIsWord) {
                    val text = TileLayout.pickWord(read.value, read.short, PillLayout.WORD_HERO, cols.value, measure)
                    Text(text, color = tint, style = style(TileFont.HeroWord, PillLayout.WORD_HERO), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
                } else {
                    Text(
                        read.value, Modifier.width(cols.number.dp), color = tint, textAlign = TextAlign.End,
                        style = style(TileFont.Hero, PillLayout.numberSize(compact)), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible
                    )
                    Spacer(Modifier.width((if (compact) PillLayout.C_ARROWS_GAP else PillLayout.ARROWS_GAP).dp))
                    TrendArrows(read.strength ?: 0.0, Modifier.size((if (compact) PillLayout.C_ARROWS_W else PillLayout.ARROWS_W).dp, if (compact) 15.dp else 18.dp), invert = read.invert)
                    if (!compact && cols.unit > 0f && read.unit.isNotBlank()) {
                        Spacer(Modifier.width(PillLayout.UNIT_GAP.dp))
                        Text(read.unit, color = MonitorColors.label, style = style(TileFont.Plain, PillLayout.UNIT), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
                    }
                }
            }
            if (!compact) {
                Spacer(Modifier.width(gap))
                val chip = read.shape.pillChip
                val v = read.chips[chip.label] ?: ChipValue("--")
                Row(Modifier.width(cols.detail.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(chip.label, color = MonitorColors.label, style = style(TileFont.Plain, PillLayout.DETAIL_LABEL), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
                    Spacer(Modifier.width(4.dp))
                    Text(v.value, color = v.color ?: MonitorColors.text, style = style(chip.valueFont, PillLayout.DETAIL_VALUE), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
                }
            }
            if (cols.word > 0f) {
                Spacer(Modifier.width(gap))
                Box(Modifier.width(cols.word.dp), contentAlignment = Alignment.CenterEnd) {
                    read.word?.let { w ->
                        // Compact: the word in its level color, no chip around it (a pill inside a pill was the padding).
                        if (compact) Text(w.text, color = levelColor(w.level), style = style(TileFont.Word, PillLayout.WORD), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
                        else WordChip(w, style(TileFont.Word, PillLayout.WORD), PillLayout.WORD_PAD_X, alpha)
                    }
                }
            }
        }
    }
}

/** For coloring a trend point: a stray NaN never crashes the draw. */
private fun Double.safeInt(): Int = if (isFinite()) roundToInt() else 0

private fun mmss(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "%d:%02d".format(s / 60, s % 60) }

/** Keeps the last few minutes of a value while the overlay is showing (for readings with no history of their own). */
@Composable
private fun live(kind: OverlayKind, ctx: ShapeContext): Live? {
    val shape = TileShapes.of(kind, ctx) ?: return null
    return when (kind) {
        OverlayKind.HeartRate -> {
            val heart by MonitorHub.heart.collectAsState()
            val recent by MonitorHub.recent.collectAsState()
            val fresh = heart.updatedAtMs?.let { System.currentTimeMillis() - it < 5_000L } == true
            val bpm = heart.heartRate.takeIf { fresh }
            val t = recent.trend(Metric.Hr).takeIf { bpm != null }
            Live(
                shape, MonitorColors.hr, bpm?.toString() ?: "--", numberColor(bpm != null, t), t,
                word = StateWords.heartRate(bpm),
                chips = mapOf(
                    "Avg" to ChipValue(fmt(heart.averageHr), hrBandColor(heart.averageHr)),
                    "Max" to ChipValue(heart.maxHr?.toString() ?: "--", hrBandColor(heart.maxHr?.toDouble())),
                    "Min" to ChipValue(heart.minHr?.toString() ?: "--", hrBandColor(heart.minHr?.toDouble())),
                    "RMSSD" to ChipValue(fmt(heart.rmssdMs), heart.rmssdMs?.let(metricBand(Metric.Rmssd))),
                    "Load" to ChipValue(heart.load.score?.toString() ?: "--", heart.load.score?.let { loadColor(it) })
                ),
                series = recent.values(Metric.Hr), band = metricBand(Metric.Hr)
            )
        }
        OverlayKind.Hrv -> {
            val heart by MonitorHub.heart.collectAsState()
            val recent by MonitorHub.recent.collectAsState()
            val t = recent.trend(Metric.Rmssd).takeIf { heart.rmssdMs != null }
            Live(
                shape, MonitorColors.rmssd, fmt(heart.rmssdMs), numberColor(heart.rmssdMs != null, t, invert = true), t, invert = true,
                word = StateWords.rmssd(heart.rmssdMs),
                chips = mapOf(
                    "SDNN" to ChipValue(fmt(heart.sdnnMs), heart.sdnnMs?.let(metricBand(Metric.Sdnn))),
                    "pNN50" to ChipValue(heart.pnn50Percent?.let { "${fmt(it)}%" } ?: "--", heart.pnn50Percent?.let(metricBand(Metric.Pnn50)))
                ),
                series = recent.values(Metric.Rmssd), band = metricBand(Metric.Rmssd)
            )
        }
        OverlayKind.Load -> {
            val heart by MonitorHub.heart.collectAsState()
            val recent by MonitorHub.recent.collectAsState()
            val l = heart.load
            val t = recent.trend(Metric.Load).takeIf { l.score != null }
            Live(
                shape, MonitorColors.load, l.score?.toString() ?: "--", numberColor(l.score != null, t), t,
                word = StateWords.load(l.score),
                chips = mapOf(
                    "HR" to ChipValue(l.hrLoadPercent?.let { "$it%" } ?: "--", percentBandColor(l.hrLoadPercent)),
                    "HRV" to ChipValue(l.hrvSuppressionPercent?.let { "$it%" } ?: "--", percentBandColor(l.hrvSuppressionPercent))
                ),
                series = recent.values(Metric.Load), band = metricBand(Metric.Load)
            )
        }
        OverlayKind.Stress -> {
            val st by MonitorHub.stress.collectAsState()
            val recent by MonitorHub.recent.collectAsState()
            val aroused by com.pulsepointlabs.sarahmonitor.core.ArousalContext.active.collectAsState()
            // Moving reads the strap's motion right now, the same as Breathing's chip (one source on every overlay).
            val mo by MonitorHub.motion.collectAsState()
            val activity = mo?.activity ?: st.activity
            // Fixed slots: a missing driver shows "--" instead of reshuffling the readings.
            val slots = StressComponent.slots(st.components, ctx.tension)
            val t = recent.trend(Metric.Stress).takeIf { st.score != null }
            Live(
                shape, StressColor, st.score?.toString() ?: "--", numberColor(st.score != null, t), t,
                word = StateWords.stress(st.score, aroused != null),
                chips = StressChips.KEYS.associate { (key, label) ->
                    // 0.60: the reading itself (HRV ms, bpm, breaths a minute), colored by its push on stress.
                    val c = slots.firstOrNull { it.key == key }
                    label to ChipValue(StressChips.text(key, c, activity), if (key == "activity") StressChips.activityColor(activity) else StateWords.stress(c?.score).color())
                },
                series = recent.values(Metric.Stress), band = { v -> levelColor(StateWords.stress(v.safeInt())!!.level) }
            )
        }
        OverlayKind.BloodPressure -> {
            val all by MonitorHub.bp.items.collectAsState()
            val session by MonitorHub.session.collectAsState()
            val inSession = all.duringSession(session?.startTimeMs)
            val last = inSession.lastOrNull()
            val now = System.currentTimeMillis()
            // The trend: this session's readings, or the last day's when the session has fewer than two.
            val history = (if (inSession.size >= 2) inSession else all.filter { now - it.timestampMs < 86_400_000L }).sortedBy { it.timestampMs }
            val previous = last?.let { l -> history.lastOrNull { it.timestampMs < l.timestampMs } }
            val t = StateWords.bpDirection(previous?.systolic, last?.systolic)
            Live(
                shape, MonitorColors.bp, last?.let { "${it.systolic}/${it.diastolic}" } ?: "--/--", numberColor(last != null, t), t,
                word = StateWords.bloodPressure(last?.systolic, last?.diastolic),
                chips = mapOf(
                    "Pulse" to ChipValue(last?.pulse?.toString() ?: "--", last?.pulse?.let { hrBandColor(it.toDouble()) }),
                    "Taken" to ChipValue(StateWords.ago(last?.let { ((now - it.timestampMs) / 60_000L).toInt() }) ?: "--"),
                    "MAP" to ChipValue(last?.let { fmt(it.meanArterial) } ?: "--"),
                    "Vs first" to ChipValue(history.firstOrNull()?.takeIf { history.size >= 2 && last != null }?.let { f -> "%+d".format(last!!.systolic - f.systolic) } ?: "--"),
                    "Readings" to ChipValue("${inSession.size}")
                ),
                series = history.map { it.systolic.toDouble() }, span = if (inSession.size >= 2) "session" else "24 h", band = { v -> bpColor(v.safeInt(), 70) }
            )
        }
        OverlayKind.Pelvic -> {
            val p by MonitorHub.pelvic.collectAsState()
            val recent by MonitorHub.recent.collectAsState()
            val fresh = p.trace.lastOrNull()?.let { System.currentTimeMillis() - it.timestampMs < 2_000L } == true
            // 0.59: the same number as the card, and only pressure that may be read (an inflating sensor read 200).
            val usable = p.quality.usable
            val above = p.aboveRestKpa.takeIf { fresh && usable }
            val t = recent.trend(Metric.Pelvic).takeIf { above != null }
            Live(
                shape, MonitorColors.pelvic, if (above != null) Pressure.fmt(above) else "--",
                if (above == null) MonitorColors.dim else directionColor(t), t,
                word = if (!fresh) StateWord("Off", StateWord.NEUTRAL)
                    else if (p.seat == com.pulsepointlabs.sarahmonitor.core.Seat.Out) StateWord("Not in", StateWord.NEUTRAL)
                    else StateWords.pelvic(above?.let(Pressure::value), p.quality.name, usable),
                chips = mapOf(
                    "Pulses" to ChipValue(if (above != null) "${p.livePulses}/min" else "--"),
                    "Tone" to ChipValue(Pressure.fmt(p.toneKpa?.takeIf { above != null })),
                    "30 s peak" to ChipValue(Pressure.fmt(p.max30s?.takeIf { above != null }), p.max30s?.takeIf { above != null }?.let { metricBand(Metric.Pelvic)(Pressure.value(it)) })
                ),
                series = recent.values(Metric.Pelvic).map(Pressure::value), band = metricBand(Metric.Pelvic)
            )
        }
        OverlayKind.Phase -> {
            val r by MonitorHub.response.collectAsState()
            val (word, color) = when {
                ctx.exploring -> explorationState(r)
                r.climaxLogic -> r.phase.label to phaseColor(r.phase)
                r.phase == ResponsePhase.Warming -> "HR up" to phaseColor(r.phase)
                else -> "Resting" to phaseColor(r.phase)
            }
            Live(
                shape, color, word, color,
                unit = r.phaseSinceMs?.let { mmss(System.currentTimeMillis() - it) } ?: "",
                short = when (word) { "Approaching climax" -> "Approaching"; "Strong response" -> "Strong"; else -> null },
                chips = mapOf(
                    "Arousal" to ChipValue("${r.arousal}", percentBandColor(r.arousal)),
                    "HR" to ChipValue(r.hrDelta?.let { "%+d".format(it) } ?: "--", r.hrDelta?.let { percentBandColor(it * 100 / 35) }),
                    "Builds" to ChipValue("${r.nearClimaxBuilds}", if (r.nearClimaxBuilds > 0) MonitorColors.pnn50 else null),
                    "Climax" to ChipValue(climaxText(r), if (r.climaxes > 0) ClimaxPink else null)
                ),
                phases = r.timeline
            )
        }
        OverlayKind.NearClimax -> {
            val r by MonitorHub.response.collectAsState()
            val recent by MonitorHub.recent.collectAsState()
            val t = recent.trend(Metric.Approach)
            val breaths = r.breathsPerMin?.roundToInt()
            Live(
                shape, ClimaxPink, "${r.approach}", directionColor(t), t,
                word = StateWords.nearClimax(r.approach),
                chips = mapOf(
                    "Plateau" to ChipValue("${r.plateau}", percentBandColor(r.plateau)),
                    "HR" to ChipValue(r.hrDelta?.let { "%+d".format(it) } ?: "--", r.hrDelta?.let { percentBandColor(it * 100 / 35) }),
                    // Low HRV against rest is the strained end, so it reddens as it drops.
                    "HRV" to ChipValue(r.rmssdPctOfRest?.let { "$it%" } ?: "--", r.rmssdPctOfRest?.let { percentBandColor(100 - it) }),
                    "Breath" to ChipValue(breaths?.toString() ?: "--", StateWords.breathing(breaths?.toDouble()).color()),
                    "Builds" to ChipValue("${r.nearClimaxBuilds}", if (r.nearClimaxBuilds > 0) MonitorColors.pnn50 else null),
                    "Strokes" to ChipValue(r.strokesPerMin?.takeIf { r.stroking == true }?.let { "${it.roundToInt()}" } ?: "--")
                ),
                series = r.timeline.takeLast(120).map { it.approach.toDouble() }, span = null,
                band = { v -> levelColor(StateWords.nearClimax(v.safeInt())!!.level) }
            )
        }
        OverlayKind.Respiration -> {
            val r by MonitorHub.response.collectAsState()
            val mo by MonitorHub.motion.collectAsState()
            val rate = r.breathsPerMin
            val recent by MonitorHub.recent.collectAsState()
            val series = recent.values(Metric.Breath)
            val t = recent.trend(Metric.Breath).takeIf { rate != null }
            Live(
                shape, MonitorColors.sdnn, rate?.let { "%.0f".format(it) } ?: "--", numberColor(rate != null, t), t,
                word = StateWords.breathing(rate),
                chips = mapOf(
                    "Pattern" to when {
                        rate == null -> ChipValue("--")
                        r.breathHold -> ChipValue("Held", MonitorColors.load)
                        r.breathShallow -> ChipValue("Shallow", MonitorColors.rmssd)
                        else -> ChipValue("Free")
                    },
                    "Position" to ChipValue(mo?.posture?.label ?: "--"),
                    "Moving" to ChipValue(mo?.activity?.label ?: "--", StressChips.activityColor(mo?.activity)),
                    "Strokes" to ChipValue(r.strokesPerMin?.let { if (r.stroking == true) "${it.roundToInt()}/m" else "pause" } ?: "--")
                ),
                series = series, band = { v -> levelColor(StateWords.breathing(v)!!.level) }
            )
        }
        OverlayKind.Emg -> {
            val e by MonitorHub.emg.collectAsState()
            val pct = e.peakPct.takeIf { e.fresh }
            val recent by MonitorHub.recent.collectAsState()
            val series = recent.values(Metric.Emg)
            val t = recent.trend(Metric.Emg).takeIf { pct != null }
            Live(
                shape, EmgColor, pct?.let { "%.0f".format(it) } ?: "--", numberColor(pct != null, t), t,
                word = StateWords.emg(pct),
                chips = e.channels.take(2).associate { ch ->
                    val v = ch.pct?.takeIf { e.fresh }
                    TileShapes.chipName(ch.name) to ChipValue(v?.let { "%.0f%%".format(it) } ?: "--", StateWords.emg(v).color())
                },
                series = series, band = { v -> levelColor(StateWords.emg(v)!!.level) }
            )
        }
        OverlayKind.Ecg -> {
            val heart by MonitorHub.heart.collectAsState()
            val recent by MonitorHub.recent.collectAsState()
            val fresh = heart.updatedAtMs?.let { System.currentTimeMillis() - it < 5_000L } == true
            val bpm = heart.heartRate.takeIf { fresh }
            val t = recent.trend(Metric.Hr).takeIf { bpm != null }
            Live(
                shape, MonitorColors.ecg, bpm?.toString() ?: "--", numberColor(bpm != null, t), t,
                word = StateWords.heartRate(bpm),
                chips = mapOf(
                    "RR" to ChipValue(heart.latestRrMs?.takeIf { fresh }?.let { "$it ms" } ?: "--"),
                    "Avg" to ChipValue(fmt(heart.averageHr), hrBandColor(heart.averageHr))
                ),
                ecg = true
            )
        }
        OverlayKind.MarkEvent -> null
    }
}

/** One climax per session: "none", "just now" or how long ago (and how many, in the rare case of more). */
internal fun climaxText(r: ResponseState): String = when {
    r.climaxes == 0 -> "none"
    else -> (r.sinceClimaxS?.let { if (it < 60) "just now" else "${it / 60}m ago" } ?: "yes") + if (r.climaxes > 1) " ×${r.climaxes}" else ""
}

/** 0.64: how strongly an overlay's background takes its trend color: faint when steady, fuller as it moves. Pure; tested. */
object TrendWash {
    // 0.64.2: stronger (0.07–0.24 couldn't be seen on the phone): a clear tint when steady, a strong one when moving.
    fun alpha(strength: Double?): Float = 0.16f + 0.32f * (kotlin.math.abs(strength ?: 0.0).toFloat().coerceIn(0f, 1f))
}
