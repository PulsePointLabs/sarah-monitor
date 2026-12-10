package com.pulsepointlabs.sarahmonitor.session

import com.pulsepointlabs.sarahmonitor.core.PelvicSignal

/** One landmark reached: how long it took, how hard it was, what the body did. */
data class LandmarkPass(
    val name: String,
    val atMs: Long,
    /** Seconds since the previous landmark (or since insertion started). */
    val timeToPassS: Int?,
    val resistance: Int?,
    /** Pelvic tone peak around it (kPa above rest) and how long it took to come halfway back down. */
    val tonePeak: Double?,
    val toneReleaseS: Int?,
    /** HR change: the highest in the 30 s after vs the 30 s before. */
    val hrChange: Double?,
    val rmssdChange: Double?,
    /** Erection Hardness Score last stated by then. */
    val ehs: Int?
)

/** One size in a sounding session. */
data class HegarStep(val sizeMm: Int, val atMs: Long, val depthCm: Double?, val resistance: Int?, val heldS: Int?, val ehs: Int?, val tonePeak: Double?)

/** One enema round: everything in until he released. */
data class EnemaRound(
    val number: Int, val startMs: Long, val totalMl: Int, val retentionS: Int?, val urges: List<Pair<Long, Int>>,
    val cramps: List<Pair<Long, String?>>, val releasedAtMs: Long?
)

/** A stretch of one way of stimulating (hand, sleeve, vibrator, prostate toy, e-stim), and the body's response in it. */
data class StimSegment(
    val method: String, val site: String?, val startMs: Long, val endMs: Long, val hrMean: Double?, val hrMax: Int?, val nearClimaxNotes: Int,
    /** Highest HR in the segment minus HR as it started. */
    val hrRise: Double? = null, val rmssdMean: Double? = null, val strokesPerMin: Double? = null, val climaxes: Int = 0
) {
    val durationS: Int get() = ((endMs - startMs) / 1000).toInt()
}

data class ProcedureReport(
    val landmarks: List<LandmarkPass>,
    val hegar: List<HegarStep>,
    val enema: List<EnemaRound>,
    val stimulation: List<StimSegment>,
    /** Catheter in place: from reaching the bladder (or the balloon) to removal, in seconds; null if never there. */
    val indwellingS: Int? = null,
    val indwellingOpen: Boolean = false
) {
    val empty: Boolean get() = landmarks.isEmpty() && hegar.isEmpty() && enema.isEmpty() && stimulation.isEmpty()
    /**
     * A real procedure happened (landmarks, a Hegar ladder, enema rounds, a catheter in place): only then does the
     * report get a Procedure tab. Stimulation stretches alone belong with the builds.
     */
    val hasProcedure: Boolean get() = landmarks.isNotEmpty() || hegar.isNotEmpty() || enema.isNotEmpty() || indwellingS != null
    val enemaTotalMl: Int get() = enema.sumOf { it.totalMl }
    val maxResistance: Int? get() = (landmarks.mapNotNull { it.resistance } + hegar.mapNotNull { it.resistance }).maxOrNull()
    val deepest: String? get() = landmarks.maxByOrNull { l -> ProcedureLog.LANDMARKS.indexOfFirst { it.first == l.name } }?.name
}

/** Procedure timelines from a recording's notes and signals. Pure; unit-tested. */
object ProcedureReports {
    private val METHOD_WORDS = listOf(
        "silicone sleeve" to Regex("\\b(sleeve|stroker|fleshlight)\\b"),
        "vibrator" to Regex("\\b(vibrator|wand|hitachi)\\b"),
        "prostate toy" to Regex("\\b(prostate (?:toy|massager)|aneros)\\b"),
        "e-stim" to Regex("\\b(e-?stim|howl)\\b"),
        // Fingers on the glans and plain "masturbating" are hand work too (Dec 7: only the sleeve showed up).
        "hand" to Regex("\\b(hand|by hand|stroking with my hand|my hand|fingers?|fingertips|masturbat\\w*|jerking off)\\b")
    )

    private val NOT_FLUID = setOf("balloon", "prep", "insert")

