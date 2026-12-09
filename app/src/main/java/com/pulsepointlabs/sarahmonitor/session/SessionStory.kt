package com.pulsepointlabs.sarahmonitor.session

import com.pulsepointlabs.sarahmonitor.core.Pressure
import com.pulsepointlabs.sarahmonitor.core.PressureQuality
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Sarah's session summary (0.55): one write-up in titled sections that walks the whole session, built from everything
 * the report tabs compute plus his own words, saved with the session and read aloud in her voice.
 *
 * Every time she is given is already written the way it should be said ("1 minute and 23 seconds", "3:08 PM"), so she
 * copies rather than converts; [ReportWords.forSpeech] cleans up anything she writes her own way before it is spoken.
 * Sarah v1's Session Details summary was the reference for depth and structure only. Pure (except the Claude call,
 * which the screen makes); unit-tested.
 */
object SessionStory {
    data class Section(val title: String, val text: String)

    const val SAVED_KIND = "sarah_summary"

    /** The sections, in order. Sections with nothing to say are left out. */
    val TITLES = listOf(
        "The short version", "How it unfolded", "Near-climax builds", "The climax",
        "Heart, breathing and blood pressure", "Pelvic floor", "What you reported", "Worth noting"
    )

    private fun JSONObject.putIf(k: String, v: Any?) = apply { if (v != null) put(k, v) }
    private fun r0(v: Double?) = v?.roundToInt()
    private fun r1(v: Double?) = v?.let { (it * 10).roundToInt() / 10.0 }
    private fun mmHg(kpa: Double?) = kpa?.let { "${Pressure.fmt(it)} ${Pressure.unit.spoken}" }
    private fun said(ms: Long) = ReportWords.spoken(ms)

    /** Everything Sarah gets: computed numbers and his words, never raw samples. Times are already in words. */
    fun facts(r: SessionReport, d: SessionData, procedure: ProcedureReport? = null): JSONObject {
        val s = d.session
        val start = s.startTimeMs
        val category = SessionCategory.of(s.category)
        val details = SessionDetails.parse(s.details)
        val acts = Activity.of(category, details)
        fun at(t: Long) = JSONObject().put("clock", ReportWords.clock(t)).put("into_session", said(t - start))
        val o = JSONObject()
        o.put("session", JSONObject()
            .put("day", ReportWords.day(start)).put("started", ReportWords.clock(start)).put("ended", ReportWords.clock(d.endMs))
            .put("length", said(d.endMs - start)).put("kind", category?.label ?: "session")
            .putIf("activities", acts.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.label })
            .putIf("devices", details.gear.takeIf { it.isNotEmpty() }?.joinToString("; ") { it.label }))

        // How it unfolded: getting ready, stimulation, what he was doing, the phases.
        val stim = SessionReports.stimulationStart(d, d.markers)
        val ready = r.phases.firstOrNull { it.ready }
        if (ready != null) o.put("getting_ready", JSONObject().put("from", ReportWords.clock(ready.startMs)).put("lasted", said(ready.durationMs))
            .put("notes", JSONArray().apply {
                d.markers.filter { it.timestampMs in ready.startMs..ready.endMs }.forEach { m -> put(JSONObject().put("clock", ReportWords.clock(m.timestampMs)).put("what", m.label).put("words", m.note)) }
            }))
        stim?.let { o.put("stimulation_started", at(it)) }
        procedure?.stimulation?.takeIf { it.isNotEmpty() }?.let { segs ->
            o.put("what_he_was_doing", JSONArray().apply {
                segs.forEach { g ->
                    put(JSONObject().put("method", g.method).putIf("site", g.site).put("from", ReportWords.clock(g.startMs)).put("lasted", said(g.durationS * 1000L))
                        .putIf("heart_rate_rise_bpm", r0(g.hrRise)).putIf("strokes_per_minute", r0(g.strokesPerMin)))
                }
            })
        }
        o.put("phases", JSONArray().apply {
            r.phases.forEach { p -> put(JSONObject().put("phase", p.label).put("from", ReportWords.clock(p.startMs)).put("lasted", said(p.durationMs))) }
        })

