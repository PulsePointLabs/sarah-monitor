package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.PelvicProcessor
import com.pulsepointlabs.sarahmonitor.core.PressureQuality
import com.pulsepointlabs.sarahmonitor.core.Seat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

/** 0.59: the sensor's seating is read from pressure, so placing, inflating and removing it need no buttons. */
class PelvicSeatingTest {
    private val step = 100L // 10 Hz, like the CIVET
    private fun proc() = PelvicProcessor().apply { autoSeat = true }
    private fun feed(p: PelvicProcessor, from: Long, seconds: Double, kpa: (Long) -> Double): Long {
        var t = from; val end = from + (seconds * 1000).toLong()
        while (t < end) { p.ingest(t, kpa(t)); t += step }
        return t
    }
    private fun wobble(t: Long) = 0.03 * sin(t / 300.0)

    @Test fun roomPressureIsNeverData() {
        val p = proc()
        val t = feed(p, 0, 60.0) { -0.2 + wobble(it) }
        val s = p.ingest(t, -0.2)
        assertEquals(Seat.Out, s.seat)
        assertFalse(s.quality.usable)
        assertFalse(s.logging)
    }

    @Test fun inflatingIsPlacementThenRestSetsItself() {
        val p = proc()
        var t = feed(p, 0, 10.0) { -0.2 }
        // Pumping it up: big jumps, then it holds.
        t = feed(p, t, 3.0) { 10.0 + (it % 1000) / 50.0 }
        var s = p.ingest(t, 30.0)
        assertEquals(Seat.Settling, s.seat)
        assertEquals(PressureQuality.Placement, s.quality)
        assertEquals(0, s.pulseCount)
        t = feed(p, t, 6.0) { 24.0 + wobble(it) }
        s = p.ingest(t, 24.0)
        assertEquals(Seat.Seated, s.seat)
        assertTrue(s.logging)
        assertTrue(s.quality.usable)
        assertEquals(24.0, s.restKpa!!, 0.1)
        // A squeeze now counts.
        t = feed(p, t, 1.5) { 28.0 }
        s = p.ingest(feed(p, t, 1.0) { 24.0 }, 24.0)
        assertEquals(1, s.pulseCount)
    }

    @Test fun takingItOutIsQuietNotAnAlarm() {
        val p = proc()
        var t = feed(p, 0, 7.0) { 24.0 + wobble(it) }
        assertEquals(Seat.Seated, p.ingest(t, 24.0).seat)
        t = feed(p, t, 3.0) { -0.2 }
        val s = p.ingest(t, -0.2)
        assertEquals(Seat.Out, s.seat)
        assertFalse(s.quality.fault)
        assertFalse(s.quality.usable)
        assertTrue(p.drainEvents().any { it.kind == "sensor_out" })
    }

    @Test fun aCoughDoesntCountAsOut() {
        val p = proc()
        var t = feed(p, 0, 7.0) { 24.0 + wobble(it) }
        t = feed(p, t, 0.5) { 0.2 }
        val s = p.ingest(feed(p, t, 1.0) { 24.0 }, 24.0)
        assertEquals(Seat.Seated, s.seat)
    }

    @Test fun addingAirReseats() {
        val p = proc()
        var t = feed(p, 0, 7.0) { 20.0 + wobble(it) }
        t = feed(p, t, 36.0) { 30.0 + wobble(it) }
        val s = p.ingest(t, 30.0)
        assertEquals(30.0, s.restKpa!!, 0.2)
        assertTrue(p.drainEvents().any { it.kind == "rest_auto" && "re-inflated" in it.detail })
    }

    @Test fun aLongArousalPlateauIsNotAReseat() {
        val p = proc()
        var t = feed(p, 0, 7.0) { 24.0 + wobble(it) }
        // Two minutes 3-5 kPa up and moving: physiology, never steady enough to re-seat.
        t = feed(p, t, 120.0) { 28.0 + 1.0 * sin(it / 700.0) }
        assertEquals(24.0, p.ingest(t, 28.0).restKpa!!, 0.2)
    }

    @Test fun historyKeepsFiveSecondBins() {
        val p = proc()
        val t = feed(p, 0, 7.0) { 24.0 + wobble(it) }
        feed(p, t, 60.0) { if ((it / 5000) % 2 == 0L) 27.0 else 24.0 }
        val (bins, pulses) = p.history()
        assertTrue(bins.size >= 12)
        assertNotNull(bins.last().maxAboveKpa)
        assertTrue(pulses.isNotEmpty())
    }

    @Test fun inButNotInflatedIsNotSeated() {
        val p = proc()
        var t = feed(p, 0, 5.0) { -0.2 }
        // Going in uninflated reads about 1-1.5 kPa (8-12 mmHg) and sits still: not a rest.
        t = feed(p, t, 10.0) { 1.4 + wobble(it) }
        val s = p.ingest(t, 1.4)
        assertFalse(s.seat == Seat.Seated)
        assertFalse(s.logging)
        assertFalse(s.quality.usable)
    }

    @Test fun pullingItOutIsNeverADisplacementAlarm() {
        val p = proc()
        var t = feed(p, 0, 7.0) { 24.0 + wobble(it) }
        assertEquals(Seat.Seated, p.ingest(t, 24.0).seat)
        p.drainEvents()
        // Deflate and pull: straight down to room pressure.
        t = feed(p, t, 0.5) { 24.0 - (it % 1000) / 25.0 }
        t = feed(p, t, 3.0) { -0.2 }
        val kinds = p.drainEvents().map { it.kind }
        assertFalse(kinds.toString(), "suspected_displacement" in kinds)
        assertFalse(p.ingest(t, -0.2).quality.fault)
    }

    @Test fun kegelReferenceWorksOnceSeated() {
        val p = proc()
        var t = feed(p, 0, 3.0) { -0.2 }
        assertNotNull("no reference before it's in", p.startCapture(com.pulsepointlabs.sarahmonitor.core.CaptureKind.Reference, t))
        t = feed(p, t, 7.0) { 24.0 + wobble(it) }
        assertEquals(Seat.Seated, p.ingest(t, 24.0).seat)
        assertEquals(null, p.startCapture(com.pulsepointlabs.sarahmonitor.core.CaptureKind.Reference, t))
        t = feed(p, t, 8.0) { 30.0 + wobble(it) }
        t = feed(p, t, 3.0) { 24.0 + wobble(it) }
        val s = p.ingest(t, 24.0)
        assertNotNull(s.referenceKpa)
        assertEquals(6.0, s.referenceKpa!!, 1.0)
        assertEquals(Seat.Seated, s.seat)
    }

    @Test fun aHardTenSecondKegelHoldIsNotAReseat() {
        val p = proc()
        var t = feed(p, 0, 7.0) { 24.0 + wobble(it) }
        // A strong, steady 15 s hold (about 75 mmHg up), then relax.
        t = feed(p, t, 15.0) { 34.0 + wobble(it) }
        val s = p.ingest(feed(p, t, 3.0) { 24.0 + wobble(it) }, 24.0)
        assertEquals(24.0, s.restKpa!!, 0.2)
    }
}