    /** Urethral work: the only sessions where meatus … bladder landmarks mean anything. */
    private val URETHRAL = setOf(Activity.Foley, Activity.StraightCath, Activity.Sounding)

    /** Getting ready (lube, prep, putting the sensor in or out): never the start of a stimulation stretch. */
    private val PREP_TYPES = setOf("prep", "sensor_placement", "sensor_issue", "insert", "seated", "balloon", "remove", "adjust")
    private val PREP_WORDS = Regex("\\b(lube|lubric\\w*|lubing|prep\\w*|clean\\w*|probe|sensor|civet|inflat\\w*|deflat\\w*|insert\\w*)\\b")
    private val STROKE_WORDS = Regex("\\b(strok\\w*|jerk\\w*|masturbat\\w*|rubbing|start(?:ing|ed)? (?:to )?(?:stroke|play|touch|rub)|touching myself|playing with)\\b")
    private fun gettingReady(n: Note): Boolean =
        (n.types.any { it in PREP_TYPES } || PREP_WORDS.containsMatchIn(n.words)) && !STROKE_WORDS.containsMatchIn(n.words)
    private const val MIN_TONE_KPA = 0.2

    private data class Note(val m: MarkerEntity, val types: Set<String>, val measures: Measures, val words: String)

    private fun notes(d: SessionData): List<Note> = d.markers.sortedBy { it.timestampMs }.map { m ->
        val o = runCatching { org.json.JSONObject(m.snapshot ?: "{}") }.getOrNull()
        val voice = o?.optJSONObject("voice")
        val meas = Measures.fromJson(voice?.optJSONObject("measures")).orElse(ProcedureLog.parseLocal(m.note))
        Note(m, MarkerTypes.split(m.types), meas, (voice?.optString("raw")?.takeIf { it.isNotBlank() } ?: m.note).lowercase())
    }

