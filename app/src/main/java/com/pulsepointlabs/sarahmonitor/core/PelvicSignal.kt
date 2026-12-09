package com.pulsepointlabs.sarahmonitor.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * One pelvic pulse found on top of the tone: a fast contraction riding on whatever the pelvic floor is holding.
 * [amplitudeKpa] is its height above the local baseline (parabolic peak interpolation; at the CIVET's ~10 Hz the true
 * peak force is underestimated, so treat force as approximate). [intervalS] is from the previous pulse's peak.
 */
data class PelvicPulsePeak(
    val peakMs: Long,
    val amplitudeKpa: Double,
    val durationS: Double,
    val intervalS: Double?,
    val areaKpaS: Double,
    /** Tone (slow part) at the peak, kPa above rest. */
    val toneKpa: Double,
    /** E-stim was delivering when it happened: it may be driven by the e-stim. Set by the caller. */
    val possiblyEstim: Boolean = false
)

/**
 * A run of pulses on falling tone after a tone peak: the expulsion pattern. In Bohlen, Held & Sanderson's anal-probe
 * study (Arch Sex Behav 1980) contractions start about 0.6 s apart, the interval grows with each, and the muscle
 * relaxes between them.
 */
data class ExpulsionTrain(
    val firstPulseMs: Long,
    val lastPulseMs: Long,
    val pulses: List<PelvicPulsePeak>,
    /** When tone peaked before the train. */
    val tonePeakMs: Long?,
    val firstGapS: Double,
    val lastGapS: Double
) {
    val count: Int get() = pulses.size
    val durationS: Double get() = (lastPulseMs - firstPulseMs) / 1000.0
}

/**
 * Splits CIVET pressure into tone and pulses, the same way live and in review.
 *
 * - Tone: the slow part, a centered moving average of about [TONE_WINDOW_MS] (live: trailing, so it lags ~1.5 s).
 * - Pulses: the fast part. The local baseline is a rolling low percentile over ±[BASE_HALF_MS]; a pulse is a local
 *   maximum of (pressure − baseline) at least [MIN_AMP_KPA] high (or 4× the rest noise) and at least [MIN_SEP_MS]
 *   from the next. This finds pulses riding on raised tone (Ben holds tone through plateau and climax), which the
 *   old "rise then fall back below half the threshold" rule never saw.
 *
 * Pure; unit-tested with synthetic 10 Hz traces shaped like his recordings.
 */
object PelvicSignal {
    const val TONE_WINDOW_MS = 3_000L
    const val BASE_HALF_MS = 1_500L
    const val MIN_AMP_KPA = 0.25
    const val MIN_SEP_MS = 400L

    /** Tone at each sample: centered moving average over [TONE_WINDOW_MS]. */
    fun tone(t: LongArray, v: DoubleArray): DoubleArray {
        val out = DoubleArray(v.size)
        var lo = 0; var hi = 0; var sum = 0.0
        for (i in v.indices) {
            while (hi < v.size && t[hi] <= t[i] + TONE_WINDOW_MS / 2) { sum += v[hi]; hi++ }
            while (lo < hi && t[lo] < t[i] - TONE_WINDOW_MS / 2) { sum -= v[lo]; lo++ }
            out[i] = sum / (hi - lo).coerceAtLeast(1)
        }
        return out
    }

    /** Local baseline: 20th percentile over ±[BASE_HALF_MS]. */
    private fun baseline(t: LongArray, v: DoubleArray): DoubleArray {
        val out = DoubleArray(v.size)
        var lo = 0; var hi = 0
        for (i in v.indices) {
            while (hi < v.size && t[hi] <= t[i] + BASE_HALF_MS) hi++
            while (lo < hi && t[lo] < t[i] - BASE_HALF_MS) lo++
            val w = v.copyOfRange(lo, hi); w.sort()
            out[i] = w[((w.size - 1) * 0.2).toInt()]
        }
        return out
    }

