package com.pulsepointlabs.sarahmonitor.response

import com.pulsepointlabs.sarahmonitor.core.PelvicPulse
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Where the body appears to be in the response cycle. A read of the signals, not a diagnosis. */
enum class ResponsePhase(val label: String, val blurb: String) {
    Baseline("Baseline", "Near resting levels"),
    Warming("HR rising", "Heart rate above resting; not a sexual phase on its own"),
    Building("Building", "Heart rate climbing with arousal"),
    Plateau("Plateau", "Elevated and holding steady"),
    Approaching("Approaching climax", "Signals converging toward threshold"),
    Climax("Climax", "Climax signature or marked climax"),
    EasingOff("Easing off", "Came close, then eased off on its own"),
    Recovery("Recovery", "Settling after the peak")
}

/**
 * One near-climax build: the climb, the peak and how it ended. He has several before a climax, usually each stronger,
 * longer and closer than the last; they ease off on their own (his body, a distraction, a video ending). Not edging.
 */
data class NearClimaxBuild(
    val number: Int,
    val startMs: Long,
    val peakMs: Long,
    val endMs: Long? = null,
    /** How close it got (approach 0–100). */
    val peakApproach: Int,
    val peakHr: Double? = null,
    /** HR above his resting HR at the peak. */
    val hrRise: Double? = null,
    val rmssdAtPeak: Double? = null,
    /** RMSSD at the peak vs the session median (1 = typical). */
    val rmssdRatioAtPeak: Double? = null,
    /** Pelvic tone above rest: average over the build and peak (kPa). */
    val pelvicAvg: Double? = null,
    val pelvicPeak: Double? = null,
    val contractionsPerMin: Int = 0,
    val emgPeak: Double? = null,
    val breathsAtPeak: Double? = null,
    val plateauS: Int = 0,
    /** "eased off", "climax", or null while it's going. */
    val ended: String? = null,
    /** Seconds from the peak until HR was 10 bpm below it (how fast it settled). */
    val recoveryS: Int? = null,
    /** He said "near climax" (or similar) during it. */
    val voiced: Boolean = false,
    /** Stroking per minute at the peak, from the chest strap. */
    val strokesPerMin: Double? = null,
    /** RMSSD at the peak as a % of his resting RMSSD. */
    val rmssdPctOfRest: Int? = null,
    /** Pelvic tone at the peak, kPa above rest. */
    val tonePeak: Double? = null,
    /** Breath held around the peak. */
    val breathHeld: Boolean = false,
    /** Stroking had stopped when it eased off (a pause) vs kept going. */
    val easedWhileStroking: Boolean? = null
) {
    val durationS: Int get() = (((endMs ?: peakMs) - startMs) / 1000).toInt()
}

/** One remembered climax, used to calibrate the approach score to this person. */
data class ClimaxSample(val hrDelta: Double, val pelvicPeakKpa: Double?, val rmssdRatio: Double?)

/** What we've learned about this person's climaxes (from events they marked). */
data class PersonalProfile(val samples: List<ClimaxSample> = emptyList()) {
    /** Typical HR rise above baseline at climax; 30 bpm until there's data. */
    val climaxHrDelta: Double
        get() = samples.map { it.hrDelta }.filter { it > 5 }.sorted().let { if (it.isEmpty()) 30.0 else it[it.size / 2] }.coerceIn(15.0, 60.0)
    val learned: Boolean get() = samples.size >= 2
}

data class TimelinePoint(
    val timestampMs: Long, val phase: ResponsePhase, val approach: Int, val arousal: Int,
    val plateau: Int = 0, val recovery: Int = 0, val hr: Double? = null, val baseline: Double? = null, val rmssd: Double? = null
)

/**
 * A climax waiting for him to confirm (confirming marks it and teaches the profile). [confidence] "probable" /
 * "possible" = detected from the body; "voice" = he said a climax word without plainly saying it's happening, and the
 * marker ([markerId]) is already saved.
 */
data class ClimaxCandidate(val timestampMs: Long, val confidence: String, val reason: String, val markerId: String? = null)

/** What a mark changed in the engine, so Undo can put it back. */
data class MarkUndo(
    val climaxes: Int, val climaxAt: Long?, val firstClimaxAt: Long?, val refractoryUntil: Long?,
    val phase: ResponsePhase, val phaseSince: Long?, val candidate: ClimaxCandidate?, val approachSmooth: Double?, val lastCandidateAt: Long?,
    val builds: List<NearClimaxBuild>, val openBuild: NearClimaxBuild?
)

data class ResponseState(
    val phase: ResponsePhase = ResponsePhase.Baseline,
    val phaseSinceMs: Long? = null,
    /** 0–100: overall arousal (HR above baseline, pelvic activity, HRV tightening). */
    val arousal: Int = 0,
    /** 0–100: how close the signals look to this person's climax. */
    val approach: Int = 0,
    val hr: Int? = null,
    val baselineHr: Int? = null,
    val hrDelta: Int? = null,
    /** bpm change per 30 s. */
    val hrSlope: Double = 0.0,
    val rmssd: Double? = null,
    /** RMSSD vs this session's median (1.0 = typical). */
    val rmssdRatio: Double? = null,
    val hrvSignal: String = "waiting",
    val pelvicKpa: Double? = null,
    val pelvicAvg30: Double? = null,
    val pulsesPerMin: Int = 0,
    val rhythmSpacingS: Double? = null,
    val load: Int? = null,
    val buildSeconds: Int = 0,
    val plateauSeconds: Int = 0,
    /** Near-climax builds that eased off this session. */
    val nearClimaxBuilds: Int = 0,
    val climaxes: Int = 0,
    /** Every build this session, oldest first (the open one last, if any). */
    val builds: List<NearClimaxBuild> = emptyList(),
    /** The build going on right now. */
    val currentBuild: NearClimaxBuild? = null,
    val signals: List<String> = emptyList(),
    /** 0–100: elevated and holding (Sarah's plateau score). */
    val plateau: Int = 0,
    /** 0–100: settling after a peak. */
    val recovery: Int = 0,
    /** bpm below the HR peak of the last 2 minutes. */
    val dropFromPeak: Double = 0.0,
    val drop30: Double? = null,
    val drop60: Double? = null,
    val peakHr: Double? = null,
    /** Independent signal families agreeing (0–7). */
    val confirmations: Int = 0,
    val breathsPerMin: Double? = null,
    /** Chest movement, mg (0.49: movement band with gravity and breathing taken out, see BodyMotion). */
    val motionMg: Double? = null,
    val emgPct: Double? = null,
    val candidate: ClimaxCandidate? = null,
    val timeline: List<TimelinePoint> = emptyList(),
    val sessionStartMs: Long? = null,
    val learned: Boolean = false,
    /** Seconds since the (first) climax of this session; null before one. */
    val sinceClimaxS: Int? = null,
    /** After a climax: no "approaching again" reads for a good while (see [ArousalEngine.REFRACTORY_MS]). */
    val refractory: Boolean = false,
    /** Moving about (walking, cleaning up): HR rises from that, not arousal. */
    val moving: Boolean = false,
    /** Where the resting HR comes from: "captured" (his quiet minute), "history" (earlier sessions) or "session". */
    val restSource: String? = null,
    /** Climax detection is on (a sexual activity is part of this session). */
    val climaxLogic: Boolean = true,
    /** He said he started (or stroking/pelvic signals showed it): sexual phases and builds are allowed. */
    val started: Boolean = false,
    /** Each signal family's vote toward climax (0–100), for the ones connected. */
    val votes: Map<String, Int> = emptyMap(),
    /** The families voting 50+ right now ("which signals agree"). */
    val agreeing: List<String> = emptyList(),
    /** This build's HR rise against the highest earlier build's (1.2 = 20% higher). */
    val stackVsLast: Double? = null,
    /** Pelvic tone (the slow part of the pressure), kPa above rest. */
    val toneKpa: Double? = null,
    /** The expulsion pattern is showing (pulses on falling tone after a tone peak). */
    val expulsion: Boolean = false,
    val stroking: Boolean? = null,
    val strokesPerMin: Double? = null,
    val breathHold: Boolean = false,
    /** Breathing noticeably shallower than his usual in this posture (chest strap). */
    val breathShallow: Boolean = false,
    /** 0.66: fast breathing confirmed by two independent measures for two minutes ([BreathEvidence]); the only time Sarah coaches breathing. */
    val breathFastConfirmed: Boolean = false,
    /** Where the breathing rate came from: "chest", "ecg", "rr" or "mic". */
    val breathSource: String? = null,
    /** RMSSD now as a % of his resting RMSSD (his rest is low, about 10–14 ms). */
    val rmssdPctOfRest: Int? = null
)

