package com.pulsepointlabs.sarahmonitor.overlay

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Which font a piece of overlay text is set in. The layout only needs each piece's width; the screen measures it. */
enum class TileFont {
    /** The overlay's name: bold capitals, slightly spaced ("HEART RATE" style). */
    Name,
    /** Units and chip labels. */
    Plain,
    /** Chip and pill readings: bold monospace. */
    Value,
    /** The big number: bold monospace. */
    Hero,
    /** The big word (Phase): bold. */
    HeroWord,
    /** State words in their little pill ("Normal", "Elevated"): bold. */
    Word
}

/** What runs along the bottom of a tile: a trend line, the live ECG trace, or nothing. */
enum class TileTrend { None, Spark, Wave }

/** One small reading, always one line: "Label value". [template] is the widest value it shows, so columns don't jump. */
data class TileChip(val label: String, val template: String) {
    /**
     * 0.64.2: numbers keep the monospace font (digits line up as they change); words (Still, Vigorous, Shallow, Right
     * side) use the plain bold one. In monospace "Vigorous" was as wide as a 9-digit number and pushed Moving off
     * Stress at phone sizes.
     */
    val valueFont: TileFont get() = if (template.any { it.isDigit() }) TileFont.Value else TileFont.Word
}

/**
 * The fixed shape of one overlay (what it can show, never what it shows right now, so nothing jumps as readings
 * change): its one name, unit, the widest number (or, for Phase, the longest word it sizes for), rise/fall arrows,
 * its longest state word, its readings in the order they drop out (last first), what runs along the bottom, and the
 * one reading its minimized pill shows beside the number.
 */
data class TileShape(
    val name: String,
    val unit: String,
    val heroTemplate: String,
    val heroIsWord: Boolean = false,
    val arrows: Boolean,
    val wordTemplate: String?,
    val chips: List<TileChip>,
    val trend: TileTrend,
    val pillChip: TileChip
)

/** A rectangle inside a tile, in dp from its top-left corner. */
data class TileBox(val x: Float, val y: Float, val w: Float, val h: Float) {
    val right: Float get() = x + w
    val bottom: Float get() = y + h
}

/** One reading placed in a tile: [index] into its shape's chips. */
data class PlacedChip(val index: Int, val box: TileBox)

/** Where everything goes in one tile at one size. Every text size is in dp. */
data class TilePlan(
    val head: TileBox,
    val nameSize: Float,
    val showUnit: Boolean,
    val unitSize: Float,
    val showWord: Boolean,
    val wordSize: Float,
    val wordPadX: Float,
    val gap: Float,
    /** The big reading's box; the number sits right-aligned in [numberW] with its arrows after it. */
    val hero: TileBox,
    val heroSize: Float,
    val numberW: Float,
    val arrowsW: Float,
    val chips: List<PlacedChip>,
    val chipLabelSize: Float,
    val chipValueSize: Float,
    val chipPadX: Float,
    val trend: TileBox?
)

/**
 * One layout for every overlay at every size. The same four pieces, top to bottom: a name bar (name, unit, state
 * word), the big reading, small one-line readings, and a trend along the bottom. Nothing restyles at a size
 * threshold; as an overlay shrinks, pieces drop out in a fixed order (readings, then the trend, then the state word,
 * then the unit) and the rest grow into the room. Readings go beside the number when the number leaves them width,
 * and under it when it doesn't. Pure, so it's unit-tested at every size.
 */
object TileLayout {
    const val BORDER = 1f
    const val BAR_W = 3f
    private const val HERO_FILL = 0.92f
    private const val WORD_FILL = 0.8f
    private const val SIDE_GAP = 8f
    private const val CHIP_GAP = 3f
    private const val COL_GAP = 4f
    private const val MIN_HERO = 12f
    /** The arrows' slot beside a number, in em: 0.42 wide plus a small gap. */
    const val ARROWS_EM = 0.42f
    const val ARROWS_GAP_EM = 0.08f

    /** 1 at a small overlay, growing to 2.3 on a big one: text and spacing scale with it. */
    fun scale(w: Float, h: Float): Float = min(w / 170f, h / 100f).coerceIn(1f, 2.3f)

