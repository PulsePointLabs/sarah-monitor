package com.pulsepointlabs.sarahmonitor.session

import com.pulsepointlabs.sarahmonitor.core.BreathRead
import com.pulsepointlabs.sarahmonitor.core.ExpulsionTrain
import com.pulsepointlabs.sarahmonitor.core.PelvicPulse
import com.pulsepointlabs.sarahmonitor.core.PelvicPulsePeak
import com.pulsepointlabs.sarahmonitor.core.PelvicSignal
import com.pulsepointlabs.sarahmonitor.core.StrokeRead
import com.pulsepointlabs.sarahmonitor.response.ArousalEngine
import com.pulsepointlabs.sarahmonitor.response.NearClimaxBuild
import com.pulsepointlabs.sarahmonitor.response.PersonalProfile
import com.pulsepointlabs.sarahmonitor.response.ResponsePhase
import com.pulsepointlabs.sarahmonitor.response.TimelinePoint
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A stretch of one response phase, for the ribbon. [ready] = getting ready before any stimulation (sensor in, lube,
 * settling): the engine's read there is just him moving around, so it is shown as "Getting ready".
 */
data class PhaseSpan(val phase: ResponsePhase, val startMs: Long, val endMs: Long, val ready: Boolean = false) {
    val label: String get() = if (ready) READY_LABEL else phase.label
    val durationMs: Long get() = endMs - startMs

    companion object { const val READY_LABEL = "Getting ready" }
}

/** One stage of the climax: plateau → point of no return / emission → expulsion → aftershocks → resolution. */
data class ClimaxStage(val name: String, val startMs: Long, val endMs: Long) {
    val durationS: Double get() = (endMs - startMs) / 1000.0
}

/** The climax, as the recording shows it. */
data class ClimaxReport(
    /** When it happened (the body's signature when there is one). */
    val atMs: Long,
    /** When he said it, if that's different. */
    val reportedAtMs: Long?,
    /** "expulsion" (pelvic pattern), "hr_peak", "marked" or "detected" (pattern, never confirmed). */
    val placedBy: String,
    val confirmed: Boolean,
    val stages: List<ClimaxStage>,
    /** Expulsion pulses (regular run), numbered in order. */
    val pulses: List<PelvicPulsePeak>,
    /** Pulses after the regular run (in the 60 s after it). */
    val aftershocks: List<PelvicPulsePeak>,
    /** "regular" or "regular + irregular" (Bohlen 1980: a regular run, then for some men an irregular tail). */
    val pattern: String?,
    /** Last regular pulse's amplitude as % of the first. */
    val forceDecayPct: Int?,
    val hrPeak: Double?,
    val hrPeakAtMs: Long?,
    val hrRise: Double?,
    /** HR fall in the 60 s after the peak. */
    val hrDrop60: Double?,
    val rmssdLow: Double?,
    val breathHoldAtMs: Long?,
    /** Some pulses happened while e-stim was delivering. */
    val estimDuring: Boolean,
    val pelvicRecorded: Boolean
) {
    val expulsionDurationS: Double? get() = if (pulses.size >= 2) (pulses.last().peakMs - pulses.first().peakMs) / 1000.0 else null
}

/** A logged moment with what the body was doing around it. */
/**
 * 0.58: does his own mark agree with the detector's phase at that moment? His "near climax" sat beside "Phase: Building"
 * and the page contradicted itself. null = the mark says nothing about the phase. Pure; unit-tested.
 */
object MomentPhase {
    fun agrees(types: Set<String>, phase: com.pulsepointlabs.sarahmonitor.response.ResponsePhase?): Boolean? {
        val implied = when {
            "orgasm" in types || "ejaculation" in types -> setOf(com.pulsepointlabs.sarahmonitor.response.ResponsePhase.Climax)
            "near" in types -> with(com.pulsepointlabs.sarahmonitor.response.ResponsePhase.entries) { filter { it.name in setOf("Approaching", "EasingOff", "Plateau", "Climax") }.toSet() }
            "plateau" in types -> com.pulsepointlabs.sarahmonitor.response.ResponsePhase.entries.filter { it.name in setOf("Plateau", "Approaching") }.toSet()
            "resolution" in types -> setOf(com.pulsepointlabs.sarahmonitor.response.ResponsePhase.Recovery)
            else -> return null
        }
        return phase != null && phase in implied
    }
}

