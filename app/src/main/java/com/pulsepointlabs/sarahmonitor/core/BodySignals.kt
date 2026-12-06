package com.pulsepointlabs.sarahmonitor.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** What the chest strap's accelerometer says about stroking at a moment. */
data class StrokeRead(
    /** Rhythmic motion (stroking) going on. */
    val stroking: Boolean,
    /** Strokes per minute while stroking. */
    val perMin: Double?,
    /** Dynamic motion, 90th percentile of the last few seconds (milli-g). */
    val motionMg: Double,
    /** How periodic the motion is (autocorrelation 0–1). */
    val rhythm: Double
)

/**
 * Stroking from the H10 accelerometer (on the chest: the arm's rhythm shows up as small periodic chest motion).
 * Every second it looks at the last [WINDOW_MS]: gravity removed, how big the motion is, and how periodic it is at a
 * 40–240 per minute rhythm (autocorrelation). Stroking = periodic enough and big enough; otherwise a pause.
 * Exploratory thresholds, set on synthetic signals; to be checked on his recordings. Pure; unit-tested.
 */
class StrokeDetector {
    private val t = ArrayDeque<Long>()
    private val m = ArrayDeque<Double>()
    private var lastRun = 0L
    var latest: StrokeRead? = null; private set

    fun reset() { t.clear(); m.clear(); lastRun = 0L; latest = null }

    fun add(ms: Long, xMg: Int, yMg: Int, zMg: Int): StrokeRead? {
        t.addLast(ms); m.addLast(sqrt(xMg.toDouble() * xMg + yMg.toDouble() * yMg + zMg.toDouble() * zMg))
        while (t.isNotEmpty() && ms - t.first() > WINDOW_MS) { t.removeFirst(); m.removeFirst() }
        if (ms - lastRun < 1_000L || t.size < 50) return latest
        lastRun = ms
        latest = read(t.toLongArray(), m.toDoubleArray())
        return latest
    }

    companion object {
        const val WINDOW_MS = 8_000L
        const val MIN_RHYTHM = 0.35
        const val MIN_MOTION_MG = 12.0

        /** One read of a window of acceleration magnitude (mg) sampled about evenly. */
        fun read(t: LongArray, mag: DoubleArray): StrokeRead {
            val n = mag.size
            val rate = (n - 1) * 1000.0 / (t.last() - t.first()).coerceAtLeast(1)
            // Gravity / posture: subtract a 1 s moving average.
            val w = (rate).toInt().coerceAtLeast(3)
            val dyn = DoubleArray(n)
            var sum = 0.0
            val q = ArrayDeque<Double>()
            for (i in 0 until n) {
                q.addLast(mag[i]); sum += mag[i]
                if (q.size > w) sum -= q.removeFirst()
                dyn[i] = mag[i] - sum / q.size
            }
            val absSorted = dyn.map { abs(it) }.sorted()
            val p90 = absSorted[(absSorted.size * 0.9).toInt().coerceAtMost(absSorted.size - 1)]
            val mean = dyn.average()
            val v = dyn.map { it - mean }
            val var0 = v.sumOf { it * it }
            val minLag = (rate * 0.25).toInt().coerceAtLeast(1)
            val maxLag = (rate * 1.5).toInt().coerceAtMost(n / 2)
            val r = DoubleArray(maxLag + 2)
            if (var0 > 0) for (lag in minLag..maxLag) {
                var c = 0.0
                for (i in 0 until n - lag) c += v[i] * v[i + lag]
                r[lag] = c / var0 * n / (n - lag)
            }
            val best = (minLag..maxLag).maxOfOrNull { r[it] } ?: 0.0
            // The period is the first strong peak (a multiple of it scores about as well and would halve the rate).
            val bestLag = (minLag..maxLag).firstOrNull { lag -> r[lag] >= 0.85 * best && r[lag] >= r[lag - 1] && r[lag] >= r[lag + 1] } ?: 0
            val stroking = best >= MIN_RHYTHM && p90 >= MIN_MOTION_MG && bestLag > 0
            return StrokeRead(stroking, if (stroking) 60.0 * rate / bestLag else null, p90, best.coerceIn(0.0, 1.0))
        }
    }
}

