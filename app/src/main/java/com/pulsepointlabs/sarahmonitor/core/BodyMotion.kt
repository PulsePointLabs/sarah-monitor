package com.pulsepointlabs.sarahmonitor.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * What the H10's accelerometer says about the body (0.49.0): how much he's moving, his posture, and his breathing
 * from the chest wall itself. Replaces the old "how far is the reading from 1 g" motion number.
 *
 * Why the old one was wrong: it took |acceleration| − 1000 mg as motion. The H10 doesn't read exactly 1000 mg at
 * rest (his strap reads about 940–965 mg standing still, and up to ~1040 lying on some sides), so standing like a
 * statue read about 40 mg of "motion" (checked on 150+ hours of his recordings), which the stress estimate then
 * called moving.
 *
 * How this one works (all on the raw 25 Hz x/y/z, milli-g):
 *  - Gravity / posture: the 4 s average of each axis. Trunk angle from upright, then which way he's lying.
 *  - Movement: each axis high-passed at 1 Hz (removes gravity, posture and breathing, which are all slower), the
 *    3-D size of what's left, averaged over 10 s (a mean-amplitude measure, in the spirit of MAD / VeDBA). The
 *    floor (heartbeat and sensor noise) is about 3–6 mg lying still and 6–12 mg upright and still.
 *  - Walking: that movement repeating at a step rhythm (75–180 steps/min).
 *  - Breathing: each axis band-passed to 0.1–0.7 Hz (6–42 breaths/min); the chest rocks the strap a little with
 *    every breath, so the strongest direction of that motion (principal component over 40 s) is a breathing
 *    waveform, like a respiratory belt. Only read while he's still enough for it to be clean. A breath hold shows
 *    as that waveform going flat.
 *
 * Thresholds were set from real H10 recordings (checked on the home base, see RealDataCheck): see [Activity].
 * Pure; unit-tested.
 */
class BodyMotion(private val rateHz: Double = 25.0) {
    private val hp = Array(3) { Biquad.highPass(1.0, rateHz) }
    private val bHp = Array(3) { Biquad.highPass(0.1, rateHz) }
    private val bLp = Array(3) { Biquad.lowPass(0.7, rateHz) }

    // Last 10 s of movement (per-sample size of the high-passed acceleration).
    private val moveT = ArrayDeque<Long>()
    private val moveV = ArrayDeque<Double>()
    private var moveSum = 0.0
    // Last 4 s of raw axes, for gravity.
    private val gT = ArrayDeque<Long>()
    private val gV = ArrayDeque<DoubleArray>()
    private val gSum = DoubleArray(3)
    // Breathing band, decimated to 5 Hz, last 40 s; plus the movement level at each point.
    private val brT = ArrayDeque<Long>()
    private val brV = ArrayDeque<DoubleArray>()
    private val brMove = ArrayDeque<Double>()
    private var decim = 0
    private var lastT = Long.MIN_VALUE
    private var lastRun = 0L
    private var warm = 0
    private var lastPosture: Posture? = null
    private var postureSince = 0L

    /** Calibrated references (from the bedtime "on your back" / "on your right side" taps), or null for defaults. */
    var back: DoubleArray? = null
    var right: DoubleArray? = null

    var motion: MotionRead? = null; private set
    /** Movement of the latest sample, mg (gravity and breathing taken out). */
    var lastMoveMg = 0.0; private set
    /** 0.64: movement over the last second, mg, and when (the 10 s read is too slow to tell a shift from a squeeze). */
    private val shortT = ArrayDeque<Long>()
    private val shortV = ArrayDeque<Double>()
    private var shortSum = 0.0
    val recentMoveMg: Double? get() = if (shortV.isEmpty()) null else shortSum / shortV.size
    val recentAtMs: Long get() = shortT.lastOrNull() ?: Long.MIN_VALUE
    var breath: ChestBreath? = null; private set

    fun reset() {
        hp.forEach { it.reset() }; bHp.forEach { it.reset() }; bLp.forEach { it.reset() }
        moveT.clear(); moveV.clear(); moveSum = 0.0; gT.clear(); gV.clear(); gSum.fill(0.0)
        brT.clear(); brV.clear(); brMove.clear(); decim = 0; lastT = Long.MIN_VALUE; lastRun = 0L; warm = 0
        motion = null; breath = null; lastPosture = null; postureSince = 0L; lastMoveMg = 0.0
        shortT.clear(); shortV.clear(); shortSum = 0.0
    }

