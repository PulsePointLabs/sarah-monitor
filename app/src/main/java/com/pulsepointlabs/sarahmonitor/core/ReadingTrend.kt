package com.pulsepointlabs.sarahmonitor.core

import kotlin.math.roundToInt

/**
 * 0.51: his readings over a stretch, a few minutes at a time, so Sarah can see how a half hour went (she used to get
 * only the whole session's average, min and max: "I can't see that half hour minute by minute"). Shared by the phone
 * and the home base (the :analysis module compiles this same file). Pure; unit-tested.
 */
object ReadingTrend {
    /** One reading (about a second apart while recording). Nulls where the strap didn't give it. */
    class Sample(
        val t: Long,
        val bpm: Int?,
        val rmssd: Double? = null,
        val stress: Int? = null,
        val breaths: Double? = null,
        val motionMg: Double? = null,
        val contact: Boolean? = null
    )

    /** One stretch: heart rate (average, low, high), HRV (RMSSD), stress, breathing and movement. */
    class Bucket(
        val start: Long,
        val minutes: Int,
        val hrAvg: Int?, val hrLow: Int?, val hrHigh: Int?,
        val rmssd: Int?, val stress: Int?, val breaths: Double?, val motionMg: Int?,
        /** Share of the stretch with good strap contact and a heart rate, 0–100. */
        val coverage: Int
    )

    /** The bucket size for a stretch this long: about 30–60 rows, never finer than a minute. */
    fun bucketMinutes(spanMs: Long): Int {
        val min = spanMs / 60_000.0
        return when {
            min <= 45 -> 1
            min <= 150 -> 3
            min <= 300 -> 5
            min <= 720 -> 15
            else -> 30
        }
    }

    /**
     * [samples] (any order) from [from] to [to] in buckets of [minutes] (chosen by [bucketMinutes] when null).
     * Buckets with no heart rate at all are left out (a gap in the recording).
     */
    fun buckets(samples: List<Sample>, from: Long, to: Long, minutes: Int? = null): List<Bucket> {
        if (to <= from) return emptyList()
        val size = (minutes ?: bucketMinutes(to - from)).coerceAtLeast(1)
        val ms = size * 60_000L
        val inRange = samples.filter { it.t in from until to }
        if (inRange.isEmpty()) return emptyList()
        return inRange.groupBy { (it.t - from) / ms }.toSortedMap().mapNotNull { (i, rows) ->
            val good = rows.filter { it.bpm != null && it.bpm in 25..250 && it.contact != false }
            if (good.isEmpty()) return@mapNotNull null
            val hr = good.map { it.bpm!! }
            fun avg(v: List<Double>) = v.takeIf { it.isNotEmpty() }?.average()
            Bucket(
                start = from + i * ms, minutes = size,
                hrAvg = hr.average().roundToInt(), hrLow = hr.min(), hrHigh = hr.max(),
                rmssd = avg(good.mapNotNull { it.rmssd?.takeIf { v -> v > 0 && v < 400 } })?.roundToInt(),
                stress = avg(good.mapNotNull { it.stress?.toDouble() })?.roundToInt(),
                breaths = avg(good.mapNotNull { it.breaths?.takeIf { v -> v in 3.0..60.0 } })?.let { (it * 10).roundToInt() / 10.0 },
                motionMg = avg(good.mapNotNull { it.motionMg })?.roundToInt(),
                coverage = (100.0 * good.size / (ms / 1000.0)).roundToInt().coerceIn(0, 100)
            )
        }
    }

    /**
     * Compact rows for Sarah, one per bucket: "9:40 PM hr 70 (66-75) rmssd 40 stress 20 br 14.0 move 5". [clock]
     * formats a time. At most [maxRows] (evenly thinned past that).
     */
    fun rows(buckets: List<Bucket>, clock: (Long) -> String, maxRows: Int = 60): List<String> {
        val kept = if (buckets.size <= maxRows) buckets else {
            val step = buckets.size.toDouble() / maxRows
            (0 until maxRows).map { buckets[(it * step).toInt()] }
        }
        return kept.map { b ->
            buildString {
                append(clock(b.start)).append(" hr ").append(b.hrAvg)
                if (b.hrLow != b.hrHigh) append(" (").append(b.hrLow).append('-').append(b.hrHigh).append(')')
                b.rmssd?.let { append(" rmssd ").append(it) }
                b.stress?.let { append(" stress ").append(it) }
                b.breaths?.let { append(" br ").append(it) }
                b.motionMg?.let { append(" move ").append(it) }
                if (b.coverage < 50) append(" (partial ").append(b.coverage).append("%)")
            }
        }
    }

