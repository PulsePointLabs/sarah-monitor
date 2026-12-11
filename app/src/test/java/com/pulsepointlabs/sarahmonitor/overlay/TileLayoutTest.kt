package com.pulsepointlabs.sarahmonitor.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one overlay layout, checked for every overlay at every size from its minimum up to a big DeX window: nothing
 * outside the tile, nothing on top of anything else, every label on one line and whole, the number never cut, the
 * trend filling the spare height, and the minimized pills all the same width whatever they show.
 */
class TileLayoutTest {
    /** Roboto-ish widths (dp per dp of font size), close enough to check the layout's arithmetic. */
    private val measure: (String, Float, TileFont) -> Float = { text, size, font ->
        text.sumOf { c ->
            when (font) {
                TileFont.Name -> if (c == ' ' || c == 'I') 0.34 else 0.72
                TileFont.Value, TileFont.Hero -> 0.6
                TileFont.HeroWord -> if (c.isUpperCase()) 0.68 else 0.58
                TileFont.Word -> if (c == ' ') 0.25 else 0.58
                TileFont.Plain -> if (c == ' ') 0.25 else 0.55
            }
        }.toFloat() * size
    }

    private val kinds = OverlayKind.entries.filter { it.card != null }
    private val contexts = listOf(ShapeContext(), ShapeContext(exploring = true, climaxLogic = false), ShapeContext(tension = false))
    private val tol = 0.51f

    private fun sizes(kind: OverlayKind): List<Pair<Float, Float>> {
        val ws = (listOf(kind.minWidthDp) + (80..600 step 13)).filter { it >= kind.minWidthDp }
        val hs = listOf(44) + (50..400 step 11)
        return ws.flatMap { w -> hs.map { h -> w.toFloat() to h.toFloat() } }
    }

    private fun inside(b: TileBox, w: Float, h: Float) = b.x >= -tol && b.y >= -tol && b.right <= w + tol && b.bottom <= h + tol
    private fun overlap(a: TileBox, b: TileBox) = a.x < b.right - tol && b.x < a.right - tol && a.y < b.bottom - tol && b.y < a.bottom - tol

    @Test fun everyOverlayFitsAtEverySize() {
        for (c in contexts) for (kind in kinds) {
            val shape = TileShapes.of(kind, c)!!
            for ((w, h) in sizes(kind)) {
                val p = TileLayout.plan(w, h, shape, measure)
                val at = "$kind ${w.toInt()}×${h.toInt()}"
                // The name bar: name, unit and word on one line, inside the bar.
                assertTrue("$at head", inside(p.head, w, h))
                var line = TileLayout.BAR_W + p.gap + measure(shape.name, p.nameSize, TileFont.Name)
                if (p.showUnit) line += p.gap + measure(shape.unit, p.unitSize, TileFont.Plain)
                if (p.showWord) line += p.gap + measure(shape.wordTemplate!!, p.wordSize, TileFont.Word) + 2 * p.wordPadX + 2f
                assertTrue("$at name bar $line > ${p.head.w}", line <= p.head.w + tol)
                assertTrue("$at name readable (${p.nameSize})", p.nameSize >= 9.5f)
                // The big reading: whole, never cut.
                assertTrue("$at hero", inside(p.hero, w, h))
                val heroW = if (shape.heroIsWord) measure(shape.heroTemplate, p.heroSize, TileFont.HeroWord)
                    else p.numberW + if (shape.arrows) p.heroSize * (TileLayout.ARROWS_EM + TileLayout.ARROWS_GAP_EM) else 0f
                assertTrue("$at hero width $heroW > ${p.hero.w}", heroW <= p.hero.w + tol)
                assertTrue("$at hero height ${p.heroSize} in ${p.hero.h}", p.heroSize * 0.8f <= p.hero.h + tol)
                assertTrue("$at hero readable (${p.heroSize})", p.heroSize >= 12f)
                // Readings: one line each, whole, in the tile, clear of everything else.
                val boxes = listOfNotNull(p.hero, p.trend) + p.chips.map { it.box }
                p.chips.forEach { pc ->
                    val chip = shape.chips[pc.index]
                    val need = measure(chip.label, p.chipLabelSize, TileFont.Plain) + measure(chip.template, p.chipValueSize, TileFont.Value) + 3 * p.chipPadX + 2f
                    assertTrue("$at chip ${chip.label} $need > ${pc.box.w}", need <= pc.box.w + tol)
                    assertTrue("$at chip inside", inside(pc.box, w, h))
                }
                assertEquals("$at chips shown once", p.chips.size, p.chips.map { it.index }.toSet().size)
                for (i in boxes.indices) for (j in i + 1 until boxes.size) assertTrue("$at overlap ${boxes[i]} ${boxes[j]}", !overlap(boxes[i], boxes[j]))
                p.trend?.let { t ->
                    assertTrue("$at trend inside", inside(t, w, h))
                    // The trend reaches the bottom edge: no empty band under it.
                    assertEquals("$at trend bottom", h - TileLayout.BORDER - (if (h < 70f) 4f else 6f * minOf(TileLayout.scale(w, h), 1.6f)), t.bottom, 0.6f)
                }
            }
        }
    }