    /** One sample. Returns the latest read (refreshed once a second). */
    fun add(ms: Long, xMg: Int, yMg: Int, zMg: Int): MotionRead? {
        // A gap (strap dropped out) or time going backwards: start the filters fresh.
        if (lastT != Long.MIN_VALUE && (ms - lastT > 1_000L || ms < lastT)) reset()
        val first = lastT == Long.MIN_VALUE
        lastT = ms
        val a = doubleArrayOf(xMg.toDouble(), yMg.toDouble(), zMg.toDouble())
        if (first) {
            for (k in 0..2) { hp[k].prime(a[k], highPass = true); bHp[k].prime(a[k], highPass = true); bLp[k].prime(0.0, highPass = false) }
        }
        var m2 = 0.0
        val band = DoubleArray(3)
        for (k in 0..2) {
            val h = hp[k].step(a[k]); m2 += h * h
            band[k] = bLp[k].step(bHp[k].step(a[k]))
        }
        // The high-pass needs about a second to settle after a start.
        val move = if (warm < rateHz.toInt()) { warm++; 0.0 } else sqrt(m2)
        lastMoveMg = move
        shortT.addLast(ms); shortV.addLast(move); shortSum += move
        while (ms - shortT.first() > SHORT_WINDOW_MS) { shortT.removeFirst(); shortSum -= shortV.removeFirst() }
        moveT.addLast(ms); moveV.addLast(move); moveSum += move
        while (ms - moveT.first() > MOVE_WINDOW_MS) { moveT.removeFirst(); moveSum -= moveV.removeFirst() }
        gT.addLast(ms); gV.addLast(a); for (k in 0..2) gSum[k] += a[k]
        while (ms - gT.first() > GRAVITY_WINDOW_MS) { gT.removeFirst(); val o = gV.removeFirst(); for (k in 0..2) gSum[k] -= o[k] }
        if (++decim >= (rateHz / BREATH_HZ).toInt().coerceAtLeast(1)) {
            decim = 0
            brT.addLast(ms); brV.addLast(band); brMove.addLast(moveSum / moveV.size)
            while (ms - brT.first() > BREATH_WINDOW_MS) { brT.removeFirst(); brV.removeFirst(); brMove.removeFirst() }
        }
        if (ms - lastRun >= 1_000L && moveV.size >= rateHz * 3) {
            lastRun = ms
            motion = readMotion(ms)
            breath = readBreath(ms, motion!!)
        }
        return motion
    }

    private fun readMotion(ms: Long): MotionRead {
        val n = moveV.size
        val mean = moveSum / n
        val cadence = if (mean >= Activity.WALK_MIN_MG) cadence(moveV.toDoubleArray(), rateHz) else null
        val activity = Activity.of(mean, cadence != null)
        val g = DoubleArray(3) { gSum[it] / gV.size }
        val p = Postures.read(g, back, right)
        if (p.posture != lastPosture) { lastPosture = p.posture; postureSince = ms }
        return MotionRead(mean, activity, cadence, p.posture, p.inclineDeg, g, postureSince, ms)
    }

    // His usual breathing size in each posture group (upright / reclined / lying), from clear reads: the last ~10 min.
    private val depthRef = HashMap<Int, ArrayDeque<Double>>()

    private fun readBreath(ms: Long, m: MotionRead): ChestBreath? {
        if (brV.size < BREATH_HZ * 30) return null
        val b = ChestBreathing.read(brV.toList(), brMove.toDoubleArray(), BREATH_HZ, m.activity)
        val group = when { m.posture.lying -> 2; m.posture == Posture.Reclined -> 1; else -> 0 }
        val ref = depthRef.getOrPut(group) { ArrayDeque() }
        if (b.perMin != null) { ref.addLast(b.depthMg); while (ref.size > 600) ref.removeFirst() }
        val usual = ref.takeIf { it.size >= 120 }?.sorted()?.let { it[it.size / 2] }
        return b.copy(depthPct = usual?.takeIf { b.usable && it > 0 }?.let { (b.depthMg / it * 100).toInt() })
    }