    fun compute(d: SessionData): ProcedureReport {
        val ns = notes(d)
        val usable = d.pelvic.indices.filter { d.pelvicQuality[it].usable && d.pelvic[it].aboveRestKpa != null }
        val tT = usable.map { d.pelvic[it].timestampMs }.toLongArray()
        val tV = usable.map { d.pelvic[it].aboveRestKpa!! }.toDoubleArray()
        val tone = if (tV.isEmpty()) DoubleArray(0) else PelvicSignal.tone(tT, tV)
        fun tonePeakNear(t: Long): Pair<Double, Long>? {
            var best: Pair<Double, Long>? = null
            for (i in tT.indices) if (tT[i] in (t - 30_000L)..(t + 30_000L) && (best == null || tone[i] > best.first)) best = tone[i] to tT[i]
            // Below about 1.5 mmHg it's sensor noise, not the sphincter answering.
            return best?.takeIf { it.first >= MIN_TONE_KPA }
        }
        fun releaseS(peak: Pair<Double, Long>?): Int? {
            peak ?: return null
            val i0 = tT.indexOfFirst { it >= peak.second }.takeIf { it >= 0 } ?: return null
            for (i in i0 until tT.size) if (tone[i] <= peak.first / 2) return ((tT[i] - peak.second) / 1000).toInt()
            return null
        }
        fun hrMax(from: Long, to: Long) = d.hr.filter { it.timestampMs in from..to }.maxOfOrNull { it.bpm }?.toDouble()
        fun hrMean(from: Long, to: Long) = d.hr.filter { it.timestampMs in from..to }.map { it.bpm }.takeIf { it.isNotEmpty() }?.average()
        fun rmssd(from: Long, to: Long) = d.hr.filter { it.timestampMs in from..to }.mapNotNull { it.rmssdMs }.takeIf { it.isNotEmpty() }?.average()
        fun ehsBy(t: Long) = ns.lastOrNull { it.m.timestampMs <= t && it.measures.erectionEhs != null }?.measures?.erectionEhs

        // Landmarks, each once (the first time it's reached), in the order reached. Only in urethral work (catheter,
        // sounding) or when he filed the note as a landmark himself: in a masturbation session "the tip", "the shaft"
        // and "the sphincter" are not the meatus, the penile urethra and the external sphincter.
        val urethral = Activity.of(SessionCategory.of(d.session.category), SessionDetails.parse(d.session.details)).any { it in URETHRAL }
        val landmarks = mutableListOf<LandmarkPass>()
        val since = ns.firstOrNull { "insert" in it.types || "prep" in it.types }?.m?.timestampMs
        ns.forEach { n ->
            if (!urethral && "landmark" !in n.types) return@forEach
            val l = n.measures.landmark ?: return@forEach
            if (landmarks.any { it.name == l }) return@forEach
            val t = n.m.timestampMs
            val prev = landmarks.lastOrNull()?.atMs ?: since
            val res = ns.filter { it.m.timestampMs > (prev ?: (t - 120_000L)) && it.m.timestampMs <= t }.mapNotNull { it.measures.resistance }.maxOrNull()
            val peak = tonePeakNear(t)
            val before = hrMean(t - 30_000L, t); val after = hrMax(t, t + 30_000L)
            val rb = rmssd(t - 30_000L, t); val ra = rmssd(t, t + 30_000L)
            landmarks += LandmarkPass(l, t, prev?.let { ((t - it) / 1000).toInt() }, res, peak?.first, releaseS(peak),
                if (before != null && after != null) after - before else null, if (rb != null && ra != null) ra - rb else null, ehsBy(t))
        }

        // Hegar ladder.
        val sizes = ns.filter { it.measures.hegarMm != null }
        val hegar = sizes.mapIndexed { i, n ->
            val t = n.m.timestampMs
            val next = sizes.getOrNull(i + 1)?.m?.timestampMs ?: ns.firstOrNull { it.m.timestampMs > t && "remove" in it.types }?.m?.timestampMs
            val window = ns.filter { it.m.timestampMs in t..(next ?: Long.MAX_VALUE) }
            HegarStep(n.measures.hegarMm!!, t, window.mapNotNull { it.measures.depthCm }.maxOrNull(), window.mapNotNull { it.measures.resistance }.maxOrNull(),
                next?.let { ((it - t) / 1000).toInt() }, ehsBy(next ?: t), tonePeakNear(t)?.first)
        }

        // Enema rounds: amounts in until a release.
        val rounds = mutableListOf<EnemaRound>()
        var start: Long? = null; var total = 0; var hold: Long? = null
        val urges = mutableListOf<Pair<Long, Int>>(); val cramps = mutableListOf<Pair<Long, String?>>()
        fun close(at: Long?) {
            val s0 = start ?: return
            rounds += EnemaRound(rounds.size + 1, s0, total, hold?.let { h -> at?.let { ((it - h) / 1000).toInt() } }, urges.toList(), cramps.toList(), at)
            start = null; total = 0; hold = null; urges.clear(); cramps.clear()
        }
        ns.forEach { n ->
            val t = n.m.timestampMs
            // Balloon, lube and prep amounts aren't enema volume.
            val fluid = "instill" in n.types || (n.types.none { it in NOT_FLUID } && ((n.measures.addedMl ?: n.measures.totalMl ?: 0) >= 60))
            if (fluid) {
                n.measures.addedMl?.let { if (start == null) start = t; total += it }
                n.measures.totalMl?.let { if (start == null) start = t; total = it }
            }
            if ("instill" in n.types && start == null) start = t
            if ("hold" in n.types && start != null && hold == null) hold = t
            n.measures.urge?.let { if (start != null) urges += t to it }
            if (("cramp" in n.types || n.measures.crampSite != null) && start != null) cramps += t to n.measures.crampSite
            if ("release" in n.types) close(t)
        }
        close(null)

        // Stimulation timeline: method changes from what he said, and the Howl turning on/off.
        val changes = mutableListOf<Triple<Long, String, String?>>()
        ns.forEach { n ->
            if (gettingReady(n)) return@forEach
            val method = n.measures.stimMethod?.lowercase() ?: METHOD_WORDS.firstOrNull { it.second.containsMatchIn(n.words) }?.first?.takeIf { "stimulation" in n.types || Regex("\\b(switch|switching|using|with the|now|start|starting)\\b").containsMatchIn(n.words) }
            if (method != null && !(changes.lastOrNull()?.let { it.second == method && it.third == n.measures.stimSite } ?: false)) changes += Triple(n.m.timestampMs, method, n.measures.stimSite)
            if ("pause" in n.types) changes += Triple(n.m.timestampMs, "pause", null)
        }
        d.sensorEvents.filter { it.device == "howl" && it.kind == "state" }.forEach { e ->
            val on = e.detail.contains("playing") && !e.detail.contains("muted") && Regex("A (\\d+) · B (\\d+)").find(e.detail)?.let { (it.groupValues[1].toIntOrNull() ?: 0) + (it.groupValues[2].toIntOrNull() ?: 0) > 0 } == true
            if (on && changes.lastOrNull()?.second != "e-stim") changes += Triple(e.timestampMs, "e-stim", null)
        }
        changes.sortBy { it.first }
        val end = d.endMs
        val stim = changes.mapIndexedNotNull { i, (t, method, site) ->
            if (method == "pause") return@mapIndexedNotNull null
            val next = changes.getOrNull(i + 1)?.first ?: end
            // With the strap's stroke detection, a stretch ends when the stroking did (not at the next note or the end of the session).
            val strokes = d.hr.filter { it.timestampMs in t..next && it.stroking != null }
            val to = strokes.lastOrNull { it.stroking == true }?.timestampMs?.plus(5_000L)?.coerceAtMost(next)?.takeIf { strokes.isNotEmpty() } ?: next
            if (to - t < 15_000L) return@mapIndexedNotNull null
            val inSeg = d.hr.filter { it.timestampMs in t..to }
            val startHr = inSeg.take(10).map { it.bpm }.takeIf { it.isNotEmpty() }?.average()
            StimSegment(method, site, t, to, hrMean(t, to), inSeg.maxOfOrNull { it.bpm },
                ns.count { it.m.timestampMs in t..to && "near" in it.types },
                hrRise = startHr?.let { s0 -> inSeg.maxOf { it.bpm } - s0 }, rmssdMean = rmssd(t, to),
                strokesPerMin = inSeg.mapNotNull { it.strokesPerMin }.takeIf { it.isNotEmpty() }?.average(),
                climaxes = ns.count { it.m.timestampMs in t..to && "orgasm" in it.types })
        }
        // Indwelling: from the bladder (or balloon) to removal.
        val inPlace = landmarks.firstOrNull { it.name == "bladder" }?.atMs ?: ns.firstOrNull { "balloon" in it.types }?.m?.timestampMs
        val removed = inPlace?.let { t -> ns.firstOrNull { it.m.timestampMs > t && "remove" in it.types }?.m?.timestampMs }
        val indwelling = inPlace?.let { ((removed ?: end) - it) / 1000 }?.toInt()
        return ProcedureReport(landmarks, hegar, rounds, stim, indwelling, inPlace != null && removed == null)
    }