/**
 * Live sexual-response read from the H10 and CIVET: baseline, arousal, an approach-to-climax score, the phase
 * (warming → building → plateau → approaching → climax → recovery, or easing off after a near-climax build), and a climax
 * signature (a train of rhythmic pelvic contractions ~0.5–1.5 s apart while highly aroused).
 *
 * Generic rules first; [PersonalProfile] scales the approach score to the HR rise this person reaches at the
 * climaxes they mark, so it gets more accurate with use. Loosely modeled on Sarah's live climax prediction
 * (build duration, HRV compression, caps early in a session), rewritten for this app's signals.
 */
class ArousalEngine(private var profile: PersonalProfile = PersonalProfile()) {
    private val hrHistogram = IntArray(256)
    private var hrCount = 0
    private val rmssdHistogram = IntArray(401)
    private var rmssdCount = 0
    private val hr10 = ArrayDeque<Pair<Long, Int>>()
    private val smooth = ArrayDeque<Pair<Long, Double>>()
    private val rmssdRecent = ArrayDeque<Pair<Long, Double>>()
    private val pelvic = ArrayDeque<Pair<Long, Double>>()
    private val pulses = ArrayDeque<PelvicPulse>()
    private var lastPulseCount = 0
    private var holding = false
    private var lastLoad: Int? = null
    private var lastRmssd: Double? = null
    private var start: Long? = null
    private var buildStart: Long? = null
    private var lastBuildEvidence: Long? = null
    private var plateauStart: Long? = null
    private var phase = ResponsePhase.Baseline
    private var phaseSince: Long? = null
    private var peakApproachAt: Long? = null
    private var peakApproach = 0
    private var peakHr = 0.0
    private var climaxAt: Long? = null
    private var firstClimaxAt: Long? = null
    private var refractoryUntil: Long? = null
    private val builds = ArrayList<NearClimaxBuild>()
    private var openBuild: NearClimaxBuild? = null
    private var buildPelvicSum = 0.0
    private var buildPelvicN = 0
    /** When approach last climbed through 30: where a build starts. */
    private var climbStart: Long? = null
    /** The last eased-off build, still waiting for its recovery time. */
    private var awaitingRecovery: Int? = null
    private var buildMaxHr: Double? = null
    private var buildArmed = true
    private var closedAt = 0L
    private var closedAtHr: Double? = null
    private var climaxes = 0
    private var candidate: ClimaxCandidate? = null
    private var lastCandidateAt: Long? = null
    /** His resting HR captured this session (a quiet minute), and from earlier sessions. */
    private var capturedRest: Double? = null
    private var historyRest: Double? = null
    /** The resting HR in use; it can come down but never goes up during a session (arousal can't raise "rest"). */
    private var baselineLow: Double? = null
    private var restSource: String? = null
    /** Since when the body has looked like a new build after a climax (then it wasn't one, or he's going again). */
    private var renewSince: Long? = null
    private val timeline = ArrayList<TimelinePoint>()
    private var state = ResponseState()
    // Phase 3 inputs: pelvic tone / pulses / expulsion, breathing, stroking.
    private var toneKpa: Double? = null
    private var toneAt = 0L
    private var pelvicPulses: List<com.pulsepointlabs.sarahmonitor.core.PelvicPulsePeak> = emptyList()
    private var expTrain: com.pulsepointlabs.sarahmonitor.core.ExpulsionTrain? = null
    private var lastExpulsion: com.pulsepointlabs.sarahmonitor.core.ExpulsionTrain? = null
    private var expStartingAt = 0L
    private var breath: com.pulsepointlabs.sarahmonitor.core.BreathRead? = null
    private var breathAt = 0L
    private var chest: com.pulsepointlabs.sarahmonitor.core.ChestBreath? = null
    private var chestAt = 0L
    private val breathEvidence = com.pulsepointlabs.sarahmonitor.core.BreathEvidence.Tracker()
    private var stroke: com.pulsepointlabs.sarahmonitor.core.StrokeRead? = null
    private var strokeAt = 0L
    /** Off when the session has no sexual activity (a procedure): no climax detection, prompt or phase. */
    private var climaxLogic = true
    /**
     * 0.71.1 (audit finding 7): when he said stimulation started (or arousal, plateau, near, a climax). Until then, or
     * until the body shows it on its own (stroking, pelvic pulses, a hold), a rising heart rate is only "HR rising":
     * no Building, Plateau or Approaching, no numbered build. On Dec 13 at 2:03 PM a build opened while he was up
     * picking a video and hadn't touched himself, and Sarah narrated a session that hadn't begun.
     */
    private var stimulationAt: Long? = null
    @Synchronized fun setClimaxLogic(on: Boolean) {
        climaxLogic = on
        if (!on) { candidate = null; openBuild = null; if (phase != ResponsePhase.Baseline && phase != ResponsePhase.Warming) phase = ResponsePhase.Baseline }
    }
    private val restRmssdValues = ArrayDeque<Double>()
    private val restBreathValues = ArrayDeque<Double>()

    @Synchronized
    fun setProfile(p: PersonalProfile) { profile = p }

