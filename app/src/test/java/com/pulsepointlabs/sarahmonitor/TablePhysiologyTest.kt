package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.audio.AlertKind
import com.pulsepointlabs.sarahmonitor.audio.LiveAlertEngine
import com.pulsepointlabs.sarahmonitor.core.Activity
import com.pulsepointlabs.sarahmonitor.core.BpPosition
import com.pulsepointlabs.sarahmonitor.core.MotionRead
import com.pulsepointlabs.sarahmonitor.core.Posture
import com.pulsepointlabs.sarahmonitor.core.PostureShift
import com.pulsepointlabs.sarahmonitor.response.ArousalEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.50: exam-table sessions (catheter, exploration, masturbation). Synthetic numbers only. */
class TablePhysiologyTest {
    private fun read(p: Posture, t: Long) = MotionRead(5.0, Activity.Still, null, p, 0.0, doubleArrayOf(0.0, 0.0, 0.0), 0L, t)

    @Test
    fun sittingUpOnTheTableLiftsTheBaselineNotArousal() {
        val shift = PostureShift()
        var t = 0L
        fun run(p: Posture, seconds: Int, rest: (Int) -> Double? = { null }): Double {
            var lift = 0.0
            repeat(seconds) { t += 1000; lift = shift.offset(t, read(p, t), rest) }
            return lift
        }
        // Ten minutes semi-Fowler's: the baseline is reclined, so reclined lifts nothing.
        assertEquals(0.0, run(Posture.Reclined, 600), 0.01)
        // Sitting up to drain: the typical upright lift over reclined until his own rests are known.
        assertEquals(5.0, run(Posture.Upright, 30), 0.01)
        // With his own rests in both postures, those are used.
        assertEquals(12.0, run(Posture.Upright, 5) { g -> if (g == 0) 80.0 else if (g == 1) 68.0 else null }, 0.01)
        // Lying flat (lower than the baseline's posture) never pulls the baseline down.
        assertEquals(0.0, run(Posture.Back, 5), 0.01)
    }

    @Test
    fun theBaselinePostureIsWhereHeSpentTheSession() {
        val shift = PostureShift()
        var t = 0L
        var lift = 0.0
        // Mostly sitting, one minute lying: the baseline (calm 15%) comes from sitting, so sitting isn't lifted.
        repeat(60) { t += 1000; shift.offset(t, read(Posture.Back, t)) { null } }
        repeat(900) { t += 1000; lift = shift.offset(t, read(Posture.Upright, t)) { null } }
        assertEquals(0.0, lift, 0.01)
    }

    @Test
    fun arousalReadsFromRestInThePostureHesIn() {
        val e = ArousalEngine()
        e.setRest(null, 70.0)
        var s = e.onHeart(0L, 70, 40.0, null)
        for (i in 1..120) s = e.onHeart(i * 1000L, 70, 40.0, null)
        val base = s.baselineHr!!
        e.setPostureLift(8.0)
        s = e.onHeart(121_000L, 70, 40.0, null)
        assertEquals(base + 8, s.baselineHr)
        // Never more than the cap, never below zero.
        e.setPostureLift(-5.0)
        assertEquals(base, e.onHeart(122_000L, 70, 40.0, null).baselineHr)
    }

    @Test
    fun bpPositionComesFromTheStrap() {
        assertEquals("supine", BpPosition.fromStrap(Posture.Back, "semi_fowler"))
        assertEquals("lithotomy", BpPosition.fromStrap(Posture.Back, "lithotomy"))       // the strap can't see legs
        assertEquals("semi_fowler", BpPosition.fromStrap(Posture.Reclined, "supine"))
        assertEquals("sitting", BpPosition.fromStrap(Posture.Upright, "semi_fowler"))
        assertEquals("standing", BpPosition.fromStrap(Posture.Upright, "standing"))       // nor sitting from standing
        assertEquals("semi_fowler", BpPosition.fromStrap(null, "semi_fowler"))
    }

    private fun drive(engine: LiveAlertEngine, from: Long, seconds: Int, bpm: (Int) -> Int) =
        (0 until seconds).flatMap { i -> engine.onHeart(from + i * 1000L, bpm(i), null, null, true, false) }

    @Test
    fun aVagalDropUnderRestIsCalledOut() {
        val e = LiveAlertEngine()
        drive(e, 0L, 600) { 72 }
        // A sudden fall from 74 to 52 within about 30 s.
        val alerts = drive(e, 600_000L, 90) { i -> if (i < 20) 74 else maxOf(52, 74 - (i - 20)) }
        assertTrue(alerts.any { it.kind == AlertKind.HrDrop })
    }

    @Test
    fun settlingAfterAClimaxIsNotADrop() {
        val e = LiveAlertEngine()
        drive(e, 0L, 600) { 72 }
        drive(e, 600_000L, 120) { 125 }
        // Back down to about rest within a minute: normal recovery.
        val alerts = drive(e, 720_000L, 120) { i -> maxOf(73, 125 - i) }
        assertFalse(alerts.any { it.kind == AlertKind.HrDrop })
    }

    @Test
    fun lowBloodPressureIsCalledOut() {
        val e = LiveAlertEngine()
        assertTrue(e.onBp(0L, 86, 52, "semi-fowler's").any { it.kind == AlertKind.LowBp })
        assertFalse(e.onBp(1L, 118, 74).any { it.kind == AlertKind.LowBp })
    }
}
