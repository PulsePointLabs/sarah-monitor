package com.pulsepointlabs.sarahmonitor.hrv

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 0.75.2: names the extra beats. Replaces "Irregular beat on the heart strap", which fired on any early interval,
 * including the junk a shifting strap makes.
 *
 * Beats come from the raw ECG when it's streaming (the strap's own RR intervals otherwise). A beat is early when its
 * interval is under 86% of the local normal and abruptly shorter than the one before. Then:
 *
 *  - Shape: each early beat's QRS is compared with a running template of his normal beats. A different shape or a
 *    wide complex reads as a PVC; the same narrow shape reads as a PAC.
 *  - Pause: when shape can't decide (or there's no ECG), the pause after it does. A full compensatory pause (early
 *    interval plus the next equal two normal ones) points to a PVC; a shorter reset points to a PAC.
 *  - Patterns: 2 early beats in a row is a couplet, 3 or more is a run (with its rate), and every other beat or
 *    every third beat early for 4 cycles is bigeminy or trigeminy.
 *
 * Nothing is called while the strap is off his skin, in the 5 seconds after it comes back, while he's moving hard, or
 * when the beat's size jumps far from his normal QRS (the signature of the strap shifting). Pure Kotlin; unit-tested.
 */
class EctopyDetector(private val ecgHz: Double = 130.0) {
    enum class Kind(val short: String, val long: String) { PVC("PVC", "PVCs"), PAC("PAC", "PACs"), Early("early beat", "early beats") }
    enum class Pattern { Single, Couplet, Run, Bigeminy, Trigeminy }

    data class Event(
        val t: Long, val kind: Kind, val pattern: Pattern, val beats: Int, val rateBpm: Int?, val basis: String,
        /** How many early beats of any kind in the 10 minutes up to [t], this one included. */
        val last10Min: Int
    ) {
        fun short(): String = when (pattern) {
            Pattern.Single -> kind.short
            Pattern.Couplet -> "${kind.short} couplet"
            Pattern.Run -> "Run of $beats ${kind.long}" + (rateBpm?.let { ", $it/min" } ?: "")
            Pattern.Bigeminy -> "${kind.short} bigeminy"
            Pattern.Trigeminy -> "${kind.short} trigeminy"
        }
        fun spoken(): String {
            val what = when (pattern) {
                Pattern.Single -> "A ${if (kind == Kind.Early) "early beat" else kind.short}"
                Pattern.Couplet -> "Two ${kind.long} in a row"
                Pattern.Run -> "A run of $beats ${kind.long}" + (rateBpm?.let { " at $it a minute" } ?: "")
                Pattern.Bigeminy -> "Bigeminy: every other beat is a ${kind.short}"
                Pattern.Trigeminy -> "Trigeminy: every third beat is a ${kind.short}"
            }
            val burden = if (last10Min > 1) " That's $last10Min early beats in the last 10 minutes." else ""
            return "$what.$burden"
        }
    }

    private class Beat(val t: Long, var rr: Int?, val seg: DoubleArray?, val amp: Double?, val wander: Double? = null, val jitter: Double? = null) {
        var early = false; var kind: Kind? = null; var reported = false; var basis = ""
        /** Early but not clean (strap shifting, moving): never named, never learned from. */
        var noisy = false
        /** Looked at once the beat after it was in (early or not). */
        var judged = false
    }

    // ---- inputs -------------------------------------------------------------------------------------------

    private var contactOk = false
    private var contactSince = 0L
    private var movingHard = false
    private var lastEcgMs = 0L

    fun onContact(ms: Long, contact: Boolean?) {
        val ok = contact != false
        if (ok && !contactOk) contactSince = ms
        if (!ok) { beats.clear(); pending.clear() }
        contactOk = ok
    }

    /** "Still", "Light", "Active", "Walking", "Vigorous" from the body-motion reader. */
    fun onActivity(activity: String?) { movingHard = activity == "Active" || activity == "Walking" || activity == "Vigorous" }