    @Synchronized
    fun reset() {
        hrHistogram.fill(0); hrCount = 0; rmssdHistogram.fill(0); rmssdCount = 0
        hr10.clear(); smooth.clear(); rmssdRecent.clear(); pelvic.clear(); pulses.clear()
        lastPulseCount = 0; holding = false; lastLoad = null; lastRmssd = null; start = null
        buildStart = null; lastBuildEvidence = null; plateauStart = null
        phase = ResponsePhase.Baseline; phaseSince = null; peakApproachAt = null; peakApproach = 0; peakHr = 0.0
        climaxAt = null; firstClimaxAt = null; refractoryUntil = null; climaxes = 0; candidate = null; lastCandidateAt = null
        builds.clear(); openBuild = null; buildPelvicSum = 0.0; buildPelvicN = 0; climbStart = null; awaitingRecovery = null
        buildMaxHr = null; buildArmed = true; closedAt = 0L; closedAtHr = null
        approachSmooth = null; arousalSmooth = null; rrRecent.clear(); motion.clear()
        capturedRest = null; baselineLow = null; restSource = null; renewSince = null; postureLift = 0.0
        toneKpa = null; toneAt = 0L; pelvicPulses = emptyList(); expTrain = null; lastExpulsion = null; expStartingAt = 0L
        breath = null; breathAt = 0L; chest = null; chestAt = 0L; breathEvidence.reset(); stroke = null; strokeAt = 0L; restRmssdValues.clear(); restBreathValues.clear()
        stimulationAt = null
        timeline.clear(); state = ResponseState()
    }

    /**
     * Resting heart rate to measure arousal from: [captured] = a quiet minute he took this session (or the rest a
     * continued session already used); [history] = his usual rest from earlier sessions. Either beats learning "rest"
     * from a session that started aroused (a restart learned 106 bpm and read 1 out of 100 at climax).
     */
    @Synchronized
    fun setRest(captured: Double?, history: Double?) {
        historyRest = history
        if (captured != null) { capturedRest = captured; baselineLow = captured }
    }

    /** The resting HR in use right now, if there is one. */
    @Synchronized
    fun restNow(): Double? = baseline()

    private fun startBuild(t: Long, approach: Int, voiced: Boolean = false): NearClimaxBuild {
        buildPelvicSum = 0.0; buildPelvicN = 0
        val st = state
        return NearClimaxBuild(
            number = builds.size + 1, startMs = climbStart ?: t, peakMs = t, peakApproach = approach,
            peakHr = st.hr?.toDouble(), hrRise = st.hrDelta?.toDouble(), rmssdAtPeak = st.rmssd, rmssdRatioAtPeak = st.rmssdRatio,
            breathsAtPeak = st.breathsPerMin, voiced = voiced
        )
    }

    private fun closeBuild(b: NearClimaxBuild) {
        builds += b
        openBuild = null
        if (b.ended == "eased off") awaitingRecovery = builds.lastIndex
    }

    /** He said a climax word but not plainly that it's happening: ask him, don't change the phase yet. */
    @Synchronized
    fun offerClimax(t: Long, reason: String, markerId: String?) {
        candidate = ClimaxCandidate(t, "voice", reason, markerId)
    }

    /** The state a mark is about to change, for Undo. */
    @Synchronized
    fun undoPoint(): MarkUndo = MarkUndo(climaxes, climaxAt, firstClimaxAt, refractoryUntil, phase, phaseSince, candidate, approachSmooth, lastCandidateAt, builds.toList(), openBuild)

    @Synchronized
    fun restore(u: MarkUndo) {
        climaxes = u.climaxes; climaxAt = u.climaxAt; firstClimaxAt = u.firstClimaxAt; refractoryUntil = u.refractoryUntil
        phase = u.phase; phaseSince = u.phaseSince; candidate = u.candidate; approachSmooth = u.approachSmooth
        builds.clear(); builds.addAll(u.builds); openBuild = u.openBuild
        lastCandidateAt = u.lastCandidateAt; renewSince = null
    }

    @Synchronized
    fun current(): ResponseState = state.copy(
        phase = phase, phaseSinceMs = phaseSince, climaxes = climaxes, candidate = candidate,
        nearClimaxBuilds = builds.count { it.ended == "eased off" }, builds = builds.toList() + listOfNotNull(openBuild), currentBuild = openBuild
    )

    private var emgPct: Double? = null
    private var emgAt = 0L
    private var approachSmooth: Double? = null
    private var arousalSmooth: Double? = null
    private val rrRecent = ArrayDeque<Int>()
    private val motion = ArrayDeque<Pair<Long, Double>>()

    /** Clean RR intervals for the breathing-rate estimate. */
    @Synchronized
    fun onRr(rr: List<Int>) { rr.forEach { rrRecent.addLast(it) }; while (rrRecent.size > 120) rrRecent.removeFirst() }

    /**
     * Pelvic tone and pulses from [com.pulsepointlabs.sarahmonitor.core.LivePelvicSignal] (usable pressure only).
     * [starting] = the first pulses of an expulsion pattern (the gauge goes straight to the top).
     */
    @Synchronized
    fun onPelvicSignal(t: Long, tone: Double?, pulses: List<com.pulsepointlabs.sarahmonitor.core.PelvicPulsePeak>, train: com.pulsepointlabs.sarahmonitor.core.ExpulsionTrain?, starting: Boolean) {
        toneKpa = tone; if (tone != null) toneAt = t
        pelvicPulses = pulses
        expTrain = train
        if (train != null) lastExpulsion = train
        val refractory = refractoryUntil?.let { t < it } == true
        if ((starting || train != null) && !refractory && climaxLogic) {
            if (starting) expStartingAt = t
            // Straight to the top, now (not at the next heartbeat packet).
            approachSmooth = 100.0
            state = state.copy(approach = 100, expulsion = true)
        }
    }

    @Synchronized
    fun onBreath(t: Long, b: com.pulsepointlabs.sarahmonitor.core.BreathRead?) { breath = b; if (b != null) breathAt = t }

    /** Breathing from the chest wall (strap accelerometer), refreshed once a second. */
    @Synchronized
    fun onChest(t: Long, c: com.pulsepointlabs.sarahmonitor.core.ChestBreath?) { chest = c; if (c != null) chestAt = t }

    @Synchronized
    fun onStroke(t: Long, s: com.pulsepointlabs.sarahmonitor.core.StrokeRead?) { stroke = s; if (s != null) strokeAt = t }

    /**
     * Where a climax he reported at [reportedAt] actually happened, if the body shows it: the first pulse of an
     * expulsion pattern in the 90 s before (pelvic sensor), else the heart-rate peak in the 45 s before (he says
     * "climax" 15–23 s after it). Null = keep his time. Returns (time, "expulsion" | "hr_peak").
     */
    @Synchronized
    fun climaxAnchor(reportedAt: Long): Pair<Long, String>? {
        lastExpulsion?.takeIf { it.firstPulseMs in (reportedAt - 90_000L)..(reportedAt + 5_000L) }?.let { return it.firstPulseMs to "expulsion" }
        val base = postureBase() ?: return null
        val peak = smooth.filter { it.first in (reportedAt - 45_000L)..reportedAt }.maxByOrNull { it.second } ?: return null
        return if (peak.second - base >= profile.climaxHrDelta * 0.5 && reportedAt - peak.first >= 3_000L) peak.first to "hr_peak" else null
    }

