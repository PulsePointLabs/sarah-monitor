package com.pulsepointlabs.sarahmonitor.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.78.2: digital silence is dithered before Vosk (its native code aborted the app on flat audio). */
class DitherTest {
    @Test fun onlyFlatAudioIsDithered() {
        assertTrue(Dither.isFlat(ShortArray(1600), 1600))
        assertTrue(Dither.isFlat(ShortArray(1600) { if (it % 7 == 0) 1 else 0 }, 1600))
        assertFalse(Dither.isFlat(ShortArray(1600) { if (it == 800) 40 else 0 }, 1600))
        assertFalse(Dither.isFlat(ShortArray(0), 0))
        repeat(100) { val v = Dither.sample(0); assertTrue(v in -1..1) }
    }
}
