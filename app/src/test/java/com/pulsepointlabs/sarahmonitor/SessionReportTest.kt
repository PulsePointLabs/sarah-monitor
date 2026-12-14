package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.PelvicFixtures
import com.pulsepointlabs.sarahmonitor.core.PressureQuality
import com.pulsepointlabs.sarahmonitor.session.HrSampleEntity
import com.pulsepointlabs.sarahmonitor.session.MarkerEntity
import com.pulsepointlabs.sarahmonitor.session.PelvicSampleEntity
import com.pulsepointlabs.sarahmonitor.session.SessionData
import com.pulsepointlabs.sarahmonitor.session.SessionEntity
import com.pulsepointlabs.sarahmonitor.session.SessionReports
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Phase 4: the session report's numbers, from a synthetic session shaped like his (never real data). */
class SessionReportTest {
    private val t0 = 1_000_000_000L

    /** Rest, three builds stacking, then a climax with the fixture's 13 pulses, said 23 s after the first pulse. */
    private fun session(withPressure: Boolean = true): Pair<SessionData, Long> {
        val hr = mutableListOf<HrSampleEntity>()
        fun add(s: Int, bpm: Int, rmssd: Double) { hr += HrSampleEntity(sessionId = "s", timestampMs = t0 + s * 1000L, bpm = bpm, rmssdMs = rmssd, sdnnMs = 20.0, pnn50Percent = 1.0, load = 40, contact = true) }
        var s = 0
        repeat(300) { add(s++, 82, 12.0) }
        listOf(106, 112, 118).forEach { peak ->
            repeat(240) { i -> add(s++, 82 + (peak - 82) * i / 240, 12.0 - 6.0 * i / 240) }
            repeat(60) { add(s++, peak, 6.0) }
            repeat(120) { i -> add(s++, peak - (peak - 82) * i / 120, 6.0 + 6.0 * i / 120) }
            repeat(120) { add(s++, 82, 12.0) }
        }
        val (pt, pv, first) = PelvicFixtures.climax()
        val climaxStartS = s
        // HR climbs to 129 along with the pressure build, peaks at the first pulse, then falls.
        val buildS = (first / 1000).toInt()
        repeat(buildS) { i -> add(s++, 82 + 47 * i / buildS, 12.0 - 9.0 * i / buildS) }
        repeat(180) { i -> add(s++, (129 - i / 2).coerceAtLeast(95), 3.0 + i / 30.0) }
        val pelvic = if (!withPressure) emptyList() else pt.indices.map { i ->
            PelvicSampleEntity(sessionId = "s", timestampMs = t0 + climaxStartS * 1000L + pt[i], pressureKpa = 20 + pv[i], aboveRestKpa = pv[i], holding = false, quality = PressureQuality.Valid.name)
        }
        val firstPulse = t0 + climaxStartS * 1000L + first
        val mark = MarkerEntity("m1", "s", firstPulse + 23_000L, "orgasm", "Orgasm", "I'm cumming", snapshot = """{"climax_status":"confirmed"}""")
        val near = MarkerEntity("m0", "s", t0 + 900_000L, "near", "Near climax", "near climax", snapshot = """{"voice":{"raw":"Sarah, near climax","measures":{"erection_ehs":4}}}""")
        val session = SessionEntity("s", "t", t0, t0 + s * 1000L, category = "Masturbation", details = """{"post":{"outcome":"Climax with ejaculation","ejac_volume":"Moderate","ejac_force":"Strong spurts"}}""")
        val start = MarkerEntity("ms", "s", t0 + 300_000L, "stimulation", "Stimulation", "starting")
        return SessionData(session, hr, emptyList(), pelvic, listOf(start, near, mark), emptyList(), emptyList(), false) to firstPulse
    }

    @Test fun buildsAndTheClimaxFromTheBody() {
        val (d, firstPulse) = session()
        val r = SessionReports.compute(d)
        assertEquals(r.nearClimaxBuilds.joinToString { "${it.number}:${it.peakApproach}" }, 3, r.nearClimaxBuilds.size)
        val c = r.climax!!
        assertEquals("expulsion", c.placedBy)
        assertTrue(abs(c.atMs - firstPulse) <= 200)
        assertEquals(firstPulse + 23_000L, c.reportedAtMs)
        assertTrue("${c.pulses.size} + ${c.aftershocks.size}", c.pulses.size + c.aftershocks.size >= 11)
        assertTrue(c.stages.map { it.name }.containsAll(listOf("Point of no return / emission", "Expulsion", "Resolution")))
        assertNotNull(c.forceDecayPct)
        assertEquals("Moderate · Strong spurts", r.ejaculate)
        assertNotNull(r.stackingVerdict())
    }

    @Test fun momentsKeepHisWordsAndFields() {
        val (d, _) = session()
        val r = SessionReports.compute(d)
        val m = r.moments.first { it.marker.id == "m0" }
        assertEquals("Sarah, near climax", m.words)
        assertTrue(m.fields.any { it.first.startsWith("Erection") && it.second == "4" })
        assertNotNull(m.hrAt)
    }

    @Test fun strapOnlyClimaxUsesTheHeartRatePeak() {
        val (d, _) = session(withPressure = false)
        val c = SessionReports.compute(d).climax!!
        assertTrue(c.pulses.isEmpty())
        assertTrue(!c.pelvicRecorded)
        assertNotNull(c.hrPeak)
    }

    @Test fun theReadIsWrittenFromNumbersOnly() {
        val (d, _) = session()
        val j = SessionReports.metricsJson(SessionReports.compute(d))
        assertEquals(3, j.getJSONArray("near_climax_builds").length())
        assertTrue(j.getJSONObject("climax").getInt("pulses") >= 8)
        assertNull(j.optJSONArray("hr_samples"))
    }
}
