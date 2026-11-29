package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.ui.CardType
import com.pulsepointlabs.sarahmonitor.ui.FitLayout
import com.pulsepointlabs.sarahmonitor.ui.GridLayoutEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.40.1: the telemetry boards never scroll. Everything fits; a resize that would squash a card is refused. */
class DashboardResizeTest {
    @Test fun dexBoardAlwaysShowsEveryRow() {
        val g = GridLayoutEngine
        assertEquals(16, g.fitRows(12))
        assertEquals(16, g.fitRows(16))
        assertEquals(20, g.fitRows(20))      // full screen on DeX: the Load / HRV trend row was cut off
        assertEquals(24, g.fitRows(24))
        assertEquals(30, g.fitRows(30))      // even a tall saved layout fits; it never scrolls
    }

    @Test fun dexResizeThatWouldSquashTheBoardIsRefused() {
        val g = GridLayoutEngine
        val board = g.defaultLayout
        val hr = board.first { it.type == CardType.HeartRate }
        // Make the heart card enormously tall: it grows only as far as the board stays within MAX_ROWS.
        val huge = g.placeWithinScreen(board, hr.copy(h = 40))
        assertTrue(huge.first { it.type == CardType.HeartRate }.h > hr.h)
        assertTrue(huge.filter { it.visible }.maxOf { it.bottom } <= g.MAX_ROWS)
        // A small resize still works.
        val grown = g.placeWithinScreen(board, hr.copy(h = hr.h + 1))
        assertEquals(hr.h + 1, grown.first { it.type == CardType.HeartRate }.h)
        assertTrue(grown.filter { it.visible }.maxOf { it.bottom } <= g.MAX_ROWS)
    }

    @Test fun aSensorCardComingBackPushesStretchedNeighborsDown() {
        val g = GridLayoutEngine
        val board = g.defaultLayout.filter { it.visible }
        val hr = board.first()
        // A neighbor stretched over the space where another card sits (as after arranging with a sensor hidden).
        val overlapping = board.map { if (it.type == hr.type) it else it } + listOf()
        val stretched = overlapping.map { if (it.type == hr.type) it.copy(w = 24) else it }
        val settled = g.settle(stretched)
        val vis = settled.filter { it.visible }
        for (i in vis.indices) for (j in vis.indices) if (i < j) assertFalse("${vis[i].type} overlaps ${vis[j].type}", vis[i].overlaps(vis[j]))
        // A layout with no overlaps is left as compact would leave it.
        assertEquals(g.compact(board), g.settle(board))
    }

    @Test fun phoneResizeRule() {
        // Shrinking the shortest row below the floor is refused; a change that doesn't make it worse is fine.
        assertFalse(FitLayout.resizeAllowed(shortestBefore = 120f, shortestAfter = 60f))
        assertTrue(FitLayout.resizeAllowed(shortestBefore = 120f, shortestAfter = 95f))
        assertTrue(FitLayout.resizeAllowed(shortestBefore = 60f, shortestAfter = 60f))
    }

    @Test fun growingACardTakesRoomFromTheTallestOthers() {
        val cards = GridLayoutEngine.defaultLayout.filter { it.visible }.sortedWith(compareBy({ it.y }, { it.x }))
            .map { if (it.type == CardType.Stress) it.copy(fitHeight = 250) else it }
        val grown = cards.map { if (it.type == CardType.HeartRate) it.copy(fitHeight = 200) else it }
        // A board height where everything fits now but growing the heart card alone would squeeze a row.
        val board = (300..1600 step 5).map { it.toFloat() }.first {
            FitLayout.shortestRowDp(cards, 2, it, 8f) >= FitLayout.MIN_ROW_DP && FitLayout.shortestRowDp(grown, 2, it, 8f) < FitLayout.MIN_ROW_DP
        }
        // Without making room the shortest row would be squeezed under the floor...
        assertTrue(FitLayout.shortestRowDp(grown, 2, board, 8f) < FitLayout.MIN_ROW_DP)
        // ...so the big Stress card gives up height and everything stays readable.
        val made = FitLayout.makeRoom(grown, CardType.HeartRate, 2, board, 8f)
        assertTrue(FitLayout.shortestRowDp(made, 2, board, 8f) >= FitLayout.MIN_ROW_DP)
        assertTrue(made.first { it.type == CardType.Stress }.fitHeight < 250)
        assertEquals(200, made.first { it.type == CardType.HeartRate }.fitHeight)
    }

    @Test fun phoneRowsShareTheScreen() {
        val cards = GridLayoutEngine.defaultLayout.filter { it.visible }
        val shortest = FitLayout.shortestRowDp(cards, 2, 700f, 8f)
        assertTrue("shortest $shortest", shortest > 0f)
        val bigHr = cards.map { if (it.type == CardType.HeartRate) it.copy(fitHeight = 300) else it }
        assertTrue(FitLayout.shortestRowDp(bigHr, 2, 700f, 8f) < shortest)
    }
}
