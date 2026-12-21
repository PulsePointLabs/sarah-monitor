package com.pulsepointlabs.sarahmonitor.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaRuleTest {
    @Test fun playingStatesCountAsPlaying() {
        // PlaybackState: STOPPED 1, PAUSED 2, PLAYING 3, FAST_FORWARDING 4, REWINDING 5, BUFFERING 6, ERROR 7, CONNECTING 8.
        listOf(3, 4, 5, 6, 8).forEach { assertTrue("state $it", ResumePlan.isPlaying(it)) }
        listOf(0, 1, 2, 7).forEach { assertFalse("state $it", ResumePlan.isPlaying(it)) }
        assertFalse(ResumePlan.isPlaying(null))
    }

    @Test fun herVoiceRetriesWaitLongerEachTime() {
        assertEquals(700L, VoiceRetry.backoffMs(1))
        assertEquals(1_800L, VoiceRetry.backoffMs(2))
    }

    @Test fun stressAndRelaxationAreAlertsLikeTheRest() {
        assertTrue(AlertKind.StressCheckIn.stress)
        assertTrue(AlertKind.Relaxation.stress)
        assertEquals(2, AlertKind.entries.count { it.stress })
        // Same delivery choices as every other alert.
        assertEquals(AlertMode.Voice, AlertKind.StressCheckIn.defaultMode)
    }

    @Test fun oneMediaRuleForEverything() {
        AudioSettings.setVoiceOverOthers(VoiceOverOthers.Pause)
        assertTrue(AudioSettings.pausesMedia())
        AudioSettings.setVoiceOverOthers(VoiceOverOthers.Lower)
        assertFalse(AudioSettings.pausesMedia())
    }

    @Test fun alertsWaitForHerVoiceLongEnoughForALongLine() {
        // 0.78.2's 4 s sent every longer alert to the phone's voice.
        assertTrue(AudioEngine.ALERT_CLIP_MS >= 10_000L)
    }
}
