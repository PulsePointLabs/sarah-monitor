package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.ui.Area
import com.pulsepointlabs.sarahmonitor.ui.BoardTree
import com.pulsepointlabs.sarahmonitor.ui.CardSlot
import com.pulsepointlabs.sarahmonitor.ui.CardType
import com.pulsepointlabs.sarahmonitor.ui.DropZone
import com.pulsepointlabs.sarahmonitor.ui.GridLayoutEngine
import com.pulsepointlabs.sarahmonitor.ui.Side
import com.pulsepointlabs.sarahmonitor.ui.Tile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.43.0: the DeX boards are tiles. Whatever he does, the cards cover the whole screen: no gaps, nothing hidden. */
class BoardTreeTest {
    private val W = 1800f
    private val H = 1000f
    private val G = 9f
    private val response = BoardTree.fromSlots(GridLayoutEngine.responseLayout)!!
    private val monitor = BoardTree.fromSlots(GridLayoutEngine.defaultLayout)!!

    /** Every shown card is on the board, nothing overlaps, and the cards plus the gaps between them cover it all. */
    private fun assertTiles(t: Tile?, shown: (CardType) -> Boolean = { true }, mins: Boolean = true) {
        val a = BoardTree.layout(t, W, H, G, shown)
        assertEquals(BoardTree.types(t).filter(shown).toSet(), a.keys)
        a.values.forEach { r -> assertTrue("$r on board", r.l >= -0.01f && r.t >= -0.01f && r.r <= W + 0.01f && r.b <= H + 0.01f) }
        val list = a.entries.toList()
        for (i in list.indices) for (j in i + 1 until list.size) {
            val p = list[i].value; val q = list[j].value
            val overlap = minOf(p.r, q.r) - maxOf(p.l, q.l) > 0.5f && minOf(p.b, q.b) - maxOf(p.t, q.t) > 0.5f
            assertFalse("${list[i].key} overlaps ${list[j].key}", overlap)
        }
        // Coverage: sample the board; every point is in a card or within one gap of one.
        var y = 2f
        while (y < H) {
            var x = 2f
            while (x < W) {
                assertTrue("hole at $x,$y", a.values.any { it.grow(G + 0.5f).contains(x, y) })
                x += 37f
            }
            y += 29f
        }
        if (mins) a.forEach { (c, r) ->
            assertTrue("$c too narrow: ${r.w}", r.w >= (W + G) / 24 * c.minW - G - 1f)
            assertTrue("$c too short: ${r.h}", r.h >= (H + G) / 16 * c.minH - G - 1f)
        }
    }

    @Test fun defaultsKeepEveryVisibleCardAndTile() {
        assertEquals(GridLayoutEngine.responseLayout.filter { it.visible }.map { it.type }.toSet(), BoardTree.types(response).toSet())
        assertEquals(GridLayoutEngine.defaultLayout.filter { it.visible }.map { it.type }.toSet(), BoardTree.types(monitor).toSet())
        assertTiles(response); assertTiles(monitor)
    }

    @Test fun anOldLayoutWithGapsAndCardsBelowTheScreenComesInWhole() {
        // Like his screenshot: holes, and cards pushed far below the screen.
        val old = listOf(
            CardSlot(CardType.HeartRate, 0, 0, 7, 5), CardSlot(CardType.Hrv, 7, 2, 4, 3), CardSlot(CardType.Phase, 11, 0, 13, 6),
            CardSlot(CardType.Load, 0, 5, 6, 4), CardSlot(CardType.NearClimax, 6, 5, 5, 4), CardSlot(CardType.Matrix, 13, 6, 11, 5),
            CardSlot(CardType.Recovery, 0, 9, 7, 3), CardSlot(CardType.ResponseTimeline, 7, 9, 6, 3), CardSlot(CardType.Cardiac, 13, 11, 11, 6),
            CardSlot(CardType.HrTrend, 0, 12, 13, 4), CardSlot(CardType.Respiration, 0, 24, 6, 4), CardSlot(CardType.QuickMarks, 6, 30, 6, 4)
        )
        val t = BoardTree.fromSlots(old)
        assertEquals(old.map { it.type }.toSet(), BoardTree.types(t).toSet())
        assertTiles(t, mins = false)
    }