    /** Landmark resistance this time against his earlier sessions ("vs your last N"). Pure. */
    fun versusHistory(now: List<LandmarkPass>, history: List<List<LandmarkPass>>): Map<String, Pair<Double, Int>> =
        now.mapNotNull { l ->
            val past = history.flatMap { s -> s.filter { it.name == l.name }.mapNotNull { it.resistance } }
            if (past.isEmpty()) null else l.name to (past.average() to past.size)
        }.toMap()

}

/** How one way of stimulating has gone across sessions. Every number carries its n. */
data class MethodTrend(val method: String, val segments: Int, val sessions: Int, val hrRise: Double?, val hrRiseN: Int, val nearPer10Min: Double?, val minutes: Double, val climaxes: Int)

/** Sessions with and without something (a catheter in, e-stim on). */
data class ComboTrend(val label: String, val sessions: Int, val climaxes: Int, val timeToClimaxMin: Double?, val timeToClimaxN: Int, val hrPeak: Double?, val hrPeakN: Int, val nearPerSession: Double?)

/** One landmark across sessions: resistance and time to pass, with n, and this session's numbers. */
data class LandmarkTrend(val name: String, val resistance: Double?, val resistanceN: Int, val timeToPassS: Double?, val timeN: Int, val now: LandmarkPass?)

