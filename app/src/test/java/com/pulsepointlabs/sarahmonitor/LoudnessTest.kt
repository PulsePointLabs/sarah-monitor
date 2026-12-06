package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.audio.AlertTone
import com.pulsepointlabs.sarahmonitor.audio.BeatSound
import com.pulsepointlabs.sarahmonitor.audio.BeatSynth
import com.pulsepointlabs.sarahmonitor.audio.Loudness
import com.pulsepointlabs.sarahmonitor.audio.SoundLevels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

class LoudnessTest {
    private fun raw(name: String) = Loudness.readWav(File("src/main/res/raw/$name.wav").readBytes())!!
    private fun beat(s: BeatSound): Pair<ShortArray, Int> = BeatSynth.render(s)?.let { it to BeatSynth.SAMPLE_RATE } ?: raw(mapOf(
        BeatSound.Classic to "heartbeat_beep", BeatSound.Monitor to "heartbeat_monitor", BeatSound.Crisp to "heartbeat_crisp",
        BeatSound.Soft to "heartbeat_soft", BeatSound.LubDub to "heartbeat_lub_dub")[s]!!)
    private fun tone(t: AlertTone): Pair<ShortArray, Int> = BeatSynth.render(t)?.let { it to BeatSynth.SAMPLE_RATE } ?: raw(if (t == AlertTone.Soft) "hr_alert_soft" else "hr_alert_monitor")

    @Test fun everyBeatSoundComesOutEquallyLoud() {
        BeatSound.entries.forEach { s ->
            val (p, r) = beat(s)
            val out = Loudness.normalize(p, r, SoundLevels.BEATS_DB)
            val lv = Loudness.level(out, r)
            assertTrue("${s.label} at $lv dB", abs(lv - SoundLevels.BEATS_DB) < 1.0)
            assertTrue("${s.label} clips", out.maxOf { abs(it.toInt()) } < 32767)
        }
    }

    @Test fun alertTonesAndCuesToo() {
        AlertTone.entries.map { tone(it) }.plus(listOf(true, false).map { BeatSynth.listenCue(it) to BeatSynth.SAMPLE_RATE }).forEach { (p, r) ->
            assertEquals(SoundLevels.ALERTS_DB, Loudness.level(Loudness.normalize(p, r, SoundLevels.ALERTS_DB), r), 1.0)
        }
    }

    @Test fun beforeLevelingTheyWereFarApart() {
        val levels = BeatSound.entries.map { val (p, r) = beat(it); Loudness.level(p, r) }
        assertTrue(levels.max() - levels.min() > 25)
    }

    @Test fun sliderMovesEvenly() {
        assertEquals(1f, SoundLevels.gain(1f), 1e-4f)
        assertEquals(0f, SoundLevels.gain(0f), 0f)
        // Half way is 25 dB down: about 5.6 % of full volume.
        assertEquals(0.0562f, SoundLevels.gain(0.5f), 0.001f)
        listOf(0.1f, 0.33f, 0.8f).forEach { assertEquals(it, SoundLevels.position(SoundLevels.gain(it)), 1e-4f) }
    }

    @Test fun oldSettingKeepsTheSameLoudness() {
        // The Bedside beep (about 9 dB above the new level) at 2 % used to play at 2 % of full; now that's
        // 2 % x 2.8 on a leveled sound, which sits near the middle of the slider.
        val (p, r) = beat(BeatSound.Bedside)
        val old = Loudness.level(p, r)
        val pos = SoundLevels.migrated(0.02f, old, SoundLevels.BEATS_DB)
        val before = 0.02 * Math.pow(10.0, old / 20)
        val after = SoundLevels.gain(pos) * Math.pow(10.0, SoundLevels.BEATS_DB / 20)
        assertEquals(before, after, before * 0.01)
        assertTrue(pos in 0.3f..0.6f)
    }
}