    private val qrs = QrsFinder(ecgHz)
    private val ecgT = LongArray(ECG_KEEP); private val ecgV = DoubleArray(ECG_KEEP); private var ecgN = 0; private var ecgHead = 0

    fun onEcg(ms: Long, microvolts: Int) {
        if (lastEcgMs > 0 && ms - lastEcgMs > 1_000L) { qrs.reset(); beats.clear() }
        lastEcgMs = ms
        val i = (ecgHead + ecgN) % ECG_KEEP
        ecgT[i] = ms; ecgV[i] = microvolts.toDouble()
        if (ecgN < ECG_KEEP) ecgN++ else ecgHead = (ecgHead + 1) % ECG_KEEP
        qrs.add(ms, microvolts)?.let { pending += it }
    }

    private var rrCursor = 0L
    /** The strap's RR intervals, used only while the ECG isn't streaming. */
    fun onRr(ms: Long, intervals: List<Int>) {
        if (ecgFresh(ms)) return
        if (rrCursor == 0L || abs(ms - rrCursor) > 2_500L) rrCursor = ms - intervals.sum()
        for (rr in intervals) { rrCursor += rr; addBeat(Beat(rrCursor, rr, null, null)) }
    }

    private fun ecgFresh(now: Long) = lastEcgMs > 0 && now - lastEcgMs < 3_000L

    // ---- beats -------------------------------------------------------------------------------------------

    private val pending = ArrayList<Long>()
    private val beats = ArrayList<Beat>()
    private val template = DoubleArray(SEG)
    private var templateN = 0
    private var templateAmp = 0.0
    private var templateWidth = 0.0
    private var templateJitter = 0.0
    private val recent = ArrayDeque<Long>()
    private var lastPatternAt = 0L

    /** Call about once a second. Returns what it named since the last call. */
    fun poll(now: Long): List<Event> {
        // ECG beats are cut out once 300 ms of signal after them has arrived.
        val ready = pending.filter { lastEcgMs - it >= 300L }
        pending.removeAll(ready.toSet())
        for (t in ready) {
            val prev = beats.lastOrNull()
            // A wide PVC's T wave is not a second beat: nothing closer than 300 ms (200 a minute) counts.
            if (prev != null && t - prev.t < REFRACTORY_MS) continue
            val seg = segment(t)
            addBeat(Beat(t, prev?.let { (t - it.t).toInt() }, seg?.first, seg?.second, wander(t), jitter(t)))
        }
        return classify(now)
    }

    private fun addBeat(b: Beat) {
        if (b.rr != null && (b.rr!! < 240 || b.rr!! > 2_200)) b.rr = null
        beats += b
        while (beats.size > 40) beats.removeAt(0)
    }

    private fun normalRr(upTo: Int): Double? {
        val ok = (maxOf(1, upTo - 12) until upTo).mapNotNull { i -> beats[i].takeIf { !it.early && !it.noisy }?.rr }
        if (ok.size < 5) return null
        return ok.sorted()[ok.size / 2].toDouble()
    }

