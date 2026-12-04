package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.audio.BeatCategory
import com.pulsepointlabs.sarahmonitor.audio.BeatSound
import com.pulsepointlabs.sarahmonitor.audio.BeatSynth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** 0.44.1: the sound dropdown, rate-following and the new tones. */
class BeatSoundsTest {
    @Test fun everySoundHasAFileOrIsSynthesized() {
        BeatSound.entries.forEach { s -> assertTrue(s.name, s.rawRes != null || BeatSynth.render(s) != null) }
    }

    @Test fun onlyTheHeartbeatSoundsKeepASteadyPitch() {
        assertEquals(setOf(BeatSound.Heartbeat, BeatSound.LubDub), BeatSound.entries.filter { !it.canFollowHr }.toSet())
    }

    @Test fun bothGroupsHaveSounds() {
        BeatCategory.entries.forEach { c -> assertTrue(c.label, BeatSound.entries.any { it.category == c }) }
        assertTrue(BeatSound.entries.count { it.category == BeatCategory.Beeps } >= 10)
    }

    @Test fun synthesizedSoundsStartAndEndSilentAndNeverClip() {
        BeatSound.entries.mapNotNull { s -> BeatSynth.render(s)?.let { s to it } }.forEach { (s, pcm) ->
            assertTrue("${s.name} starts with a click", abs(pcm.first().toInt()) < 200)
            assertTrue("${s.name} ends with a click", abs(pcm.last().toInt()) < 200)
            assertTrue("${s.name} clips", pcm.maxOf { abs(it.toInt()) } < Short.MAX_VALUE)
            assertTrue("${s.name} rings longer than its focus hold", pcm.size * 1000L / BeatSynth.SAMPLE_RATE <= s.durationMs)
        }
    }

    @Test fun pitchRisesWithHeartRate() {
        assertTrue(BeatSynth.hrPitch(150) > BeatSynth.hrPitch(70))
        assertTrue(BeatSynth.hrPitch(70) > BeatSynth.hrPitch(45))
    }
}