    /**
     * Pulses in a trace of pressure above rest ([t] ascending, ms). [noiseKpa] = rest noise (SD), if known.
     * [estimActive] says whether e-stim was delivering at a time (pulses then are "possibly e-stim").
     */
    fun pulses(t: LongArray, v: DoubleArray, noiseKpa: Double? = null, estimActive: (Long) -> Boolean = { false }): List<PelvicPulsePeak> {
        if (v.size < 5) return emptyList()
        val base = baseline(t, v)
        val tone = tone(t, v)
        val d = DoubleArray(v.size) { v[it] - base[it] }
        val minAmp = max(MIN_AMP_KPA, 4 * (noiseKpa ?: 0.0))
        val out = mutableListOf<PelvicPulsePeak>()
        var i = 1
        while (i < v.size - 1) {
            if (d[i] >= minAmp && d[i] >= d[i - 1] && d[i] > d[i + 1]) {
                // Must be the highest point within ±MIN_SEP_MS.
                var j = i - 1
                var isMax = true
                while (j >= 0 && t[i] - t[j] <= MIN_SEP_MS) { if (d[j] > d[i]) { isMax = false; break }; j-- }
                j = i + 1
                while (isMax && j < v.size && t[j] - t[i] <= MIN_SEP_MS) { if (d[j] > d[i]) { isMax = false; break }; j++ }
                if (isMax) {
                    // Parabolic interpolation of the true peak between samples.
                    val y0 = d[i - 1]; val y1 = d[i]; val y2 = d[i + 1]
                    val den = y0 - 2 * y1 + y2
                    val off = if (abs(den) > 1e-9) (0.5 * (y0 - y2) / den).coerceIn(-0.5, 0.5) else 0.0
                    val amp = y1 - 0.25 * (y0 - y2) * off
                    val dt = (t[i + 1] - t[i - 1]) / 2.0
                    val peakMs = (t[i] + off * dt).toLong()
                    // Width at half height, and area above the baseline over that width.
                    val half = amp / 2
                    var a = i; while (a > 0 && d[a - 1] > half) a--
                    var b = i; while (b < v.size - 1 && d[b + 1] > half) b++
                    var area = 0.0
                    for (k in a until b) area += max(0.0, d[k]) * (t[k + 1] - t[k]) / 1000.0
                    val prev = out.lastOrNull()
                    out += PelvicPulsePeak(
                        peakMs = peakMs, amplitudeKpa = amp, durationS = max(0.1, (t[b] - t[a]) / 1000.0),
                        intervalS = prev?.let { (peakMs - it.peakMs) / 1000.0 }, areaKpaS = area, toneKpa = tone[i],
                        possiblyEstim = estimActive(peakMs)
                    )
                    i += 1
                }
            }
            i++
        }
        return out
    }

    /**
     * The expulsion pattern: at least [MIN_TRAIN] pulses in a row, the first gaps 0.45–1.6 s, the gaps widening over
     * the train, tone falling across it, and a tone peak in the 20 s before it. Returns the strongest (see [expulsions]).
     */
    fun expulsion(t: LongArray, tone: DoubleArray, pulses: List<PelvicPulsePeak>): ExpulsionTrain? =
        expulsions(t, tone, pulses).maxByOrNull { strength(it) }

