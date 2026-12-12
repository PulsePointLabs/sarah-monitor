package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.audio.LiveSlots
import com.pulsepointlabs.sarahmonitor.audio.VoiceLog
import com.pulsepointlabs.sarahmonitor.core.ReadingTrend
import com.pulsepointlabs.sarahmonitor.core.WhatHesDoing
import com.pulsepointlabs.sarahmonitor.response.MomentChips
import com.pulsepointlabs.sarahmonitor.response.MomentSeries
import com.pulsepointlabs.sarahmonitor.response.MomentVitals
import com.pulsepointlabs.sarahmonitor.response.SarahChat
import com.pulsepointlabs.sarahmonitor.session.PlayByPlay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.70: voice-note bubbles without the times, the readings strip under each bubble, and chat numbers off the screen. */
class MomentVitalsTest {

    // --- His voice-note bubble ---------------------------------------------------------------------------------

    @Test fun witnessBubbleShowedEveryPlayByPlayTime() {
        // How a long voice note was kept (and shown, before 0.70): the tidied note, then each sentence with its time.
        val kept = "I have not started it yet, I was walking the dogs.\n" +
            "10:28:41 PM  Sarah, we just talked about this.\n" +
            "10:28:46 PM  I have not started it yet, I was walking the dogs."
        val shown = PlayByPlay.shown(kept)
        assertFalse("no clock times in the bubble", Regex("\\d{1,2}:\\d{2}:\\d{2} [AP]M").containsMatchIn(shown))
        // The tidied line had dropped a sentence: the bubble keeps every word he said.
        assertTrue(shown.contains("Sarah, we just talked about this."))
        assertTrue(shown.contains("walking the dogs"))
        assertEquals(1, Regex("walking the dogs").findAll(shown).count())
    }

    @Test fun plainNoteIsUntouched() {
        assertEquals("Feeling fine.\nSecond line.", PlayByPlay.shown("Feeling fine.\nSecond line."))
        // A note that merely mentions a time isn't a play-by-play.
        assertEquals("Meet at 10:30 PM", PlayByPlay.shown("Meet at 10:30 PM"))
    }

    @Test fun tidiedNoteWinsWhenItKeptMore() {
        val kept = "Stand by, stream started, still going, done.\n9:41:07 PM  Stream started.\n9:41:20 PM  Done."
        assertEquals("Stand by, stream started, still going, done.", PlayByPlay.shown(kept))
    }

    // --- The strip -----------------------------------------------------------------------------------------------

    @Test fun stripShowsOnlyWhatWasReading() {
        val strapOnly = MomentVitals(hr = 120, hrTrend = 0.5, stress = 44, stressTrend = -0.3, rmssd = 8.0)
        assertEquals(listOf("HR", "Stress", "HRV"), MomentChips.of(strapOnly).map { it.name })
        // No CIVET in: no pelvic chip.
        assertTrue(MomentChips.of(strapOnly).none { it.name == "Pelvic" })
        val withCivet = strapOnly.copy(pelvic = 12.0)
        assertTrue(MomentChips.of(withCivet).any { it.name == "Pelvic" && it.value == "12 mmHg" })
        // Words come from the overlays' own bands.
        val chips = MomentChips.of(strapOnly)
        assertEquals("High", chips[0].word?.text)
        assertEquals("Mild", chips[1].word?.text)
        assertEquals("Very low", chips[2].word?.text)
        assertTrue("HRV arrows read falling as the strained way", chips[2].invert)
        // Aroused context reads stress as arousal, the same as the overlay.
        assertEquals("Aroused", MomentChips.of(strapOnly.copy(aroused = true))[1].word?.text)
        // Nothing reading: no strip.
        assertNull(MomentVitals.fromJson(MomentVitals().toJson()))
    }

    @Test fun keptWithTheLineAndReadBack() {
        val v = MomentVitals(hr = 118, hrTrend = 0.42, stress = 30, stressTrend = 0.1, rmssd = 7.5, rmssdTrend = -0.2, breath = 9.6, moving = true)
        assertEquals(v, MomentVitals.fromJson(v.toJson()))
    }

    private fun minute(i: Int, bpm: Double, stress: Double?, rmssd: Double?, motion: Double = 10.0) =
        ReadingTrend.Minute(T0 + i * 60_000L, bpm, bpm.toInt() - 4, bpm.toInt() + 4, rmssd, stress, 10.0, motion, 60)

    @Test fun olderLinesUseTheStrapMinuteRecord() {
        val minutes = listOf(minute(0, 110.0, 20.0, 9.0), minute(1, 111.0, 22.0, 9.0), minute(2, 112.0, 24.0, 9.0), minute(3, 124.0, 44.0, 6.0, motion = 130.0))
        val v = MomentVitals.fromMinutes(T0 + 3 * 60_000L + 20_000L, minutes)
        assertNotNull(v)
        assertEquals(124, v!!.hr)
        assertEquals(44, v.stress)
        assertTrue("rising against the minutes before", v.hrTrend > 0.9)
        assertTrue(v.rmssdTrend < 0)
        assertTrue(v.moving)
        assertEquals("minute", v.source)
        // The strap wasn't on: nothing to show.
        assertNull(MomentVitals.fromMinutes(T0 + 3_600_000L, minutes))
    }

    @Test fun telemetrySeriesSitMidMinute() {
        val s = MomentSeries.of(listOf(minute(0, 110.0, null, 9.0)))
        assertEquals(T0 + 30_000L, s.hr.timestamps[0])
        assertTrue(s.stress.values[0].isNaN())
    }

    // --- Her numbers -------------------------------------------------------------------------------------------

    @Test fun witnessChatGotOneBeatAsHisHeartRate() {
        // She said "down to 103" while the screen showed 123: the chat was handed one instantaneous beat as hr_bpm.
        assertTrue(SarahChat.SYSTEM.contains("{hr}"))
        assertTrue(SarahChat.SYSTEM.contains("hr_last_minute is the spread, never a \"now\""))
        // A slot she writes is filled with the screen's number when the line is kept and shown.
        assertEquals("Your heart's at 123.", LiveSlots.resolve("Your heart's at {hr}.") { if (it == "hr") 123.0 else null })
    }

    @Test fun startingIsNotLit() {
        assertTrue(WhatHesDoing.RULES.contains("never say it's lit, on board or underway"))
        assertTrue(WhatHesDoing.RULES.contains("doesn't explain a reading in the next ten minutes"))
    }

    // --- Where the sound went ------------------------------------------------------------------------------------

    @Test fun voiceLogSaysWhereSheWasHeard() {
        assertEquals("phone speaker · volume 7/15", VoiceLog.outputWords(android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, null, 7, 15, false))
        assertEquals("HDMI screen (DeX) · VOLUME MUTED", VoiceLog.outputWords(android.media.AudioDeviceInfo.TYPE_HDMI, null, 0, 15, false))
        assertEquals("Bluetooth (Buds) · volume 9/15", VoiceLog.outputWords(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Buds", 9, 15, false))
        assertEquals("output unknown · volume 3/15", VoiceLog.outputWords(null, null, 3, 15, false))
    }

    companion object { private const val T0 = 1_765_000_000_000L }
}
