package com.pulsepointlabs.sarahmonitor.kegel

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

enum class StepKind(val label: String, val cue: String) {
    Squeeze("Squeeze", "Squeeze"),
    Hold("Hold", "Hold"),
    Relax("Relax", "Relax"),
    PushOut("Release", "Gently release and let it drop"),
    Ready("Get ready", "Get ready")
}

/** One timed step; [targetPct] is the squeeze strength aimed for, as % of the reference hold (null = relax). */
data class KegelStep(val kind: StepKind, val seconds: Double, val rep: Int, val targetPct: Int? = null)

/** A routine: what each rep looks like. */
enum class KegelRoutine(val label: String, val detail: String) {
    Flicks("Quick flicks", "Fast 1 s squeezes — power and reflex"),
    Holds("Long holds", "Steady holds — strength"),
    Endurance("Endurance", "Long sub-max holds — stamina"),
    Elevator("Elevator", "Step up 25 → 50 → 75 → 100 %, then down — control"),
    Reverse("Reverse kegel", "Release and lengthen — relaxation and down-training");

    fun defaults(): Triple<Int, Double, Double> = when (this) {
        Flicks -> Triple(10, 1.0, 2.0)
        Holds -> Triple(10, 5.0, 5.0)
        Endurance -> Triple(3, 30.0, 30.0)
        Elevator -> Triple(3, 3.0, 8.0)
        Reverse -> Triple(8, 5.0, 5.0)
    }

    fun steps(reps: Int, holdS: Double, restS: Double): List<KegelStep> {
        val out = mutableListOf(KegelStep(StepKind.Ready, 3.0, 0))
        for (r in 1..reps) {
            when (this) {
                Flicks -> out += KegelStep(StepKind.Squeeze, holdS, r, 80)
                Holds -> out += KegelStep(StepKind.Hold, holdS, r, 70)
                Endurance -> out += KegelStep(StepKind.Hold, holdS, r, 40)
                Elevator -> {
                    listOf(25, 50, 75, 100).forEach { out += KegelStep(StepKind.Squeeze, holdS, r, it) }
                    listOf(75, 50, 25).forEach { out += KegelStep(StepKind.Hold, holdS * 0.67, r, it) }
                }
                Reverse -> out += KegelStep(StepKind.PushOut, holdS, r, null)
            }
            if (r < reps) out += KegelStep(StepKind.Relax, restS, r)
        }
        out += KegelStep(StepKind.Relax, 3.0, reps)
        return out
    }
}

/** Score for one rep: how much of the squeeze time was on target, and how strong it was. */
data class RepScore(val rep: Int, val onTargetPct: Int, val avgPctOfRef: Int?)

data class KegelResult(
    val timestampMs: Long,
    val routine: KegelRoutine,
    val reps: Int,
    val score: Int,
    val avgPctOfRef: Int?,
    val relaxQualityPct: Int?,
    /** 0.71.1: reps the set called for; [reps] is how many he actually did. */
    val planned: Int = reps
) {
    /** "3 of 10 reps" when he stopped early, else "10 reps". */
    val repsLabel: String get() = if (reps < planned) "$reps of $planned reps" else "$reps reps"
}

/**
 * Runs a guided set against the clock and scores it from CIVET pressure (above rest, as % of the reference hold;
 * without a reference, the hold threshold counts as "on"). Pure: the caller supplies the time and pressure.
 */