/**
 * Breathing at a moment: rate, whether he's holding his breath, and where it came from ("chest", "ecg", "rr",
 * "mic"). [shallow]: noticeably shallower than his usual in this posture (chest strap only).
 */
data class BreathRead(val perMin: Double?, val holding: Boolean, val source: String, val shallow: Boolean = false)

/**
 * Breathing derived from the ECG (ECG-derived respiration): each breath changes the heart's electrical axis and the
 * chest's impedance, so the R-wave height rises and falls with it. R waves are found in the H10's 130 Hz ECG, their
 * heights tracked, and breaths counted from that slow wave. A breath hold shows as the wave going flat for 8 s or more
 * (point of no return / emission often comes with one).
 *
 * The old rate (from RR intervals only) sat on a floor of 8–9/min and was missing about half the time. Pure;
 * unit-tested on synthetic ECG.
 */
class EdrEstimator {
    private val ecgT = ArrayDeque<Long>()
    private val ecgV = ArrayDeque<Double>()
    private val beats = ArrayDeque<Pair<Long, Double>>()       // (R time, R height)
    private var lastR = -1_000_000L
    private var thresh = 0.0
    private var lastRun = 0L
    var latest: BreathRead? = null; private set

    fun reset() { ecgT.clear(); ecgV.clear(); beats.clear(); lastR = -1_000_000L; thresh = 0.0; lastRun = 0L; latest = null }

    fun add(ms: Long, microvolts: Int): BreathRead? {
        ecgT.addLast(ms); ecgV.addLast(microvolts.toDouble())
        while (ecgT.isNotEmpty() && ms - ecgT.first() > 2_000L) { ecgT.removeFirst(); ecgV.removeFirst() }
        detect()
        while (beats.isNotEmpty() && ms - beats.first().first > HISTORY_MS) beats.removeFirst()
        if (ms - lastRun >= 1_000L) { lastRun = ms; latest = read(beats.toList(), ms) }
        return latest
    }

    /** R detection on the last ~0.3 s: a steep peak well above the recent ones, at least 300 ms after the last. */
    private fun detect() {
        val n = ecgV.size
        if (n < 12) return
        val i = n - 6   // look at a sample with ~40 ms of signal after it
        val x = ecgV[i]
        var isPeak = true
        for (k in (i - 5)..(i + 5)) if (k != i && ecgV[k] > x) { isPeak = false; break }
        thresh *= 0.9995
        if (!isPeak) return
        // Height above the baseline 120–250 ms before.
        val ti = ecgT[i]
        var base = 0.0; var bn = 0
        for (k in 0 until i) { val dt = ti - ecgT[k]; if (dt in 120..250) { base += ecgV[k]; bn++ } }
        if (bn == 0) return
        // The true peak usually falls between samples at 130 Hz; reading the sample itself makes the height wander
        // as the beat drifts against the sampling, which looks like breathing. Interpolate the peak (parabola).
        val y0 = ecgV[i - 1]; val y2 = ecgV[i + 1]
        val den = y0 - 2 * x + y2
        val off = if (abs(den) > 1e-9) (0.5 * (y0 - y2) / den).coerceIn(-0.5, 0.5) else 0.0
        val h = (x - 0.25 * (y0 - y2) * off) - base / bn
        if (h < max(thresh * 0.45, 150.0) || ti - lastR < 300) return
        // A tall T wave at a resting heart rate comes after the 300 ms lockout and looked like a second beat, which
        // turned the R-height wave into fast noise (read as 40+ breaths a minute sitting still). A real R is close to
        // the recent R heights and comes at least about half a beat after the last one.
        val recent = beats.takeLast(8)
        if (recent.size >= 4) {
            val refH = recent.map { it.second }.sorted()[recent.size / 2]
            val gaps = recent.zipWithNext { a, b -> b.first - a.first }.sorted()
            val refGap = gaps[gaps.size / 2]
            if (h < refH * 0.6 || ti - lastR < max(300L, (refGap * 0.55).toLong())) return
        }
        thresh = max(thresh, h)
        lastR = ti
        beats.addLast(ti to h)
    }

