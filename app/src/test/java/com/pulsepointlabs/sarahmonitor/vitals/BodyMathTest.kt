package com.pulsepointlabs.sarahmonitor.vitals

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Made-up scale whose measurements are fixed functions of weight and fat, like the real one's. */
class BodyMathTest {
    private val day = 86_400_000L
    private fun full(i: Int): BodyEntry {
        val w = 70.0 + (i % 9) * 0.7; val f = 20.0 + (i % 7) * 0.6
        val lean = w * (1 - f / 100)
        return BodyEntry(i * day, w, bmi = Math.round(w / 3.1 * 10) / 10.0, bodyFatPct = f, leanMassKg = Math.round(lean * 100) / 100.0,
            muscleMassKg = Math.round(lean * 0.95 * 100) / 100.0, skeletalMusclePct = Math.round((60 - f * 0.9) * 10) / 10.0,
            bodyWaterPct = Math.round((72 - f * 0.7) * 10) / 10.0, boneMassKg = Math.round(lean * 0.05 * 100) / 100.0,
            visceralFat = Math.round(f / 2).toInt(), subcutaneousFatPct = Math.round(f * 0.88 * 10) / 10.0,
            proteinPct = Math.round((20 - f * 0.1) * 10) / 10.0, bmrKcal = Math.round(370 + 21.6 * lean).toInt(),
            metabolicAge = Math.round(30 + f - 20).toInt(), source = "CSV · VeSync export")
    }

    @Test fun worksOutTheRestLikeTheScale() {
        val known = (0 until 40).map(::full)
        val truth = full(41)
        val bare = BodyEntry(truth.timestampMs, truth.weightKg, bodyFatPct = truth.bodyFatPct, source = "Health Connect · scale")
        val out = BodyMath.complete(known + bare).last()
        assertTrue(out.worked)
        assertEquals(truth.bodyWaterPct!!, out.bodyWaterPct!!, 0.11)
        assertEquals(truth.leanMassKg!!, out.leanMassKg!!, 0.06)
        assertEquals(truth.bmrKcal!!.toDouble(), out.bmrKcal!!.toDouble(), 2.0)
        assertEquals(truth.visceralFat!!.toDouble(), out.visceralFat!!.toDouble(), 1.0)
        assertEquals(truth.source.isNotEmpty(), true)
        assertEquals("Health Connect · scale", out.source)
    }

    @Test fun nothingWorkedOutWithoutEnoughFullWeighIns() {
        val bare = BodyEntry(50 * day, 72.0, bodyFatPct = 22.0)
        val out = BodyMath.complete((0 until 5).map(::full) + bare).last()
        assertFalse(out.worked); assertNull(out.bodyWaterPct)
    }

    @Test fun realNumbersFromTheScaleReplaceWorkedOutOnes() {
        val store = listOf(BodyEntry(1, 72.0, bodyFatPct = 22.0, bodyWaterPct = 50.0, worked = true))
        val real = full(3).copy(timestampMs = 1, weightKg = 72.0)
        val fill = BodyStoreFillProbe.fill(store.first(), real)
        assertFalse(fill.worked); assertEquals(real.bodyWaterPct, fill.bodyWaterPct)
    }

    @Test fun completingTwiceChangesNothing() {
        val list = (0 until 30).map(::full) + BodyEntry(60 * day, 72.0, bodyFatPct = 22.0)
        val once = BodyMath.complete(list)
        assertEquals(once, BodyMath.complete(once))
    }
}
