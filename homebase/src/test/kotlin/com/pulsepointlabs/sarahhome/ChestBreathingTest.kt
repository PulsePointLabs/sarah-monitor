package com.pulsepointlabs.sarahhome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** 0.59: breathing read from the chest moving under the strap, the independent check beside the ECG number. */
class ChestBreathingTest {
    /** 25 Hz strap on a lying chest: gravity on z, breathing tilts it a few mg; [shake] adds movement. */
    private fun acc(minutes: Int, perMin: (Double) -> Double, shake: (Double) -> Double = { 0.0 }): ChestBreathing.Acc {
        val n = minutes * 60 * 25
        val rnd = java.util.Random(7)
        var phase = 0.0
        val t = LongArray(n) { it * 40L }
        val x = DoubleArray(n); val y = DoubleArray(n); val z = DoubleArray(n)
        for (i in 0 until n) {
            val s = i / 25.0
            phase += 2 * PI * perMin(s) / 60.0 / 25.0
            val m = shake(s)
            x[i] = 40 + rnd.nextGaussian() * 2 + m * rnd.nextGaussian()
            y[i] = -60 + 8 * sin(phase) + rnd.nextGaussian() * 2 + m * rnd.nextGaussian()
            z[i] = 995 + 4 * sin(phase + 0.4) + rnd.nextGaussian() * 2 + m * rnd.nextGaussian()
        }
        return ChestBreathing.Acc(t, x, y, z)
    }

    @Test fun findsTheBreathingRate() {
        val r = ChestBreathing.reads(acc(4, { 14.0 }))
        assertTrue(r.size > 10)
        r.forEach { assertEquals(14.0, it.perMin, 0.6) }
    }

    @Test fun followsAChange() {
        val r = ChestBreathing.reads(acc(6, { s -> if (s < 180) 10.0 else 22.0 }))
        assertEquals(10.0, r.first().perMin, 0.8)
        assertEquals(22.0, r.last().perMin, 0.8)
    }

    @Test fun movementGivesNothingRatherThanAGuess() {
        val r = ChestBreathing.reads(acc(4, { 14.0 }, shake = { 120.0 }))
        assertTrue(r.toString(), r.isEmpty())
    }
}