    @Test fun readingsUseTheWidthOfAWideOverlay() {
        // A short, wide overlay puts its readings beside the number instead of leaving the width empty.
        val p = TileLayout.plan(260f, 70f, TileShapes.of(OverlayKind.HeartRate)!!, measure)
        assertTrue("chips beside the number", p.chips.isNotEmpty() && p.chips.all { it.box.x > p.hero.x + 20f })
        // A big one shows most of its readings and a trend, and a bigger one all of them.
        val big = TileLayout.plan(320f, 220f, TileShapes.of(OverlayKind.NearClimax)!!, measure)
        assertTrue(big.chips.size >= 4)
        assertTrue(big.trend != null)
        assertEquals(6, TileLayout.plan(480f, 300f, TileShapes.of(OverlayKind.NearClimax)!!, measure).chips.size)
    }

    @Test fun piecesDropInOrderAsItShrinks() {
        val shape = TileShapes.of(OverlayKind.HeartRate)!!
        val tiny = TileLayout.plan(76f, 44f, shape, measure)
        assertTrue("tiny: no readings", tiny.chips.isEmpty())
        assertTrue("tiny: no trend", tiny.trend == null)
        assertTrue("tiny: name and number only", !tiny.showWord)
        val mid = TileLayout.plan(170f, 100f, shape, measure)
        assertTrue("mid: word and unit", mid.showWord && mid.showUnit)
        assertTrue("mid: trend", mid.trend != null)
    }

    @Test fun phaseWordSizeDoesNotDependOnThePhase() {
        val shape = TileShapes.of(OverlayKind.Phase)!!
        val p = TileLayout.plan(200f, 120f, shape, measure)
        // "Approaching climax" doesn't fit at the phase size: it shows its short form, at the same size.
        assertEquals("Approaching", TileLayout.pickWord("Approaching climax", "Approaching", p.heroSize, p.hero.w, measure))
        assertEquals("Building", TileLayout.pickWord("Building", null, p.heroSize, p.hero.w, measure))
        val wide = TileLayout.plan(600f, 56f, shape, measure)
        assertEquals("Approaching climax", TileLayout.pickWord("Approaching climax", "Approaching", wide.heroSize, wide.hero.w, measure))
    }

    /** 0.64: the compact pill is only as wide as what it shows: no gap around a short number or a short word. */
    @Test fun compactPillFitsItsContent() {
        val name = measure("STRESS", PillLayout.NAME, TileFont.Name)
        fun w(n: String, word: String) = PillLayout.compactWidth(name, measure(n, PillLayout.C_NUMBER, TileFont.Hero), true,
            measure(word, PillLayout.WORD, TileFont.Word) + 2 * PillLayout.C_WORD_PAD, 0f)
        val small = w("1", "Calm")
        val big = w("100", "Elevated")
        assertTrue("$small < $big", small < big)
        // Nothing but the pieces and the fixed gaps.
        val pieces = name + measure("1", PillLayout.C_NUMBER, TileFont.Hero) + PillLayout.C_ARROWS_GAP + PillLayout.C_ARROWS_W +
            measure("Calm", PillLayout.WORD, TileFont.Word) + 2 * PillLayout.C_WORD_PAD
        assertTrue(small - pieces <= 2 * PillLayout.C_PAD + 2 * PillLayout.C_GAP + 1f)
        // ECG: the trace instead of the word.
        assertTrue(PillLayout.compactWidth(name, 20f, true, 0f, PillLayout.C_WAVE_W) >= PillLayout.C_WAVE_W + 20f)
        assertTrue("phone pill $big", big <= 180f)
    }

    @Test fun pillsShareOneWidth() {
        val shapes = kinds.mapNotNull { TileShapes.of(it) }
        for (compact in listOf(false, true)) {
            val cols = PillLayout.columns(shapes, compact, measure)
            // Every pill on a screen uses the same columns, so they all have the same width.
            val w = cols.width(compact)
            assertTrue("pill width $w", w in 120f..470f)
            shapes.forEach { s ->
                assertTrue("${s.name} name", measure(s.name, PillLayout.NAME, TileFont.Name) <= cols.name + tol)
                s.wordTemplate?.let { assertTrue("${s.name} word", measure(it, PillLayout.WORD, TileFont.Word) + (if (compact) 2f else 2 * PillLayout.WORD_PAD_X + 2f) <= cols.word + tol) }
            }
        }
        // 0.63.4: the phone's three usual pills (stress, HRV, HR) stay well under half a phone wide (411 dp).
        val usual = listOf(OverlayKind.Stress, OverlayKind.Hrv, OverlayKind.HeartRate).mapNotNull { TileShapes.of(it) }
        val compactCols = PillLayout.columns(usual, true, measure)
        val compactW = compactCols.width(true)
        assertTrue("compact pill $compactW", compactW <= 172f)
        assertTrue(compactW < PillLayout.columns(usual, false, measure).width(false) * 0.8f)
        // Fewer pills minimized: narrower columns (just what those need).
        val two = PillLayout.columns(listOf(TileShapes.of(OverlayKind.HeartRate)!!, TileShapes.of(OverlayKind.Hrv)!!), false, measure)
        assertTrue(two.width(false) < PillLayout.columns(shapes, false, measure).width(false))
    }
}