    /**
     * How much of its own size the big number keeps when readings come in beside or under it (0.64.2: 0.55, was
     * 0.65). At 0.65 Stress dropped Moving and left the room under its readings empty.
     */
    const val HERO_KEEP = 0.55f

    fun plan(w: Float, h: Float, shape: TileShape, measure: (String, Float, TileFont) -> Float): TilePlan {
        // 0.64.2: a slimmer trend when that lets one more reading in (Stress lost Moving to the trend's height); the
        // trend still fills whatever room is left, so nothing sits empty.
        val full = planWith(w, h, shape, measure, 1f)
        if (full.trend == null || full.chips.size == shape.chips.size) return full
        val slim = planWith(w, h, shape, measure, TREND_SLIM)
        return if (slim.chips.size > full.chips.size && slim.trend != null) slim else full
    }

    /** The trend's share of the height when it gives way to a reading (it never goes below its minimum). */
    const val TREND_SLIM = 0.55f
    /** The least height a trend keeps when a row of readings takes some of it (or 13% of the overlay, if more). */
    const val TREND_MIN = 14f
    /** The smallest a reading's line gets (its text about 8.5 dp) before readings start dropping out. */
    const val MIN_CHIP_H = 13f
    /** How much a dp of reading height counts against a dp of the big number when sharing the room. */
    const val CHIP_WEIGHT = 2.5f