    @Test fun droppingOnAnEdgeAlwaysLeavesAFullBoard() {
        // Every card dropped on every side of every other card (and every board edge): tiles, or "no room".
        for (t0 in listOf(response, monitor)) {
            val cards = BoardTree.types(t0)
            for (m in cards) {
                val zones = cards.filter { it != m }.flatMap { c -> Side.entries.map { DropZone(c, it) } } + listOf(Side.Left, Side.Right, Side.Top, Side.Bottom).map { DropZone(null, it) }
                for (z in zones) {
                    val out = BoardTree.drop(t0, m, z, W, H, G) ?: continue
                    assertEquals(cards.toSet(), BoardTree.types(out).toSet())
                    assertTiles(out)
                }
            }
        }
    }

    @Test fun aWideCardDroppedIntoARowOfSquaresBecomesOneOfThem() {
        // A row of three square-ish cards on top, a wide timeline below.
        val t = Tile.Split(false, listOf(
            Tile.Split(true, listOf(Tile.Card(CardType.HeartRate), Tile.Card(CardType.Hrv), Tile.Card(CardType.Load)), listOf(1f, 1f, 1f)),
            Tile.Card(CardType.Cardiac), Tile.Card(CardType.Phase)
        ), listOf(1f, 1f, 1f))
        val out = BoardTree.drop(t, CardType.Cardiac, DropZone(CardType.Load, Side.Right), W, H, G)!!
        val a = BoardTree.layout(out, W, H, G)
        val hr = a.getValue(CardType.HeartRate); val c = a.getValue(CardType.Cardiac)
        assertEquals(hr.w, c.w, 2f); assertEquals(hr.h, c.h, 2f); assertEquals(hr.t, c.t, 1f)
        assertTrue(c.r > a.getValue(CardType.Load).r)
        assertTiles(out)
    }

    @Test fun centerSwaps() {
        val out = BoardTree.drop(response, CardType.Phase, DropZone(CardType.Cardiac, Side.Center), W, H, G)!!
        val before = BoardTree.layout(response, W, H, G); val after = BoardTree.layout(out, W, H, G)
        assertEquals(before[CardType.Phase], after[CardType.Cardiac])
        assertEquals(before[CardType.Cardiac], after[CardType.Phase])
    }

    @Test fun droppingBesideACardLandsOnThatSide() {
        val out = BoardTree.drop(response, CardType.HeartRate, DropZone(CardType.Phase, Side.Bottom), W, H, G)!!
        val a = BoardTree.layout(out, W, H, G)
        assertEquals(a.getValue(CardType.Phase).b + G, a.getValue(CardType.HeartRate).t, 1f)
        assertEquals(a.getValue(CardType.Phase).l, a.getValue(CardType.HeartRate).l, 1f)
    }

    @Test fun boardEdgeMakesAFullHeightColumn() {
        val out = BoardTree.drop(response, CardType.HeartRate, DropZone(null, Side.Right), W, H, G)!!
        val hr = BoardTree.layout(out, W, H, G).getValue(CardType.HeartRate)
        assertEquals(0f, hr.t, 0.5f); assertEquals(H, hr.b, 0.5f); assertEquals(W, hr.r, 0.5f)
    }

    @Test fun noRoomWhenACardCantFit() {
        // Seven cards stacked in one column can't all keep their minimum height (3 rows of 16 each).
        val col = Tile.Split(false, listOf(CardType.HeartRate, CardType.Hrv, CardType.Phase, CardType.Matrix, CardType.NearClimax).map { Tile.Card(it) }, List(5) { 1f })
        val t = Tile.Split(true, listOf(col, Tile.Card(CardType.Cardiac)), listOf(1f, 1f))
        assertNull(BoardTree.drop(t, CardType.Cardiac, DropZone(CardType.Matrix, Side.Bottom), W, H, G))
    }

    @Test fun resizingALineStopsAtTheMinimumAndKeepsTheBoardFull() {
        val lines = BoardTree.dividers(response, W, H, G)
        assertTrue(lines.isNotEmpty())
        for (line in lines) for (delta in listOf(-5000f, -200f, 120f, 5000f)) {
            val out = BoardTree.resize(response, line, delta, W, H, G)
            assertTiles(out)
        }
        // A real move moves it.
        val first = lines.first { it.across }
        val out = BoardTree.resize(response, first, 100f, W, H, G)
        val moved = BoardTree.dividers(out, W, H, G).first { it.path == first.path && it.a == first.a }
        assertEquals(first.area.l + 100f, moved.area.l, 1f)
    }

