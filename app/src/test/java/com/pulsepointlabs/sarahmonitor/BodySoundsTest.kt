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
}
