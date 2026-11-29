package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.CaptureKind
import com.pulsepointlabs.sarahmonitor.core.PelvicProcessor
import com.pulsepointlabs.sarahmonitor.core.PressureQuality
import com.pulsepointlabs.sarahmonitor.session.PelvicSampleEntity
import com.pulsepointlabs.sarahmonitor.session.PressureReview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

/** Phase 3: a slow slide of the resting floor re-bases the rest instead of throwing the data away. */
class RestRebaseTest {
    private fun setUp(p: PelvicProcessor, rest: Double): Long {
        var t = 0L
        p.startCapture(CaptureKind.Rest, t)
        while (t <= 5_200L) { p.ingest(t, rest + 0.02 * sin(t / 50.0)); t += 100 }
        assertNull(p.startLogging(t))
        return t
    }

    @Test fun aSlowOneKpaDipDoesNotExcludeAnything() {
        val p = PelvicProcessor()
        val rest = 23.0
        var t = setUp(p, rest)
        val bad = mutableListOf<PressureQuality>()
        val dipAt = 51 * 60_000L
        val end = dipAt + 10 * 60_000L
        while (t < end) {
            // The floor slides ~0.94 kPa down over 40 s at minute 51 and stays there; builds keep going on top.
            val dip = if (t < dipAt) 0.0 else -0.94 * minOf(1.0, (t - dipAt) / 40_000.0)
            val build = if ((t / 60_000L) % 3 == 0L) 2.0 * sin((t % 60_000L) / 60_000.0 * Math.PI) else 0.0
            val s = p.ingest(t, rest + dip + build + 0.02 * sin(t / 50.0))
            if (!s.quality.usable && s.quality != PressureQuality.Stabilizing) bad += s.quality
            t += 100
        }
        assertTrue("excluded: ${bad.distinct()}", bad.isEmpty())
        assertTrue(p.drainEvents().any { it.kind == "rest_rebased" })
    }

    @Test fun aSuddenSlipIsStillFlaggedAndClearsItself() {
        val p = PelvicProcessor()
        val rest = 23.0
        var t = setUp(p, rest)
        repeat(300) { p.ingest(t, rest); t += 100 }
        var flagged = false
        repeat(50) { flagged = flagged || p.ingest(t, rest - 8.0).quality == PressureQuality.SuspectedDisplacement; t += 100 }   // probe slipped
        assertTrue(flagged)
        var back = false
        repeat(120) { back = back || p.ingest(t, rest).quality.usable; t += 100 }   // re-seated
        assertTrue(back)
        assertTrue(p.drainEvents().any { it.kind == "auto_resumed" })
    }

    @Test fun olderRecordingsAreReBasedInReview() {
        val samples = (0 until 1200).map { i ->
            val t = i * 100L
            val shifted = i >= 600
            // Stored above-rest against the old rest: ~-0.94 at rest after the shift, pulses on top.
            val above = (if (shifted) -0.94 else 0.0) + if (i % 50 in 20..24) 1.5 else 0.0
            PelvicSampleEntity(sessionId = "s", timestampMs = t, pressureKpa = 23.0 + above, aboveRestKpa = above, holding = false,
                quality = if (shifted) PressureQuality.BaselineShift.name else PressureQuality.Valid.name)
        }
        val r = PressureReview.rebase(samples)
        val q = PressureReview.qualities(r)
        assertTrue(q.all { it.usable })
        val restAfter = r.drop(600).filter { it.timestampMs % 5000 < 1500 }.mapNotNull { it.aboveRestKpa }
        assertEquals(0.0, restAfter.average(), 0.15)
        // Raw pressure is never changed.
        assertEquals(samples.map { it.pressureKpa }, r.map { it.pressureKpa })
    }
}