    private fun planWith(w: Float, h: Float, shape: TileShape, measure: (String, Float, TileFont) -> Float, trendScale: Float): TilePlan {
        val s = scale(w, h)
        val small = h < 70f
        val pad = if (small) 4f else 6f * min(s, 1.6f)
        val x0 = BORDER + pad
        val y0 = BORDER + pad
        val innerW = max(0f, w - 2 * x0)
        val innerH = max(0f, h - 2 * y0)
        val gap = if (small) 2f else 3f * min(s, 1.6f)

        // Name bar: the name always (shrunk rather than cut if it must), then the unit, then the state word.
        val headH = 12f * s
        val headGap = 5f * min(s, 1.6f)
        val nameRoom = innerW - BAR_W - headGap
        val nameAt10 = measure(shape.name, 10f, TileFont.Name)
        val nameSize = if (nameAt10 <= 0f) 10f * s else min(10f * s, 10f * nameRoom / nameAt10)
        var room = nameRoom - measure(shape.name, nameSize, TileFont.Name)
        val unitSize = 9f * s
        val unitW = if (shape.unit.isBlank()) 0f else measure(shape.unit, unitSize, TileFont.Plain)
        val showUnit = unitW > 0f && room >= unitW + headGap
        if (showUnit) room -= unitW + headGap
        val wordSize = 9f * s
        val wordPadX = 5f * min(s, 1.6f)
        val wordW = shape.wordTemplate?.let { measure(it, wordSize, TileFont.Word) + 2 * wordPadX + 2f } ?: 0f
        val showWord = wordW > 0f && room >= wordW + headGap
        val head = TileBox(x0, y0, innerW, headH)

        // The body under the name bar, and the trend's share of it when there's height to spare.
        val bodyTop = y0 + headH + gap
        val bodyFull = max(0f, innerH - headH - gap)
        val trendPref = when (shape.trend) {
            TileTrend.Spark -> (h * 0.2f * trendScale).coerceIn(12f, 34f * s)
            TileTrend.Wave -> (h * 0.34f * trendScale).coerceIn(16f, 70f * s)
            TileTrend.None -> 0f
        }
        val keep = when (shape.trend) {
            TileTrend.Wave -> max(20f, bodyFull * 0.4f)
            else -> max(20f, bodyFull * 0.5f)
        }
        val showTrend = shape.trend != TileTrend.None && h >= 50f && bodyFull - trendPref - gap >= keep
        val bodyH = if (showTrend) bodyFull - trendPref - gap else bodyFull

        // Chips: one line each, a little bigger on a big overlay.
        val cs = min(s, 1.8f)
        var chipH = 15f * cs
        var chipLabel = 10.5f * cs
        var chipValue = 12f * cs
        var chipPadX = 4f * min(s, 1.6f)
        var needs = shape.chips.map { measure(it.label, chipLabel, TileFont.Plain) + measure(it.template, chipValue, it.valueFont) + 3 * chipPadX + 2f }
        // 0.75.2: a reading's width at chip height 1 dp (it grows in proportion with its height).
        val needPerH = shape.chips.map { (measure(it.label, 10.5f, TileFont.Plain) + measure(it.template, 12f, it.valueFont) + 12f) / 15f }

        // The big reading: its width per dp of font size, from its widest value.
        val heroFont = if (shape.heroIsWord) TileFont.HeroWord else TileFont.Hero
        val em = max(0.1f, measure(shape.heroTemplate, 100f, heroFont) / 100f)
        val arrowEm = if (shape.arrows && !shape.heroIsWord) ARROWS_EM + ARROWS_GAP_EM else 0f
        val fill = if (shape.heroIsWord) WORD_FILL else HERO_FILL
        val lineK = if (shape.heroIsWord) 1.2f else 1.08f
        /** The biggest reading that fits a box (its whole line, arrows included). */
        fun heroPx(boxW: Float, boxH: Float): Float = max(0f, min(boxH * fill, boxW / (em + arrowEm)))

        // Try every arrangement (readings beside the number in 1–3 columns, or in rows under it) and keep the one
        // that shows the most readings while the number keeps at least two thirds (four fifths on a short tile) of the size it could have on its own; ties
        // go to the bigger number. So a small overlay is all number, a wide one puts its readings beside it, and a
        // tall one stacks them under it: no empty half.
        val alone = heroPx(innerW, bodyH)
        // On a short tile, four fifths: at two thirds a small HR tile shrank its own number to fit two readings beside it.
        val floorPx = max(MIN_HERO, alone * (if (small) 0.8f else HERO_KEEP))
        val maxRows = floor((bodyH + CHIP_GAP) / (chipH + CHIP_GAP)).toInt().coerceAtLeast(0)
        var best = Arrangement(heroW = innerW, px = alone, chips = emptyList(), side = false, cols = 1, colW = 0f, rows = 0)
        // 0.75.2: every reading, always. He resizes and wants the same readings at every size, the number and the
        // readings growing together into the room (readings no bigger than half the number), not a giant number
        // beside tiny chips. Readings drop out only on a tile too small to show them all at a readable size.
        val all = shape.chips.indices.toList()
        var bestScore = -1f
        var bestH = 0f
        if (all.isNotEmpty()) {
            var hTry = min(15f * s * 1.4f, 48f)
            while (hTry >= MIN_CHIP_H) {
                val colNeed = all.maxOf { needPerH[it] } * hTry + 2f
                val n = all.size
                for (cols in 1..3) {
                    val rows = ceil(n / cols.toFloat()).toInt()
                    val blockH = rows * hTry + (rows - 1) * CHIP_GAP
                    if (blockH > bodyH) continue
                    val ws = (0 until cols).map { c -> all.filterIndexed { i, _ -> i / rows == c }.maxOfOrNull { needPerH[it] * hTry + 2f } ?: 0f }
                    val heroW = innerW - ws.sum() - (cols - 1) * COL_GAP - SIDE_GAP
                    if (heroW <= 0f) continue
                    val px = heroPx(heroW, bodyH)
                    if (px < MIN_HERO || hTry > px * 0.8f) continue
                    // A hole in the grid (one reading left alone in its column) counts against the layout.
                    val score = px + CHIP_WEIGHT * hTry - (cols * rows - n) * hTry * 1.5f
                    if (score > bestScore) { bestScore = score; bestH = hTry; best = Arrangement(heroW, px, all, side = true, cols = cols, colW = colNeed, rows = rows, colWs = ws) }
                }
                for (cols in 1..4) {
                    val usedCols = min(cols, n)
                    val cellW = (innerW - (usedCols - 1) * COL_GAP) / usedCols
                    val need = (0 until usedCols).map { c -> all.filterIndexed { i, _ -> i % usedCols == c }.maxOf { needPerH[it] * hTry + 2f } }
                    val free = innerW - (usedCols - 1) * COL_GAP - need.sum()
                    if (free < 0f) continue
                    // Each column gets what it needs, and the spare width is shared out evenly.
                    val ws = need.map { it + free / usedCols }
                    val rows = ceil(n / usedCols.toFloat()).toInt()
                    val heroBox = bodyH - rows * hTry - (rows - 1) * CHIP_GAP - CHIP_GAP
                    if (heroBox <= 0f) continue
                    val px = min(heroBox / lineK, innerW / (em + arrowEm))
                    if (px < MIN_HERO || hTry > px * 0.8f) continue
                    // A reading alone on its row ("a whole line by itself") counts against the layout.
                    val score = px + CHIP_WEIGHT * hTry - (usedCols * rows - n) * hTry * 1.5f
                    if (score > bestScore) { bestScore = score; bestH = hTry; best = Arrangement(innerW, px, all, side = false, cols = usedCols, colW = cellW, rows = rows, colWs = ws) }
                }
                hTry -= 1f
            }
        }
        if (bestScore > 0f) {
            val k = bestH / 15f
            chipH = bestH; chipLabel = 10.5f * k; chipValue = 12f * k; chipPadX = 3.5f * k
            needs = all.map { needPerH[it] * bestH + 2f }
        }
        fun consider(a: Arrangement) {
            if (a.chips.isEmpty() || a.px < floorPx) return
            val better = when {
                a.chips.size != best.chips.size -> a.chips.size > best.chips.size
                kotlin.math.abs(a.px - best.px) > 0.5f -> a.px > best.px
                else -> a.chips.sum() < best.chips.sum() // the same: the higher-priority readings
            }
            if (better) best = a
        }
        // A reading too wide for the room is skipped (the next one may fit); otherwise they keep their order.
        val widths = if (bestScore > 0f) emptyList() else needs.distinct().sorted()
        for (limit in widths) {
            val ok = needs.indices.filter { needs[it] <= limit }
            if (limit <= innerW * 0.6f) for (rows in 1..maxRows) for (cols in 1..3) {
                val chosen = ok.take(rows * cols)
                if (chosen.size <= (cols - 1) * rows) continue
                val usedCols = ceil(chosen.size / rows.toFloat()).toInt()
                val heroW = innerW - limit * usedCols - (usedCols - 1) * COL_GAP - SIDE_GAP
                if (heroW <= 0f) continue
                consider(Arrangement(heroW, heroPx(heroW, bodyH), chosen, side = true, cols = usedCols, colW = limit, rows = min(rows, chosen.size)))
            }
            if (limit <= innerW) for (rows in 1..maxRows) for (cols in 1..4) {
                val chosen = ok.take(rows * cols)
                if (chosen.size <= (rows - 1) * cols) continue
                val usedCols = min(cols, chosen.size)
                if (usedCols * limit + (usedCols - 1) * COL_GAP > innerW) continue
                val usedRows = ceil(chosen.size / usedCols.toFloat()).toInt()
                val heroBox = bodyH - usedRows * chipH - (usedRows - 1) * CHIP_GAP - CHIP_GAP
                if (heroBox <= 0f) continue
                consider(Arrangement(innerW, min(heroBox / lineK, innerW / (em + arrowEm)), chosen, side = false, cols = usedCols, colW = limit, rows = usedRows))
            }
        }

        val heroW = best.heroW
        val heroSize = max(4f, best.px)
        val chipBoxes = mutableListOf<PlacedChip>()
        var used: Float
        val heroH: Float
        if (best.side) {
            val blockH = best.rows * chipH + (best.rows - 1) * CHIP_GAP
            used = min(bodyH, max(heroSize * lineK, blockH))
            heroH = used
            val chipX = x0 + heroW + SIDE_GAP
            best.chips.forEachIndexed { i, chip ->
                val col = i / best.rows
                val row = i % best.rows
                val cx = if (best.colWs.isNotEmpty()) chipX + best.colWs.take(col).sum() + col * COL_GAP else chipX + col * (best.colW + COL_GAP)
                val cw = best.colWs.getOrNull(col) ?: best.colW
                chipBoxes += PlacedChip(chip, TileBox(cx, bodyTop + (used - blockH) / 2f + row * (chipH + CHIP_GAP), cw, chipH))
            }
        } else if (best.chips.isNotEmpty()) {
            heroH = heroSize * lineK
            val cellW = (innerW - (best.cols - 1) * COL_GAP) / best.cols
            best.chips.forEachIndexed { i, chip ->
                val c = i % best.cols
                val cx = if (best.colWs.isNotEmpty()) x0 + best.colWs.take(c).sum() + c * COL_GAP else x0 + c * (cellW + COL_GAP)
                chipBoxes += PlacedChip(chip, TileBox(cx, bodyTop + heroH + CHIP_GAP + (i / best.cols) * (chipH + CHIP_GAP), best.colWs.getOrNull(c) ?: cellW, chipH))
            }
            used = heroH + CHIP_GAP + best.rows * chipH + (best.rows - 1) * CHIP_GAP
        } else {
            heroH = min(bodyH, heroSize * lineK)
            used = heroH
        }
        // 0.64.2: a reading too wide for the column beside the number (Stress's "Moving  Vigorous" is twice "HRV 74")
        // gets a full-width row under them, taken from the trend's height (the trend keeps [TREND_MIN]). Before, it
        // was dropped and the room it needed sat empty.
        val trendFloor = min(trendPref, max(TREND_MIN, h * 0.13f))
        if (best.side) {
            val skipped = shape.chips.indices.filter { it !in best.chips }
            val room = bodyH - used + (if (showTrend) max(0f, trendPref - trendFloor) else 0f)
            if (skipped.isNotEmpty() && room >= chipH + CHIP_GAP) {
                var n = min(skipped.size, 3)
                while (n > 0 && (innerW - (n - 1) * COL_GAP) / n < skipped.take(n).maxOf { needs[it] }) n--
                if (n > 0) {
                    val cellW = (innerW - (n - 1) * COL_GAP) / n
                    val y = bodyTop + used + CHIP_GAP
                    skipped.take(n).forEachIndexed { i, chip -> chipBoxes += PlacedChip(chip, TileBox(x0 + i * (cellW + COL_GAP), y, cellW, chipH)) }
                    used += CHIP_GAP + chipH
                }
            }
        }
        val numberW = if (shape.heroIsWord) heroW else heroSize * em
        val arrowsW = if (arrowEm > 0f) heroSize * ARROWS_EM else 0f

        // What's left goes to the trend (it grows into spare height); with no trend the content is centred.
        val spare = bodyH - used
        val trend = if (showTrend) TileBox(x0, bodyTop + used + gap, innerW, max(trendFloor, trendPref + spare)) else null
        val shift = if (trend == null) max(0f, spare) / 2f else 0f
        // Beside its readings the number is centred on their block; above them it sits in its own row.
        val hero = TileBox(x0, bodyTop + shift, heroW, heroH)
        val chips = if (shift == 0f) chipBoxes else chipBoxes.map { it.copy(box = it.box.copy(y = it.box.y + shift)) }
        return TilePlan(
            head, nameSize, showUnit, unitSize, showWord, wordSize, wordPadX, headGap,
            hero, heroSize, numberW, arrowsW,
            chips, chipLabel, chipValue, chipPadX, trend
        )
    }

