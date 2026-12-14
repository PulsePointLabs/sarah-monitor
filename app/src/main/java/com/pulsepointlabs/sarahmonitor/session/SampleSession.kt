package com.pulsepointlabs.sarahmonitor.session

import com.pulsepointlabs.sarahmonitor.core.PelvicFixtures
import com.pulsepointlabs.sarahmonitor.core.PressureQuality
import java.util.UUID
import kotlin.math.exp
import kotlin.math.sin

/**
 * A synthetic masturbation session for checking the report: three near-climax builds stacking, then a climax with 13
 * pelvic pulses on falling tone, said 23 s after the first pulse. Shaped after the plan's §7 fixtures; never real
 * data. Titled so it can't be mistaken for a real one, and deletable like any session.
 */
object SampleSession {
    const val TITLE = "Sample session (synthetic)"
    const val EXPLORATION_TITLE = "Sample exploration (synthetic)"
    const val DAY_TITLE = "Sample day (synthetic)"

    /** Everything a synthetic session is made of (also used by the tests, without a database). */
    class Parts(val session: SessionEntity, val hr: List<HrSampleEntity>, val pelvic: List<PelvicSampleEntity>, val markers: List<MarkerEntity>) {
        fun data() = SessionData(session, hr, emptyList(), pelvic, markers, emptyList(), emptyList(), false)
    }

    /**
     * A synthetic body-exploration session: a Foley passed landmark by landmark (a hitch at the bulb, a tight
     * sphincter), two enema rounds with urges and a cramp, then stroking by hand and then with the sleeve while the
     * catheter is in, ending in a climax. Never real data.
     */
    fun exploration(id: String, t0: Long): Parts {
        val hr = mutableListOf<HrSampleEntity>()
        val total = 2_700
        // Heart: resting 72, bumps where a landmark was hard or a cramp hit, climbing while stroking, a climax at 2 520 s.
        val bumps = listOf(380 to 9.0, 455 to 14.0, 900 to 8.0, 1_230 to 6.0)
        for (s in 0 until total) {
            var bpm = 72.0 + 2 * sin(s / 23.0)
            bumps.forEach { (at, h) -> bpm += h * exp(-((s - at) * (s - at)) / (2.0 * 25 * 25)) }
            if (s in 1_500 until 1_800) bpm += 14.0 * (s - 1_500) / 300
            if (s in 1_800 until 2_520) bpm += 14.0 + 30.0 * (s - 1_800) / 720
            if (s >= 2_520) bpm += 44.0 * exp(-(s - 2_520) / 60.0)
            val stroking = s in 1_500 until 2_520
            val rmssd = (13.0 - (bpm - 72) / 6).coerceAtLeast(3.0)
            hr += HrSampleEntity(
                sessionId = id, timestampMs = t0 + s * 1000L, bpm = bpm.toInt(), rmssdMs = rmssd, sdnnMs = 20.0, pnn50Percent = 1.0,
                load = (bpm - 72).toInt().coerceIn(0, 100), contact = true, breathsPerMin = 13.0 + (bpm - 72) / 8, motionMg = if (stroking) 35.0 else 8.0,
                strokesPerMin = if (stroking) (if (s < 1_800) 80.0 else 104.0) else null, stroking = stroking, breathHold = false, breathSource = "ecg"
            )
        }
        // Pelvic tone (5 a second): the sphincter tightening as the catheter passes the bulb and the sphincter.
        val tone = listOf(380 to 0.9, 455 to 1.6, 540 to 0.5)
        val pelvic = (0 until total * 5).map { i ->
            val s = i / 5.0
            var v = 0.05 * sin(i / 7.0)
            tone.forEach { (at, h) -> if (s >= at - 10) v += h * exp(-(s - at).coerceAtLeast(0.0) / 18.0) * ((s - at + 10) / 10).coerceIn(0.0, 1.0) }
            PelvicSampleEntity(sessionId = id, timestampMs = t0 + (s * 1000).toLong(), pressureKpa = 22.0 + v, aboveRestKpa = v, holding = false, quality = PressureQuality.Valid.name)
        }
        fun mark(sec: Int, types: String, label: String, words: String, measures: String = "{}") = MarkerEntity(
            UUID.randomUUID().toString(), id, t0 + sec * 1000L, types, label, words.replaceFirstChar { it.uppercase() } + ".",
            snapshot = """{"voice":{"raw":"Sarah, $words","measures":$measures}}"""
        )
        val markers = listOf(
            mark(120, "prep", "Prep / lube", "starting flaccid, swabbing the glans", """{"erection_ehs":1}"""),
            mark(240, "insert", "Insertion start", "catheter going in at the tip", """{"landmark":"meatus"}"""),
            mark(300, "landmark", "Landmark", "past the fossa", """{"landmark":"fossa navicularis"}"""),
            mark(380, "resistance,landmark", "Resistance", "little hitch at the bulb, four out of ten", """{"landmark":"bulbar urethra","resistance_0_10":4}"""),
            mark(440, "resistance", "Resistance", "sphincter's tight, six", """{"resistance_0_10":6}"""),
            mark(455, "landmark", "Landmark", "through the sphincter", """{"landmark":"external sphincter","erection_ehs":2}"""),
            mark(540, "urine,landmark", "Urine return", "urine's back", """{"landmark":"bladder","erection_ehs":3}"""),
            mark(570, "balloon", "Balloon inflated", "balloon's up, ten cc", "{}"),
            mark(700, "instill", "Instillation start", "starting the enema, five hundred in", """{"added_ml":500}"""),
            mark(760, "instill", "Instillation start", "another two fifty in", """{"added_ml":250}"""),
            mark(800, "hold", "Retention / hold", "holding", "{}"),
            mark(860, "urge", "Urge", "urge is a seven", """{"urge_0_10":7}"""),
            mark(900, "cramp", "Cramp", "cramp low on the left", """{"cramp_site":"left lower quadrant","urge_0_10":8}"""),
            mark(1_000, "release", "Release / expel", "releasing", "{}"),
            mark(1_100, "instill", "Instillation start", "round two, five hundred in", """{"added_ml":500}"""),
            mark(1_140, "hold", "Retention / hold", "holding again", "{}"),
            mark(1_230, "urge", "Urge", "urge is a five", """{"urge_0_10":5}"""),
            mark(1_400, "release", "Release / expel", "letting it go", "{}"),
            mark(1_500, "stimulation", "Stimulation", "starting with my hand", """{"stim_method":"hand","stim_site":"shaft"}"""),
            mark(1_800, "stimulation", "Stimulation", "switching to the sleeve", """{"stim_method":"silicone sleeve","erection_ehs":4}"""),
            mark(2_250, "near", "Near climax", "getting close, easing off", """{"erection_ehs":4}"""),
            mark(2_520, "orgasm", "Orgasm", "I'm cumming", "{}"),
            mark(2_640, "remove", "Removal", "balloon down, catheter out", "{}")
        )
        val details = """{"v":1,"sample":true,"activities":["Foley","Enema","Masturbation"],"post":{"outcome":"Climax with ejaculation","landmark_reached":"Bladder","max_resistance":"6"}}"""
        val session = SessionEntity(id, EXPLORATION_TITLE, t0, t0 + total * 1000L, category = SessionCategory.Exploration.name, details = details)
        return Parts(session, hr, pelvic, markers)
    }