    /**
     * Every expulsion pattern in the trace, in order, none overlapping.
     *
     * 0.55: stroking shows on the CIVET as a steady ripple (pulses about 0.6 s apart, all the same size). Before, a long
     * ripple passed as one 77-pulse, 83-second "expulsion" and the climax was placed at its start. Now a train
     * - starts at the climax, not before it: it is read from each pulse on, and a start that is just more of the
     *   ripple running before it (pulses no bigger than the ones in the 30 s before) is passed over;
     * - must really widen (the last gaps at least [MIN_WIDENING] × the first), as Bohlen's contractions do, where a
     *   steady rhythm keeps the same spacing;
     * - is at most [MAX_TRAIN_PULSES] pulses and [MAX_TRAIN_MS] long (later pulses are the aftershocks).
     */
    fun expulsions(t: LongArray, tone: DoubleArray, pulses: List<PelvicPulsePeak>): List<ExpulsionTrain> {
        if (pulses.size < MIN_TRAIN) return emptyList()
        val out = mutableListOf<ExpulsionTrain>()
        var start = 0
        while (start <= pulses.size - MIN_TRAIN) {
            val train = trainFrom(t, tone, pulses, start)
            if (train == null) { start++; continue }
            // A stronger train starting within this one (the real climax after a ripple's tail) wins over it.
            val inside = (start + 1 until start + train.count).mapNotNull { trainFrom(t, tone, pulses, it) }.maxByOrNull { strength(it) }
            val keep = if (inside != null && strength(inside) > strength(train) * 1.2) inside else train
            out += keep
            start = pulses.indexOfFirst { it.peakMs > keep.lastPulseMs }.let { if (it < 0) pulses.size else it }
        }
        return out
    }

    /** How strong a train is: its pulses' summed height (a long weak ripple doesn't beat a short strong climax). */
    fun strength(train: ExpulsionTrain): Double = train.pulses.sumOf { it.amplitudeKpa }

    private fun trainFrom(t: LongArray, tone: DoubleArray, pulses: List<PelvicPulsePeak>, start: Int): ExpulsionTrain? {
        if (start + 1 >= pulses.size) return null
        val firstGap = (pulses[start + 1].peakMs - pulses[start].peakMs) / 1000.0
        if (firstGap !in 0.45..1.6) return null
        // Grow a run while gaps stay plausible (≤ 3.5 s) and don't collapse, up to the train's longest.
        var end = start + 1
        while (end + 1 < pulses.size && end + 1 - start < MAX_TRAIN_PULSES) {
            val gap = (pulses[end + 1].peakMs - pulses[end].peakMs) / 1000.0
            if (gap !in 0.3..3.5 || gap < firstGap * 0.6) break
            if (pulses[end + 1].peakMs - pulses[start].peakMs > MAX_TRAIN_MS) break
            end++
        }
        val run = pulses.subList(start, end + 1)
        if (run.size < MIN_TRAIN) return null
        // A train opens with one of its strong contractions, not a small pulse just before them.
        if (run.first().amplitudeKpa < 0.6 * median(run.take(MIN_TRAIN).map { it.amplitudeKpa })) return null
        val gaps = run.zipWithNext { a, b -> (b.peakMs - a.peakMs) / 1000.0 }
        // First vs last gaps, not overlapping (with four gaps: the first two against the last two).
        val half = minOf(3, gaps.size / 2)
        val firstGaps = gaps.take(half).average()
        val lastGaps = gaps.takeLast(half).average()
        if (lastGaps < firstGaps * MIN_WIDENING) return null
        val toneAtStart = toneAt(t, tone, run.first().peakMs)
        val toneAtEnd = toneAt(t, tone, run.last().peakMs)
        if (toneAtEnd > toneAtStart + 0.05) return null
        // A tone peak in the 20 s before the first pulse (or at it), above where the train ends.
        var peakMs: Long? = null
        var peakV = Double.NEGATIVE_INFINITY
        var k = t.binarySearch(run.first().peakMs - 20_000L).let { if (it < 0) -it - 1 else it }
        while (k < t.size && t[k] <= run.first().peakMs) { if (tone[k] > peakV) { peakV = tone[k]; peakMs = t[k] }; k++ }
        if (peakMs == null || peakV < toneAtEnd + 0.2) return null
        // Not the stroking ripple carrying on: the train's first pulses stand out from the pulses just before it.
        val before = pulses.filter { it.peakMs in (run.first().peakMs - 30_000L) until (run.first().peakMs - 300L) }
        if (before.size >= MIN_TRAIN) {
            val ripple = median(before.map { it.amplitudeKpa })
            val head = median(run.take(MIN_TRAIN).map { it.amplitudeKpa })
            if (head < ripple * MIN_STAND_OUT) return null
        }
        return ExpulsionTrain(run.first().peakMs, run.last().peakMs, run.toList(), peakMs, gaps.first(), gaps.last())
    }