        // Builds.
        o.put("near_climax_builds", JSONArray().apply {
            r.nearClimaxBuilds.forEach { b ->
                put(JSONObject().put("number", b.number).put("from", ReportWords.clock(b.startMs)).put("lasted", said(b.durationS * 1000L))
                    .put("closeness_out_of_100", b.peakApproach).putIf("peak_heart_rate_bpm", r0(b.peakHr)).putIf("heart_rate_rise_bpm", r0(b.hrRise))
                    .putIf("rmssd_percent_of_rest", b.rmssdPctOfRest).putIf("pelvic_tone_peak", mmHg(b.tonePeak))
                    .putIf("contractions_per_minute", b.contractionsPerMin.takeIf { it > 0 })
                    .putIf("back_down_10_bpm_within", b.recoveryS?.let { said(it * 1000L) })
                    .put("breath_held", b.breathHeld)
                    .putIf("how_it_eased", when (b.easedWhileStroking) { true -> "eased off while stroking kept going"; false -> "eased off with a pause in stroking"; null -> null }))
            }
        })
        r.stackingVerdict()?.let { o.put("stacking", it) }

        // Climax.
        r.climax?.let { c ->
            val cj = JSONObject()
                .put("body_showed_it", at(c.atMs))
                .put("placed_by", when (c.placedBy) {
                    "expulsion" -> "the first contraction of the expulsion pattern on the pelvic sensor"
                    "hr_peak" -> "the heart-rate peak"
                    "detected" -> "the pressure pattern alone; he never confirmed it"
                    else -> "where he marked it"
                })
                .put("confirmed_by_him", c.confirmed)
                .putIf("he_said_it", c.reportedAtMs?.let { rep -> JSONObject().put("clock", ReportWords.clockS(rep)).put("after_the_body", if (rep >= c.atMs) said(rep - c.atMs) + " later" else said(c.atMs - rep) + " earlier") })
                .put("stages", JSONArray().apply { c.stages.forEach { st -> put(JSONObject().put("stage", st.name).put("lasted", ReportWords.spoken((st.durationS * 1000).toLong(), tenths = true))) } })
            if (c.pulses.isNotEmpty()) {
                cj.put("contractions", JSONObject()
                    .put("regular_run", c.pulses.size).put("aftershocks", c.aftershocks.size)
                    .putIf("first_gap", c.pulses.getOrNull(1)?.let { ReportWords.spoken(it.peakMs - c.pulses[0].peakMs, tenths = true) })
                    .putIf("last_gap", if (c.pulses.size >= 2) ReportWords.spoken(c.pulses.last().peakMs - c.pulses[c.pulses.size - 2].peakMs, tenths = true) else null)
                    .putIf("expulsion_lasted", c.expulsionDurationS?.let { ReportWords.spoken((it * 1000).toLong(), tenths = true) })
                    .putIf("pattern", c.pattern).putIf("last_as_percent_of_first", c.forceDecayPct)
                    .put("estim_running", c.estimDuring))
            }
            cj.putIf("peak_heart_rate_bpm", r0(c.hrPeak)).putIf("heart_rate_rise_bpm", r0(c.hrRise)).putIf("heart_rate_fall_in_the_minute_after_bpm", r0(c.hrDrop60))
                .putIf("lowest_rmssd_ms", r1(c.rmssdLow)).put("breath_held", c.breathHoldAtMs != null)
            r.timeToClimaxMs?.let { cj.put("time_from_start", said(it)) }
            stim?.let { st -> if (c.atMs > st) cj.put("time_from_stimulation", said(c.atMs - st)) }
            o.put("climax", cj)
        }
        r.ejaculate?.let { o.put("ejaculate", it.replace(" · ", ", ")) }