    suspend fun addExploration(dao: SessionDao): String {
        val id = UUID.randomUUID().toString()
        val p = exploration(id, System.currentTimeMillis() - 2 * 3_600_000L)
        dao.upsertSession(p.session)
        dao.insertHr(p.hr)
        dao.insertPelvic(p.pelvic)
        p.markers.forEach { dao.upsertMarker(it) }
        dao.upsertSession(SessionAnalysis.summarize(p.session, p.hr, emptyList(), p.pelvic, p.markers.size, p.markers))
        return id
    }

    /**
     * A made-up ordinary day (General session, 2 h): calm, then rushing through chores with stress and fidgeting up,
     * an HRV drop while frustrated, a cigarette break, then settling. Spoken notes along the way. For looking over
     * the session review (zoom, tooltips, alerts) without a real day's data.
     */
    suspend fun addDay(dao: SessionDao): String {
        val id = UUID.randomUUID().toString()
        val t0 = System.currentTimeMillis() - 5 * 3_600_000L
        val hr = mutableListOf<HrSampleEntity>()
        var s = 0
        fun add(bpm: Double, rmssd: Double, stress: Int, breaths: Double, motion: Double) {
            val wobble = 2.5 * sin(s / 23.0) + 1.5 * sin(s / 7.0)
            hr += HrSampleEntity(
                sessionId = id, timestampMs = t0 + s * 1000L, bpm = (bpm + wobble).toInt(), rmssdMs = rmssd + 1.5 * sin(s / 31.0),
                sdnnMs = rmssd * 1.6 + 3 * sin(s / 47.0), pnn50Percent = (rmssd / 4).coerceAtMost(20.0), load = ((bpm - 70) * 2).toInt().coerceIn(0, 100),
                contact = true, stress = stress.coerceIn(0, 100), breathsPerMin = breaths + 0.6 * sin(s / 19.0),
                motionMg = motion + (if (s % 37 == 0) 140.0 else 0.0), breathSource = "ecg"
            )
            s++
        }
        fun ramp(seconds: Int, from: DoubleArray, to: DoubleArray) = repeat(seconds) { i ->
            val f = i.toDouble() / seconds
            fun v(k: Int) = from[k] + (to[k] - from[k]) * f
            add(v(0), v(1), v(2).toInt(), v(3), v(4))
        }
        val calm = doubleArrayOf(72.0, 30.0, 12.0, 12.0, 20.0)
        val rush = doubleArrayOf(96.0, 14.0, 55.0, 17.0, 90.0)
        val drop = doubleArrayOf(101.0, 7.0, 68.0, 18.0, 60.0)
        val settle = doubleArrayOf(78.0, 24.0, 22.0, 13.0, 25.0)
        ramp(1_800, calm, calm)
        ramp(300, calm, rush); ramp(1_200, rush, rush)
        ramp(180, rush, drop); ramp(720, drop, drop)
        ramp(600, drop, settle); ramp(600, settle, settle)
        ramp(300, settle, calm); ramp(1_500, calm, calm)
        fun note(minute: Int, types: String, label: String, words: String, measures: String = "{}", answer: String? = null) = MarkerEntity(
            UUID.randomUUID().toString(), id, t0 + minute * 60_000L, types, label, words,
            snapshot = """{"voice":{"raw":"Sarah, ${words.replace("\"", "")}","measures":$measures${answer?.let { ",\"answer\":\"$it\"" } ?: ""}}}"""
        )
        val markers = listOf(
            note(3, "activity,substance", "Activity + Substance", "Starting the day, coffee and emails.", """{"substance":"caffeine","substance_detail":"coffee"}"""),
            note(33, "activity", "Activity", "Rushing to finish the chores before the call."),
            note(58, "state", "How I feel", "Frustrated, the code still isn't working.", answer = "That's a lot at once. Your breathing's up, so a slower breath out might help before you dig back in."),
            note(76, "activity,substance", "Activity + Substance", "Cigarette break on the porch.", """{"substance":"nicotine","substance_detail":"cigarette"}"""),
            note(96, "state", "How I feel", "Feeling calmer now, the dogs are asleep.", answer = "Good. You've come down a long way from that stretch around the call.")
        )
        val end = t0 + s * 1000L
        val session = SessionEntity(id, DAY_TITLE, t0, end, category = SessionCategory.General.name, details = """{"v":1,"sample":true}""")
        dao.upsertSession(session)
        dao.insertHr(hr)
        markers.forEach { dao.upsertMarker(it) }
        val summed = SessionAnalysis.summarize(session, hr, emptyList(), emptyList(), markers.size, markers)
        // No beat-to-beat intervals in made-up data, so the summary takes HRV from the per-second readings.
        fun mid(v: List<Double>) = v.sorted()[v.size / 2]
        dao.upsertSession(summed.copy(
            rmssdMs = summed.rmssdMs ?: mid(hr.mapNotNull { it.rmssdMs }),
            sdnnMs = summed.sdnnMs ?: mid(hr.mapNotNull { it.sdnnMs }),
            pnn50Percent = summed.pnn50Percent ?: mid(hr.mapNotNull { it.pnn50Percent })
        ))
        return id
    }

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
        val details = """{"v":1,"sample":true,"post":{"outcome":"Climax with ejaculation","climax_intensity":"8","ejac_volume":"Moderate","ejac_force":"Strong spurts","ejac_consistency":"Normal","ejac_color":"White / gray","contractions":"10"}}"""
        val session = SessionEntity(id, TITLE, t0, end, category = SessionCategory.Masturbation.name, details = details)
        dao.upsertSession(session)
        dao.insertHr(hr)
        dao.insertPelvic(pelvic)
        markers.forEach { dao.upsertMarker(it) }
        dao.upsertSession(SessionAnalysis.summarize(session, hr, emptyList(), pelvic, markers.size, markers))
        return id
    }
}