data class Moment(
    val marker: MarkerEntity,
    val phase: ResponsePhase?,
    /** Spoken words exactly as heard (when spoken), else the note. */
    val words: String,
    val fields: List<Pair<String, String>>,
    val hrAt: Double?,
    val hrChange60: Double?,
    val toneAt: Double?,
    /** The ribbon's name for the phase then ("Getting ready" before stimulation). */
    val phaseLabel: String? = phase?.label
)

/** Everything the session report shows, computed from the recording. */
data class SessionReport(
    val phases: List<PhaseSpan>,
    val timeline: List<TimelinePoint>,
    val builds: List<NearClimaxBuild>,
    val climax: ClimaxReport?,
    val moments: List<Moment>,
    val lengthMs: Long,
    val restHr: Double?,
    val hrPeak: Double?,
    val rmssdLow: Double?,
    /** Wrap-up words about ejaculation ("Moderate · Strong spurts · Normal · White / gray"), if any. */
    val ejaculate: String?,
    val pelvicRecorded: Boolean
) {
    val nearClimaxBuilds: List<NearClimaxBuild> get() = builds.filter { it.ended == "eased off" }
    val timeToClimaxMs: Long? get() = climax?.let { it.atMs - (timeline.firstOrNull()?.timestampMs ?: it.atMs) }

    /** The stacking verdict in one plain line: are the builds climbing (closeness and heart-rate rise)? */
    fun stackingVerdict(): String? {
        val b = nearClimaxBuilds
        if (b.size < 2) return null
        fun climbs(v: List<Double>) = v.zipWithNext().all { (x, y) -> y > x }
        val close = b.map { it.peakApproach.toDouble() }
        val rise = b.mapNotNull { it.hrRise }.takeIf { it.size == b.size }
        val closeText = b.joinToString(" → ") { "${it.peakApproach}" }
        val riseText = rise?.joinToString(" → ") { "+${it.roundToInt()}" }
        val longer = b.zipWithNext().all { (x, y) -> y.durationS > x.durationS }
        return when {
            climbs(close) && rise != null && climbs(rise) -> "Stacking: each build got closer ($closeText) with a bigger heart-rate rise ($riseText)" + (if (longer) ", and longer." else ".")
            rise != null && climbs(rise) -> "Stacking by heart rate: a bigger rise each time ($riseText); closeness $closeText."
            climbs(close) -> "Stacking: each build got closer ($closeText)" + (riseText?.let { "; heart-rate rise $it." } ?: ".")
            close.last() > close.first() -> "Mostly stacking: closer overall ($closeText), not every time."
            else -> "No clear stacking this time (closeness $closeText" + (riseText?.let { "; rise $it" } ?: "") + ")."
        }
    }
}