    companion object {
        const val MOVE_WINDOW_MS = 10_000L
        const val SHORT_WINDOW_MS = 1_000L
        const val GRAVITY_WINDOW_MS = 4_000L
        const val BREATH_WINDOW_MS = 40_000L
        const val BREATH_HZ = 5.0

        /** Steps a minute when the movement repeats at a walking rhythm (first strong autocorrelation peak). */
        fun cadence(x0: DoubleArray, rate: Double): Double? {
            val n = x0.size
            val mean = x0.average()
            val x = DoubleArray(n) { x0[it] - mean }
            val v = x.sumOf { it * it }
            if (v <= 0) return null
            val minLag = (rate * 60 / 180).toInt().coerceAtLeast(2)   // 180 steps/min
            val maxLag = (rate * 60 / 75).toInt().coerceAtMost(n / 2)  // 75 steps/min
            val r = DoubleArray(maxLag + 2)
            for (lag in (minLag - 1)..(maxLag + 1)) {
                if (lag <= 0 || lag >= n) continue
                var c = 0.0
                for (i in 0 until n - lag) c += x[i] * x[i + lag]
                r[lag] = c / v * n / (n - lag)
            }
            val best = (minLag..maxLag).maxOf { r[it] }
            if (best < WALK_RHYTHM) return null
            val lag = (minLag..maxLag).firstOrNull { it in 1 until r.size - 1 && r[it] >= 0.85 * best && r[it] >= r[it - 1] && r[it] >= r[it + 1] } ?: return null
            return 60.0 * rate / lag
        }

        const val WALK_RHYTHM = 0.45
    }
}

/** How much he's moving, from the 10 s mean of movement-band acceleration (mg). */
enum class Activity(val label: String) {
    Still("Still"), Light("Light"), Active("Active"), Walking("Walking"), Vigorous("Vigorous");

    /** Moving enough that heart rate and breathing are partly exertion. */
    val moving: Boolean get() = this >= Active

    companion object {
        /**
         * From his recordings (10 s means): lying still 2.5–6 mg (5th–75th percentile), upright and still 6–12 mg,
         * upright doing things 12–40, walking 45–300 (median 100). Vigorous: hard, unrhythmic effort (200+), or a
         * step rhythm well past his brisk walking (400+, jogging).
         */
        const val STILL_MAX_MG = 15.0
        const val LIGHT_MAX_MG = 40.0
        const val WALK_MIN_MG = 40.0
        const val VIGOROUS_MG = 200.0
        const val RUN_MG = 400.0

        fun of(meanMg: Double, rhythmic: Boolean): Activity = when {
            meanMg < STILL_MAX_MG -> Still
            meanMg < LIGHT_MAX_MG -> Light
            rhythmic -> if (meanMg >= RUN_MG) Vigorous else Walking
            meanMg >= VIGOROUS_MG -> Vigorous
            else -> Active
        }
    }
}

enum class Posture(val label: String, val lying: Boolean) {
    Upright("Upright", false), Reclined("Reclined", false), Back("On back", true), Right("Right side", true),
    Left("Left side", true), Front("Face down", true);
}

data class MotionRead(
    /** Movement, mg (10 s mean of the 1 Hz high-passed acceleration). */
    val activityMg: Double,
    val activity: Activity,
    /** Steps a minute while walking. */
    val cadence: Double?,
    val posture: Posture,
    /** Trunk angle from upright, degrees (0 standing or sitting up, ~45 semi-Fowler's, 90 lying flat). */
    val inclineDeg: Double,
    val gravity: DoubleArray,
    /** When this posture started (ms). */
    val postureSinceMs: Long,
    /** When this was read (ms). */
    val atMs: Long = postureSinceMs
)

/**
 * Posture from the gravity direction. Default strap axes (from his recordings): upright = −x; lying on the back = +z;
 * on the right side = +y. The bedtime calibration (on the back, on the right side) replaces the defaults when set.
 */
object Postures {
    val UPRIGHT = doubleArrayOf(-1.0, 0.0, 0.0)
    val BACK = doubleArrayOf(0.0, 0.0, 1.0)
    val RIGHT = doubleArrayOf(0.0, 1.0, 0.0)
    /** Trunk angle bands: under 30° is upright (sitting or standing), 30–65° reclined (Fowler's, semi-Fowler's, a recliner). */
    const val UPRIGHT_MAX_DEG = 30.0
    const val RECLINED_MAX_DEG = 65.0