    private fun classify(now: Long): List<Event> {
        val out = ArrayList<Event>()
        // A beat is judged once the one after it is in (the pause after it decides between PAC and PVC).
        for (i in 1 until beats.size - 1) {
            val b = beats[i]
            if (b.judged) continue
            b.judged = true
            val rr = b.rr ?: continue
            val prevRr = beats[i - 1].rr ?: continue
            val normal = normalRr(i) ?: continue
            if (!(rr < PREMATURE * normal && rr < PREMATURE_PREV * prevRr) && !(beats[i - 1].early && rr < PREMATURE * normal)) continue
            // The beat before must look like his normal beat (or be part of the same run): muscle noise and a
            // shifting strap make every beat look different.
            val before = beats[i - 1]
            if (!clean(b) || !(before.early || looksNormal(before))) { b.noisy = true; continue }
            val shape = shapeKind(b)
            // Inside a run, a normal-shaped beat only counts when it's clearly fast: otherwise it's his rate speeding up.
            val firstOfRun = rr < PREMATURE * normal && rr < PREMATURE_PREV * prevRr
            if (!firstOfRun && shape != Kind.PVC && rr >= 0.75 * normal) continue
            b.early = true
            val next = beats[i + 1].rr
            val pause = next?.let { n ->
                val sum = rr + n
                when {
                    abs(sum - 2 * normal) <= COMP_TOL * 2 * normal -> Kind.PVC
                    sum < (1 - COMP_TOL) * 2 * normal && n < 1.25 * normal -> Kind.PAC
                    else -> null
                }
            }
            // With the ECG in hand, a PVC must look like one: a normal-shaped beat isn't called a PVC from its pause.
            b.kind = shape ?: (if (b.seg != null && pause == Kind.PVC) Kind.Early else pause) ?: Kind.Early
            b.basis = when { shape != null -> "ECG shape"; pause != null -> "the pause after it"; else -> "timing only" }
        }
        for (b in beats) if (b.early && b.kind != null && !b.reported) {
            // Wait for the next beat to know if it's part of a couplet or run.
            val idx = beats.indexOf(b)
            val after = beats.getOrNull(idx + 1)
            if (after == null || !after.judged) continue
            if (after.early) continue // reported with the chain's last beat
            if (!looksNormal(after) && after.seg != null) { b.reported = true; continue }
            // b is the last early beat of a chain: walk back.
            var start = idx
            while (start > 0 && beats[start - 1].early && !beats[start - 1].reported) start--
            val chain = beats.subList(start, idx + 1).toList()
            chain.forEach { it.reported = true }
            // A real couplet or run is regular and the same shape beat to beat; noise is neither.
            if (chain.size >= 2 && !organizedRun(chain)) continue
            chain.forEach { recent.addLast(it.t) }
            while (recent.isNotEmpty() && b.t - recent.first() > 600_000L) recent.removeFirst()
            val kind = chain.groupingBy { it.kind!! }.eachCount().maxByOrNull { (k, n) -> n * 10 + if (k == Kind.PVC) 1 else 0 }!!.key
            val pattern = when (chain.size) { 1 -> Pattern.Single; 2 -> Pattern.Couplet; else -> Pattern.Run }
            val rate = if (chain.size >= 3) chain.mapNotNull { it.rr }.average().takeIf { !it.isNaN() }?.let { (60_000 / it).toInt() } else null
            val basis = chain.first().basis
            val ev = Event(chain.first().t, kind, pattern, chain.size, rate, basis, recent.size)
            val bigTri = if (pattern == Pattern.Single) cyclePattern(idx) else null
            if (bigTri != null && b.t - lastPatternAt > 60_000L) { lastPatternAt = b.t; out += ev.copy(pattern = bigTri) }
            else out += ev
        }
        // Learn the normal QRS from beats that are clearly normal.
        for (i in 1 until beats.size - 1) {
            val b = beats[i]; val seg = b.seg ?: continue
            if (b.early || b.noisy || beats[i + 1].early || beats[i + 1].noisy || b.kind != null) continue
            if (b.reported) continue
            b.reported = true
            learn(seg, b.amp!!)
            b.jitter?.let { templateJitter = if (templateJitter == 0.0) it else templateJitter + (it - templateJitter) / 32 }
        }
        return out
    }

    private fun organizedRun(chain: List<Beat>): Boolean {
        val rrs = chain.mapNotNull { it.rr }.drop(1)
        if (rrs.size >= 2) {
            val m = rrs.average(); val sd = sqrt(rrs.sumOf { (it - m) * (it - m) } / rrs.size)
            if (sd / m > 0.15) return false
        }
        val segs = chain.mapNotNull { it.seg }
        if (segs.size == chain.size) for (k in 1 until segs.size) if (corr(segs[k], segs[k - 1]) < 0.75) return false
        val amps = chain.mapNotNull { it.amp }
        if (templateAmp > 0 && amps.any { it > 2.2 * templateAmp }) return false
        return true
    }