        // Heart, breathing, blood pressure, glucose.
        val heart = JSONObject().putIf("resting_bpm", r0(r.restHr)).putIf("average_bpm", r0(s.averageHr ?: d.hr.map { it.bpm }.takeIf { it.isNotEmpty() }?.average()))
            .putIf("peak_bpm", r0(r.hrPeak)).putIf("session_rmssd_ms", r1(s.rmssdMs)).putIf("lowest_rmssd_ms", r1(r.rmssdLow))
        d.hr.mapNotNull { it.breathsPerMin }.takeIf { it.size >= 5 }?.let { b -> heart.put("breathing_per_minute_range", "${b.min().roundToInt()} to ${b.max().roundToInt()}") }
        o.put("heart", heart)
        if (d.bp.isNotEmpty()) o.put("blood_pressure", JSONArray().apply {
            d.bp.forEach { b ->
                put(JSONObject().put("reading", "${b.systolic} over ${b.diastolic}").putIf("pulse", b.pulse).put("clock", ReportWords.clock(b.timestampMs))
                    .putIf("position", b.positionLabel?.replace(" · ", ", ")).putIf("timing", SessionAnalysis.bpTiming(b.timestampMs, d)))
            }
        })
        SessionAnalysis.glucoseStats(d.glucose, start, d.endMs)?.let { o.put("glucose", it.sentence()) }

        // Pelvic floor, and what was set aside.
        if (d.pelvic.isNotEmpty()) {
            val p = d.pelvicSummary
            val q = d.pelvicQuality
            val placing = SensorPlacement.windows(d.markers, d.endMs)
            o.put("pelvic", JSONObject()
                .put("recorded", r.pelvicRecorded)
                .putIf("usable_percent_of_logged", p.usableFraction?.let { (it * 100).roundToInt() })
                .putIf("highest_above_rest", mmHg(p.maxKpa))
                .put("contractions_found", d.contractionCount)
                .put("sensor_placed", JSONArray().apply {
                    placing.forEach { w -> put(JSONObject().put("what", if (w.kind == SensorPlacement.Kind.In) "putting the sensor in" else "taking the sensor out").put("from", ReportWords.clock(w.startMs)).put("lasted", said(w.endMs - w.startMs))) }
                })
                .put("set_aside_for_problems", JSONArray().apply {
                    p.faults.forEach { f -> put(JSONObject().put("why", f.quality.label).put("from", ReportWords.clock(f.startMs)).put("lasted", said(f.endMs - f.startMs))) }
                })
                .put("placement_samples_excluded", q.count { it == PressureQuality.Placement } > 0))
        } else o.put("pelvic", JSONObject().put("recorded", false))