    companion object {
        const val HISTORY_MS = 120_000L
        const val RATE_WINDOW_MS = 40_000L

        /** Rate and hold from R heights (time, height). Pure. */
        fun read(beats: List<Pair<Long, Double>>, now: Long): BreathRead? {
            val win = beats.filter { now - it.first <= RATE_WINDOW_MS }
            if (win.size < 20) return null
            // Resample the R-height wave at 4 Hz, remove its slow drift (8 s mean), smooth it (1 s).
            val start = win.first().first; val end = win.last().first
            val n = ((end - start) / 250).toInt()
            if (n < 40) return null
            val wave = DoubleArray(n) { k ->
                val tk = start + k * 250L
                val j = win.indexOfFirst { it.first >= tk }.let { if (it <= 0) 1 else it }
                val (t0, h0) = win[j - 1]; val (t1, h1) = win[j]
                h0 + (h1 - h0) * ((tk - t0).toDouble() / (t1 - t0).coerceAtLeast(1))
            }
            fun movAvg(a: DoubleArray, w: Int) = DoubleArray(a.size) { k -> var s = 0.0; var c = 0; for (q in (k - w / 2)..(k + w / 2)) if (q in a.indices) { s += a[q]; c++ }; s / c }
            val slow = movAvg(wave, 32)
            val resp = movAvg(DoubleArray(n) { wave[it] - slow[it] }, 4)
            val sd = sqrt(resp.sumOf { it * it } / n)
            if (sd <= 0) return BreathRead(null, false, "ecg")
            // The rate is the breathing wave's strongest rhythm between 5 and 42 a minute, and only when it stands
            // well clear of the rest (beat-to-beat wobble alone has no clear rhythm: no reading, not a made-up one).
            // Counting peaks counted that wobble as breaths.
            var bestF = 0.0; var bestP = 0.0; var total = 0.0; var steps = 0
            var f = 0.08
            while (f <= 0.70) {
                var re = 0.0; var im = 0.0
                for (k in 0 until n) { val a = 2 * Math.PI * f * k * 0.25; re += resp[k] * kotlin.math.cos(a); im -= resp[k] * kotlin.math.sin(a) }
                val pw = re * re + im * im
                total += pw; steps++
                if (pw > bestP) { bestP = pw; bestF = f }
                f += 0.005
            }
            val clear = bestP > total / steps * PEAK_CLEAR
            // Second opinion: whole breaths counted (up through +0.3 SD after being below -0.3 SD, so small wiggles
            // don't count). If the two disagree by more than 30%, neither is trusted: no reading.
            var cycles = 0; var low = false
            for (k in 0 until n) { if (resp[k] < -0.3 * sd) low = true else if (low && resp[k] > 0.3 * sd) { cycles++; low = false } }
            val counted = cycles / (n * 0.25 / 60.0)
            val spectral = bestF * 60
            val agree = kotlin.math.abs(counted - spectral) <= 0.3 * spectral
            val rate = spectral.takeIf { clear && agree && it in 4.0..42.0 }
            // Hold: the last 8 s nearly flat next to the breathing before it.
            val tail = resp.takeLast(32)
            val tailSd = sqrt(tail.sumOf { it * it } / tail.size)
            val before = resp.dropLast(32)
            val beforeSd = if (before.size >= 40) sqrt(before.sumOf { it * it } / before.size) else null
            val holding = beforeSd != null && tailSd < 0.3 * beforeSd
            return BreathRead(rate, holding, "ecg")
        }

        /** How far the breathing rhythm must stand above the band's average power to count. */
        const val PEAK_CLEAR = 8.0

        /**
         * The breathing rate to use (0.49). A plugged-in chest mic first. Then, while he's still, the chest wall
         * itself (the strap's accelerometer, [ChestBreath]): it's the most direct measure, and it's the one that
         * can tell a held breath — the ECG and RR methods kept "finding" a rate (often ~10–24/min) while he wasn't
         * breathing. On his recordings lying still, chest and ECG agree within 15% about 85–92% of the time.
         * While he moves the chest can't be read, so the ECG rate, checked against the heart-rhythm one, then that.
         */
        fun best(ecg: BreathRead?, chest: ChestBreath?, rr: Double?, mic: Double? = null): BreathRead? {
            val still = chest?.usable == true
            return when {
                mic != null -> BreathRead(mic, (still && chest!!.holding) || (!still && ecg?.holding == true), "mic")
                still && chest!!.holding -> BreathRead(null, true, "chest")
                still && chest!!.perMin != null -> BreathRead(chest.perMin, false, "chest", chest.shallow)
                // Still but no clear chest rhythm: the ECG / RR read, minus the ECG's own hold call (the chest
                // would have seen a hold).
                ecg?.perMin != null && rr != null && ecg.perMin > rr * 1.5 -> BreathRead(rr, false, "rr")
                ecg?.perMin != null -> ecg.copy(holding = ecg.holding && !still)
                rr != null -> BreathRead(rr, false, "rr")
                ecg != null -> ecg.copy(holding = ecg.holding && !still)
                else -> null
            }
        }
    }
}

