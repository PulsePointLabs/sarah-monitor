package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.Activity
import com.pulsepointlabs.sarahmonitor.core.BreathEvidence
import com.pulsepointlabs.sarahmonitor.core.StressComponent
import com.pulsepointlabs.sarahmonitor.core.StressEvent
import com.pulsepointlabs.sarahmonitor.core.StressLevel
import com.pulsepointlabs.sarahmonitor.core.StressReading
import com.pulsepointlabs.sarahmonitor.core.StressShift
import com.pulsepointlabs.sarahmonitor.core.StressVoice
import com.pulsepointlabs.sarahmonitor.core.BreathRead
import com.pulsepointlabs.sarahmonitor.core.ChestBreath
import com.pulsepointlabs.sarahmonitor.response.ArousalEngine
import com.pulsepointlabs.sarahmonitor.response.SarahCoach
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.66: her stress coaching was nearly all "breathe slower", built on the H10's breathing estimate. Breathing advice now
 * needs fast breathing confirmed by two independent measures for two minutes while still; otherwise she works from what
 * he's doing, or just keeps him posted.
 */
class StressCoachingTest {
    private val fastEstimate = StressReading(score = 58, level = StressLevel.Elevated, breathsPerMin = 24.0,
        components = listOf(StressComponent("breath", "Breathing", 90, "24 /min"), StressComponent("hrv", "HRV", 60, "")))

    @Test fun oneMeasureOrADisagreementIsntFastBreathing() {
        assertTrue(BreathEvidence.fastAgreeing(chest = 22.0, ecg = 23.0, mic = null))
        assertTrue(BreathEvidence.fastAgreeing(chest = null, ecg = 24.0, mic = 22.0))
        assertFalse(BreathEvidence.fastAgreeing(chest = null, ecg = 26.0, mic = null)) // one measure alone
        assertFalse(BreathEvidence.fastAgreeing(chest = 22.0, ecg = 14.0, mic = null)) // they disagree
        assertFalse(BreathEvidence.fastAgreeing(chest = 19.0, ecg = 19.0, mic = null)) // not fast
        assertFalse(BreathEvidence.fastAgreeing(chest = 21.0, ecg = 30.0, mic = null)) // both fast, too far apart
    }

    @Test fun itHasToHoldForTwoMinutesWhileStill() {
        fun run(seconds: Int, agreeing: (Int) -> Boolean, moving: (Int) -> Boolean = { false }): Boolean {
            val tr = BreathEvidence.Tracker()
            var out = false
            for (s in 0..seconds) out = tr.update(s * 1_000L, agreeing(s), moving(s))
            return out
        }
        assertTrue(run(125, { true }))
        assertFalse("a minute isn't long enough", run(60, { true }))
        assertFalse("half the time isn't confirmed", run(125, { it % 2 == 0 }))
        assertFalse("not while moving", run(125, { true }, { it > 100 }))
        assertTrue("a few dropped readings are fine", run(125, { it % 10 != 0 }))
        // It lets go once the agreement stops.
        val tr = BreathEvidence.Tracker()
        for (s in 0..125) tr.update(s * 1_000L, true, false)
        assertTrue(tr.confirmed)
        for (s in 126..200) tr.update(s * 1_000L, false, false)
        assertFalse(tr.confirmed)
    }

