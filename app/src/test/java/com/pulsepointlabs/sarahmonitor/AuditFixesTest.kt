package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.ble.ConnectionState
import com.pulsepointlabs.sarahmonitor.response.ResponsePhase
import com.pulsepointlabs.sarahmonitor.review.ChipRows
import com.pulsepointlabs.sarahmonitor.review.SampleCount
import com.pulsepointlabs.sarahmonitor.review.SessionList
import com.pulsepointlabs.sarahmonitor.session.MomentPhase
import com.pulsepointlabs.sarahmonitor.session.OrphanWatch
import com.pulsepointlabs.sarahmonitor.session.SessionEntity
import com.pulsepointlabs.sarahmonitor.ui.AxisLabels
import com.pulsepointlabs.sarahmonitor.ui.Strap
import com.pulsepointlabs.sarahmonitor.ui.strapOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.58: the fixes from the Dec 9 audit, each pinned. */
class AuditFixesTest {
    private val min = 60_000L

    @Test fun anOrphanedRecordingIsAskedAboutThenEnded() {
        val start = 1_000_000_000L
        val last = start + 20 * min
        // Data still coming: nothing to do.
        assertEquals(OrphanWatch.Step.Fine, OrphanWatch.step("s", start, last, last + 5 * min, null, 0L))
        // 10 minutes of nothing: ask.
        val asked = OrphanWatch.step("s", start, last, last + 11 * min, null, 0L)
        assertTrue(asked is OrphanWatch.Step.AskNow)
        val ask = (asked as OrphanWatch.Step.AskNow).ask
        // Nobody answered: it ends at the last data, not now.
        assertEquals(OrphanWatch.Step.EndNow(last), OrphanWatch.step("s", start, last, ask.endsAt + 1, ask, 0L))
        // "Keep going" holds it off.
        assertEquals(OrphanWatch.Step.Fine, OrphanWatch.step("s", start, last, last + 12 * min, null, last + 40 * min))
        // An app restart hours later: ended right away, at the last data.
        assertEquals(OrphanWatch.Step.EndNow(last), OrphanWatch.step("s", start, last, last + 263 * 60 * min, null, 0L))
        // A recording with nothing at all counts from its start.
        assertTrue(OrphanWatch.step("s", start, null, start + 11 * min, null, 0L) is OrphanWatch.Step.AskNow)
    }

    @Test fun chipRowsNeverStrandOne() {
        // Seven fit on the first line and one wraps alone, greedy; balanced is 4 + 4.
        val w = List(8) { 100 }
        assertEquals(listOf(7, 1), ChipRows.greedy(w, 760, 6).map { it.size })
        assertEquals(listOf(4, 4), ChipRows.balance(w, 760, 6).map { it.size })
        // Everything fits: one row, untouched.
        assertEquals(listOf(3), ChipRows.balance(List(3) { 100 }, 760, 6).map { it.size })
        assertEquals(emptyList<List<Int>>(), ChipRows.balance(emptyList(), 760, 6))
    }

    @Test fun axisLabelsNeverTouch() {
        // A short chart: 0 and 10 eight pixels apart; only the top one is drawn.
        assertEquals(listOf(false, true), AxisLabels.keep(listOf(48f, 40f), 20f, 100f))
        // Room for both.
        assertEquals(listOf(true, true), AxisLabels.keep(listOf(80f, 20f), 20f, 100f))
        // Nothing on top of the time labels.
        assertEquals(listOf(false, true), AxisLabels.keep(listOf(105f, 40f), 20f, 100f))
    }

    @Test fun sampleCountsComeOutOfTheText() {
        assertEquals("HR rise +12" to 3, SampleCount.split("HR rise +12 (n=3)"))
        assertEquals("Climaxed" to 2, SampleCount.split("Climaxed (n=2)"))
        assertEquals("first time logged" to null, SampleCount.split("first time logged"))
    }

    @Test fun shortEmptyTestsFold() {
        val t = 1_000_000_000L
        assertTrue(SessionList.isShortTest(SessionEntity("a", "t", t, t + 42_000L)))
        assertFalse(SessionList.isShortTest(SessionEntity("b", "t", t, t + 42_000L, averageHr = 70.0)))
        assertFalse(SessionList.isShortTest(SessionEntity("c", "t", t, t + 42_000L, markerCount = 1)))
        assertFalse(SessionList.isShortTest(SessionEntity("d", "t", t, t + 5 * min)))
        assertFalse(SessionList.isShortTest(SessionEntity("e", "t", t, null)))
    }

    @Test fun aMarkAndTheDetectorAreToldApart() {
        assertEquals(false, MomentPhase.agrees(setOf("near"), ResponsePhase.Building))
        assertEquals(true, MomentPhase.agrees(setOf("near"), ResponsePhase.Approaching))
        assertEquals(true, MomentPhase.agrees(setOf("orgasm"), ResponsePhase.Climax))
        assertNull(MomentPhase.agrees(setOf("stimulation"), ResponsePhase.Building))
    }

    @Test fun oneWordForTheStrap() {
        assertEquals(Strap.Live, strapOf(ConnectionState.Connected, 1_000L))
        assertEquals(Strap.Off, strapOf(ConnectionState.Connected, 60_000L))
        assertEquals(Strap.Off, strapOf(ConnectionState.Disconnected, null))
        assertEquals(Strap.Connecting, strapOf(ConnectionState.Reconnecting, null))
        assertEquals(Strap.NotSetUp, strapOf(ConnectionState.NotConfigured, null))
    }
}