    private fun median(v: List<Double>): Double = v.sorted().let { s -> if (s.isEmpty()) 0.0 else if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2 }

    /**
     * The first pulses of the expulsion pattern, for the live gauge: the last three pulses (≤ 3 s old) about
     * 0.45–1.6 s apart and not speeding up, the resting floor between them not rising, and the tone well up in the
     * 20 s before (≥ 1 kPa above rest, the floor still at least half of it). The full [expulsion] check needs five.
     */
    fun expulsionStart(t: LongArray, v: DoubleArray, pulses: List<PelvicPulsePeak>, nowMs: Long): Boolean {
        if (pulses.size < 3 || t.isEmpty()) return false
        val last = pulses.takeLast(3)
        if (nowMs - last.last().peakMs > 3_000L) return false
        val g1 = (last[1].peakMs - last[0].peakMs) / 1000.0
        val g2 = (last[2].peakMs - last[1].peakMs) / 1000.0
        if (g1 !in 0.45..1.6 || g2 !in 0.45..2.0 || g2 < g1 * 0.8) return false
        val base = baseline(t, v)
        fun at(ms: Long): Double { var i = t.binarySearch(ms); if (i < 0) i = (-i - 1).coerceAtMost(t.size - 1); return base[i] }
        val floorStart = at(last[0].peakMs); val floorEnd = at(last[2].peakMs)
        if (floorEnd > floorStart + 0.05) return false
        val tone = tone(t, v)
        var peak = Double.NEGATIVE_INFINITY
        for (k in t.indices) if (t[k] in (last[0].peakMs - 20_000L)..last[0].peakMs) peak = max(peak, tone[k])
        // Riding on a high, held tone (Kegels on a flat, low tone don't count).
        return peak >= 1.0 && floorStart >= peak * 0.5
    }

    private fun toneAt(t: LongArray, tone: DoubleArray, ms: Long): Double {
        var i = t.binarySearch(ms); if (i < 0) i = (-i - 1).coerceAtMost(t.size - 1)
        return tone[i]
    }

    const val MIN_TRAIN = 5
    /** Bohlen's trains run up to about a dozen strong contractions; past this it's aftershocks (or not a climax). */
    const val MAX_TRAIN_PULSES = 20
    const val MAX_TRAIN_MS = 30_000L
    /** The last gaps must be at least this much wider than the first (a steady rhythm isn't an expulsion). */
    const val MIN_WIDENING = 1.25
    /** A train's first pulses must be at least this much bigger than a ripple running in the 30 s before it. */
    const val MIN_STAND_OUT = 1.4
}

/**
 * Live version of [PelvicSignal]: keeps the last [WINDOW_MS] of usable pressure and re-reads it every second. Pulses
 * are reported once they are [CONFIRM_MS] old (the peak needs the samples after it), so the live read is about a
 * second behind the sensor, which is far faster than the old smoothed gauge.
 */
class LivePelvicSignal(private val estimActive: (Long) -> Boolean = { false }) {
    private val t = ArrayDeque<Long>()
    private val v = ArrayDeque<Double>()
    private var lastRun = 0L
    private val pulses = ArrayDeque<PelvicPulsePeak>()
    var tone: Double? = null; private set
    var train: ExpulsionTrain? = null; private set
    /** The first pulses of an expulsion pattern are showing (see [PelvicSignal.expulsionStart]). */
    var starting: Boolean = false; private set

    fun reset() { t.clear(); v.clear(); pulses.clear(); tone = null; train = null; starting = false; lastRun = 0L }