object SessionReports {
    fun compute(d: SessionData, profile: PersonalProfile = PersonalProfile()): SessionReport {
        val engine = ArousalEngine(profile)
        val quality = d.pelvicQuality
        val pulsesOld = d.pelvicSummary.pulses
        val peaks = d.pelvicPeaks
        val trains = d.expulsions
        val markers = d.markers.sortedBy { it.timestampMs }
        // The climax goes to the engine where the body shows it (re-read now, not where an older version anchored it).
        val climaxMark = climaxMarker(markers)
        val climaxFix = climaxMark?.let { m -> climaxPlace(m, trains).first.takeIf { it != m.timestampMs }?.let { m.id to it } }
        val engineMarkers = if (climaxFix == null) markers
            else markers.map { if (it.id == climaxFix.first) it.copy(timestampMs = climaxFix.second) else it }.sortedBy { it.timestampMs }
        // Tone at each pelvic sample (usable only), for the engine and the moments.
        val usable = d.pelvic.indices.filter { quality[it].usable && d.pelvic[it].aboveRestKpa != null }
        val tT = usable.map { d.pelvic[it].timestampMs }.toLongArray()
        val tV = usable.map { d.pelvic[it].aboveRestKpa!! }.toDoubleArray()
        val tone = if (tV.isEmpty()) DoubleArray(0) else PelvicSignal.tone(tT, tV)
        fun toneAt(t: Long): Double? {
            if (tT.isEmpty()) return null
            var i = tT.binarySearch(t); if (i < 0) i = (-i - 1).coerceAtMost(tT.size - 1)
            return if (abs(tT[i] - t) <= 2_000L) tone[i] else null
        }
        var pIdx = 0; var pulseIdx = 0; var mIdx = 0; var peakIdx = 0
        d.hr.forEach { h ->
            val t = h.timestampMs
            while (pIdx < d.pelvic.size && d.pelvic[pIdx].timestampMs <= t) {
                val p = d.pelvic[pIdx]
                while (pulseIdx < pulsesOld.size && pulsesOld[pulseIdx].endMs <= p.timestampMs) pulseIdx++
                val last = pulsesOld.getOrNull(pulseIdx - 1)?.let { PelvicPulse(it.startMs, it.endMs, it.peakKpa) }
                val ok = quality[pIdx].usable
                engine.onPelvic(p.timestampMs, p.aboveRestKpa.takeIf { ok }, p.holding && ok, pulseIdx, last)
                pIdx++
            }
            while (peakIdx < peaks.size && peaks[peakIdx].peakMs <= t) peakIdx++
            val recent = peaks.subList(0, peakIdx).filter { t - it.peakMs <= 60_000L }
            val train = trains.firstOrNull { t in it.firstPulseMs..(it.lastPulseMs + 15_000L) }
            engine.onPelvicSignal(t, toneAt(t), recent, train, false)
            h.breathsPerMin?.let { engine.onBreath(t, BreathRead(it, h.breathHold == true, h.breathSource ?: "rr")) }
            h.stroking?.let { engine.onStroke(t, StrokeRead(it, h.strokesPerMin, h.motionMg ?: 0.0, 0.0)) }
            while (mIdx < engineMarkers.size && engineMarkers[mIdx].timestampMs <= t) {
                val m = engineMarkers[mIdx]
                val types = MarkerTypes.split(m.types).let { tt -> if (SessionRecorder.climaxCounts(m.snapshot)) tt else tt - setOf("orgasm", "ejaculation") }
                engine.onMarker(m.timestampMs, types); mIdx++
            }
            engine.onHeart(t, h.bpm, h.rmssdMs, h.load)
        }
        val st = engine.current()
        val timeline = st.timeline
        val rawPhases = mutableListOf<PhaseSpan>()
        timeline.forEach { p ->
            val last = rawPhases.lastOrNull()
            if (last != null && last.phase == p.phase) rawPhases[rawPhases.lastIndex] = last.copy(endMs = p.timestampMs + 5_000L)
            else rawPhases += PhaseSpan(p.phase, p.timestampMs, p.timestampMs + 5_000L)
        }
        val restHr = timeline.mapNotNull { it.baseline }.minOrNull()
        val climax = climax(d, markers, trains, peaks, restHr, ::toneAt)
        val phases = alignClimax(smoothPhases(rawPhases, stimulationStart(d, markers)), climax?.takeIf { it.confirmed }?.let { minOf(it.atMs, it.reportedAtMs ?: it.atMs) })
        fun spanAt(t: Long) = phases.lastOrNull { t >= it.startMs }
        fun hrNear(t: Long) = d.hr.minByOrNull { abs(it.timestampMs - t) }?.takeIf { abs(it.timestampMs - t) <= 10_000L }?.bpm?.toDouble()
        val urethral = Activity.of(SessionCategory.of(d.session.category), SessionDetails.parse(d.session.details)).any { it == Activity.Foley || it == Activity.StraightCath || it == Activity.Sounding }
        val moments = markers.map { m ->
            val voice = runCatching { org.json.JSONObject(m.snapshot ?: "{}").optJSONObject("voice") }.getOrNull()
            val words = voice?.optString("raw")?.takeIf { it.isNotBlank() } ?: m.note
            val fields = buildList {
                // Urethral landmarks only mean something in catheter or sounding work (not "the tip" while stroking).
                voice?.optJSONObject("measures")?.let { ms -> ms.keys().forEach { k -> if (k != "landmark" || urethral || "landmark" in MarkerTypes.split(m.types)) add(fieldLabel(k) to fieldValue(k, ms.get(k).toString())) } }
                voice?.optInt("intensity", -1)?.takeIf { it >= 0 && voice.has("intensity") && !voice.isNull("intensity") }?.let { add("Intensity" to "$it/10") }
                voice?.optString("site")?.takeIf { it.isNotBlank() && it != "null" }?.let { add("Site" to it) }
            }
            val hrAt = hrNear(m.timestampMs)
            val span = spanAt(m.timestampMs)
            Moment(m, span?.phase, words, fields, hrAt, hrNear(m.timestampMs + 60_000L)?.let { a -> hrAt?.let { a - it } }, toneAt(m.timestampMs), span?.label)
        }
        val post = SessionDetails.parse(d.session.details).post
        val ejac = listOfNotNull(post["ejac_volume"], post["ejac_force"], post["ejac_consistency"], post["ejac_color"]).joinToString(" · ").ifBlank { null }
        return SessionReport(
            phases, timeline, st.builds, climax, moments, d.endMs - d.session.startTimeMs, restHr,
            d.hr.maxOfOrNull { it.bpm }?.toDouble(), d.hr.mapNotNull { it.rmssdMs }.minOrNull(), ejac, usable.isNotEmpty()
        )
    }