data class ProcedureTrends(val sessions: Int, val methods: List<MethodTrend>, val combos: List<ComboTrend>, val landmarks: List<LandmarkTrend>) {
    /** Below [SMALL_N], it's a trend to watch, not proof. */
    fun small(n: Int) = n < SMALL_N
    companion object { const val SMALL_N = 5 }
}

/** Cross-session comparisons from lightweight session data (markers, heart, Howl events). Pure; unit-tested. */
object Trends {
    private val CATHETER = setOf(Activity.Foley, Activity.StraightCath, Activity.Sounding)

    fun compute(sessions: List<SessionData>, current: SessionData? = null): ProcedureTrends {
        val reports = sessions.associateWith { ProcedureReports.compute(it) }
        val methods = reports.flatMap { (d, r) -> r.stimulation.map { d.session.id to it } }.groupBy { it.second.method }.map { (m, list) ->
            val segs = list.map { it.second }
            val rises = segs.mapNotNull { it.hrRise }
            val minutes = segs.sumOf { it.durationS } / 60.0
            MethodTrend(m, segs.size, list.map { it.first }.distinct().size, rises.takeIf { it.isNotEmpty() }?.average(), rises.size,
                if (minutes >= 1) segs.sumOf { it.nearClimaxNotes } / minutes * 10 else null, minutes, segs.sumOf { it.climaxes })
        }.sortedByDescending { it.minutes }

        fun median(v: List<Double>) = v.takeIf { it.isNotEmpty() }?.sorted()?.let { it[it.size / 2] }
        fun combo(label: String, of: List<SessionData>): ComboTrend {
            val climax = of.mapNotNull { d -> d.markers.filter { "orgasm" in MarkerTypes.split(it.types) }.minOfOrNull { it.timestampMs }?.let { d to it } }
            val ttc = climax.map { (d, t) -> (t - d.session.startTimeMs) / 60_000.0 }
            val peaks = of.mapNotNull { d -> d.hr.maxOfOrNull { it.bpm }?.toDouble() }
            return ComboTrend(label, of.size, climax.size, median(ttc), ttc.size, peaks.takeIf { it.isNotEmpty() }?.average(), peaks.size,
                of.takeIf { it.isNotEmpty() }?.map { d -> d.markers.count { "near" in MarkerTypes.split(it.types) }.toDouble() }?.average())
        }
        val acts = sessions.associate { it.session.id to Activity.of(SessionCategory.of(it.session.category), SessionDetails.parse(it.session.details)) }
        val stroking = sessions.filter { d -> acts.getValue(d.session.id).any { it.sexual } }
        val combos = buildList {
            val cath = stroking.filter { d -> acts.getValue(d.session.id).any { it in CATHETER } }
            if (cath.isNotEmpty()) { add(combo("With a catheter in", cath)); add(combo("Without", stroking.filter { it !in cath })) }
            val estim = stroking.filter { d -> Activity.Estim in acts.getValue(d.session.id) || d.sensorEvents.any { it.device == "howl" } }
            if (estim.isNotEmpty()) { add(combo("With e-stim", estim)); add(combo("Without e-stim", stroking.filter { it !in estim })) }
        }
        val now = current?.let { ProcedureReports.compute(it).landmarks }.orEmpty()
        val past = reports.filterKeys { it.session.id != current?.session?.id }.values.flatMap { it.landmarks }
        val landmarks = ProcedureLog.LANDMARKS.map { it.first }.mapNotNull { name ->
            val p = past.filter { it.name == name }
            val n = now.firstOrNull { it.name == name }
            if (p.isEmpty() && n == null) return@mapNotNull null
            val res = p.mapNotNull { it.resistance }
            val tt = p.mapNotNull { it.timeToPassS?.toDouble() }
            LandmarkTrend(name, res.takeIf { it.isNotEmpty() }?.average(), res.size, median(tt), tt.size, n)
        }
        return ProcedureTrends(sessions.size, methods, combos, landmarks)
    }
}
