package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.ui.CardSlot
import com.pulsepointlabs.sarahmonitor.ui.CardType
import com.pulsepointlabs.sarahmonitor.ui.FitLayout
import com.pulsepointlabs.sarahmonitor.ui.GridLayoutEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.42.2: moving and resizing on the DeX boards lands where he puts it and moves only what's in the way. */
class GridArrangeTest {
    private val board = GridLayoutEngine.responseLayout.filter { it.visible }
    private fun at(l: List<CardSlot>, t: CardType) = l.first { it.type == t }

    private fun assertTidy(l: List<CardSlot>) {
        val v = l.filter { it.visible }
        v.forEach { a ->
            assertTrue("$a inside", a.x >= 0 && a.right <= GridLayoutEngine.COLUMNS && a.y >= 0)
            assertTrue("$a min size", a.w >= a.type.minW && a.h >= a.type.minH)
            v.forEach { b -> if (a.type != b.type) assertFalse("$a overlaps $b", a.overlaps(b)) }
        }
        assertTrue("fits", v.maxOf { it.bottom } <= GridLayoutEngine.MAX_ROWS)
    }

    @Test fun sarahLiveIsOffTheBoards() {
        assertTrue(GridLayoutEngine.responseLayout.none { it.type == CardType.SarahLive })
        assertTrue(FitLayout.responseDefaults.none { it.type == CardType.SarahLive })
        // An old saved layout with the card drops it.
        val old = GridLayoutEngine.toJson(GridLayoutEngine.responseLayout + CardSlot(CardType.SarahLive, 18, 0, 6, 4))
        assertTrue(GridLayoutEngine.fromJson(old, GridLayoutEngine.responseLayout).none { it.type == CardType.SarahLive })
    }

    @Test fun droppingOnASameSizeCardSwapsThem() {
        // Matrix (0,4 6x4) dropped onto Hrv (6,4 6x4): Hrv takes Matrix's old place; nothing else moves.
        val out = GridLayoutEngine.dropAt(board, at(board, CardType.Matrix).copy(x = 6, y = 4))
        assertTidy(out)
        assertEquals(CardSlot(CardType.Matrix, 6, 4, 6, 4), at(out, CardType.Matrix))
        assertEquals(0, at(out, CardType.Hrv).x); assertEquals(4, at(out, CardType.Hrv).y)
        listOf(CardType.Phase, CardType.NearClimax, CardType.Cardiac, CardType.Load).forEach { assertEquals(at(board, it), at(out, it)) }
    }

    @Test fun theCardLandsWhereItIsDroppedAtItsSize() {
        // Recovery (3x4) dropped over Phase's spot: it lands there at 3x4; Phase gives way.
        val rec = at(board, CardType.Recovery)
        val out = GridLayoutEngine.dropAt(board, rec.copy(x = 0, y = 0))
        assertTidy(out)
        val r = at(out, CardType.Recovery)
        assertEquals(0, r.x); assertEquals(0, r.y); assertEquals(rec.w, r.w); assertEquals(rec.h, r.h)
    }

    @Test fun growingIntoANeighborThatCanShrinkShrinksIt() {
        // Phase (0,0 6x4) grows 2 columns right into Near-climax (6,0 6x4, min width 4): it gives up 2 columns, right edge kept.
        val out = GridLayoutEngine.dropAt(board, at(board, CardType.Phase).copy(w = 8))
        assertTidy(out)
        assertEquals(8, at(out, CardType.Phase).w)
        val nc = at(out, CardType.NearClimax)
        assertEquals(8, nc.x); assertEquals(12, nc.right); assertEquals(0, nc.y)
    }

    @Test fun heartRateDraggedAllTheWayRightKeepsTheBoardTidy() {
        // His case: heart rate stretched to the right edge across the narrow cards beside it.
        val l = listOf(
            CardSlot(CardType.Phase, 0, 0, 12, 4), CardSlot(CardType.HeartRate, 12, 0, 6, 4),
            CardSlot(CardType.Recovery, 18, 0, 3, 4), CardSlot(CardType.Respiration, 21, 0, 3, 4),
            CardSlot(CardType.Matrix, 0, 4, 6, 4), CardSlot(CardType.NearClimax, 6, 4, 12, 4), CardSlot(CardType.Load, 18, 4, 6, 4),
            CardSlot(CardType.Hrv, 0, 8, 24, 4), CardSlot(CardType.ResponseTimeline, 0, 12, 24, 4)
        )
        val out = GridLayoutEngine.dropAt(l, at(l, CardType.HeartRate).copy(w = 12))
        assertTidy(out)
        val hr = at(out, CardType.HeartRate)
        assertEquals(12, hr.x); assertEquals(24, hr.right)
        // Everything still on one screen, and the cards on the left half didn't move.
        assertTrue(out.maxOf { it.bottom } <= GridLayoutEngine.SCREEN_ROWS)
        assertEquals(at(l, CardType.Phase), at(out, CardType.Phase))
        assertEquals(0, at(out, CardType.Matrix).x)
    }

    @Test fun cardsPushedAsideStayReadable() {
        // What the emulator showed: HRV stretched to the right edge squeezed Recovery into a flat 2-row ribbon.
        val hrv = at(board, CardType.Hrv)
        val out = GridLayoutEngine.dropAt(board, hrv.copy(w = 24 - hrv.x))
        assertTidy(out)
        assertEquals(24, at(out, CardType.Hrv).right)
        out.filter { it.visible && it.type != CardType.Hrv }.forEach { c ->
            val was = at(board, c.type)
            assertTrue("$c too short", c.h >= minOf(GridLayoutEngine.READABLE_ROWS, was.h))
            assertTrue("$c a ribbon", c.w <= was.w || c.w <= c.h * 5)
        }
    }

    @Test fun anyDropLeavesATidyBoard() {
        // Every card dropped at a spread of places and sizes: never an overlap, never off the board.
        board.forEach { c ->
            for (x in 0..18 step 3) for (y in 0..12 step 3) {
                val out = GridLayoutEngine.dropAt(board, c.copy(x = x, y = y))
                assertTidy(out)
            }
            val grown = GridLayoutEngine.dropAt(board, c.copy(w = minOf(24 - c.x, c.w + 6), h = c.h + 2))
            assertTidy(grown)
        }
    }
}