    /** Every other (or every third) beat early for the last 4 cycles. */
    private fun cyclePattern(lastEarly: Int): Pattern? {
        for ((step, p) in listOf(2 to Pattern.Bigeminy, 3 to Pattern.Trigeminy)) {
            var ok = true
            for (c in 0 until 4) {
                val i = lastEarly - c * step
                if (i < 0 || !beats[i].early) { ok = false; break }
                for (k in 1 until step) if (beats.getOrNull(i - k)?.early != false) { ok = false; break }
            }
            if (ok) return p
        }
        return null
    }

    /** Strap on (and settled), not moving hard, and the beat's size within reach of his usual QRS. */
    private fun clean(b: Beat): Boolean {
        if (!contactOk || b.t - contactSince < SETTLE_MS || movingHard) return false
        val amp = b.amp ?: return true
        if (templateN < 8) return false
        return amp in templateAmp * 0.35..templateAmp * 3.0
    }

    /** A beat whose shape matches his learned normal one (true when there's no ECG to judge by). */
    private fun looksNormal(b: Beat): Boolean {
        val seg = b.seg ?: return b.amp == null
        if (templateN < 8) return false
        // Muscle noise: the flat stretch before a normal beat jitters far more than usual. (Judged on the normal
        // beats around an early one: before an early beat that stretch holds the last beat's T wave.)
        val quiet = b.jitter == null || templateJitter <= 0.0 || b.jitter <= 2.5 * maxOf(templateJitter, 4.0)
        return corr(seg, template) >= 0.85 && (b.wander ?: 0.0) < 1.2 * templateAmp && quiet
    }

    /** Mean size of the sample-to-sample bend from 480 to 120 ms before the beat (muscle noise), in µV. */
    private fun jitter(t: Long): Double? {
        val xs = ArrayList<Double>()
        for (j in 0 until ecgN) { val i = (ecgHead + j) % ECG_KEEP; if (ecgT[i] in (t - 480)..(t - 120)) xs += ecgV[i] }
        if (xs.size < 20) return null
        return (2 until xs.size).sumOf { abs(xs[it] - 2 * xs[it - 1] + xs[it - 2]) } / (xs.size - 2)
    }

    /** How far the baseline swings (a 70 ms moving average) from 700 ms before the beat to 300 ms after, in µV. */
    private fun wander(t: Long): Double? {
        val xs = ArrayList<Double>()
        for (j in 0 until ecgN) { val i = (ecgHead + j) % ECG_KEEP; if (ecgT[i] in (t - 700)..(t + 300)) xs += ecgV[i] }
        if (xs.size < 40) return null
        val k = 9
        val avg = (0..xs.size - k).map { a -> (a until a + k).sumOf { xs[it] } / k }
        return avg.max() - avg.min()
    }

    /** PVC if the shape is clearly different or wide, PAC if it matches his normal narrow QRS, null if unsure. */
    private fun shapeKind(b: Beat): Kind? {
        val seg = b.seg ?: return null
        if (templateN < 8) return null
        val r = corr(seg, template)
        val w = width(seg)
        return when {
            r < 0.6 || w > templateWidth * 1.45 -> Kind.PVC
            r >= 0.85 && w <= templateWidth * 1.25 -> Kind.PAC
            else -> null
        }
    }

    private fun learn(seg: DoubleArray, amp: Double) {
        if (templateN >= 8 && corr(seg, template) < 0.8) return
        val a = if (templateN < 16) 1.0 / (templateN + 1) else 1.0 / 16
        for (k in 0 until SEG) template[k] += a * (seg[k] - template[k])
        templateAmp += a * (amp - templateAmp)
        templateWidth += a * (width(seg) - templateWidth)
        templateN++
    }

