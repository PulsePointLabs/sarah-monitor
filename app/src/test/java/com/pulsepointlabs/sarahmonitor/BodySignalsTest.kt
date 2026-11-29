package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.BodyFixtures
import com.pulsepointlabs.sarahmonitor.core.EdrEstimator
import com.pulsepointlabs.sarahmonitor.core.StrokeDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 3: breathing from the ECG (with breath holds) and stroking from the chest accelerometer. */
class BodySignalsTest {
    @Test fun breathingFromTheEcg() {
        listOf(12.0, 18.0, 24.0).forEach { bpmBreath ->
            val (t, v) = BodyFixtures.ecg(90, bpm = 78.0, breathsPerMin = bpmBreath)
            val e = EdrEstimator()
            for (i in t.indices) e.add(t[i], v[i])
            val r = e.latest
            assertNotNull(r)
            assertEquals("at $bpmBreath/min", bpmBreath, r!!.perMin!!, 3.0)
            assertFalse(r.holding)
        }
    }

    @Test fun aBreathHoldIsSeen() {
        val (t, v) = BodyFixtures.ecg(100, bpm = 110.0, breathsPerMin = 20.0, holdFromMs = 88_000L)
        val e = EdrEstimator()
        for (i in t.indices) e.add(t[i], v[i])
        assertTrue(e.latest!!.holding)
    }

    @Test fun strokingAndPauses() {
        val d = StrokeDetector()
        BodyFixtures.acc(12, perMin = 120.0).forEach { (ms, x, z) -> d.add(ms, x, 0, z) }
        val s = d.latest!!
        assertTrue(s.stroking)
        assertEquals(120.0, s.perMin!!, 12.0)
        val still = StrokeDetector()
        BodyFixtures.acc(12, perMin = null).forEach { (ms, x, z) -> still.add(ms, x, 0, z) }
        assertFalse(still.latest!!.stroking)
    }

    @Test fun slowStrokingToo() {
        val d = StrokeDetector()
        BodyFixtures.acc(12, perMin = 60.0, mg = 40.0).forEach { (ms, x, z) -> d.add(ms, x, 0, z) }
        assertEquals(60.0, d.latest!!.perMin!!, 8.0)
    }
}
