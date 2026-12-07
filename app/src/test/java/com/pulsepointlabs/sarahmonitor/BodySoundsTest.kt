package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.BreathRead
import com.pulsepointlabs.sarahmonitor.core.EdrEstimator
import com.pulsepointlabs.sarahmonitor.session.BodySounds
import com.pulsepointlabs.sarahmonitor.session.LocalEars
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** 0.45.0: the mic's ear for breathing and moans, and the always-listening gate. Synthetic audio only. */
class BodySoundsTest {
    private fun tone(hz: Double, amp: Double = 8000.0) = ShortArray(1600) { (sin(2 * PI * hz * it / 16_000) * amp).toInt().toShort() }
    private fun noise(seed: Long = 3L): ShortArray { val r = java.util.Random(seed); return ShortArray(1600) { (r.nextGaussian() * 3000).toInt().toShort() } }

    @Test fun aHeldPitchIsVoicedAndHissIsNot() {
        assertTrue(BodySounds.voicing(tone(150.0), 1600) > 0.9)
        assertTrue(BodySounds.voicing(noise(), 1600) < 0.3)
    }

    @Test fun breathingRhythmIsFoundInTheHiss() {
        // 40 s of breath noise swelling and fading 15 times a minute (every 4 s), with a little jitter.
        val r = java.util.Random(5L)
        val env = DoubleArray(400) { i -> -40 + 6 * sin(2 * PI * i / 40.0) + r.nextGaussian() * 0.8 }
        val bpm = BodySounds.breathRate(env)
        assertNotNull(bpm)
        assertEquals(15.0, bpm!!, 1.5)
    }

    @Test fun aSteadyRoomHasNoBreathingRate() {
        val r = java.util.Random(9L)
        assertNull(BodySounds.breathRate(DoubleArray(400) { -50 + r.nextGaussian() * 0.3 }))
    }

    @Test fun onlyRealWordsUpCloseStartANoteWithoutHerName() {
        assertTrue(LocalEars.ambientStarts("erection is forming now", 26.0))
        assertFalse(LocalEars.ambientStarts("oh ah oh", 30.0))           // a moan the recogniser half-heard
        assertFalse(LocalEars.ambientStarts("the weather tomorrow", 9.0)) // the TV across the room
        assertEquals(0, LocalEars.contentWords("oh god uh"))
    }

    @Test fun aPluggedInMicIsTheOneBreathingSource() {
        val ecg = BreathRead(12.0, false, "ecg")
        assertEquals("mic", EdrEstimator.best(ecg, null, 11.0, mic = 16.0)?.source)
        assertEquals("ecg", EdrEstimator.best(ecg, null, 11.0)?.source)
    }

    // 0.51: 600–800 "moans" a session, every one to four seconds: talking, the TV, the dogs.
    private fun chunk(hz: Double, amp: Double, phase: Int) = ShortArray(1600) { (sin(2 * PI * hz * (it + phase) / 16_000) * amp).toInt().toShort() }
    private fun quiet(seed: Int) = java.util.Random(seed.toLong()).let { r -> ShortArray(1600) { (r.nextGaussian() * 30).toInt().toShort() } }

    @Test fun pitchIsFoundOnceAndHighSoundsAreNotHim() {
        assertEquals(107.0, BodySounds.pitchLag(tone(150.0), 1600)!!.toDouble(), 2.0)
        assertEquals(80.0, BodySounds.pitchLag(tone(200.0), 1600)!!.toDouble(), 2.0)   // not 160 (twice the period)
        assertTrue(BodySounds.pitchLag(tone(800.0), 1600)!! < 16_000 / 400)               // a whine: above a man's range
        assertNull(BodySounds.pitchLag(noise(), 1600))
    }

    @Test fun aMoanHoldsWhereSpeechPumpsAndHops() {
        assertTrue(BodySounds.wobbleDb(List(30) { -20.0 + (it % 3) * 0.5 }) < 2.0)
        assertTrue(BodySounds.wobbleDb(List(30) { if ((it / 5) % 2 == 0) -18.0 else -32.0 }) > BodySounds.MAX_WOBBLE_DB)
        assertTrue(BodySounds.pitchJump(listOf(107, 105, 104, 102, 101, 100)) < 0.05)       // a sliding groan
        assertTrue(BodySounds.pitchJump(listOf(107, 80, 120, 90, 133, 94)) > BodySounds.MAX_PITCH_JUMP)
        assertTrue(BodySounds.isMoan(1_200, 25, 0, external = true))
        assertFalse(BodySounds.isMoan(1_200, 25, 3, external = true))     // in the middle of talking
        assertFalse(BodySounds.isMoan(600, 25, 0, external = false))      // the phone hears the room: short ones don't count
        assertTrue(BodySounds.isMoan(1_500, 22, 0, external = false))
        assertFalse(BodySounds.isMoan(400, 30, 0, external = true))
    }

    @Test fun aHeldGroanCountsAndChatterDoesNot() {
        var t = 1_000_000L
        fun feed(pcm: ShortArray) { BodySounds.feed(pcm, 1600, false, t); t += 100 }
        BodySounds.setSource(true, "test lav")
        BodySounds.begin(t)
        repeat(30) { feed(quiet(it)) }
        repeat(12) { feed(chunk(150.0 - it, 8000.0, it * 1600)) }      // 1.2 s, gliding down a little
        repeat(30) { feed(quiet(100 + it)) }
        assertEquals(1, BodySounds.state.value.moansSession)
        // Ten seconds of talk-like sound: pitch hopping, loudness pumping syllable to syllable.
        BodySounds.begin(t)
        repeat(30) { feed(quiet(200 + it)) }
        repeat(100) { i -> feed(chunk(if (i % 2 == 0) 120.0 else 175.0, if ((i / 2) % 2 == 0) 8000.0 else 1500.0, i * 1600)) }
        repeat(30) { feed(quiet(400 + it)) }
        assertEquals(0, BodySounds.state.value.moansSession)
        assertTrue(BodySounds.state.value.setAsideSession > 0)
    }
}