    /** About 230 ms of ECG around the beat, centered on its biggest swing, baseline removed and scaled to its size. */
    private fun segment(t: Long): Pair<DoubleArray, Double>? {
        if (ecgN < SEG + 20) return null
        // find sample nearest t
        var idx = -1
        for (j in ecgN - 1 downTo 0) { if (ecgT[(ecgHead + j) % ECG_KEEP] <= t) { idx = j; break } }
        if (idx < 0) return null
        val search = (0.05 * ecgHz).toInt()
        var peak = idx; var best = -1.0
        val base = med((maxOf(0, idx - (0.25 * ecgHz).toInt()) until maxOf(1, idx - (0.12 * ecgHz).toInt())).map { ecgV[(ecgHead + it) % ECG_KEEP] })
        for (j in maxOf(0, idx - search)..minOf(ecgN - 1, idx + search)) {
            val v = abs(ecgV[(ecgHead + j) % ECG_KEEP] - base)
            if (v > best) { best = v; peak = j }
        }
        val from = peak - SEG / 2
        if (from < 0 || from + SEG > ecgN) return null
        val seg = DoubleArray(SEG) { ecgV[(ecgHead + from + it) % ECG_KEEP] - base }
        val amp = seg.maxOf { abs(it) }
        if (amp < 50.0) return null
        for (k in 0 until SEG) seg[k] /= amp
        return seg to amp
    }

    private fun width(seg: DoubleArray): Double = seg.count { abs(it) > 0.3 }.toDouble()

    // ---- small helpers ------------------------------------------------------------------------------------

    companion object {
        const val PREMATURE = 0.86
        const val PREMATURE_PREV = 0.88
        const val COMP_TOL = 0.10
        const val SETTLE_MS = 5_000L
        const val REFRACTORY_MS = 300L
        const val SEG = 30
        private const val ECG_KEEP = 130 * 12

        fun corr(a: DoubleArray, b: DoubleArray): Double {
            val ma = a.average(); val mb = b.average()
            var num = 0.0; var da = 0.0; var db = 0.0
            for (i in a.indices) { val x = a[i] - ma; val y = b[i] - mb; num += x * y; da += x * x; db += y * y }
            return if (da == 0.0 || db == 0.0) 0.0 else num / sqrt(da * db)
        }

        private fun med(v: List<Double>): Double = if (v.isEmpty()) 0.0 else v.sorted()[v.size / 2]
    }
}

/** R-wave finder for the ectopy detector: slope energy with an adaptive threshold (as the safety watch's). */
internal class QrsFinder(hz: Double) {
    private var prev1 = 0; private var prev2 = 0; private var n = 0
    private val win = DoubleArray(maxOf(4, (hz * 0.08).toInt())); private var wi = 0; private var wsum = 0.0
    private var peakLevel = 0.0; private var noiseLevel = 0.0
    private var lastBeat: Long? = null
    private var rising = false; private var bestVal = 0.0; private var bestMs = 0L
    private val learn = hz.toInt()

    fun add(ms: Long, uv: Int): Long? {
        val slope = (uv - prev2).toDouble()
        prev2 = prev1; prev1 = uv; n++
        if (n < 3) return null
        val e = slope * slope
        wsum += e - win[wi]; win[wi] = e; wi = (wi + 1) % win.size
        val energy = wsum / win.size
        if (n < learn) { peakLevel = maxOf(peakLevel, energy); noiseLevel = peakLevel * 0.1; return null }
        val threshold = noiseLevel + 0.3 * (peakLevel - noiseLevel)
        var beat: Long? = null
        if (energy > threshold && lastBeat.let { it == null || ms - it > 200L }) {
            if (!rising || energy > bestVal) { bestVal = energy; bestMs = ms }
            rising = true
        } else if (rising) {
            rising = false
            beat = bestMs; lastBeat = bestMs
            peakLevel = 0.875 * peakLevel + 0.125 * bestVal
        } else {
            noiseLevel = 0.995 * noiseLevel + 0.005 * energy
        }
        peakLevel *= 0.9995
        return beat
    }

    fun reset() { prev1 = 0; prev2 = 0; n = 0; win.fill(0.0); wi = 0; wsum = 0.0; peakLevel = 0.0; noiseLevel = 0.0; lastBeat = null; rising = false }
}
