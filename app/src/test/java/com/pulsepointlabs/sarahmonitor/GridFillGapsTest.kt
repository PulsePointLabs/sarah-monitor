package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.ui.CardSlot
import com.pulsepointlabs.sarahmonitor.ui.CardType
import com.pulsepointlabs.sarahmonitor.ui.GridLayoutEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hidden sensor cards (no CIVET, no EMG) leave no empty patch on the DeX board, the cards beside them widen (never a
 * tall, narrow card), and a gap he makes himself stays his.
 */
class GridFillGapsTest {
    private val hide = CardType.entries.filter { it.sensor != null }.toSet()

    private fun fill(layout: List<CardSlot>): List<CardSlot> {
        val shown = GridLayoutEngine.settle(layout.map { if (it.type in hide) it.copy(visible = false) else it }, floatUp = false)
        return GridLayoutEngine.fillGaps(shown, anywhere = true)
    }

    @Test fun responseBoard() = check(GridLayoutEngine.responseLayout)

    @Test fun monitorBoard() = check(GridLayoutEngine.defaultLayout)

    @Test fun heartRateCardDoesNotTurnIntoATallColumn() {
        // 0.41.0: with pelvic and EMG hidden, the HR card floated up under their column and stretched the full height.
        val hr = fill(GridLayoutEngine.responseLayout).first { it.type == CardType.HeartRate }
        val orig = GridLayoutEngine.responseLayout.first { it.type == CardType.HeartRate }
        assertEquals(orig.h, hr.h)
    }

    @Test fun aCardHeShrinksStaysSmall() {
        // All sensors in use: nothing hidden, so a gap he leaves by shrinking a card isn't filled back in.
        val layout = GridLayoutEngine.defaultLayout.filter { it.visible }
        val first = layout.first()
        val shrunk = layout.map { if (it.type == first.type) it.copy(w = it.w - 1) else it }
        val filled = GridLayoutEngine.fillGaps(shrunk, withAll = shrunk)
        assertEquals(first.w - 1, filled.first { it.type == first.type }.w)
    }

    @Test fun shrinkingAWidenedCardSticks() {
        // Near-climax widens into the hidden pelvic column; he shrinks it back; it must not grow back.
        val layout = GridLayoutEngine.responseLayout
        val shown = fill(layout)
        val nc = shown.first { it.type == CardType.NearClimax }
        assertTrue("widened ${nc.w}", nc.w > 6)
        val edited = GridLayoutEngine.closeGaps(GridLayoutEngine.place(shown, nc.copy(w = 6)), CardType.NearClimax)
        val saved = GridLayoutEngine.parkHidden(edited, layout, hide)
        // The hidden pelvic card now waits below everything.
        val pelvic = saved.first { it.type == CardType.Pelvic }
        assertTrue(pelvic.y >= saved.filter { it.visible && it.type !in hide }.maxOf { it.bottom })
        assertEquals(6, fill(saved).first { it.type == CardType.NearClimax }.w)
    }

    @Test fun afterAResizeNeighborsCloseTheGap() {
        val layout = GridLayoutEngine.settle(GridLayoutEngine.responseLayout.filter { it.type !in hide })
        val nc = layout.first { it.type == CardType.NearClimax }
        val saved = GridLayoutEngine.closeGaps(GridLayoutEngine.place(layout, nc.copy(w = nc.w - 2)), CardType.NearClimax)
        assertEquals(nc.w - 2, saved.first { it.type == CardType.NearClimax }.w)
        val vis = saved.filter { it.visible }
        val bottom = vis.maxOf { it.bottom }
        for (y in 0 until bottom) for (x in 0 until GridLayoutEngine.COLUMNS)
            assertTrue("hole at $x,$y", vis.any { x >= it.x && x < it.right && y >= it.y && y < it.bottom })
    }

    private fun check(layout: List<CardSlot>) {
        val filled = fill(layout).filter { it.visible }
        val bottom = filled.maxOf { it.bottom }
        // Every cell some card covered (with the sensors in) is covered by a showing card now.
        val all = GridLayoutEngine.settle(layout, floatUp = false).filter { it.visible }
        for (y in 0 until bottom) for (x in 0 until GridLayoutEngine.COLUMNS) {
            if (all.none { x >= it.x && x < it.right && y >= it.y && y < it.bottom }) continue
            assertTrue("hole at $x,$y", filled.any { x >= it.x && x < it.right && y >= it.y && y < it.bottom })
        }
        // Nothing overlaps, and nothing hidden came back.
        filled.forEach { a -> filled.forEach { b -> if (a !== b) assertTrue("${a.type} over ${b.type}", !a.overlaps(b)) } }
        assertEquals(0, filled.count { it.type in hide })
    }
}
