package com.pulsepointlabs.sarahmonitor.session

import com.pulsepointlabs.sarahmonitor.core.PelvicFixtures
import com.pulsepointlabs.sarahmonitor.core.PressureQuality
import java.util.UUID
import kotlin.math.sin

/**
 * A synthetic masturbation session for checking the report: three near-climax builds stacking, then a climax with 13
 * pelvic pulses on falling tone, said 23 s after the first pulse. Shaped after the plan's §7 fixtures; never real
 * data. Titled so it can't be mistaken for a real one, and deletable like any session.
 */
object SampleSession {
    const val TITLE = "Sample session (synthetic)"

    suspend fun add(dao: SessionDao): String {
        val id = UUID.randomUUID().toString()
        val t0 = System.currentTimeMillis() - 3 * 3_600_000L
        val hr = mutableListOf<HrSampleEntity>()
        var s = 0
        fun add(bpm: Int, rmssd: Double, breaths: Double, motion: Double, stroking: Boolean, hold: Boolean = false) {
            hr += HrSampleEntity(
                sessionId = id, timestampMs = t0 + s * 1000L, bpm = bpm, rmssdMs = rmssd, sdnnMs = 22.0 + 4 * sin(s / 40.0), pnn50Percent = 1.0,
                load = (bpm - 80).coerceIn(0, 100), contact = true, breathsPerMin = breaths, motionMg = motion,
                strokesPerMin = if (stroking) 96.0 + 20 * sin(s / 90.0) else null, stroking = stroking, breathHold = hold, breathSource = "ecg"
            )
            s++
        }
        repeat(300) { add(82 + (2 * sin(it / 17.0)).toInt(), 12.0, 13.0, 8.0, false) }
        listOf(106, 112, 118).forEach { peak ->
            repeat(240) { i -> add(82 + (peak - 82) * i / 240, 12.0 - 6.0 * i / 240, 13.0 + 6.0 * i / 240, 35.0, true) }
            repeat(60) { add(peak, 6.0, 20.0, 35.0, true) }
            repeat(120) { i -> add(peak - (peak - 82) * i / 120, 6.0 + 6.0 * i / 120, 19.0 - 5.0 * i / 120, 30.0, i < 60) }
            repeat(120) { add(82, 12.0, 14.0, 10.0, false) }
        }
        val (pt, pv, first) = PelvicFixtures.climax()
        val climaxStart = s
        val buildS = (first / 1000).toInt()
        repeat(buildS) { i -> add(82 + 47 * i / buildS, 12.0 - 9.0 * i / buildS, 16.0 + 8.0 * i / buildS, 40.0, true, hold = i > buildS - 10) }
        repeat(240) { i -> add((129 - i / 2).coerceAtLeast(90), 3.0 + i / 30.0, (24.0 - i / 15.0).coerceAtLeast(12.0), (20.0 - i / 10.0).coerceAtLeast(5.0), false) }
        val pelvic = pt.indices.map { i ->
            PelvicSampleEntity(sessionId = id, timestampMs = t0 + climaxStart * 1000L + pt[i], pressureKpa = 22.0 + pv[i], aboveRestKpa = pv[i],
                holding = false, quality = PressureQuality.Valid.name)
        }
        val firstPulse = t0 + climaxStart * 1000L + first
        val markers = listOf(
            MarkerEntity(UUID.randomUUID().toString(), id, t0 + 320_000L, "stimulation", "Stimulation", "Starting with the sleeve.",
                snapshot = """{"voice":{"raw":"Sarah, starting with the sleeve","measures":{"stim_method":"silicone sleeve","erection_ehs":2}}}"""),
            MarkerEntity(UUID.randomUUID().toString(), id, t0 + 590_000L, "near", "Near climax", "Near climax.",
                snapshot = """{"voice":{"raw":"Sarah, near climax","measures":{"erection_ehs":4}}}"""),
            MarkerEntity(UUID.randomUUID().toString(), id, t0 + 1_550_000L, "near", "Near climax", "Getting really close, easing off.",
                snapshot = """{"voice":{"raw":"Sarah, getting really close, easing off","measures":{"erection_ehs":4,"sensation":"warmth at the base"}}}"""),
            MarkerEntity(UUID.randomUUID().toString(), id, firstPulse, "orgasm", "Orgasm", "I'm cumming.",
                snapshot = """{"climax_status":"confirmed","reported_at":${firstPulse + 23_000L},"anchored_to":"expulsion","voice":{"raw":"Sarah, I'm cumming"}}""")
        )
        val end = t0 + s * 1000L
        val details = """{"v":1,"post":{"outcome":"Climax with ejaculation","climax_intensity":"8","ejac_volume":"Moderate","ejac_force":"Strong spurts","ejac_consistency":"Normal","ejac_color":"White / gray","contractions":"10"}}"""
        val session = SessionEntity(id, TITLE, t0, end, category = SessionCategory.Masturbation.name, details = details)
        dao.upsertSession(session)
        dao.insertHr(hr)
        dao.insertPelvic(pelvic)
        markers.forEach { dao.upsertMarker(it) }
        dao.upsertSession(SessionAnalysis.summarize(session, hr, emptyList(), pelvic, markers.size, markers))
        return id
    }
}