    /** [colWs]: 0.76.1, each column's own width (its widest reading), so one wide reading (Moving) doesn't make every column wide. */
    private data class Arrangement(val heroW: Float, val px: Float, val chips: List<Int>, val side: Boolean, val cols: Int, val colW: Float, val rows: Int, val colWs: List<Float> = emptyList())

    /** The full word when it fits the hero box at [size], else its short form ("Approaching climax" → "Approaching"). */
    fun pickWord(full: String, short: String?, size: Float, boxW: Float, measure: (String, Float, TileFont) -> Float): String =
        if (short == null || measure(full, size, TileFont.HeroWord) <= boxW) full else short
}

/** Column widths shared by every minimized pill on a screen, so a stack of them lines up like a vitals list. */
data class PillColumns(val name: Float, val number: Float, val value: Float, val unit: Float, val detail: Float, val word: Float) {
    /** The whole pill's width in dp. [compact] (the phone): name, reading and state word only. */
    fun width(compact: Boolean): Float =
        if (compact) PillLayout.C_PAD + name + PillLayout.C_GAP + value + (if (word > 0f) PillLayout.C_GAP + word else 0f) + PillLayout.C_PAD
        else PillLayout.PAD_L + TileLayout.BAR_W + PillLayout.GAP + name + PillLayout.GAP + value +
            PillLayout.GAP + detail + PillLayout.GAP + word + PillLayout.PAD_R
}

