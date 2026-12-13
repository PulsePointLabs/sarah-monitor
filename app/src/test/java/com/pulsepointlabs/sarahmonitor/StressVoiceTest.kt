package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.StressAnnouncer
import com.pulsepointlabs.sarahmonitor.core.StressComponent
import com.pulsepointlabs.sarahmonitor.core.StressEstimator
import com.pulsepointlabs.sarahmonitor.core.StressEvent
import com.pulsepointlabs.sarahmonitor.core.StressLevel
import com.pulsepointlabs.sarahmonitor.core.StressReading
import com.pulsepointlabs.sarahmonitor.core.StressShift
import com.pulsepointlabs.sarahmonitor.core.StressVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StressVoiceTest {
    private fun r(score: Int, moving: Boolean = false) = StressReading(score = score, level = StressEstimator.level(score), moving = moving)
    private val gap = 180_000L

    /** Feeds one reading per second from [from] to [to] (seconds), returning every event. */
    private fun StressAnnouncer.run(from: Int, to: Int, score: Int, moving: Boolean = false, reminders: Boolean = false) =
        (from until to).mapNotNull { s -> update(s * 1000L, r(score, moving), 10, gap, reminders) }

    @Test fun firstReadingIsASilentReference() {
        val a = StressAnnouncer()
        assertTrue(a.run(0, 300, 30).isEmpty())
    }

    @Test fun sustainedRiseIsAnnouncedOnce() {
        val a = StressAnnouncer()
        a.run(0, 200, 30)
        val e = a.run(200, 400, 45)
        assertEquals(1, e.size)
        assertEquals(StressEvent(StressShift.Rising, 30, 45, StressLevel.Mild), e.single())
    }

    @Test fun briefBlipIsIgnored() {
        val a = StressAnnouncer()
        a.run(0, 200, 30)
        assertTrue(a.run(200, 210, 50).isEmpty()) // 10 s, less than the 20 s hold
        assertTrue(a.run(210, 400, 31).isEmpty())
    }

    @Test fun respectsTheGapThenEases() {
        val a = StressAnnouncer()
        a.run(0, 200, 30)
        assertEquals(StressShift.Rising, a.run(200, 260, 60).single().shift) // at ~220 s
        // Drops right away, but the next line waits for the 3-minute gap.
        val easing = (260 until 600).mapNotNull { s -> a.update(s * 1000L, r(35), 10, gap, false)?.let { s to it } }
        assertEquals(1, easing.size)
        assertTrue("spoke at ${easing.single().first}", easing.single().first >= 220 + 180)
        assertEquals(StressShift.Easing, easing.single().second.shift)
        assertEquals(35, easing.single().second.to)
    }

    @Test fun movementIsNotStress() {
        val a = StressAnnouncer()
        a.run(0, 200, 30)
        assertTrue(a.run(200, 400, 70, moving = true).isEmpty())
        // A minute after stopping it re-references silently at the new level, not announcing the exercise.
        assertTrue(a.run(400, 700, 65).isEmpty())
    }

    @Test fun fidgetingWhileStressedStillGetsSpokenTo() {
        // 0.40.5: a motion spike every 20 s (shifting, gesturing) used to reset everything, so she never spoke.
        val a = StressAnnouncer()
        a.run(0, 200, 30, reminders = true)
        val events = (200 until 900).mapNotNull { s -> a.update(s * 1000L, r(62, moving = s % 20 == 0), 10, gap, true) }
        assertTrue("events $events", events.any { it.shift == StressShift.Rising })
        // Real movement (half a minute or more) still counts as exercise, not stress.
        val b = StressAnnouncer()
        b.run(0, 200, 30)
        assertTrue(b.run(200, 260, 70, moving = true).isEmpty())
    }

    @Test fun stillHighRemindersOnlyWhenCoaching() {
        val quiet = StressAnnouncer()
        quiet.run(0, 30, 60)
        assertTrue(quiet.run(30, 1200, 62).isEmpty())
        val coach = StressAnnouncer()
        coach.run(0, 30, 60, reminders = true)
        val e = coach.run(30, 1200, 62, reminders = true)
        assertTrue(e.isNotEmpty())
        assertTrue(e.all { it.shift == StressShift.StillHigh && it.level == StressLevel.Elevated })
        assertTrue("reminders ${e.size}", e.size <= 4) // at most every 6 minutes over ~20 minutes
    }

    private fun said(l: String?) = l?.let { com.pulsepointlabs.sarahmonitor.audio.LiveSlots.resolve(it) { null } }

    @Test fun wording() {
        val rising = StressEvent(StressShift.Rising, 30, 54, StressLevel.Elevated)
        val fastBreathing = StressReading(score = 54, breathsPerMin = 19.0)
        val tense = StressReading(score = 54, breathsPerMin = 13.0, components = listOf(StressComponent("tension", "Tension", 70, "")))
        assertEquals("Stress is up from 30 to 54, elevated.", said(StressVoice.localLine(rising, fastBreathing, announce = true, relax = false)))
        // 0.66: one breathing estimate of 19 isn't evidence: no breathing advice. Confirmed fast breathing is.
        val withCue = said(StressVoice.localLine(rising, fastBreathing, announce = true, relax = true))!!
        assertTrue(withCue.startsWith("Stress is up from 30 to 54, elevated. "))
        assertTrue(withCue, !StressVoice.mentionsBreathing(withCue))
        assertEquals("Stress is up from 30 to 54, elevated. Your breathing has been quick for a couple of minutes. Let the out-breath run a little longer.",
            said(StressVoice.localLine(rising, fastBreathing.copy(breathFastConfirmed = true), announce = true, relax = true)))
        assertTrue(StressVoice.localLine(rising, tense, announce = false, relax = true)!!.startsWith("Let your shoulders drop"))
        val settled = StressEvent(StressShift.Easing, 48, 20, StressLevel.Calm)
        assertEquals("Stress is easing, from 48 down to 20. Nicely settled. Keep doing what you're doing.", said(StressVoice.localLine(settled, r(20), true, true)))
        assertNull(StressVoice.localLine(rising, fastBreathing, announce = false, relax = false))
    }

    @Test fun aCalmRiseNeverSaysRisingAndCalmTogether() {
        // 0.71: the old line put "rising" right next to "calm".
        val small = StressEvent(StressShift.Rising, 8, 19, StressLevel.Calm)
        val l = said(StressVoice.localLine(small, r(19), announce = true, relax = false))!!
        assertEquals("Stress is up a little, from 8 to 19, still in the calm range.", l)
        assertFalse(l.contains("rising"))
        // Every number in the built-in lines is digits.
        for (e in listOf(small, StressEvent(StressShift.Rising, 30, 54, StressLevel.Elevated), StressEvent(StressShift.Easing, 58, 45, StressLevel.Mild)))
            assertFalse(Regex("(?i)twenty|thirty|forty|fifty").containsMatchIn(said(StressVoice.localLine(e, r(e.to), true, false))!!))
    }

    @Test fun herCheckInNumbersAreAllDigits() {
        // 0.71: a slot reads as digits, so a spelled-out number beside it ("45 from fifty-eight") mixed the two.
        assertEquals("Easing back nicely, you're around {stress} from 58, with HRV climbing.",
            StressVoice.digits("Easing back nicely, you're around {stress} from fifty-eight, with HRV climbing."))
        assertEquals("Down to {stress} from 45, HRV back up to 36 ms.", StressVoice.digits("Down to {stress} from forty-five, HRV back up to thirty-six ms."))
        assertEquals("All the way to around {stress} from 37.", StressVoice.digits("All the way to around {stress} from thirty-seven."))
        // Not readings: left alone.
        assertEquals("Coming down from the mid-forties, one more minute.", StressVoice.digits("Coming down from the mid-forties, one more minute."))
        assertEquals("A couple of minutes ago it was quiet.", StressVoice.digits("A couple of minutes ago it was quiet."))
        // finish() makes the slots live with their fallbacks.
        val e = StressEvent(StressShift.Easing, 58, 45, StressLevel.Mild)
        assertEquals("Around {stress|45} from 58; heart rate {hr|96}, HRV {rmssd|24} ms.",
            StressVoice.finish("Around {stress} from fifty-eight; heart rate {hr}, HRV {rmssd} ms.", e, 96, 24))
    }

    @Test fun aLongCheckInIsTrimmedNotDropped() {
        // 0.71: 40 words used to throw her whole check-in away and the bare built-in line played instead.
        val fifty = "That climb has softened so gently, and you're easing down around {stress} from 58 now. " +
            "Your heart has come down off its peak and HRV is finding its way back toward where you were. " +
            "Heart rate {hr}, down from 118, HRV {rmssd} ms, up from 21, stress {stress}."
        assertTrue(fifty.split(Regex("\\s+")).size in 45..StressVoice.MAX_WORDS)
        assertEquals(fifty, StressVoice.fit(fifty))
        val tooLong = fifty + " " + "And one more sentence that keeps going and going well past where any check-in should stop, " + "then another clause and another, on and on, more words than anyone wants in their ear, still more words after that."
        val cut = StressVoice.fit(tooLong)!!
        assertEquals(fifty, cut)
        assertNull(StressVoice.fit("   "))
    }

    @Test fun aFailedCheckInSaysWhyInPlainWords() {
        assertEquals("the Anthropic account is out of credit", StressVoice.failReason("400: Your credit balance is too low to access the Anthropic API"))
        assertEquals("no internet", StressVoice.failReason("java.net.UnknownHostException: api.anthropic.com"))
        assertEquals("the reply took too long", StressVoice.failReason("Request timed out"))
    }

    @Test fun telemetryGivesHerRealNumbers() {
        val now = 10_000_000L
        val mins = (0 until 15).map { i -> com.pulsepointlabs.sarahmonitor.core.ReadingTrend.Minute(now - (14 - i) * 60_000L, 80.0 + i, 78, 90, rmssd = 40.0 - i, stress = 20.0 + i) }
        val j = StressVoice.telemetry(mins, now, 96, 24.4)
        assertEquals(96, j.getInt("hr_now_bpm"))
        assertEquals(24, j.getInt("hrv_rmssd_now_ms"))
        val rows = j.getJSONArray("last_minutes")
        assertEquals(10, rows.length())
        assertEquals(0, rows.getJSONObject(9).getInt("minutes_ago"))
        assertEquals(94, rows.getJSONObject(9).getInt("hr"))
        assertEquals(26, rows.getJSONObject(9).getInt("hrv_ms"))
        assertFalse(StressVoice.telemetry(emptyList(), now, null, null).has("last_minutes"))
    }

    @Test fun builtInLinesDontRepeat() {
        // 0.40.4: without Claude she still varies: never the cue she just said.
        val rising = StressEvent(StressShift.Rising, 30, 54, StressLevel.Elevated)
        val restless = StressReading(score = 54, breathsPerMin = 13.0, components = listOf(StressComponent("restless", "Restless", 70, "")))
        val said = mutableListOf<String>()
        repeat(3) { said += StressVoice.localLine(rising, restless, announce = false, relax = true, recent = said)!! }
        assertEquals(3, said.distinct().size)
        assertTrue(said.none { it.contains("fidget") || it.contains("still") })
    }
}
