package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.LivePelvicSignal
import com.pulsepointlabs.sarahmonitor.core.PelvicFixtures
import com.pulsepointlabs.sarahmonitor.core.PelvicSignal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Phase 3: tone and pulses, and the expulsion pattern (synthetic traces shaped like his 11-26 climax). */
class PelvicSignalTest {
    @Test fun thirteenPulsesOnFallingToneAreFound() {
        val (t, v, first) = PelvicFixtures.climax()
        val p = PelvicSignal.pulses(t, v)
        val inClimax = p.filter { it.peakMs >= first - 200 }
        assertEquals(inClimax.joinToString { "${it.peakMs}:${"%.2f".format(it.amplitudeKpa)}" }, 13, inClimax.size)
        assertTrue(abs(inClimax.first().peakMs - first) <= 150)
        // Amplitude is measured above the local baseline, not above rest: the pulses ride on the tone.
        assertTrue(inClimax.first().amplitudeKpa in 1.0..2.0)
        assertTrue(inClimax.first().toneKpa > 2.0)
    }

    @Test fun theExpulsionTrainIsRecognized() {
        val (t, v, first) = PelvicFixtures.climax()
        val tone = PelvicSignal.tone(t, v)
        val train = PelvicSignal.expulsion(t, tone, PelvicSignal.pulses(t, v))
        assertNotNull(train)
        assertTrue("${train!!.count}", train.count >= 11)
        assertTrue(abs(train.firstPulseMs - first) <= 150)
        assertTrue(train.lastGapS > train.firstGapS)
        assertNotNull(train.tonePeakMs)
    }

    @Test fun evenlySpacedKegelsOnFlatToneAreNotAClimax() {
        // Voluntary squeezes every 2 s on a flat tone: pulses, but no tone peak and no widening.
        val n = 400
        val t = LongArray(n) { it * 100L }
        val v = DoubleArray(n) { i -> val ms = t[i]; val ph = (ms % 2000) / 1000.0 - 0.5; 0.5 + 1.2 * kotlin.math.exp(-ph * ph / (2 * 0.15 * 0.15)) }
        val p = PelvicSignal.pulses(t, v)
        assertTrue(p.size >= 15)
        assertNull(PelvicSignal.expulsion(t, PelvicSignal.tone(t, v), p))
    }

    @Test fun theLiveReadFindsItWithinAFewSeconds() {
        val (t, v, first) = PelvicFixtures.climax()
        val live = LivePelvicSignal()
        var seenAt: Long? = null
        for (i in t.indices) {
            live.add(t[i], v[i], 0.03)
            if (seenAt == null && live.train != null) seenAt = t[i]
        }
        assertNotNull(seenAt)
        // Five pulses (about 3.5 s) plus the ~1 s confirmation.
        assertTrue("seen ${(seenAt!! - first) / 1000.0} s after the first pulse", seenAt - first <= 6_000L)
    }

    @Test fun eStimPulsesAreFlagged() {
        val (t, v, first) = PelvicFixtures.climax()
        val p = PelvicSignal.pulses(t, v, estimActive = { it < first + 5_000L })
        assertTrue(p.first { it.peakMs >= first - 200 }.possiblyEstim)
        assertTrue(!p.last().possiblyEstim)
    }
}