    private fun fieldLabel(k: String) = when (k) {
        "erection_ehs" -> "Erection (EHS 1–4)"; "erection" -> "Erection"; "erection_note" -> "Erection note"; "sensation" -> "Sensation"
        "stim_site" -> "Site"; "activity" -> "Activity"; "intensity" -> "Intensity"; "arousal_0_10" -> "Arousal"; "urge_0_10" -> "Urge"
        "discomfort_0_10" -> "Discomfort"; "fullness_0_10" -> "Fullness"; "total_ml" -> "Total mL"; "out_ml" -> "Out mL"; "added_ml" -> "Added mL"; "depth_cm" -> "Depth cm"
        "stim_method" -> "Method"; "landmark" -> "Landmark"; "resistance_0_10" -> "Resistance"; "hegar_mm" -> "Hegar"; "cramp_site" -> "Cramp"
        "substance" -> "Substance"; "substance_detail" -> "Detail"; "effect_0_10" -> "Effect"
        else -> k.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    /** "7/10" for the 0–10 scales, the number alone otherwise ("3.0" from JSON becomes "3"). */
    private fun fieldValue(k: String, v: String): String {
        val n = v.toDoubleOrNull()
        val shown = if (n != null && n == Math.floor(n) && !n.isInfinite()) n.toLong().toString() else v
        return if (k.endsWith("_0_10") && n != null) "$shown/10" else shown
    }

    /** The climax he marked (and didn't reject), if any. */
    fun climaxMarker(markers: List<MarkerEntity>): MarkerEntity? =
        markers.firstOrNull { m -> MarkerTypes.split(m.types).any { it == "orgasm" || it == "ejaculation" } && SessionRecorder.climaxCounts(m.snapshot) }

    /** When he said it: the moment he spoke (kept as reported_at when the live read moved the mark), else the mark. */
    fun saidAt(mark: MarkerEntity): Long =
        runCatching { org.json.JSONObject(mark.snapshot ?: "{}").optLong("reported_at") }.getOrNull()?.takeIf { it > 0 } ?: mark.timestampMs

    /**
     * Where a marked climax goes, and the expulsion that places it. Searched around when he SAID it (his words come
     * a few seconds to about half a minute after the body's climax), not around where an older live read anchored the
     * mark: 0.54 could anchor it to a long stroking ripple it took for an expulsion. Without an expulsion there, a mark
     * that was anchored to one goes back to when he said it; any other mark stays put. Pure; unit-tested.
     */
    fun climaxPlace(mark: MarkerEntity, trains: List<ExpulsionTrain>): Pair<Long, ExpulsionTrain?> {
        val said = saidAt(mark)
        val train = trains.filter { it.firstPulseMs in (said - 60_000L)..(said + 10_000L) }.maxByOrNull { PelvicSignal.strength(it) }
            ?: trains.filter { it.firstPulseMs in (mark.timestampMs - 30_000L)..(mark.timestampMs + 10_000L) }.maxByOrNull { PelvicSignal.strength(it) }
        if (train != null) return train.firstPulseMs to train
        val anchoredToExpulsion = runCatching { org.json.JSONObject(mark.snapshot ?: "{}").optString("anchored_to") }.getOrNull() == "expulsion"
        return (if (anchoredToExpulsion) said else mark.timestampMs) to null
    }

    /**
     * When stimulation started: the first note about stimulation, stroking or arousal, or the first half-minute of
     * steady stroking the strap saw. Getting the sensor in, lube and settling come before it. Null = can't tell.
     */
    fun stimulationStart(d: SessionData, markers: List<MarkerEntity>): Long? {
        // "Sensation" alone isn't stimulation: lube going on, a test squeeze for the monitor (his real Dec 7 session
        // started the clock at the lidocaine note, six minutes early). Prep words in the note rule it out too.
        val sexual = setOf("stimulation", "arousal", "plateau", "near", "orgasm", "ejaculation", "erection")
        val prep = setOf("prep", "sensor_placement", "sensor_issue", "insert", "seated", "balloon")
        val byNote = markers.firstOrNull { m -> val t = MarkerTypes.split(m.types); t.any { it in sexual } && t.none { it in prep } && !PREP_WORDS.containsMatchIn(m.note) }?.timestampMs
        var run: Long? = null
        var byStroke: Long? = null
        for (h in d.hr) {
            when (h.stroking) {
                true -> { if (run == null) run = h.timestampMs; if (h.timestampMs - run!! >= 30_000L) { byStroke = run; break } }
                false -> run = null
                null -> {}
            }
        }
        return listOfNotNull(byNote, byStroke).minOrNull()
    }

    /** Getting set up, not touching himself yet. */
    val PREP_WORDS = Regex("(?i)\\b(lube|lubricant|lidocaine|preparing|prepare|getting (in )?position|not started|insert(ing)?|sensor|balloon|inflat)")

    /** Shortest phase the ribbon shows on its own; shorter ones fold into the phase around them. */
    const val MIN_PHASE_MS = 20_000L

    /**
     * The ribbon as he'd describe it: "Getting ready" until stimulation started, then the engine's phases with the
     * flicker taken out (a stretch under [MIN_PHASE_MS] joins its neighbor; a climax is always kept). Pure; unit-tested.
     */
    fun smoothPhases(raw: List<PhaseSpan>, stimStartMs: Long?): List<PhaseSpan> {
        if (raw.isEmpty()) return raw
        var spans = raw.toMutableList()
        // Getting ready: before stimulation, the engine is reading him moving around, not arousal.
        if (stimStartMs != null && stimStartMs > raw.first().startMs) {
            val ready = PhaseSpan(ResponsePhase.Baseline, raw.first().startMs, stimStartMs, ready = true)
            val after = spans.filter { it.endMs > stimStartMs }.map { if (it.startMs < stimStartMs) it.copy(startMs = stimStartMs) else it }
            spans = (listOf(ready) + after).toMutableList()
        }
        // Fold short stretches into the longer neighbor, shortest first, until none is left (climax and getting ready stay).
        while (true) {
            val i = spans.indices.filter { spans[it].durationMs < MIN_PHASE_MS && spans[it].phase != ResponsePhase.Climax && !spans[it].ready && spans.size > 1 }
                .minByOrNull { spans[it].durationMs } ?: break
            val prev = spans.getOrNull(i - 1)?.takeIf { !it.ready || spans.getOrNull(i + 1) == null }
            val next = spans.getOrNull(i + 1)
            val into = when {
                prev == null && next == null -> break
                prev == null -> i + 1
                next == null -> i - 1
                prev.phase == ResponsePhase.Climax -> i + 1
                next.phase == ResponsePhase.Climax -> i - 1
                else -> if (prev.durationMs >= next.durationMs) i - 1 else i + 1
            }
            val s = spans[i]; val t = spans[into]
            spans[into] = t.copy(startMs = minOf(s.startMs, t.startMs), endMs = maxOf(s.endMs, t.endMs))
            spans.removeAt(i)
        }
        // Neighbors that are now the same phase become one.
        val out = mutableListOf<PhaseSpan>()
        spans.forEach { p ->
            val last = out.lastOrNull()
            if (last != null && last.phase == p.phase && last.ready == p.ready) out[out.lastIndex] = last.copy(endMs = maxOf(last.endMs, p.endMs))
            else out += p
        }
        return out
    }

    /**
     * The climax span starts no later than the climax he confirmed: the engine can see it a few seconds after he said
     * "orgasm" (Dec 7: his note sat in "Building", 3 s before "Climax"). Spans it swallows go. Pure; unit-tested.
     */
    fun alignClimax(spans: List<PhaseSpan>, atMs: Long?): List<PhaseSpan> {
        if (atMs == null) return spans
        val i = spans.indexOfFirst { it.phase == ResponsePhase.Climax }
        if (i < 0 || atMs >= spans[i].startMs || atMs <= spans.first().startMs) return spans
        return spans.mapIndexedNotNull { k, p ->
            when {
                k == i -> p.copy(startMs = atMs)
                k < i && p.startMs >= atMs -> null
                k < i && p.endMs > atMs -> p.copy(endMs = atMs)
                else -> p
            }
        }
    }

    /** The climax: a confirmed mark (placed at the body's signature), or a pressure pattern on its own. */
    private fun climax(
        d: SessionData, markers: List<MarkerEntity>, trains: List<ExpulsionTrain>, peaks: List<PelvicPulsePeak>, restHr: Double?, toneAt: (Long) -> Double?
    ): ClimaxReport? {
        val mark = climaxMarker(markers)
        val snap = mark?.snapshot?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
        val placed = mark?.let { climaxPlace(it, trains) }
        val train = if (mark != null) placed!!.second else trains.maxByOrNull { PelvicSignal.strength(it) }
        if (mark == null && train == null) return null
        // HR peak in the 2 minutes up to (and just after) the climax.
        val ref = train?.firstPulseMs ?: placed!!.first
        val window = d.hr.filter { it.timestampMs in (ref - 120_000L)..(ref + 15_000L) }
        val peak = window.maxByOrNull { it.bpm }
        val at = train?.firstPulseMs ?: placed!!.first
        val placedBy = when {
            train != null -> "expulsion"
            snap?.optString("anchored_to") == "hr_peak" -> "hr_peak"
            else -> "marked"
        }.let { if (mark == null) "detected" else it }
        val reported = snap?.optLong("reported_at")?.takeIf { it > 0 } ?: mark?.timestampMs?.takeIf { it != at }
        // The regular run is the train itself (gaps widening smoothly, Bohlen's pattern); pulses after it are the
        // irregular tail (within 15 s) and aftershocks.
        val regular = train?.pulses.orEmpty()
        val after = if (train == null) emptyList() else peaks.filter { it.peakMs in (train.lastPulseMs + 1)..(train.lastPulseMs + 60_000L) }
        val pattern = train?.let { if (after.any { it.peakMs - train.lastPulseMs <= 15_000L }) "regular + irregular" else "regular" }
        val decay = if (regular.size >= 2) (regular.last().amplitudeKpa / regular.first().amplitudeKpa * 100).roundToInt() else null
        // Stages.
        val stages = mutableListOf<ClimaxStage>()
        if (train != null) {
            val toneRampStart = run {
                val peakT = train.tonePeakMs ?: train.firstPulseMs
                val peakV = toneAt(peakT) ?: return@run train.firstPulseMs - 10_000L
                var s = peakT
                var t = peakT
                while (t > peakT - 30_000L) { val v = toneAt(t) ?: break; if (v < peakV * 0.8) break; s = t; t -= 500 }
                s
            }
            stages += ClimaxStage("Plateau", toneRampStart - 60_000L, toneRampStart)
            stages += ClimaxStage("Point of no return / emission", toneRampStart, train.firstPulseMs)
            stages += ClimaxStage("Expulsion", regular.first().peakMs, regular.last().peakMs)
            if (after.isNotEmpty()) stages += ClimaxStage("Aftershocks", after.first().peakMs, after.last().peakMs)
        } else peak?.let { stages += ClimaxStage("Peak", it.timestampMs - 30_000L, it.timestampMs) }
        val endOfBursts = (after.lastOrNull() ?: regular.lastOrNull())?.peakMs ?: (peak?.timestampMs ?: at)
        val settled = d.hr.firstOrNull { it.timestampMs > endOfBursts && restHr != null && it.bpm <= restHr + 10 }?.timestampMs
        stages += ClimaxStage("Resolution", endOfBursts, settled ?: minOf(endOfBursts + 180_000L, d.endMs))
        val hrDrop60 = peak?.let { p -> d.hr.firstOrNull { it.timestampMs >= p.timestampMs + 60_000L }?.let { p.bpm - it.bpm.toDouble() } }
        val rmssdLow = d.hr.filter { it.timestampMs in (at - 60_000L)..(at + 60_000L) }.mapNotNull { it.rmssdMs }.minOrNull()
        val hold = d.hr.firstOrNull { it.timestampMs in (at - 30_000L)..(at + 10_000L) && it.breathHold == true }?.timestampMs
        return ClimaxReport(
            at, reported, placedBy, mark != null, stages, regular, after, pattern, decay,
            peak?.bpm?.toDouble(), peak?.timestampMs, peak?.bpm?.let { b -> restHr?.let { b - it } }, hrDrop60, rmssdLow, hold,
            (regular + after).any { it.possiblyEstim }, d.pelvic.isNotEmpty()
        )
    }

    /**
     * What Sarah's research read is written from: the computed numbers only (never raw data). Pure; unit-tested.
     */
    fun metricsJson(r: SessionReport): org.json.JSONObject = org.json.JSONObject().apply {
        put("session_minutes", (r.lengthMs / 6_000L) / 10.0)
        put("resting_hr", r.restHr?.roundToInt())
        put("near_climax_builds", org.json.JSONArray().apply {
            r.nearClimaxBuilds.forEach { b ->
                put(org.json.JSONObject().put("number", b.number).put("closeness_0_100", b.peakApproach).put("minutes", (b.durationS / 6) / 10.0)
                    .put("peak_hr", b.peakHr?.roundToInt()).put("hr_rise", b.hrRise?.roundToInt()).put("rmssd_pct_of_rest", b.rmssdPctOfRest)
                    .put("tone_peak_kpa", b.tonePeak?.let { (it * 10).roundToInt() / 10.0 }).put("contractions_per_min", b.contractionsPerMin)
                    .put("recovery_s", b.recoveryS).put("breath_held", b.breathHeld).put("eased_while_stroking", b.easedWhileStroking))
            }
        })
        r.stackingVerdict()?.let { put("stacking", it) }
        r.climax?.let { c ->
            put("climax", org.json.JSONObject()
                .put("confirmed", c.confirmed).put("placed_by", c.placedBy)
                .put("minutes_into_session", r.timeToClimaxMs?.let { (it / 6_000L) / 10.0 })
                .put("seconds_after_hr_peak_he_said_it", c.reportedAtMs?.let { rep -> c.hrPeakAtMs?.let { ((rep - it) / 1000.0).roundToInt() } })
                .put("pulses", c.pulses.size).put("first_gap_s", c.pulses.getOrNull(1)?.let { ((it.peakMs - c.pulses[0].peakMs) / 100) / 10.0 })
                .put("last_gap_s", if (c.pulses.size >= 2) ((c.pulses.last().peakMs - c.pulses[c.pulses.size - 2].peakMs) / 100) / 10.0 else null)
                .put("expulsion_s", c.expulsionDurationS?.let { (it * 10).roundToInt() / 10.0 }).put("pattern", c.pattern)
                .put("force_decay_pct", c.forceDecayPct).put("aftershocks", c.aftershocks.size)
                .put("hr_peak", c.hrPeak?.roundToInt()).put("hr_rise", c.hrRise?.roundToInt()).put("hr_drop_60s", c.hrDrop60?.roundToInt())
                .put("rmssd_low_ms", c.rmssdLow?.let { (it * 10).roundToInt() / 10.0 }).put("breath_hold", c.breathHoldAtMs != null)
                .put("estim_during", c.estimDuring).put("pelvic_sensor", c.pelvicRecorded)
                .put("stages", org.json.JSONArray().apply { c.stages.forEach { s -> put(org.json.JSONObject().put("name", s.name).put("seconds", s.durationS.roundToInt())) } }))
        }
        r.ejaculate?.let { put("ejaculate_wrap_up", it) }
    }

    val READ_PROMPT = """
You are Sarah, Ben's research partner. Ben is a paramedic and EMS educator studying his own sexual response with Sarah Monitor. You get the computed numbers from one of his sessions (never raw data). Write his research read: 3 to 5 plain sentences about what this session shows, as a sharp colleague would. Lead with what's most interesting. Compare his near-climax builds with each other (stacking: were they each closer, longer, stronger?) and with the climax. When the pelvic sensor recorded the climax, describe the contractions (count, spacing, how the gaps widened, force decay) and the stages. Use hedged research language where it fits ("looks very much like plateau", "this pattern matches expulsion"), with no stack of disclaimers and no advice. His near-climax builds are involuntary (they ease off on their own): never call them edging. Say "near-climax build". Plain text, no lists, no markdown, no headings.
""".trimIndent()
}