    @Test fun aSensorCardThatIsOffLeavesNoHole() {
        val noPelvic: (CardType) -> Boolean = { it != CardType.Pelvic && it != CardType.Emg }
        assertTiles(response, noPelvic, mins = false)
        assertTiles(monitor, { it.sensor == null }, mins = false)
        // ...and moving things while it's off keeps it in the board for when it's back.
        val out = BoardTree.drop(response, CardType.HeartRate, DropZone(CardType.Phase, Side.Right), W, H, G, noPelvic)!!
        assertTrue(CardType.Pelvic in BoardTree.types(out))
        assertTiles(out, noPelvic)
    }

    @Test fun turningACardOnPutsItOnScreen() {
        var t: Tile? = response
        listOf(CardType.HrTrend, CardType.Ecg, CardType.BloodPressure).forEach { c ->
            t = BoardTree.add(t, c)
            assertTrue(c in BoardTree.layout(t, W, H, G).keys)
        }
        assertTiles(t, mins = false)
        val off = BoardTree.remove(t, CardType.Ecg)
        assertFalse(CardType.Ecg in BoardTree.types(off))
        assertTiles(off, mins = false)
    }

    @Test fun aCrampedOldLayoutCanStillBeRearranged() {
        // His saved board had cards buried far below the screen: brought in, it's tight. Moves must still work, and
        // fitting it to the screen gives every card its minimum where the board has room.
        val old = (0 until 9).map { i -> CardSlot(listOf(CardType.Phase, CardType.NearClimax, CardType.Matrix, CardType.Hrv, CardType.Recovery, CardType.Respiration, CardType.Load, CardType.QuickMarks, CardType.HeartRate)[i], (i % 2) * 12, (i / 2) * 3, 12, 3) } +
            CardSlot(CardType.Cardiac, 0, 15, 24, 3) + CardSlot(CardType.HrTrend, 0, 40, 24, 3)
        val t = BoardTree.fit(BoardTree.fromSlots(old), W, H, G)!!
        assertTiles(t, mins = false)
        var moved = 0
        BoardTree.types(t).forEach { m ->
            BoardTree.types(t).filter { it != m }.forEach { c ->
                BoardTree.drop(t, m, DropZone(c, Side.Right), W, H, G)?.let { assertTiles(it, mins = false); moved++ }
            }
        }
        assertTrue("moves work on a tight board ($moved)", moved > 20)
        val line = BoardTree.dividers(t, W, H, G).first()
        assertTiles(BoardTree.resize(t, line, 80f, W, H, G), mins = false)
    }

    @Test fun turningCardsOnNeverCrushesTheRest() {
        // What the emulator showed: two cards turned on became full-width rows and squashed every row above them.
        var t: Tile? = response
        val before = BoardTree.layout(response, W, H, G)
        listOf(CardType.HrTrend, CardType.Ecg).forEach { t = BoardTree.add(t, it, W, H, G) }
        val after = BoardTree.layout(t, W, H, G)
        // Only the cards that were split to make room got smaller; everything else is untouched.
        val changed = before.keys.filter { before[it] != after[it] }
        assertTrue("changed: $changed", changed.size <= 6)
        listOf(CardType.Phase, CardType.NearClimax, CardType.QuickMarks, CardType.Matrix).forEach { assertEquals(before[it], after[it]) }
        assertEquals(0f, BoardTree.shortfall(t, W, H, G), 1f)
    }

    @Test fun zonesFollowThePointer() {
        val a = mapOf(CardType.Phase to Area(0f, 0f, 900f, 500f), CardType.Hrv to Area(909f, 0f, 1800f, 500f))
        assertEquals(DropZone(CardType.Phase, Side.Center), BoardTree.zoneAt(a, 450f, 250f, W, H, 30f))
        assertEquals(DropZone(CardType.Phase, Side.Right), BoardTree.zoneAt(a, 850f, 250f, W, H, 30f))
        assertEquals(DropZone(CardType.Hrv, Side.Bottom), BoardTree.zoneAt(a, 1350f, 480f, W, H, 30f))
        assertEquals(DropZone(null, Side.Left), BoardTree.zoneAt(a, 10f, 250f, W, H, 30f))
    }

    @Test fun savesAndLoads() {
        val json = BoardTree.toJson(response)
        assertEquals(response, BoardTree.fromJson(json, CardType.entries.toSet()))
        // A card this board doesn't have is dropped; its neighbors take the space.
        val noPhase = BoardTree.fromJson(json, CardType.entries.toSet() - CardType.Phase)
        assertNotNull(noPhase); assertFalse(CardType.Phase in BoardTree.types(noPhase))
        assertTiles(noPhase, mins = false)
        assertNull(BoardTree.fromJson("garbage", CardType.entries.toSet()))
    }
}