class KegelSession(
    val routine: KegelRoutine, val reps: Int, val holdS: Double, val restS: Double, val startMs: Long,
    /** 0.64: the reference for the whole set, fixed when it starts (captured by hand or learned), so scoring never changes rules mid-set. */
    val setReferenceKpa: Double? = null
) {
    val steps = routine.steps(reps, holdS, restS)
    private val boundaries = steps.runningFold(0.0) { acc, s -> acc + s.seconds }
    val totalS: Double = boundaries.last()
    private val onTarget = mutableMapOf<Int, Pair<Int, Int>>()   // rep -> (on samples, squeeze samples)
    private val strength = mutableMapOf<Int, MutableList<Double>>()
    private var relaxGood = 0
    private var relaxN = 0

    /**
     * 0.64: the set's own relaxed level, kPa above rest, re-read from every Relax (and the Get ready) step: his resting
     * pressure drifts a little over a set (posture, the probe settling), and a squeeze counts from where he actually
     * rests now, not from where he rested when the sensor seated. Starts at 0 (the rest).
     */
    var floorKpa = 0.0; private set
    private var floorStep = -1
    private val floorVals = mutableListOf<Double>()
    /** Samples skipped because he was moving (a shift reads as a squeeze); shown, never scolded. */
    var movedSamples = 0; private set
    var keptSamples = 0; private set
    var movingNow = false; private set

    /** The reference in use: the set's own (fixed at its start), else the one given with the sample. */
    fun reference(given: Double?): Double? = setReferenceKpa?.takeIf { it > 0.3 } ?: given?.takeIf { it > 0.3 }

    data class Now(val index: Int, val step: KegelStep, val stepProgress: Double, val remainingS: Double, val done: Boolean)

    fun at(nowMs: Long): Now {
        val t = (nowMs - startMs) / 1000.0
        if (t >= totalS) return Now(steps.size - 1, steps.last(), 1.0, 0.0, true)
        var i = boundaries.indexOfLast { it <= t }.coerceIn(0, steps.size - 1)
        if (i >= steps.size) i = steps.size - 1
        val step = steps[i]
        val into = t - boundaries[i]
        return Now(i, step, (into / step.seconds).coerceIn(0.0, 1.0), step.seconds - into, false)
    }

    /** This sample above the set's relaxed floor. */
    fun aboveFloor(aboveRestKpa: Double): Double = aboveRestKpa - floorKpa

    /**
     * Feed a pressure sample (kPa above rest) taken at [nowMs]. [moveMg]: the strap's movement over the last second;
     * at [MOVING_MG] or more the sample isn't scored (shifting on the table pushes the probe like a squeeze does).
     */
    fun sample(nowMs: Long, aboveRestKpa: Double?, referenceKpa: Double?, thresholdKpa: Double, moveMg: Double? = null) {
        val n = at(nowMs)
        if (n.done || aboveRestKpa == null) return
        val s = n.step
        movingNow = moveMg != null && moveMg >= MOVING_MG
        if (movingNow) { if (s.kind != StepKind.Ready) movedSamples++; return }
        if (s.kind != StepKind.Ready) keptSamples++
        // The relaxed floor: the low end of each settled relax step, set when the step ends (so a relax is scored
        // against the floor before it, and a drift is followed from the next squeeze on).
        if (floorStep != n.index) {
            // Inside the noise (half the hold threshold) it stays at the rest: only a real drift moves it.
            if (floorVals.size >= 10) floorKpa = com.pulsepointlabs.sarahmonitor.core.PelvicProcessor.percentile(floorVals, 0.2)
                .let { if (kotlin.math.abs(it) < thresholdKpa * 0.5) 0.0 else it }.coerceIn(-FLOOR_LIMIT_KPA, FLOOR_LIMIT_KPA)
            floorVals.clear(); floorStep = n.index
        }
        if ((s.kind == StepKind.Relax || s.kind == StepKind.Ready) && n.stepProgress >= 0.4) floorVals += aboveRestKpa
        val rel = aboveFloor(aboveRestKpa)
        val ref = reference(referenceKpa)
        val pct = ref?.let { rel / it * 100 }
        when (s.kind) {
            StepKind.Squeeze, StepKind.Hold -> {
                if (n.stepProgress < 0.15 && s.kind == StepKind.Hold) return // give time to get there
                val target = s.targetPct ?: 50
                val on = if (pct != null) pct >= target * 0.7 else rel >= thresholdKpa
                val (a, b) = onTarget[s.rep] ?: (0 to 0)
                onTarget[s.rep] = (a + if (on) 1 else 0) to (b + 1)
                pct?.let { strength.getOrPut(s.rep) { mutableListOf() } += it }
            }
            StepKind.Relax, StepKind.PushOut -> {
                if (n.stepProgress < 0.3) return
                relaxN++
                if (rel < thresholdKpa * 0.6) relaxGood++
            }
            StepKind.Ready -> Unit
        }
    }

    companion object {
        /** One second of strap movement at this level is a shift, not a squeeze (squeezes ran 7–12 mg, shifts 45+). */
        const val MOVING_MG = 45.0
        /** The floor follows drift up to this far from the rest; past it the sensor needs a new rest. */
        const val FLOOR_LIMIT_KPA = 4.0
    }

    /** Each step's wall-clock window (for the review graph). */
    fun stepWindows(): List<Triple<KegelStep, Long, Long>> =
        steps.mapIndexed { i, s -> Triple(s, startMs + (boundaries[i] * 1000).toLong(), startMs + (boundaries[i + 1] * 1000).toLong()) }

    /** Running totals while the set is going: on-target %, strength (% of reference) and relax quality. */
    fun soFar(): Triple<Int?, Int?, Int?> {
        val reps = repScores()
        return Triple(
            reps.takeIf { it.isNotEmpty() }?.map { it.onTargetPct }?.average()?.roundToInt(),
            reps.mapNotNull { it.avgPctOfRef }.takeIf { it.isNotEmpty() }?.average()?.roundToInt(),
            if (relaxN == 0) null else relaxGood * 100 / relaxN
        )
    }

    /** Everything about this set as JSON, frozen onto its event so the review can rebuild it. */
    fun toJson(r: KegelResult, stoppedEarly: Boolean, referenceKpa: Double? = null, thresholdKpa: Double? = null, source: String? = null): JSONObject = JSONObject()
        .put("reference_kpa", referenceKpa ?: JSONObject.NULL).put("threshold_kpa", thresholdKpa ?: JSONObject.NULL)
        .put("routine", routine.name).put("routine_label", routine.label).put("reps", reps).put("hold_s", holdS).put("rest_s", restS)
        .put("start_ms", startMs).put("score", r.score).put("strength_pct", r.avgPctOfRef ?: JSONObject.NULL).put("relax_pct", r.relaxQualityPct ?: JSONObject.NULL)
        .put("stopped_early", stoppedEarly)
        .put("floor_kpa", floorKpa).put("reference_source", source ?: referenceSourceOf(referenceKpa))
        .put("moved_pct", if (movedSamples + keptSamples == 0) 0 else movedSamples * 100 / (movedSamples + keptSamples))
        .put("rep_scores", JSONArray().apply { repScores().forEach { put(JSONObject().put("rep", it.rep).put("on_target_pct", it.onTargetPct).put("strength_pct", it.avgPctOfRef ?: JSONObject.NULL)) } })
        .put("steps", JSONArray().apply { stepWindows().forEach { (s, a, b) -> put(JSONObject().put("kind", s.kind.name).put("rep", s.rep).put("target_pct", s.targetPct ?: JSONObject.NULL).put("start_ms", a).put("end_ms", b)) } })

    private fun referenceSourceOf(given: Double?): String = if (reference(given) != null) "given" else "none"

    fun repScores(): List<RepScore> = onTarget.keys.sorted().map { r ->
        val (a, b) = onTarget[r]!!
        RepScore(r, if (b == 0) 0 else a * 100 / b, strength[r]?.takeIf { it.isNotEmpty() }?.average()?.roundToInt())
    }

    fun result(nowMs: Long): KegelResult {
        val reps = repScores()
        // 0.71.1: reps he didn't get to count as zero. Dec 10 a set he quit after 3 reps (the app was crashing) scored
        // 100, because only the reps done were averaged.
        val planned = steps.maxOf { it.rep }
        val done = reps.size.coerceAtMost(planned)
        val share = if (planned == 0) 0.0 else done.toDouble() / planned
        val onTargetAvg = if (planned == 0) 0.0 else reps.sumOf { it.onTargetPct }.toDouble() / planned
        val relax = if (relaxN == 0) null else relaxGood * 100 / relaxN
        val score = if (routine == KegelRoutine.Reverse) ((relax ?: 0) * share).roundToInt() else ((onTargetAvg * 0.8) + (relax ?: 100) * 0.2 * share).roundToInt()
        val strengths = reps.mapNotNull { it.avgPctOfRef }
        return KegelResult(nowMs, routine, done, score.coerceIn(0, 100), strengths.takeIf { it.isNotEmpty() }?.average()?.roundToInt(), relax, planned)
    }
}

