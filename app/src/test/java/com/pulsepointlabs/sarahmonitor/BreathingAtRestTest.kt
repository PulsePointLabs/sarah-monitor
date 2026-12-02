package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.BodyFixtures
import com.pulsepointlabs.sarahmonitor.core.EdrEstimator
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.43.1: sitting still, breathing slow and shallow, the ECG-derived rate read far too high (he saw about 60 a minute
 * on the porch). The breathing wave is tiny then and every beat's own wobble was being counted as a breath. Synthetic
 * signals only.
 */
class BreathingAtRestTest {
    private fun rates(breaths: Double, depth: Double, noise: Double, bpm: Double = 72.0, seed: Long = 7L): List<Double?> {
        val (t, v) = BodyFixtures.ecg(150, bpm = bpm, breathsPerMin = breaths, depth = depth, beatNoise = noise, seed = seed)
        val e = EdrEstimator()
        val out = mutableListOf<Double?>()
        var next = 60_000L
        for (i in t.indices) { e.add(t[i], v[i]); if (t[i] >= next) { out += e.latest?.perMin; next += 5_000L } }
        return out
    }

    @Test fun shallowBreathingAtRestIsNotReadHigh() {
        val cases = listOf(
            Triple(12.0, 0.04, 0.05), Triple(14.0, 0.03, 0.06), Triple(16.0, 0.05, 0.08), Triple(10.0, 0.04, 0.05), Triple(8.0, 0.05, 0.05)
        )
        for ((b, depth, noise) in cases) for (seed in 1L..4L) {
            val r = rates(b, depth, noise, seed = seed)
            println("breathing $b depth $depth noise $noise seed $seed -> ${r.map { it?.let { "%.0f".format(it) } ?: "-" }}")
            // Never high (what he saw); in these deliberately noisy cases an odd reading may dip low or drop out.
            r.filterNotNull().forEach { assertTrue("breathing $b/min read as $it (depth $depth, noise $noise)", it - b <= 3.5) }
            val good = r.filterNotNull().count { kotlin.math.abs(it - b) <= 3.5 }
            assertTrue("breathing $b/min: $good of ${r.filterNotNull().size} right", good >= r.filterNotNull().size * 0.85)
            // When the breath is buried in noise it goes quiet (the heart-rhythm estimate covers) rather than guess.
            assertTrue("breathing $b/min gets readings", r.count { it != null } >= r.size * (if (noise > 1.5 * depth) 0.4 else 0.8))
        }
    }

    @Test fun noBreathingSignalAtAllGivesNoRateNotAHighOne() {
        // Only beat-to-beat wobble, no breathing in it: say nothing rather than invent a fast rate.
        for (seed in 1L..4L) {
            val r = rates(14.0, 0.0, 0.08, seed = seed)
            println("no breathing seed $seed -> ${r.map { it?.let { "%.0f".format(it) } ?: "-" }}")
            assertTrue("invented ${r.filterNotNull()}", r.filterNotNull().none { it > 25 })
        }
    }

    @Test fun aTallLateTWaveIsNotCountedAsABeat() {
        // Resting heart (58 bpm) with a tall T wave 330 ms after the R: past the old 300 ms lockout, so it was taken
        // for a second beat and the R-height wave turned into fast noise.
        for (b in listOf(10.0, 14.0)) for (th in listOf(450.0, 600.0)) {
            val (t, v) = BodyFixtures.ecg(150, bpm = 58.0, breathsPerMin = b, depth = 0.06, beatNoise = 0.03, tHeight = th, tAt = 480.0)
            val e = EdrEstimator()
            val out = mutableListOf<Double?>()
            var next = 60_000L
            for (i in t.indices) { e.add(t[i], v[i]); if (t[i] >= next) { out += e.latest?.perMin; next += 5_000L } }
            println("T wave $th, breathing $b -> ${out.map { it?.let { "%.0f".format(it) } ?: "-" }}")
            out.filterNotNull().forEach { assertTrue("breathing $b read $it with a T wave of $th", kotlin.math.abs(it - b) <= 3.5) }
        }
    }

    @Test fun fastBreathingStillReads() {
        for (b in listOf(24.0, 30.0)) {
            val r = rates(b, 0.12, 0.03, bpm = 110.0)
            println("fast $b -> ${r.map { it?.let { "%.0f".format(it) } ?: "-" }}")
            assertTrue(r.filterNotNull().isNotEmpty())
            r.filterNotNull().forEach { assertTrue("fast $b read $it", kotlin.math.abs(it - b) <= 4.0) }
        }
    }
}