    @Test fun builtInLinesNeverCoachBreathingWithoutConfirmation() {
        val readings = listOf(
            fastEstimate,
            fastEstimate.copy(activity = Activity.Walking),
            StressReading(score = 40, level = StressLevel.Mild),
            StressReading(score = 62, level = StressLevel.Elevated, breathsPerMin = 13.0, components = listOf(StressComponent("tension", "Tension", 70, ""))),
        )
        val events = listOf(
            StressEvent(StressShift.Rising, 30, 58, StressLevel.Elevated), StressEvent(StressShift.Rising, 20, 34, StressLevel.Mild),
            StressEvent(StressShift.Easing, 58, 40, StressLevel.Mild), StressEvent(StressShift.Easing, 48, 20, StressLevel.Calm),
            StressEvent(StressShift.StillHigh, 60, 62, StressLevel.Elevated, 6),
        )
        for (r in readings) for (e in events) {
            val said = mutableListOf<String>()
            repeat(4) { // every line in the rotation, not just the first
                val l = StressVoice.localLine(e, r, announce = true, relax = true, recent = said)!!
                assertFalse("breathing advice on an estimate: $l", StressVoice.mentionsBreathing(l))
                said += l
            }
        }
        // Confirmed: breathing is fair game, and it's what she leads with.
        assertTrue(StressVoice.mentionsBreathing(StressVoice.cue(fastEstimate.copy(breathFastConfirmed = true))))
        // Movement is named, with no advice tacked on (0.45.1: never "be still").
        val moving = StressVoice.cue(StressReading(score = 50, activity = Activity.Walking))
        assertTrue(moving.contains("moving") || moving.contains("movement") || moving.contains("move"))
        assertFalse(moving.contains("still"))
    }

    @Test fun herOwnBreathingLinesAreDroppedUnlessConfirmed() {
        listOf("Slow your breathing down a little.", "Take a breath, you're up around {stress}.", "Let a long exhale go.",
            "Breathe in for four and out for six.").forEach { line ->
            assertFalse(line, StressVoice.allowed(line, fastEstimate, held = false))
            assertTrue(line, StressVoice.allowed(line, fastEstimate.copy(breathFastConfirmed = true), held = false))
        }
        assertTrue(StressVoice.allowed("You're holding your breath again.", fastEstimate, held = true))
        // Lines about what he's doing go through.
        listOf("That code fight is showing, you're up around {stress}. Step back for a minute?",
            "Up around {stress} since the call started.", "You haven't eaten since noon. Grab something?").forEach {
            assertTrue(it, StressVoice.allowed(it, fastEstimate, held = false))
        }
    }

    @Test fun sheIsntHandedTheBreathingEstimateUnlessConfirmed() {
        assertFalse(StressVoice.drivers(fastEstimate).has("breath"))
        assertTrue(StressVoice.drivers(fastEstimate).has("hrv"))
        assertEquals(90, StressVoice.drivers(fastEstimate.copy(breathFastConfirmed = true)).getInt("breath"))
    }

    @Test fun herStressPromptLeadsWithWhatHesDoing() {
        val p = StressVoice.SYSTEM_PROMPT
        assertTrue(p.contains("breathing_fast_confirmed"))
        assertTrue(p.contains("What he's doing is context, not the cause")) // 0.69.2: was "Start from what he is doing"
        assertTrue(p.contains("No stock relaxation tips"))
        assertTrue(p.contains("as Ben has tuned it"))
        assertFalse(p.contains("one slow breath"))
        assertFalse(p.contains("Talk him down softly"))
        // Kept from before: live number slot, movement rules, arousal, no repeats.
        assertTrue(p.contains("written exactly as {stress}"))
        assertTrue(p.contains("never tell him to be still"))
        assertTrue(p.contains("arousal_context"))
        assertTrue(p.contains("Don't reuse openings, phrases or suggestions from recent_lines"))
        assertTrue(SarahCoach.SYSTEM_PROMPT.contains("breathing_fast_confirmed"))
    }

    @Test fun theEngineFlagsItOnlyWhenChestAndEcgAgreeForTwoMinutes() {
        fun run(chestRate: Double?, ecgRate: Double, seconds: Int = 130): Boolean {
            val e = ArousalEngine()
            var confirmed = false
            for (s in 0..seconds) {
                val t = 1_000_000L + s * 1_000L
                e.onBreath(t, BreathRead(ecgRate, false, "ecg"))
                e.onChest(t, chestRate?.let { ChestBreath(it, false, 20.0, usable = true) })
                confirmed = e.onHeart(t, 78, 30.0, 10).breathFastConfirmed
            }
            return confirmed
        }
        assertTrue("chest and ECG both at 23 for two minutes", run(23.0, 22.0))
        assertFalse("the ECG alone says 24", run(null, 24.0))
        assertFalse("chest says 14, ECG says 24", run(14.0, 24.0))
        assertFalse("both agree but only for a minute", run(23.0, 22.0, seconds = 60))
    }
}