    /** How far his resting HR sits above the baseline's posture right now (sitting up on the table: bpm). */
    private var postureLift = 0.0

    /** 0.50: [PostureShift]'s lift for the posture he's in, so sitting up isn't read as arousal. */
    @Synchronized
    fun setPostureLift(bpm: Double) { postureLift = bpm.coerceIn(0.0, com.pulsepointlabs.sarahmonitor.core.PostureShift.MAX_BPM) }

    /** The resting HR to measure from in the posture he's in now. */
    private fun postureBase(): Double? = baseline()?.plus(postureLift)

    /** Chest-strap movement, mg (BodyMotion's activity level, gravity and breathing taken out). */
    @Synchronized
    fun onMotion(t: Long, dynamicMg: Double) {
        motion.addLast(t to dynamicMg)
        while (motion.isNotEmpty() && t - motion.first().first > 10_000L) motion.removeFirst()
    }

    /** Strongest calibrated EMG channel, % of its comfortable hold. */
    @Synchronized
    fun onEmg(t: Long, pct: Double?, placement: String? = null) { emgPct = pct; emgAt = t; emgPlacement = placement }
    private var emgPlacement: String? = null

    @Synchronized
    fun onPelvic(t: Long, aboveRestKpa: Double?, holding: Boolean, pulseCount: Int, lastPulse: PelvicPulse?) {
        if (aboveRestKpa != null) {
            pelvic.addLast(t to aboveRestKpa)
            while (pelvic.isNotEmpty() && t - pelvic.first().first > 30_000L) pelvic.removeFirst()
        }
        this.holding = holding
        if (pulseCount < lastPulseCount) lastPulseCount = 0
        if (pulseCount > lastPulseCount && lastPulse != null) {
            lastPulseCount = pulseCount
            pulses.addLast(lastPulse)
            while (pulses.isNotEmpty() && t - pulses.first().onsetMs > 120_000L) pulses.removeFirst()
        }
    }

    /**
     * User-marked events. Orgasm/ejaculation counts as a climax (and teaches the profile via [climaxSample]).
     * A man has one, then a refractory period: every orgasm/ejaculation note inside it ("that was a big one",
     * "ejaculation was strong") is the same climax, and nothing reads as "approaching again" until it's over,
     * unless he says himself that he's building again (near climax / arousal, 5+ minutes later). "Near climax" marks
     * the current near-climax build (or starts one).
     */
    @Synchronized
    fun onMarker(t: Long, types: Set<String>) {
        if (types.any { it in STARTED }) stimulationAt = stimulationAt ?: t
        val inRefractory = refractoryUntil?.let { t < it } == true
        if ("orgasm" in types || "ejaculation" in types) {
            if (inRefractory || (climaxAt != null && t - climaxAt!! <= 60_000L)) return  // the same climax, described again
            climaxes++
            climaxAt = t
            firstClimaxAt = firstClimaxAt ?: t
            refractoryUntil = t + REFRACTORY_MS
            approachSmooth = approachSmooth?.let { min(it, 15.0) }
            candidate = null
            // The build that was going ends in the climax (it isn't counted as a near-climax build).
            openBuild?.let { closeBuild(it.copy(endMs = t, ended = "climax")) }
            setPhase(ResponsePhase.Climax, t)
        } else if (inRefractory && (types.any { it in GOING_AGAIN }) && climaxAt != null && t - climaxAt!! >= 5 * 60_000L) {
            // His call, not the detector's: he's going again.
            refractoryUntil = null; climaxAt = null
            setPhase(ResponsePhase.Warming, t)
        } else if ("near" in types && !inRefractory && climaxLogic) {
            // He says he's close: that's the build he's in (or one starting now, if the signals hadn't opened one).
            val o = openBuild
            openBuild = if (o != null) o.copy(voiced = true) else startBuild(t, state.approach, voiced = true)
        }
    }

    /** Whether an orgasm/ejaculation note at [t] would be a new climax (not the last one described again). */
    @Synchronized
    fun isNewClimax(t: Long): Boolean = !(refractoryUntil?.let { t < it } == true || (climaxAt != null && t - climaxAt!! <= 60_000L))

    /** Features at this moment, to remember for a confirmed climax. */
    @Synchronized
    fun climaxSample(): ClimaxSample? {
        val base = postureBase() ?: return null
        val peak = smooth.filter { (smooth.lastOrNull()?.first ?: 0L) - it.first <= 45_000L }.maxOfOrNull { it.second } ?: return null
        return ClimaxSample(peak - base, pelvic.maxOfOrNull { it.second }, state.rmssdRatio)
    }

    @Synchronized
    fun dismissCandidate() { candidate = null }

    private fun baseline(): Double? {
        // 15th percentile of the session so far (after a minute of data).
        val pct = if (hrCount < 60) null else run {
            var seen = 0
            var v15: Double? = null
            for (v in hrHistogram.indices) { seen += hrHistogram[v]; if (seen >= hrCount * 0.15) { v15 = v.toDouble(); break } }
            v15
        }
        var value = capturedRest?.let { c -> pct?.let { minOf(c, it) } ?: c } ?: pct ?: historyRest ?: return null
        // Without a captured rest, never more than a little above his usual rest: a session that starts aroused (or
        // a restart mid-session) would otherwise learn an aroused "rest".
        if (capturedRest == null) historyRest?.let { value = minOf(value, it + HISTORY_MARGIN) }
        // And it never ratchets up during the session (once it's measured: his usual rest alone only stands in until then).
        val low = if (capturedRest != null || pct != null) (baselineLow?.let { minOf(it, value) } ?: value).also { baselineLow = it } else value
        restSource = when {
            capturedRest != null && low >= capturedRest!! - 0.5 -> "captured"
            pct != null && pct <= low + 0.5 -> "session"
            historyRest != null -> "history"
            else -> "session"
        }
        return low
    }

    private fun median(h: IntArray, n: Int): Double? {
        if (n == 0) return null
        var seen = 0
        h.forEachIndexed { v, c -> seen += c; if (seen * 2 >= n) return v.toDouble() }
        return null
    }

    private fun setPhase(p: ResponsePhase, t: Long) {
        if (p != phase) { phase = p; phaseSince = t }
    }

    @Synchronized
    fun onHeart(t: Long, bpm: Int?, rmssd: Double?, load: Int?): ResponseState {
        if (start == null) start = t
        lastLoad = load ?: lastLoad
        if (bpm != null && bpm in 25..250) {
            hrHistogram[bpm]++; hrCount++
            hr10.addLast(t to bpm)
            while (hr10.isNotEmpty() && t - hr10.first().first > 10_000L) hr10.removeFirst()
            smooth.addLast(t to hr10.sumOf { it.second }.toDouble() / hr10.size)
            while (smooth.isNotEmpty() && t - smooth.first().first > 180_000L) smooth.removeFirst()
        }
        if (rmssd != null && rmssd.isFinite()) {
            lastRmssd = rmssd
            rmssdHistogram[rmssd.roundToInt().coerceIn(0, 400)]++; rmssdCount++
            rmssdRecent.addLast(t to rmssd)
            while (rmssdRecent.isNotEmpty() && t - rmssdRecent.first().first > 60_000L) rmssdRecent.removeFirst()
        }
        state = evaluate(t)
        return state
    }

