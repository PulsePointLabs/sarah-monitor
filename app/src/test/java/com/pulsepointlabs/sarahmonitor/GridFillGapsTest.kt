package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.ui.CardType
import com.pulsepointlabs.sarahmonitor.ui.GridLayoutEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hidden sensor cards (no CIVET, no EMG) leave no empty patch on the DeX board. */
class GridFillGapsTest {
    @Test fun responseBoard() = check(GridLayoutEngine.responseLayout)

    @Test fun monitorBoard() = check(GridLayoutEngine.defaultLayout)

    private fun check(layout: List<com.pulsepointlabs.sarahmonitor.ui.CardSlot>) {
        val hide = CardType.entries.filter { it.sensor != null }.toSet()
        val shown = GridLayoutEngine.compact(layout.map { if (it.type in hide) it.copy(visible = false) else it })
        val filled = GridLayoutEngine.fillGaps(shown).filter { it.visible }
        val bottom = filled.maxOf { it.bottom }
        // Every grid cell above the bottom is covered by some card.
        for (y in 0 until bottom) for (x in 0 until GridLayoutEngine.COLUMNS) {
            assertTrue("hole at $x,$y", filled.any { x >= it.x && x < it.right && y >= it.y && y < it.bottom })
        }
        // Nothing overlaps, and nothing hidden came back.
        filled.forEach { a -> filled.forEach { b -> if (a !== b) assertTrue("${a.type} over ${b.type}", !a.overlaps(b)) } }
        assertEquals(0, filled.count { it.type in hide })
    }
}