/** Synthetic signals for tests (never real data). */
object BodyFixtures {
    /** 130 Hz ECG at [bpm] whose R heights swell and shrink at [breathsPerMin], flat (held) from [holdFromMs]. */
    fun ecg(seconds: Int, bpm: Double = 70.0, breathsPerMin: Double = 15.0, holdFromMs: Long? = null, depth: Double = 0.15, beatNoise: Double = 0.0, seed: Long = 7L, tHeight: Double = 200.0, tAt: Double = 380.0): Pair<LongArray, IntArray> {
        val n = seconds * 130
        val t = LongArray(n) { (it * 1000L) / 130 }
        val beatMs = 60_000.0 / bpm
        // [beatNoise]: each beat's R height also wanders at random by up to that share (real hearts, real straps).
        val rnd = java.util.Random(seed)
        val jitter = DoubleArray(seconds * 4 + 4) { 1.0 + beatNoise * (rnd.nextDouble() * 2 - 1) }
        val v = IntArray(n) { i ->
            val ms = t[i].toDouble()
            val inBeat = ms % beatMs                       // ms into this beat
            val held = holdFromMs != null && ms >= holdFromMs
            val mod = (if (held) 1.0 else 1.0 + depth * kotlin.math.sin(2 * Math.PI * ms / 60_000.0 * breathsPerMin)) * jitter[(ms / beatMs).toInt().coerceAtMost(jitter.size - 1)]
            // A QRS about 60 ms wide (R at 150 ms into the beat) and a T wave at 380 ms: real widths, not rate-scaled.
            val r = 1100 * mod * kotlin.math.exp(-((inBeat - 150) * (inBeat - 150)) / (2 * 12.0 * 12.0))
            val tw = tHeight * kotlin.math.exp(-((inBeat - tAt) * (inBeat - tAt)) / (2 * 40.0 * 40.0))
            (r + tw + 20 * kotlin.math.sin(ms / 3.0)).toInt()
        }
        return t to v
    }

    /** 25 Hz accelerometer: still, or stroking at [perMin] (chest rocks [mg] milli-g). */
    fun acc(seconds: Int, perMin: Double?, mg: Double = 60.0): List<Triple<Long, Int, Int>> = (0 until seconds * 25).map { i ->
        val ms = i * 40L
        val z = 1000 + (perMin?.let { mg * kotlin.math.sin(2 * Math.PI * ms / 60_000.0 * it) } ?: 0.0) + 3 * kotlin.math.sin(ms / 7.0)
        Triple(ms, 0, z.toInt())
    }
}