    private fun evaluate(t: Long): ResponseState {
        val signals = mutableListOf<String>()
        val hrNow = smooth.lastOrNull()?.second
        val base = postureBase()
        val delta = if (hrNow != null && base != null) hrNow - base else null
        val ago = smooth.firstOrNull { t - it.first <= 30_000L }
        val slope = if (hrNow != null && ago != null && t - ago.first >= 15_000L) (hrNow - ago.second) * 30_000.0 / (t - ago.first) else 0.0
        val climaxDelta = profile.climaxHrDelta
        if (hrNow != null) peakHr = max(peakHr, hrNow)
        val recentPeak = smooth.filter { t - it.first <= 120_000L }.maxOfOrNull { it.second }
        val dropFromPeak = if (hrNow != null && recentPeak != null) recentPeak - hrNow else 0.0

        // Build duration: time with HR 8+ above baseline, tolerating 15 s breaks.
        if (delta != null && delta >= 8) {
            if (buildStart == null || (lastBuildEvidence != null && t - lastBuildEvidence!! > 15_000L)) buildStart = t
            lastBuildEvidence = t
        } else if (lastBuildEvidence != null && t - lastBuildEvidence!! > 15_000L) {
            buildStart = null
        }
        val buildS = buildStart?.let { ((t - it) / 1000).toInt() } ?: 0

        // HRV: compressed / tightening / opening against this session's median.
        val rMed = median(rmssdHistogram, rmssdCount)
        val rNow = lastRmssd
        val ratio = if (rMed != null && rMed >= 3 && rNow != null && rmssdCount >= 30) rNow / rMed else null
        val rFirst = rmssdRecent.firstOrNull()?.second
        val hrvSignal = when {
            ratio == null -> "waiting"
            ratio <= 0.68 && (delta ?: 0.0) >= 8 && slope >= -0.5 -> "compressed"
            rNow != null && rFirst != null && rNow - rFirst < -3 && slope > 0.8 -> "tightening"
            ratio >= 1.5 && (delta ?: 0.0) >= 8 -> "opening"
            else -> "steady"
        }

        // Pelvic: 30 s average above rest, contraction rate and rhythm.
        val pAvg = if (pelvic.isEmpty()) null else pelvic.sumOf { it.second } / pelvic.size
        val pNow = pelvic.lastOrNull()?.second
        val minuteAgo = t - 60_000L
        val ppm = pulses.count { it.onsetMs >= minuteAgo }
        val train = rhythmicTrain(t)

        // Arousal 0–100.
        var arousal = 0.0
        if (delta != null) arousal += (delta / climaxDelta * 70).coerceIn(0.0, 70.0)
        if (pAvg != null) arousal += (pAvg / 2.0 * 12).coerceIn(0.0, 12.0)
        arousal += (ppm * 1.0).coerceIn(0.0, 8.0)
        if (hrvSignal == "compressed" || hrvSignal == "tightening") arousal += 10
        // ~10 s smoothing so a single noisy packet can't spike the read.
        arousalSmooth = arousalSmooth?.let { it + 0.12 * (arousal - it) } ?: arousal
        val arousalI = arousalSmooth!!.roundToInt().coerceIn(0, 100)

        // Approach-to-climax 0–100. Every signal family votes 0–1; heart rate is held to 35 of the 100 and the others
        // share the other 65 by what's connected. (Before 0.38 heart rate alone could make 70 of it, so a near-climax
        // build and the climax looked the same.)
        val emg = emgPct?.takeIf { t - emgAt < 3_000L }
        // Walking about (cleaning up, fetching something) raises HR on its own: without pelvic evidence that's
        // not arousal, so it can't read as "approaching".
        val motionNow = motion.map { it.second }.sorted().let { if (it.isEmpty()) null else it[(it.size * 0.9).toInt().coerceAtMost(it.size - 1)] }
        val st = stroke?.takeIf { t - strokeAt < 5_000L }
        // Stroking moves the chest rhythmically: that's not "up and about".
        val moving = motionNow != null && motionNow >= com.pulsepointlabs.sarahmonitor.core.Activity.LIGHT_MAX_MG && st?.stroking != true
        val tone = toneKpa?.takeIf { t - toneAt < 5_000L }
        val expulsion = expTrain?.takeIf { t - it.lastPulseMs <= 15_000L }
        val starting = t - expStartingAt < 5_000L
        val ppmAll = max(ppm, pelvicPulses.count { t - it.peakMs <= 60_000L })
        // Breathing: the best of chest wall, ECG and heart rhythm (a held breath from the chest wins while still).
        val rrBreaths = com.pulsepointlabs.sarahmonitor.sleep.SleepMath.breathsFromRr(rrRecent.toList())
        val br = com.pulsepointlabs.sarahmonitor.core.EdrEstimator.best(
            breath?.takeIf { t - breathAt < 10_000L }, chest?.takeIf { t - chestAt < 5_000L }, rrBreaths,
            com.pulsepointlabs.sarahmonitor.session.BodySounds.micBreaths()
        )
        // 0.66: fast breathing only counts when two independent measures agree on it for two minutes, still.
        val freshChest = chest?.takeIf { t - chestAt < 5_000L && it.usable }
        val breathFastConfirmed = breathEvidence.update(t, com.pulsepointlabs.sarahmonitor.core.BreathEvidence.fastAgreeing(
            freshChest?.perMin, breath?.takeIf { t - breathAt < 10_000L }?.perMin, com.pulsepointlabs.sarahmonitor.session.BodySounds.micBreaths()
        ), moving)
        // His resting RMSSD and breathing, from while HR is near rest.
        if (delta != null && delta < 6) {
            rNow?.let { restRmssdValues.addLast(it); while (restRmssdValues.size > 600) restRmssdValues.removeFirst() }
            br?.perMin?.let { restBreathValues.addLast(it); while (restBreathValues.size > 600) restBreathValues.removeFirst() }
        }
        val restR = restRmssdValues.takeIf { it.size >= 30 }?.sorted()?.let { it[it.size / 2] }
        val restB = restBreathValues.takeIf { it.size >= 20 }?.sorted()?.let { it[it.size / 2] }
        val votes = linkedMapOf<String, Double>()
        if (delta != null) votes["heart rate"] = (delta / climaxDelta + max(0.0, slope - 1.0) * 0.02).coerceIn(0.0, 1.0)
        if (rNow != null && (restR != null && restR >= 3 || ratio != null))
            votes["HRV"] = (if (restR != null && restR >= 3) (1 - rNow / restR) / 0.6 else (1 - ratio!!) / 0.5).coerceIn(0.0, 1.0)
        if (tone != null) votes["pelvic tone"] = (tone / 4.0).coerceIn(0.0, 1.0)
        if (tone != null || pelvic.isNotEmpty()) votes["pelvic pulses"] = if (expulsion != null || train != null || starting) 1.0 else (ppmAll / 10.0).coerceIn(0.0, 1.0)
        // EMG means most on the perineum (tonic rise = point of no return); abdominal bracing less; elsewhere least.
        if (emg != null) votes["EMG"] = (((emg - 10) / 50) * when (emgPlacement) { "Perineum", null -> 1.0; "Lower abdomen" -> 0.6; else -> 0.4 }).coerceIn(0.0, 1.0)
        if (br != null) votes["breathing"] = when {
            br.holding -> 1.0
            br.perMin != null && restB != null -> ((br.perMin / restB - 1) / 0.6).coerceIn(0.0, 1.0)
            else -> 0.0
        }
        if (st != null) votes["stroking"] = if (st.stroking) (0.5 + ((st.perMin ?: 60.0) - 60.0) / 240.0).coerceIn(0.5, 1.0) else 0.0
        val others = votes.keys.filter { it != "heart rate" }
        val otherW = others.sumOf { FAMILY_WEIGHTS.getValue(it) }
        var approach = (votes["heart rate"] ?: 0.0) * HR_SHARE +
            if (otherW > 0) others.sumOf { votes.getValue(it) * FAMILY_WEIGHTS.getValue(it) } / otherW * (100.0 - HR_SHARE) else 0.0
        // Heart rate on its own can't claim near climax.
        if (others.isEmpty()) approach = min((votes["heart rate"] ?: 0.0) * 60.0, 60.0)
        val agreeing = votes.filter { it.value >= 0.5 }.keys.toList()
        // Against this session's earlier builds: higher than the last top build nudges it up (stacking).
        val prevTop = builds.filter { it.ended == "eased off" }.mapNotNull { it.hrRise }.maxOrNull()
        val stackVsLast = if (delta != null && prevTop != null && prevTop > 3) delta / prevTop else null
        if (stackVsLast != null && stackVsLast > 1) approach += min(5.0, (stackVsLast - 1) * 20)
        // Easing off pulls it down, but not while pulses or a hold are going on.
        if (dropFromPeak > 8 && !holding && train == null && expulsion == null && !starting) approach -= 12
        if (moving && train == null && expulsion == null && ppmAll < 4) approach = min(approach, 40.0)
        // After a climax, the body building again (approach back over 60, or HR climbing back toward his climax
        // range) for 20 s means it wasn't one, or he's going again: back to the build phases. Before this, one
        // false climax locked the rest of the session in Recovery with the meter capped at 15.
        if (climaxAt != null && t - climaxAt!! > 60_000L && !moving &&
            slope > 0.5 && (approach >= 60 || (delta ?: 0.0) >= climaxDelta * 0.6)) {
            if (renewSince == null) renewSince = t
            if (t - renewSince!! >= 20_000L) {
                climaxAt = null; refractoryUntil = null; renewSince = null; candidate = null
                setPhase(ResponsePhase.Building, t)
            }
        } else renewSince = null
        // After a climax: refractory. Not "approaching another" while he recovers.
        val refractory = refractoryUntil?.let { t < it } == true
        if (refractory) approach = min(approach, 15.0)
        // Caps: a fresh build or early session can't claim "near climax" on HR alone.
        val confirmations = max(listOf(
            (delta ?: 0.0) >= 12 && buildS >= 60, hrvSignal == "compressed" || hrvSignal == "tightening",
            slope >= 1.5 && buildS >= 45, ppmAll >= 4, train != null || expulsion != null, holding, (emg ?: 0.0) >= 18
        ).count { it }, agreeing.size)
        val minutes = (t - (start ?: t)) / 60_000.0
        if (buildS < 45 && confirmations < 2) approach = min(approach, 45.0)
        if (minutes < 5 && confirmations < 3) approach = min(approach, 50.0)
        // The expulsion pattern: straight to the top.
        if ((expulsion != null || starting) && !refractory && climaxLogic) approach = 100.0
        // Not started (his word or the body's own sexual signals): heart rate alone can't climb the meter.
        // Voluntary squeezes (a Kegel, a test contraction while seating the probe) are not a start: only stroking or the
        // climax pulse patterns count on their own.
        val corroborated = st?.stroking == true || train != null || expulsion != null || starting
        val started = stimulationAt != null || corroborated
        if (!started) approach = min(approach, UNSTARTED_CAP)
        // Fast up (about a second), slow down (about 8 s): it used to lag ~8 s, as long as expulsion lasts.
        val target = approach.coerceIn(0.0, 100.0)
        approachSmooth = approachSmooth?.let { prev -> prev + (if (target > prev) 0.5 else 0.12) * (target - prev) } ?: target
        if ((expulsion != null || starting) && !refractory && climaxLogic) approachSmooth = 100.0
        // No slow fade from "close" after he's come: it drops at once.
        if (refractory) approachSmooth = min(approachSmooth!!, 15.0)
        val approachI = approachSmooth!!.roundToInt().coerceIn(0, 100)
        if (approachI > peakApproach || (peakApproachAt != null && t - peakApproachAt!! > 120_000L)) {
            peakApproach = approachI; peakApproachAt = t
        }

        // Climax signature → candidate for the user to confirm. One detected climax per 15 minutes at most (a
        // detector that found three in one session was counting aftershocks), and none in the refractory period.
        val candidateOk = !refractory && (lastCandidateAt == null || t - lastCandidateAt!! > CANDIDATE_GAP_MS) && (climaxAt == null || t - climaxAt!! > 90_000L)
        if (!climaxLogic || !started) candidate = candidate?.takeIf { it.confidence == "voice" }
        else if (expulsion != null && candidateOk) {
            lastCandidateAt = t
            candidate = ClimaxCandidate(expulsion.firstPulseMs, "probable",
                "${expulsion.count} pelvic pulses on falling tone, gaps widening ${"%.1f".format(expulsion.firstGapS)} → ${"%.1f".format(expulsion.lastGapS)} s (expulsion pattern)")
        } else if (train != null && (approachI >= 55 || (delta ?: 0.0) >= climaxDelta * 0.6) && candidateOk) {
            lastCandidateAt = t
            candidate = ClimaxCandidate(t, "probable", "${train.first} rhythmic contractions about ${"%.1f".format(train.second)} s apart at high arousal")
        } else if (train == null && pelvic.isEmpty() && tone == null && peakApproach >= 85 && dropFromPeak >= 10 && candidateOk && !moving) {
            lastCandidateAt = t
            candidate = ClimaxCandidate(t, "possible", "HR peaked near your climax range, then dropped ${dropFromPeak.roundToInt()} bpm")
        }
        if (candidate != null && t - candidate!!.timestampMs > (if (candidate!!.confidence == "voice") 300_000L else 180_000L)) candidate = null

        // Plateau: elevated and steady for a minute.
        val steadyElevated = delta != null && delta >= 12 && abs(slope) <= 1.5
        if (steadyElevated) { if (plateauStart == null) plateauStart = t } else if (abs(slope) > 2.5 || (delta ?: 0.0) < 10) plateauStart = null
        val plateauS = plateauStart?.let { ((t - it) / 1000).toInt() } ?: 0

        // Phase.
        val inClimax = climaxAt != null && t - climaxAt!! < 45_000L
        val afterClimax = climaxAt != null && !inClimax
        if (!climaxLogic || !started) {
            // No sex or masturbation in this session, or it hasn't started yet: no sexual phases, only resting vs
            // heart rate up.
            setPhase(if (delta != null && delta >= 6) ResponsePhase.Warming else ResponsePhase.Baseline, t)
        } else when {
            inClimax -> setPhase(ResponsePhase.Climax, t)
            // (A detected climax no longer flips the phase on its own: it waits for his Yes.)
            afterClimax -> setPhase(ResponsePhase.Recovery, t)
            approachI >= 75 -> setPhase(ResponsePhase.Approaching, t)
            phase == ResponsePhase.Approaching && approachI < 60 && dropFromPeak >= 8 -> setPhase(ResponsePhase.EasingOff, t)
            phase == ResponsePhase.EasingOff && phaseSince != null && t - phaseSince!! < 60_000L -> Unit
            plateauS >= 60 -> setPhase(ResponsePhase.Plateau, t)
            delta != null && delta >= 10 && slope > 1.0 -> setPhase(ResponsePhase.Building, t)
            phase == ResponsePhase.Plateau && steadyElevated -> Unit
            delta != null && delta >= 6 -> if (phase == ResponsePhase.Baseline || phase == ResponsePhase.Recovery || phase == ResponsePhase.EasingOff) setPhase(ResponsePhase.Warming, t)
            else -> setPhase(ResponsePhase.Baseline, t)
        }
        // Recovery ends once the refractory period is over and HR is back near baseline; a new build then starts fresh.
        if (afterClimax && !refractory && (delta ?: 99.0) < 8 && t - climaxAt!! > 105_000L) {
            climaxAt = null
            setPhase(ResponsePhase.Baseline, t)
        }

        // Why — plain-English signals.
        if (delta != null) signals += "HR ${"%+d".format(delta.roundToInt())} over your " + (if (restSource == "captured") "resting" else if (restSource == "history") "usual resting" else "baseline") + " ${base!!.roundToInt()}" + (if (abs(slope) >= 1) ", ${if (slope > 0) "rising" else "falling"} ${"%.1f".format(abs(slope))} bpm per 30 s" else ", steady")
        else signals += "Learning your baseline (first minute)"
        when (hrvSignal) {
            "compressed" -> signals += "HRV compressed (RMSSD ${(ratio!! * 100).roundToInt()}% of session median)"
            "tightening" -> signals += "HRV tightening as HR rises"
            "opening" -> signals += "HRV opening — reads more like settling"
        }
        if (pAvg != null) signals += "Pelvic floor ${com.pulsepointlabs.sarahmonitor.core.Pressure.withUnit(pAvg)} above rest (30 s avg)" + if (ppm > 0) ", $ppm contractions/min" else ""
        if (train != null) signals += "Rhythmic contraction train: ${train.first} at ~${"%.1f".format(train.second)} s"
        if (holding) signals += "Holding a contraction"
        tone?.let { signals += "Pelvic tone ${com.pulsepointlabs.sarahmonitor.core.Pressure.withUnit(it)} above rest" }
        if (expulsion != null) signals += "Expulsion pattern: ${expulsion.count} pulses on falling tone, gaps widening"
        else if (starting) signals += "Pulses starting on falling tone"
        if (br?.holding == true) signals += "Breath held"
        st?.let { signals += if (it.stroking) "Stroking about ${it.perMin?.roundToInt()} a minute" else "Pause in stroking" }
        if (agreeing.isNotEmpty()) signals += "Agreeing: " + agreeing.joinToString(", ")
        emg?.let { signals += "EMG ${it.roundToInt()}% of your calibrated hold" + (emgPlacement?.let { p -> " (${p.lowercase()})" } ?: "") }
        if (buildS >= 30) signals += "Building for ${buildS / 60}:${"%02d".format(buildS % 60)}"
        if (plateauS >= 30) signals += "Plateau for ${plateauS / 60}:${"%02d".format(plateauS % 60)}"
        if (!profile.learned) signals += "Approach uses a generic 30 bpm climax rise until you've marked a couple of climaxes"

        // Plateau (Sarah-style): elevation + how long it's been built + tightening HRV + pelvic/EMG + steadiness.
        var plateauScore = 0.0
        if (delta != null) plateauScore += (delta * 1.7).coerceIn(0.0, 24.0)
        plateauScore += (buildS / 6.0).coerceIn(0.0, 25.0)
        if (hrvSignal == "compressed" || hrvSignal == "tightening") plateauScore += 15
        if ((emg ?: 0.0) >= 18) plateauScore += (emg!! * 0.35).coerceAtMost(12.0)
        if (abs(slope) <= 1.5 && (delta ?: 0.0) >= 12 && buildS >= 90) plateauScore += 8
        if (ppm >= 3) plateauScore += 6
        val plateauI = plateauScore.roundToInt().coerceIn(0, 100)
        fun hrAgo(ms: Long) = smooth.lastOrNull { t - it.first >= ms }?.second
        val drop30 = hrNow?.let { n -> hrAgo(30_000L)?.let { it - n } }
        val drop60 = hrNow?.let { n -> hrAgo(60_000L)?.let { it - n } }
        val recoveryScore = when {
            phase == ResponsePhase.Recovery -> 75 + (dropFromPeak * 2).coerceAtMost(25.0)
            peakApproach >= 60 && dropFromPeak >= 4 -> (dropFromPeak * 5 + if (hrvSignal == "opening") 20 else 0).coerceAtMost(90.0)
            else -> 0.0
        }.roundToInt().coerceIn(0, 100)
        val breathBest = br
        val breaths = breathBest?.perMin
        val motionMg = motion.map { it.second }.sorted().let { if (it.isEmpty()) null else it[(it.size * 0.9).toInt().coerceAtMost(it.size - 1)] }

        // Near-climax builds: one opens when approach reaches BUILD_OPEN, HR holds a good share of his climax rise, or
        // he says he's close; it keeps its peak numbers and closes when it eases off or ends in a climax.
        if (approachI < 30) climbStart = null else if (climbStart == null) climbStart = t
        val o = openBuild
        // A build is his own rise and fall, not a fixed level: his builds peak well under his climax rise (+18 to +36
        // against about +47), so a share of that rise held for a minute opens one too.
        val riseNeeded = max(12.0, climaxDelta * 0.35)
        val climbing = slope > 0.5
        val risingEnough = delta != null && delta >= riseNeeded && buildS >= 60 && climbing
        // After one eases off, the next needs a fresh climb: HR a little below where it eased off, or a minute on and
        // climbing again (between stacked builds HR can stay well up).
        if (!buildArmed && hrNow != null && (hrNow <= (closedAtHr ?: 0.0) - 4 || (t - closedAt >= 60_000L && slope > 1.0))) buildArmed = true
        if (o == null) {
            if (climaxLogic && started && buildArmed && (approachI >= BUILD_OPEN && climbing || risingEnough) && !refractory && climaxAt == null && !moving) {
                openBuild = startBuild(t, approachI); buildMaxHr = hrNow
            }
        } else {
            var b = o
            if (approachI >= b.peakApproach) b = b.copy(
                peakMs = t, peakApproach = approachI, peakHr = hrNow, hrRise = delta, rmssdAtPeak = rNow, rmssdRatioAtPeak = ratio, breathsAtPeak = breaths,
                rmssdPctOfRest = if (rNow != null && restR != null && restR > 0) (rNow / restR * 100).roundToInt() else null,
                tonePeak = listOfNotNull(b.tonePeak, tone).maxOrNull(), strokesPerMin = st?.perMin ?: b.strokesPerMin
            )
            if (br?.holding == true) b = b.copy(breathHeld = true)
            pAvg?.let { buildPelvicSum += it; buildPelvicN++ }
            b = b.copy(
                pelvicAvg = if (buildPelvicN > 0) buildPelvicSum / buildPelvicN else null,
                pelvicPeak = listOfNotNull(b.pelvicPeak, pNow).maxOrNull(),
                contractionsPerMin = max(b.contractionsPerMin, ppm),
                emgPeak = listOfNotNull(b.emgPeak, emg).maxOrNull(),
                plateauS = max(b.plateauS, plateauS)
            )
            openBuild = b
            if (hrNow != null) buildMaxHr = maxOf(buildMaxHr ?: hrNow, hrNow)
            // Eased off: HR well down from this build's own top (a share of its rise), and closeness clearly lower.
            val top = buildMaxHr
            val rise = (b.hrRise ?: 0.0).coerceAtLeast(0.0)
            if (top != null && hrNow != null && t - b.peakMs >= 20_000L && top - hrNow >= max(6.0, rise * 0.3) && approachI <= b.peakApproach - 8) {
                buildArmed = false; closedAt = t; closedAtHr = hrNow
                // A blip that never got anywhere isn't a build.
                if (b.peakApproach < 30 && rise < riseNeeded && !b.voiced) openBuild = null
                else closeBuild(b.copy(endMs = t, ended = "eased off", easedWhileStroking = st?.stroking))
            }
        }
        // How fast the last eased-off build settled: peak to 10 bpm below it (given up after 5 minutes).
        awaitingRecovery?.let { i ->
            val b = builds.getOrNull(i)
            when {
                b == null || b.peakHr == null || t - b.peakMs > 300_000L -> awaitingRecovery = null
                hrNow != null && hrNow <= b.peakHr - 10 -> { builds[i] = b.copy(recoveryS = ((t - b.peakMs) / 1000).toInt()); awaitingRecovery = null }
            }
        }

        if (timeline.isEmpty() || t - timeline.last().timestampMs >= 5_000L) {
            timeline += TimelinePoint(t, phase, approachI, arousalI, plateauI, recoveryScore, hrNow, base, rNow)
            if (timeline.size > 10_000) timeline.subList(0, 1_000).clear()
        }
        return ResponseState(
            phase = phase, phaseSinceMs = phaseSince, arousal = arousalI, approach = approachI,
            hr = hrNow?.roundToInt(), baselineHr = base?.roundToInt(), hrDelta = delta?.roundToInt(), hrSlope = slope,
            rmssd = rNow, rmssdRatio = ratio, hrvSignal = hrvSignal,
            pelvicKpa = pNow, pelvicAvg30 = pAvg, pulsesPerMin = ppm, rhythmSpacingS = train?.second,
            load = lastLoad, buildSeconds = buildS, plateauSeconds = plateauS, nearClimaxBuilds = builds.count { it.ended == "eased off" }, climaxes = climaxes,
            builds = builds.toList() + listOfNotNull(openBuild), currentBuild = openBuild,
            signals = signals, plateau = plateauI, recovery = recoveryScore, dropFromPeak = dropFromPeak, drop30 = drop30, drop60 = drop60,
            peakHr = recentPeak, confirmations = confirmations, breathsPerMin = breaths, motionMg = motionMg, emgPct = emg,
            candidate = candidate, timeline = timeline.toList(), sessionStartMs = start, learned = profile.learned,
            sinceClimaxS = firstClimaxAt?.let { ((t - it) / 1000).toInt() }, refractory = refractory, moving = moving,
            restSource = restSource, climaxLogic = climaxLogic, started = started,
            votes = votes.mapValues { (it.value * 100).roundToInt() }, agreeing = agreeing, stackVsLast = stackVsLast,
            toneKpa = tone, expulsion = (expulsion != null || starting) && !refractory, stroking = st?.stroking, strokesPerMin = st?.perMin,
            breathHold = br?.holding == true, breathShallow = br?.shallow == true, breathSource = breathBest?.source, breathFastConfirmed = breathFastConfirmed,
            rmssdPctOfRest = if (rNow != null && restR != null && restR > 0) (rNow / restR * 100).roundToInt() else null
        )
    }