/** One short, plain coaching line for right now, from the step and the live squeeze (% of reference). */
fun kegelCoach(step: KegelStep?, livePct: Double?): String = when {
    step == null -> "Pick a routine and press start"
    step.kind == StepKind.Ready -> "Breathe out, let everything soften"
    step.kind == StepKind.PushOut -> if ((livePct ?: 0.0) > 30) "Softer, release downward, don't squeeze" else "Good, gentle release"
    step.kind == StepKind.Relax -> if ((livePct ?: 0.0) > 25) "Let it all go, fully relax" else "Good, fully relaxed"
    livePct == null -> step.kind.cue
    else -> {
        val target = (step.targetPct ?: 50).toDouble()
        when {
            livePct < target * 0.7 -> "A little stronger"
            livePct > target * 1.35 && target < 90 -> "Ease back a touch, steady at ${target.toInt()}%"
            else -> "Right on target, hold it there"
        }
    }
}

/** Saved results (last 200) for the progress chart. */
object KegelHistory {
    private const val PREFS = "sarahmonitor_kegel"
    val results = MutableStateFlow<List<KegelResult>>(emptyList())
    private var loaded = false

    @Synchronized
    fun load(c: Context) {
        if (loaded) return
        loaded = true
        val raw = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("results", "[]")
        results.value = runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { i ->
                val o = a.getJSONObject(i)
                runCatching {
                    KegelResult(
                        o.getLong("t"), KegelRoutine.valueOf(o.getString("routine")), o.getInt("reps"), o.getInt("score"),
                        o.optInt("strength", -1).takeIf { it >= 0 }, o.optInt("relax", -1).takeIf { it >= 0 },
                        o.optInt("planned", o.getInt("reps"))
                    )
                }.getOrNull()
            }
        }.getOrDefault(emptyList())
    }

    fun add(c: Context, r: KegelResult) {
        val next = (results.value + r).takeLast(200)
        results.value = next
        val a = JSONArray()
        next.forEach {
            a.put(JSONObject().put("t", it.timestampMs).put("routine", it.routine.name).put("reps", it.reps).put("planned", it.planned).put("score", it.score)
                .put("strength", it.avgPctOfRef ?: -1).put("relax", it.relaxQualityPct ?: -1))
        }
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("results", a.toString()).apply()
    }
}