/**
 * The minimized pill: color tick, NAME, the number with its arrows (and unit), one supporting reading, and the state
 * word, each in a fixed column. The columns come from every pill minimized on that screen, never from the value
 * showing right now, so pills don't change width as readings change and a stack of them lines up. Pure; unit-tested.
 */
object PillLayout {
    const val PAD_L = 10f
    const val PAD_R = 6f
    const val GAP = 8f
    const val NAME = 11f
    const val NUMBER = 18f
    const val WORD_HERO = 15f
    const val UNIT = 11f
    const val DETAIL_LABEL = 11f
    const val DETAIL_VALUE = 12f
    const val WORD = 11f
    const val WORD_PAD_X = 7f
    const val ARROWS_W = 10f
    const val ARROWS_GAP = 3f
    const val UNIT_GAP = 4f

    /**
     * 0.63.4 compact pill (every screen): no color tick, tight sides, a smaller number and the state word as plain
     * colored text instead of a chip inside the pill. He asked twice for less empty space: the old one was 40 dp tall
     * and about half a phone wide.
     */
    const val C_PAD = 8f
    const val C_GAP = 5f
    const val C_NUMBER = 16f
    const val C_ARROWS_W = 9f
    const val C_ARROWS_GAP = 2f
    /** The compact pill's height in dp, and its corner radius. */
    const val C_HEIGHT = 28
    const val C_CORNER = 9f

