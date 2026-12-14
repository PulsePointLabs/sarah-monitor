package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.LivePelvicSignal
import com.pulsepointlabs.sarahmonitor.core.PelvicFixtures
import com.pulsepointlabs.sarahmonitor.response.ArousalEngine
import com.pulsepointlabs.sarahmonitor.session.HrSampleEntity
import com.pulsepointlabs.sarahmonitor.session.SessionData
import com.pulsepointlabs.sarahmonitor.session.SessionEntity
import com.pulsepointlabs.sarahmonitor.session.SessionExport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Phase 3 "done when": the expulsion pattern drives the gauge and places the climax; the CSV carries motion and breath. */
class ClimaxSignatureTest {
    private val offset = 300_000L

    /** Rest, then a build into the fixture climax, fed the way the hub does (pressure at 10 Hz, heart at 1 Hz). */
    private fun run(e: ArousalEngine, onSample: (Long) -> Unit = {}): Long {
        val (pt, pv, first) = PelvicFixtures.climax()
        val live = LivePelvicSignal()
        e.onMarker(0L, setOf("stimulation"))  // 0.71.1: he's started (a climax read needs that or stroking)
        var hrNext = 0L
        val end = offset + pt.last()
        var pi = 0
        var t = 0L
        while (t <= end) {
            while (pi < pt.size && offset + pt[pi] <= t) {
                val ms = offset + pt[pi]
                e.onPelvic(ms, pv[pi], false, 0, null)
                live.add(ms, pv[pi], 0.03)
                e.onPelvicSignal(ms, live.tone, live.recent(ms, 60_000L), live.train, live.starting)
                onSample(ms)
                pi++
            }
            if (t >= hrNext) {
                // Rest 84; climbs to ~128 by the climax; falls after.
                val rel = t - offset
                val hr = when {
                    rel < 0 -> 84
                    rel < first -> 84 + (44 * rel / first).toInt()
                    else -> (128 - (rel - first) / 2_000).toInt().coerceAtLeast(100)
                }
                e.onHeart(t, hr, if (rel < 0) 12.0 else maxOf(3.0, 12.0 - rel / 10_000.0), null)
                hrNext = t + 1_000L
            }
            t += 100
        }
        return offset + first
    }

    @Test fun theGaugeHitsTheTopWithinThreeSecondsOfTheFirstPulse() {
        val e = ArousalEngine()
        var firstPulse = Long.MAX_VALUE
        var topAt: Long? = null
        firstPulse = run(e) { ms -> if (topAt == null && e.current().approach >= 95 && ms >= offset + 60_000L) topAt = ms }
        assertNotNull(topAt)
        val lag = topAt!! - firstPulse
        assertTrue("gauge at 95+ ${lag / 1000.0} s after the first pulse", lag in 0..3_000L)
        assertTrue(e.current().candidate?.confidence == "probable" || e.current().expulsion)
    }

    @Test fun theClimaxIsPlacedAtTheSignatureNotWhenHeSaidIt() {
        val e = ArousalEngine()
        val first = run(e)
        val a = e.climaxAnchor(first + 23_500L)
        assertNotNull(a)
        assertEquals("expulsion", a!!.second)
        assertTrue(abs(a.first - first) <= 200)
    }

    @Test fun withTheStrapOnlyItGoesToTheHeartRatePeak() {
        val e = ArousalEngine()
        // Rest 95, a climb to 132, then the drop; he says "climax" 20 s after the peak.
        for (s in 0 until 300) e.onHeart(s * 1000L, 95, 12.0, null)
        for (s in 300 until 540) e.onHeart(s * 1000L, 95 + 37 * (s - 300) / 240, 6.0, null)
        val peakAt = 540_000L
        for (s in 540 until 600) e.onHeart(s * 1000L, 132 - (s - 540) / 2, 6.0, null)
        val a = e.climaxAnchor(peakAt + 20_000L)
        assertNotNull(a)
        assertEquals("hr_peak", a!!.second)
        assertTrue("${(a.first - peakAt) / 1000.0} s", abs(a.first - peakAt) <= 6_000L)
    }

    @Test fun theCsvCarriesMotionStrokingAndBreathing() {
        val s = SessionEntity("s", "t", 1_000_000L, 1_010_000L)
        val hr = (0 until 10).map { i ->
            HrSampleEntity(sessionId = "s", timestampMs = 1_000_000L + i * 1000L, bpm = 90, rmssdMs = 10.0, sdnnMs = 20.0, pnn50Percent = 1.0, load = 40,
                contact = true, breathsPerMin = 16.0, motionMg = 35.0, strokesPerMin = 110.0, stroking = true, breathHold = i == 9, breathSource = "ecg")
        }
        val csv = SessionExport.csv(SessionData(s, hr, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), false)).lines()
        val head = csv[0].split(',')
        listOf("motion_mg", "strokes_per_min", "stroking", "breath_hold", "breath_source", "pelvic_pulses").forEach { assertTrue(it, it in head) }
        val last = csv.filter { it.isNotBlank() }.last().split(',')
        assertEquals("110", last[head.indexOf("strokes_per_min")])
        assertEquals("1", last[head.indexOf("breath_hold")])
        assertEquals("ecg", last[head.indexOf("breath_source")])
    }
}
