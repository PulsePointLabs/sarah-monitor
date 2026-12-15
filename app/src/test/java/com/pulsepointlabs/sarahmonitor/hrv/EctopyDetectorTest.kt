package com.pulsepointlabs.sarahmonitor.hrv

import com.pulsepointlabs.sarahmonitor.hrv.EctopyDetector.Kind
import com.pulsepointlabs.sarahmonitor.hrv.EctopyDetector.Pattern
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.sin

/** Synthetic single-lead ECG at 130 Hz: narrow upright normal beats, wide inverted PVCs, narrow early PACs. */
class EctopyDetectorTest {
    private enum class B { N, PVC, PAC }

    /** [beats]: (kind, RR before it in ms). Returns everything the detector named. */
    private fun run(beats: List<Pair<B, Int>>, junk: (Long) -> Int = { 0 }, contactOffAt: LongRange? = null): List<EctopyDetector.Event> {
        val d = EctopyDetector()
        val times = ArrayList<Pair<Long, B>>()
        var t = 1_000L
        for ((k, rr) in beats) { t += rr; times += t to k }
        val end = t + 2_000L
        val out = ArrayList<EctopyDetector.Event>()
        d.onContact(0L, true)
        var ms = 0L
        var lastPoll = 0L
        while (ms < end) {
            var v = 0.0
            for ((bt, k) in times) {
                val dt = (ms - bt).toDouble()
                if (dt < -300 || dt > 300) continue
                v += when (k) {
                    B.N, B.PAC -> 1000 * exp(-dt * dt / (2 * 12.0 * 12.0)) - 150 * exp(-(dt - 30) * (dt - 30) / (2 * 10.0 * 10.0))
                    B.PVC -> -1300 * exp(-dt * dt / (2 * 38.0 * 38.0)) + 500 * exp(-(dt + 60) * (dt + 60) / (2 * 25.0 * 25.0))
                }
            }
            v += 20 * sin(ms / 900.0)
            val off = contactOffAt?.contains(ms) == true
            if (ms % 1000 == 0L) d.onContact(ms, !off)
            d.onEcg(ms, (v + junk(ms)).toInt())
            if (ms - lastPoll >= 1000L) { out += d.poll(ms); lastPoll = ms }
            ms += 1000L / 130 + if (ms % 3 == 0L) 1 else 0
        }
        out += d.poll(end + 1000)
        return out
    }

    private fun normals(n: Int) = List(n) { B.N to 1000 }

    @Test fun cleanNormalRhythmNamesNothing() = assertEquals(emptyList<EctopyDetector.Event>(), run(normals(60)))

    @Test fun pvcWithCompensatoryPauseIsAPvc() {
        val e = run(normals(30) + listOf(B.PVC to 650, B.N to 1350) + normals(10))
        assertEquals(1, e.size)
        assertEquals(Kind.PVC, e[0].kind); assertEquals(Pattern.Single, e[0].pattern)
    }

    @Test fun narrowEarlyBeatWithResetIsAPac() {
        val e = run(normals(30) + listOf(B.PAC to 700, B.N to 1000) + normals(10))
        assertEquals(1, e.size)
        assertEquals(Kind.PAC, e[0].kind)
    }

    @Test fun threePvcsInARowIsARunWithItsRate() {
        val e = run(normals(30) + listOf(B.PVC to 600, B.PVC to 450, B.PVC to 450, B.N to 1300) + normals(10))
        assertEquals(1, e.size)
        assertEquals(Pattern.Run, e[0].pattern); assertEquals(3, e[0].beats); assertEquals(Kind.PVC, e[0].kind)
        assertTrue(e[0].spoken().contains("run of 3 PVCs"))
    }

    @Test fun twoPvcsIsACouplet() {
        val e = run(normals(30) + listOf(B.PVC to 600, B.PVC to 500, B.N to 1400) + normals(10))
        assertEquals(1, e.size); assertEquals(Pattern.Couplet, e[0].pattern)
    }

    @Test fun strapShiftingNamesNothing() {
        // The strap comes off for 3 s mid-recording and thrashes on the way back: big spikes, no real extra beats.
        val e = run(normals(60), junk = { ms -> if (ms in 30_000L..36_000L && (ms / 90) % 4 == 0L) 6000 else 0 }, contactOffAt = 31_000L..33_999L)
        assertEquals(emptyList<EctopyDetector.Event>(), e)
    }
}