    data class Read(val posture: Posture, val inclineDeg: Double)

    fun unit(v: DoubleArray): DoubleArray { val n = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).takeIf { it > 1e-9 } ?: 1.0; return doubleArrayOf(v[0] / n, v[1] / n, v[2] / n) }
    fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    fun angle(a: DoubleArray, b: DoubleArray) = Math.toDegrees(acos(dot(unit(a), unit(b)).coerceIn(-1.0, 1.0)))

    /** The upright direction: perpendicular to both calibrated lying directions, on the side of the default. */
    fun upright(back: DoubleArray?, right: DoubleArray?): DoubleArray {
        if (back == null || right == null) return UPRIGHT
        val b = unit(back); val r = unit(right)
        // The two taps should be about 90° apart; if not (a bad tap), don't trust them for this.
        if (abs(dot(b, r)) > 0.5) return UPRIGHT
        val u = unit(cross(b, r))
        return if (dot(u, UPRIGHT) >= 0) u else doubleArrayOf(-u[0], -u[1], -u[2])
    }

    fun read(g: DoubleArray, back: DoubleArray?, right: DoubleArray?): Read {
        val up = upright(back, right)
        val incline = angle(g, up)
        val p = when {
            incline < UPRIGHT_MAX_DEG -> Posture.Upright
            incline < RECLINED_MAX_DEG -> Posture.Reclined
            else -> {
                // Lying: which way gravity points across the body (the part of it not along the spine).
                val gu = unit(g)
                val along = dot(gu, up)
                val flat = unit(doubleArrayOf(gu[0] - along * up[0], gu[1] - along * up[1], gu[2] - along * up[2]))
                // Both calibrated references, or neither (half a calibration can't be mixed with the defaults).
                val cal = back != null && right != null
                val b = unit(if (cal) back!! else BACK); val r = unit(if (cal) right!! else RIGHT)
                listOf(Posture.Back to dot(flat, b), Posture.Front to -dot(flat, b), Posture.Right to dot(flat, r), Posture.Left to -dot(flat, r))
                    .maxBy { it.second }.first
            }
        }
        return Read(p, incline)
    }
}

/** Breathing from the chest wall (accelerometer). */
data class ChestBreath(
    /** Breaths a minute; null when there's no clear rhythm (or a hold). */
    val perMin: Double?,
    /** The chest has gone still (breath held) for the last [ChestBreathing.HOLD_S] seconds or more. */
    val holding: Boolean,
    /** Breathing size, mg (SD of the waveform over the last 40 s). */
    val depthMg: Double,
    /** Still enough for the chest reading to count. */
    val usable: Boolean,
    /** Breathing size as a share of his usual in this posture (100 = usual; 50 = half as deep). */
    val depthPct: Int? = null
) {
    /** Noticeably shallower than his usual in this posture. */
    val shallow: Boolean get() = (depthPct ?: 100) < 60
}

object ChestBreathing {
    const val HOLD_S = 10
    /** How far the breathing rhythm must stand above the band's average power (same idea as the ECG read). */
    const val PEAK_CLEAR = 6.0
    /** Too much movement in the window for the chest to show breathing (mean movement, mg). */
    const val MAX_MOVE_MG = Activity.LIGHT_MAX_MG
    /** Smaller than this (mg SD) and there's no breathing signal to read at all (strap loose, or not breathing). */
    const val MIN_DEPTH_MG = 1.5