    fun numberSize(compact: Boolean) = if (compact) C_NUMBER else NUMBER

    /** 0.64: the word's label inside the compact pill: the full overlay's label, with tight sides. */
    const val C_WORD_PAD = 5f
    /** ECG's live trace in its compact pill. */
    const val C_WAVE_W = 64f
    /** The trend strength at which the first arrow is drawn (TrendArrows' first threshold). */
    const val ARROWS_SHOWN = 0.12

    /**
     * 0.64 compact pill width from what it shows right now: name, number (+ arrows), the word's label or ECG's trace.
     * No fixed columns, so no empty space around a short number or word. Pure; tested.
     */
    fun compactWidth(name: Float, number: Float, arrows: Boolean, word: Float, wave: Float): Float = ceil(
        C_PAD + name + C_GAP + number + (if (arrows) C_ARROWS_GAP + C_ARROWS_W else 0f) +
            (if (word > 0f) C_GAP + word else 0f) + (if (wave > 0f) C_GAP + wave else 0f) + C_PAD
    )

    fun columns(shapes: List<TileShape>, compact: Boolean, measure: (String, Float, TileFont) -> Float): PillColumns {
        var name = 0f; var number = 0f; var value = 0f; var unit = 0f; var detail = 0f; var word = 0f
        for (s in shapes) {
            name = max(name, measure(s.name, NAME, TileFont.Name))
            if (s.heroIsWord) value = max(value, measure(s.heroTemplate, WORD_HERO, TileFont.HeroWord))
            else {
                val n = measure(s.heroTemplate, numberSize(compact), TileFont.Hero)
                number = max(number, n)
                val u = if (compact || s.unit.isBlank()) 0f else measure(s.unit, UNIT, TileFont.Plain)
                unit = max(unit, u)
            }
            if (!compact) detail = max(detail, measure(s.pillChip.label, DETAIL_LABEL, TileFont.Plain) + 4f + measure(s.pillChip.template, DETAIL_VALUE, s.pillChip.valueFont))
            s.wordTemplate?.let { word = max(word, measure(it, WORD, TileFont.Word) + (if (compact) 2f else 2 * WORD_PAD_X + 2f)) }
        }
        val arrows = if (compact) C_ARROWS_GAP + C_ARROWS_W else ARROWS_GAP + ARROWS_W
        val numberCol = if (number > 0f) number + arrows + (if (unit > 0f) UNIT_GAP + unit else 0f) else 0f
        return PillColumns(ceil(name), ceil(number), ceil(max(value, numberCol)), ceil(unit), ceil(detail), ceil(word))
    }
}