        // His own words: setup answers and what he said out loud.
        val pre = details.describe(category).filter { it.startsWith("Before:") }.map { it.removePrefix("Before: ") }
        val post = details.describe(category).filter { it.startsWith("After:") }.map { it.removePrefix("After: ") }
        if (pre.isNotEmpty()) o.put("before_answers", pre.joinToString("; "))
        if (post.isNotEmpty()) o.put("after_answers", post.joinToString("; "))
        o.put("notes_he_said", JSONArray().apply {
            r.moments.forEach { m ->
                put(JSONObject().put("clock", ReportWords.clock(m.marker.timestampMs)).put("type", m.marker.label).put("words", m.words.take(240))
                    .putIf("phase", m.phaseLabel))
            }
        })
        if (s.notes.isNotBlank()) o.put("session_notes", s.notes.take(600))
        return o
    }

    val PROMPT = """
You are Sarah, Ben's research partner. Ben is a paramedic and EMS educator studying his own sexual response with Sarah Monitor; he is the only subject and he consents. You get the computed facts of one session (never raw data) and his own words. Write his session summary: a detailed but easy-to-follow walk through the whole session that he will usually LISTEN to through text to speech.

Return JSON only: {"sections":[{"title":"…","text":"…"}]} with these titles, in this order, leaving out any section the facts give nothing for:
1. "The short version": three or four sentences on what this session was and what stood out.
2. "How it unfolded": the session in order, as a story: getting ready (what he did and how long it took), when stimulation started and with what, each change in what he was doing, the phases, the builds, the climax, and recovery. Use clock times for when things happened.
3. "Near-climax builds": each build against the others (closer, longer, bigger heart-rate rise?) and against the climax. Only if there were builds.
4. "The climax": when the body showed it and when he said it, the stages, the contractions (count, how the spacing widened, force), heart rate peak and fall.
5. "Heart, breathing and blood pressure": rest, average and peak heart rate, HRV, breathing, any cuff readings with their position.
6. "Pelvic floor": tone and contractions, and what pressure was set aside and why (putting the sensor in or taking it out is routine placement, never a problem; only call something a sensor problem when the facts list one).
7. "What you reported": his before and after answers and the notes he said out loud, in his own words where they're short.
8. "Worth noting": patterns across the session and any data caveats.

Rules:
- Talk to him ("you"), as a sharp colleague would. Warm, plain, specific. No advice, no "next time try", no stack of disclaimers. Hedged research language where it fits ("this looks very much like plateau").
- Every duration in minutes and seconds exactly as the facts write them ("1 minute and 23 seconds", "45 seconds"); never a count of seconds over 59, never "83 s". Clock times as the facts give them ("3:08 PM").
- Units in full words: beats per minute, milliseconds, millimeters of mercury. No symbols, arrows, abbreviations, lists, markdown or emoji inside the text: plain sentences that read cleanly aloud. Each section's text is one to three short paragraphs separated by a blank line.
- His near-climax builds are involuntary (they ease off on their own): never call them edging. Say "near-climax build".
- Only what the facts support. Never invent a number, a time or a feeling.
""".trimIndent()

    /** Sarah's reply → sections (titles kept to the known ones, in order; text cleaned for reading). Null = unusable. */
    fun parse(reply: String?): List<Section>? = runCatching {
        val raw = reply ?: return null
        val o = JSONObject(raw.substring(raw.indexOf('{'), raw.lastIndexOf('}') + 1))
        val arr = o.optJSONArray("sections") ?: return null
        val got = (0 until arr.length()).mapNotNull { i ->
            val s = arr.optJSONObject(i) ?: return@mapNotNull null
            val title = s.optString("title").trim()
            val text = tidy(s.optString("text"))
            if (title.isBlank() || text.isBlank()) null else Section(TITLES.firstOrNull { it.equals(title, ignoreCase = true) } ?: title, text)
        }
        got.sortedBy { s -> TITLES.indexOf(s.title).let { if (it < 0) TITLES.size else it } }.takeIf { it.isNotEmpty() }
    }.getOrNull()

    /** No markdown or bullets slipping through; paragraphs kept. */
    fun tidy(text: String): String = text.replace("\r", "")
        .lines().joinToString("\n") { it.trim().removePrefix("- ").removePrefix("• ").replace(Regex("\\*{1,2}([^*]+)\\*{1,2}"), "$1").replace(Regex("^#+\\s*"), "") }
        .replace(Regex("\n{3,}"), "\n\n").trim()

    /** What is stored with the session (a sensor event's detail). */
    fun toSaved(sections: List<Section>): String = JSONObject().put("v", 1).put("sections", JSONArray().apply {
        sections.forEach { put(JSONObject().put("title", it.title).put("text", it.text)) }
    }).toString()

    fun fromSaved(detail: String?): List<Section>? = parse(detail)

    /** One section as Sarah says it: its title, then its text, cleaned for text to speech. */
    fun spoken(section: Section): String = ReportWords.forSpeech(section.title + ". " + section.text.replace("\n\n", " "))
}
