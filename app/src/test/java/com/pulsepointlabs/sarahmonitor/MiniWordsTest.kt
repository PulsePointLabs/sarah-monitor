package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.overlay.MiniWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MiniWordsTest {
    @Test fun heartRateWords() {
        assertNull(MiniWords.heartRate(null))
        assertEquals("Slow", MiniWords.heartRate(50))
        assertEquals("Normal", MiniWords.heartRate(96))
        assertEquals("Up", MiniWords.heartRate(110))
        assertEquals("High", MiniWords.heartRate(130))
        assertEquals("Very high", MiniWords.heartRate(150))
    }

    @Test fun hrvWords() {
        assertNull(MiniWords.rmssd(null))
        assertEquals("Very low", MiniWords.rmssd(5.0))
        assertEquals("Low", MiniWords.rmssd(20.0))
        assertEquals("Fair", MiniWords.rmssd(30.0))
        assertEquals("Good", MiniWords.rmssd(55.0))
    }
}
