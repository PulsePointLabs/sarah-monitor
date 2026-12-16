package com.pulsepointlabs.sarahmonitor.vitals

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 0.76.4: the scale's other measurements for weigh-ins that only came with weight and body fat.
 *
 * VeSync passes only weight and body fat to Health Connect, but the scale works out everything else (BMI, lean,
 * muscle, water, bone, visceral and subcutaneous fat, protein, BMR, metabolic age) from those two, his height, and
 * his age. So each measurement is a fixed function of weight, fat and time: a straight-line fit on weight, fat %,
 * weight × fat % and years elapsed reproduces the scale's own numbers to within its rounding (checked on held-out
 * weigh-ins). The fit is learned at run time from his own complete weigh-ins (a VeSync export), never stored in code.
 * Needs [MIN_FULL] complete weigh-ins; until then nothing is worked out. Worked-out readings are marked and replaced
 * by the scale's real numbers if an export brings them later.
 */
object BodyMath {
    const val MIN_FULL = 20
    private const val YEAR_MS = 3.15576e10

    /** One measurement: how to read it from an entry, and how to write it back, rounded like the scale. */
    private class Metric(val get: (BodyEntry) -> Number?, val set: (BodyEntry, Double) -> BodyEntry)

    private fun r1(v: Double) = (v * 10).roundToInt() / 10.0
    private fun r2(v: Double) = (v * 100).roundToInt() / 100.0

    private val metrics = listOf(
        Metric({ it.bmi }) { e, v -> e.copy(bmi = r1(v)) },
        Metric({ it.leanMassKg }) { e, v -> e.copy(leanMassKg = r2(v)) },
        Metric({ it.muscleMassKg }) { e, v -> e.copy(muscleMassKg = r2(v)) },
        Metric({ it.skeletalMusclePct }) { e, v -> e.copy(skeletalMusclePct = r1(v)) },
        Metric({ it.bodyWaterPct }) { e, v -> e.copy(bodyWaterPct = r1(v)) },
        Metric({ it.boneMassKg }) { e, v -> e.copy(boneMassKg = r2(v)) },
        Metric({ it.visceralFat }) { e, v -> e.copy(visceralFat = v.roundToInt()) },
        Metric({ it.subcutaneousFatPct }) { e, v -> e.copy(subcutaneousFatPct = r1(v)) },
        Metric({ it.proteinPct }) { e, v -> e.copy(proteinPct = r1(v)) },
        Metric({ it.bmrKcal }) { e, v -> e.copy(bmrKcal = v.roundToInt()) },
        Metric({ it.metabolicAge }) { e, v -> e.copy(metabolicAge = v.roundToInt()) },
    )

    /** Complete weigh-ins the scale itself measured fully (not Sarah's own Bluetooth math, not worked out). */
    private fun teacher(e: BodyEntry) = !e.worked && e.bodyFatPct != null && e.bodyWaterPct != null && !e.source.startsWith("Etekcity ESF-551")

    private fun features(e: BodyEntry, t0: Long): DoubleArray {
        val f = e.bodyFatPct ?: 0.0
        return doubleArrayOf(e.weightKg, f, e.weightKg * f, (e.timestampMs - t0) / YEAR_MS, 1.0)
    }

    /** Least squares through the normal equations (5 unknowns), solved with partial pivoting. Null if singular. */
    internal fun fit(xs: List<DoubleArray>, ys: List<Double>): DoubleArray? {
        val n = xs.first().size
        val a = Array(n) { DoubleArray(n + 1) }
        xs.forEachIndexed { k, x -> for (i in 0 until n) { for (j in 0 until n) a[i][j] += x[i] * x[j]; a[i][n] += x[i] * ys[k] } }
        for (c in 0 until n) {
            val p = (c until n).maxByOrNull { abs(a[it][c]) }!!
            if (abs(a[p][c]) < 1e-9) return null
            val tmp = a[c]; a[c] = a[p]; a[p] = tmp
            for (r in 0 until n) if (r != c) { val m = a[r][c] / a[c][c]; for (j in c..n) a[r][j] -= m * a[c][j] }
        }
        return DoubleArray(n) { a[it][n] / a[it][it] }
    }

    fun complete(items: List<BodyEntry>): List<BodyEntry> {
        val full = items.filter(::teacher)
        if (full.size < MIN_FULL) return items
        val needs = items.filter { it.bodyFatPct != null && (it.worked || it.bodyWaterPct == null) }
        if (needs.isEmpty()) return items
        val t0 = full.minOf { it.timestampMs }
        // Only inside (or close to) what the scale has measured: a fit says nothing far outside it.
        val wLo = full.minOf { it.weightKg } * 0.9; val wHi = full.maxOf { it.weightKg } * 1.1
        val fLo = full.minOf { it.bodyFatPct!! } - 5; val fHi = full.maxOf { it.bodyFatPct!! } + 5
        val coeffs = metrics.map { m ->
            val rows = full.filter { m.get(it) != null }
            if (rows.size < MIN_FULL) null else fit(rows.map { features(it, t0) }, rows.map { m.get(it)!!.toDouble() })
        }
        return items.map { e ->
            if (e !in needs || e.weightKg !in wLo..wHi || e.bodyFatPct!! !in fLo..fHi) return@map e
            val x = features(e, t0)
            var out = e
            metrics.forEachIndexed { i, m ->
                val c = coeffs[i] ?: return@forEachIndexed
                if (!e.worked && m.get(e) != null) return@forEachIndexed
                out = m.set(out, x.indices.sumOf { x[it] * c[it] })
            }
            if (out == e) e else out.copy(worked = true)
        }
    }

}