    /** One usable sample (pressure above rest); null = not usable (preview, fault): the window restarts. */
    fun add(ms: Long, aboveKpa: Double?, noiseKpa: Double?) {
        if (aboveKpa == null) { t.clear(); v.clear(); tone = null; return }
        t.addLast(ms); v.addLast(aboveKpa)
        while (t.isNotEmpty() && ms - t.first() > WINDOW_MS) { t.removeFirst(); v.removeFirst() }
        // Tone: trailing mean of the last 3 s.
        var s = 0.0; var n = 0
        for (k in t.indices.reversed()) { if (ms - t.elementAt(k) > PelvicSignal.TONE_WINDOW_MS) break; s += v.elementAt(k); n++ }
        tone = if (n > 0) s / n else null
        if (ms - lastRun < RUN_EVERY_MS || t.size < 20) return
        lastRun = ms
        val ta = t.toLongArray(); val va = v.toDoubleArray()
        val found = PelvicSignal.pulses(ta, va, noiseKpa, estimActive).filter { ms - it.peakMs >= CONFIRM_MS }
        val known = pulses.lastOrNull()?.peakMs ?: Long.MIN_VALUE
        found.filter { it.peakMs > known + 100 }.forEach { pulses.addLast(it) }
        while (pulses.isNotEmpty() && ms - pulses.first().peakMs > WINDOW_MS) pulses.removeFirst()
        train = PelvicSignal.expulsion(ta, PelvicSignal.tone(ta, va), pulses.toList())?.takeIf { ms - it.lastPulseMs <= 15_000L }
        starting = train == null && PelvicSignal.expulsionStart(ta, va, pulses.toList(), ms)
    }

    /** Pulses confirmed in the last [ms]. */
    fun recent(nowMs: Long, ms: Long): List<PelvicPulsePeak> = pulses.filter { nowMs - it.peakMs <= ms }

    companion object {
        const val WINDOW_MS = 60_000L
        const val CONFIRM_MS = 700L
        /** How often the window is re-read (pulses then show within about a second of their peak). */
        const val RUN_EVERY_MS = 300L
    }
}

/** Synthetic 10 Hz CIVET traces shaped like Ben's recordings, for tests (never real data). */
object PelvicFixtures {
    /**
     * Rest 0, a build raising tone to [tonePeak] over [buildS], then a climax: tone falls while [pulses] pulses ride on
     * it, gaps widening from [firstGap] to [lastGap]. Returns (t, above rest) at 10 Hz and the first pulse time.
     */
    fun climax(tonePeak: Double = 3.5, buildS: Int = 60, pulses: Int = 13, firstGap: Double = 0.7, lastGap: Double = 2.8, amp: Double = 1.6): Triple<LongArray, DoubleArray, Long> {
        val gaps = (0 until pulses - 1).map { firstGap + (lastGap - firstGap) * it / (pulses - 2).coerceAtLeast(1) }
        val firstPulse = buildS * 1000L + 3_000L
        val peaks = mutableListOf(firstPulse)
        gaps.forEach { peaks += peaks.last() + (it * 1000).toLong() }
        val end = peaks.last() + 20_000L
        val n = (end / 100).toInt()
        val t = LongArray(n) { it * 100L }
        val v = DoubleArray(n) { i ->
            val ms = t[i]
            val toneV = when {
                ms < buildS * 1000L -> tonePeak * ms / (buildS * 1000.0)
                ms < firstPulse -> tonePeak
                ms < peaks.last() -> tonePeak * (1 - 0.8 * (ms - firstPulse).toDouble() / (peaks.last() - firstPulse))
                else -> tonePeak * 0.2 * max(0.0, 1 - (ms - peaks.last()) / 10_000.0)
            }
            var p = 0.0
            peaks.forEachIndexed { k, pk -> val dt = (ms - pk) / 1000.0; p += amp * (1 - 0.05 * k) * kotlin.math.exp(-dt * dt / (2 * 0.12 * 0.12)) }
            toneV + p + 0.03 * kotlin.math.sin(ms / 37.0)
        }
        return Triple(t, v, firstPulse)
    }
}