    /**
     * 0.54: one minute of the strap log, kept whenever the strap is on his skin, recording or not, so Sarah can look
     * back at an evening he never recorded. [seconds] = how many good readings went into it (about one a second).
     */
    class Minute(
        val t: Long, val bpm: Double, val low: Int, val high: Int,
        val rmssd: Double? = null, val stress: Double? = null, val breaths: Double? = null, val motionMg: Double? = null,
        val seconds: Int = 60
    )

    const val MINUTE_HEADER = "t,bpm,low,high,rmssd,stress,breaths,motion,seconds"

    /** One strap-log line. Pure. */
    fun minuteLine(m: Minute): String {
        fun d(v: Double?) = v?.let { (it * 10).roundToInt() / 10.0 }?.toString() ?: ""
        return "${m.t},${d(m.bpm)},${m.low},${m.high},${d(m.rmssd)},${d(m.stress)},${d(m.breaths)},${d(m.motionMg)},${m.seconds}"
    }

    /** A strap-log line back, or null (the header, a torn last line). Pure. */
    fun parseMinute(line: String): Minute? {
        val f = line.trim().split(',')
        if (f.size < 9) return null
        fun d(i: Int) = f[i].toDoubleOrNull()
        return runCatching {
            Minute(f[0].toLong(), f[1].toDouble(), f[2].toInt(), f[3].toInt(), d(4), d(5), d(6), d(7), f[8].toInt())
        }.getOrNull()
    }

    /** Strap-log minutes from [from] to [to] in buckets of [minutes] (by [bucketMinutes] when null), like [buckets]. */
    fun minuteBuckets(rows: List<Minute>, from: Long, to: Long, minutes: Int? = null): List<Bucket> {
        if (to <= from) return emptyList()
        val size = (minutes ?: bucketMinutes(to - from)).coerceAtLeast(1)
        val ms = size * 60_000L
        return rows.filter { it.t in from until to && it.seconds > 0 }.groupBy { (it.t - from) / ms }.toSortedMap().map { (i, g) ->
            val n = g.sumOf { it.seconds }.toDouble()
            fun w(pick: (Minute) -> Double?): Double? {
                val have = g.filter { pick(it) != null }
                val wn = have.sumOf { it.seconds }
                return if (wn == 0) null else have.sumOf { pick(it)!! * it.seconds } / wn
            }
            Bucket(
                start = from + i * ms, minutes = size,
                hrAvg = (g.sumOf { it.bpm * it.seconds } / n).roundToInt(), hrLow = g.minOf { it.low }, hrHigh = g.maxOf { it.high },
                rmssd = w { it.rmssd }?.roundToInt(), stress = w { it.stress }?.roundToInt(),
                breaths = w { it.breaths }?.let { (it * 10).roundToInt() / 10.0 }, motionMg = w { it.motionMg }?.roundToInt(),
                coverage = (100.0 * n / (ms / 1000.0)).roundToInt().coerceIn(0, 100)
            )
        }
    }

    /** "worn 6 h 10 min, hr avg 88 (62-131), rmssd 31, stress 24" for a day's strap-log minutes, or null. Pure. */
    fun wornSummary(rows: List<Minute>): String? {
        if (rows.isEmpty()) return null
        val b = minuteBuckets(rows, rows.minOf { it.t }, rows.maxOf { it.t } + 60_000L, Int.MAX_VALUE / 120_000).firstOrNull() ?: return null
        val min = rows.size
        val worn = if (min >= 60) "${min / 60} h" + (if (min % 60 > 0) " ${min % 60} min" else "") else "$min min"
        return buildString {
            append("worn ").append(worn).append(", hr avg ").append(b.hrAvg).append(" (").append(b.hrLow).append('-').append(b.hrHigh).append(')')
            b.rmssd?.let { append(", rmssd ").append(it) }
            b.stress?.let { append(", stress ").append(it) }
        }
    }

    /** What the row fields mean, once per answer. */
    const val KEY = "Each row: start time, heart rate average (low-high) bpm, rmssd = HRV in ms, stress 0-100, " +
        "br = breaths a minute, move = chest movement in milli-g (higher is more moving; movement isn't a problem), " +
        "partial = the strap gave readings for only part of that stretch."
}