    /** One read of [v] (breathing band, 3 axes, [hz] samples a second) with the movement level at each point. */
    fun read(v: List<DoubleArray>, move: DoubleArray, hz: Double, now: Activity): ChestBreath {
        val n = v.size
        val usable = now <= Activity.Light && move.average() < MAX_MOVE_MG && move.max() < MAX_MOVE_MG * 3
        // Principal direction of the breathing motion (power iteration on the 3×3 covariance).
        val mean = DoubleArray(3) { k -> v.sumOf { it[k] } / n }
        val c = Array(3) { DoubleArray(3) }
        for (s in v) for (i in 0..2) for (j in 0..2) c[i][j] += (s[i] - mean[i]) * (s[j] - mean[j])
        var e = doubleArrayOf(1.0, 1.0, 1.0)
        repeat(30) {
            val nx = DoubleArray(3) { i -> c[i][0] * e[0] + c[i][1] * e[1] + c[i][2] * e[2] }
            val norm = sqrt(nx.sumOf { it * it })
            if (norm < 1e-12) return ChestBreath(null, false, 0.0, false)
            e = DoubleArray(3) { nx[it] / norm }
        }
        val w = DoubleArray(n) { k -> (v[k][0] - mean[0]) * e[0] + (v[k][1] - mean[1]) * e[1] + (v[k][2] - mean[2]) * e[2] }
        val sd = sqrt(w.sumOf { it * it } / n)
        if (!usable) return ChestBreath(null, false, sd, false)
        // Hold: the last HOLD_S seconds nearly flat next to the breathing before it (and he stayed still through it).
        val tailN = (HOLD_S * hz).toInt()
        val tail = w.copyOfRange(n - tailN, n)
        val before = w.copyOfRange(0, n - tailN)
        val tailSd = sqrt(tail.sumOf { it * it } / tail.size)
        val beforeSd = sqrt(before.sumOf { it * it } / before.size)
        val tailMove = move.copyOfRange(n - tailN, n).maxOrNull() ?: 0.0
        // Only a hold if what came before was real breathing (a clear rhythm, not him settling after moving) and he
        // stayed still through the flat part.
        val holding = beforeSd >= MIN_DEPTH_MG * 2 && tailSd < 0.25 * beforeSd && tailMove < Activity.STILL_MAX_MG &&
            rate(before, hz) != null
        if (holding || sd < MIN_DEPTH_MG) return ChestBreath(null, holding, sd, true)
        return ChestBreath(rate(w, hz), false, sd, true)
    }

    /**
     * The breathing rate: strongest rhythm between 5 and 42 a minute, standing well clear of the rest, and agreeing
     * (within 25%) with a count of whole breaths. Null otherwise: no reading rather than a made-up one.
     */
    fun rate(w: DoubleArray, hz: Double): Double? {
        val n = w.size
        var bestF = 0.0; var bestP = 0.0; var total = 0.0; var steps = 0
        var f = 0.08
        while (f <= 0.70) {
            var re = 0.0; var im = 0.0
            for (k in 0 until n) { val a = 2 * PI * f * k / hz; re += w[k] * cos(a); im -= w[k] * sin(a) }
            val pw = re * re + im * im
            total += pw; steps++
            if (pw > bestP) { bestP = pw; bestF = f }
            f += 0.005
        }
        if (bestP <= total / steps * PEAK_CLEAR) return null
        val sd = sqrt(w.sumOf { it * it } / n)
        var cycles = 0; var low = false
        for (k in 0 until n) { if (w[k] < -0.3 * sd) low = true else if (low && w[k] > 0.3 * sd) { cycles++; low = false } }
        val counted = cycles / (n / hz / 60.0)
        val spectral = bestF * 60
        return spectral.takeIf { abs(counted - spectral) <= 0.25 * spectral && it in 5.0..42.0 }
    }
}

/** Second-order IIR filter (RBJ cookbook, Butterworth Q). One channel. */
class Biquad private constructor(private val b0: Double, private val b1: Double, private val b2: Double, private val a1: Double, private val a2: Double) {
    private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0

    fun step(x: Double): Double {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x; y2 = y1; y1 = y
        return y
    }

    fun reset() { x1 = 0.0; x2 = 0.0; y1 = 0.0; y2 = 0.0 }

    /** Start as if [x] had always been the input: a high-pass outputs 0, a low-pass outputs [x]. */
    fun prime(x: Double, highPass: Boolean) { x1 = x; x2 = x; y1 = if (highPass) 0.0 else x; y2 = y1 }

    companion object {
        private const val Q = 0.7071067811865476
        fun lowPass(f0: Double, fs: Double): Biquad {
            val w = 2 * PI * f0 / fs; val c = cos(w); val al = sin(w) / (2 * Q); val a0 = 1 + al
            return Biquad((1 - c) / 2 / a0, (1 - c) / a0, (1 - c) / 2 / a0, -2 * c / a0, (1 - al) / a0)
        }
        fun highPass(f0: Double, fs: Double): Biquad {
            val w = 2 * PI * f0 / fs; val c = cos(w); val al = sin(w) / (2 * Q); val a0 = 1 + al
            return Biquad((1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - al) / a0)
        }
    }
}