    companion object {
        /** After a climax, how long nothing reads as "approaching again" (he can lift it by saying he's building). */
        const val REFRACTORY_MS = 30 * 60_000L
        private const val CANDIDATE_GAP_MS = 15 * 60_000L
        /** Without a captured rest, "rest" stays within this of his usual resting HR. */
        const val HISTORY_MARGIN = 6.0
        /** Heart rate's share of the approach score (the plan: about 35%). */
        const val HR_SHARE = 35.0
        /** How much each other family counts, relative to each other (shared out over the other 65). */
        val FAMILY_WEIGHTS = mapOf("HRV" to 20.0, "pelvic tone" to 18.0, "pelvic pulses" to 12.0, "EMG" to 10.0, "breathing" to 12.0, "stroking" to 8.0)
        private val GOING_AGAIN = setOf("near", "arousal", "plateau")
        /** Marks that mean the sexual part has begun (his word, not the detector's). */
        val STARTED = setOf("stimulation", "arousal", "plateau", "near", "orgasm", "ejaculation")
        /** Before he's started, the approach meter stays in the low range whatever the heart does. */
        const val UNSTARTED_CAP = 30.0
        /** A near-climax build opens at this approach (or on a held share of his climax rise). */
        const val BUILD_OPEN = 45
    }

    /** The latest run of ≥4 short contractions whose onsets are 0.5–1.5 s apart, ending within the last 10 s. */
    private fun rhythmicTrain(t: Long): Pair<Int, Double>? {
        val list = pulses.toList()
        if (list.size < 4 || t - list.last().onsetMs > 10_000L) return null
        var n = 1
        for (i in list.size - 1 downTo 1) {
            val gap = (list[i].onsetMs - list[i - 1].onsetMs) / 1000.0
            if (gap in 0.5..1.5 && list[i].durationS < 2.0) n++ else break
        }
        if (n < 4) return null
        val group = list.takeLast(n)
        return n to (group.last().onsetMs - group.first().onsetMs) / 1000.0 / (n - 1)
    }
}
