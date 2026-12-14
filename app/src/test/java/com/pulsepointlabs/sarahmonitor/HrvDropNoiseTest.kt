package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.audio.AlertKind
import com.pulsepointlabs.sarahmonitor.audio.LiveAlertEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dec 13: "HRV has dropped: 4 against a median of 8" fired 15 times. A few ms at the floor is noise. */
class HrvDropNoiseTest {
    private fun run(e: LiveAlertEngine, from: Long, secs: Int, rmssd: (Int) -> Double) =
        (0 until secs).flatMap { i -> e.onHeart(from + i * 1000L, 90, rmssd(i), null, true, false) }.filter { it.kind == AlertKind.HrvDrop }

    @Test fun aFewMillisecondsAtTheFloorNeverAlerts() {
        val e = LiveAlertEngine()
        assertTrue(run(e, 0, 600) { 8.0 }.isEmpty())
        assertTrue(run(e, 600_000, 300) { 4.0 }.isEmpty())
    }

    @Test fun aRealDropStillAlertsOnce() {
        val e = LiveAlertEngine()
        assertTrue(run(e, 0, 600) { 40.0 }.isEmpty())
        assertEquals(1, run(e, 600_000, 300) { 18.0 }.size)
    }
}
