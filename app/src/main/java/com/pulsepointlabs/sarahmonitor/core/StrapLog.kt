package com.pulsepointlabs.sarahmonitor.core

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 0.54: a quiet minute-by-minute log of the strap whenever it's on his skin, recording or not: heart rate (average,
 * low, high), HRV, stress, breathing and movement. Before this only recordings kept readings, so an evening he wore
 * the strap without recording was gone and Sarah couldn't look back at it. One short line a minute, one file a day
 * (strap/2026-12-07.csv), kept [KEEP_DAYS] on the phone; the home base keeps them all. Off-skin readings never count.
 */
object StrapLog {
    const val KEEP_DAYS = 180L
    private var dir: File? = null
    private val zone: ZoneId get() = ZoneId.systemDefault()

    // The minute being filled.
    private var minuteStart = -1L
    private var n = 0
    private var bpmSum = 0.0; private var low = Int.MAX_VALUE; private var high = Int.MIN_VALUE
    private val rmssd = Acc(); private val stress = Acc(); private val breaths = Acc(); private val motion = Acc()

    private class Acc {
        var sum = 0.0; var n = 0
        fun add(v: Double?) { if (v != null && v.isFinite()) { sum += v; n++ } }
        fun avg() = if (n == 0) null else sum / n
        fun clear() { sum = 0.0; n = 0 }
    }

    fun init(context: Context) {
        dir = File(context.filesDir, "strap").apply { mkdirs() }
        runCatching { prune(System.currentTimeMillis()) }
    }

    fun folder(): File? = dir

    /** One reading off the strap. Off the skin, or a heart rate that can't be real, is left out. */
    @Synchronized
    fun add(t: Long, bpm: Int?, contact: Boolean?, rmssdMs: Double?, stressScore: Int?, breathsPerMin: Double?, motionMg: Double?) {
        val m = t - Math.floorMod(t, 60_000L)
        if (m != minuteStart) { write(); minuteStart = m }
        if (bpm == null || bpm !in 25..250 || contact == false) return
        n++; bpmSum += bpm; low = minOf(low, bpm); high = maxOf(high, bpm)
        rmssd.add(rmssdMs?.takeIf { it > 0 && it < 400 }); stress.add(stressScore?.toDouble())
        breaths.add(breathsPerMin?.takeIf { it in 3.0..60.0 }); motion.add(motionMg)
    }

    /** The minute being filled, so far (so "right now" is in a look back), or null. */
    @Synchronized
    private fun pending(): ReadingTrend.Minute? =
        if (n == 0 || minuteStart < 0) null
        else ReadingTrend.Minute(minuteStart, bpmSum / n, low, high, rmssd.avg(), stress.avg(), breaths.avg(), motion.avg(), n.coerceAtMost(60))

    /** Writes the minute just finished (nothing when the strap gave nothing good in it). */
    @Synchronized
    fun write() {
        val m = pending()
        n = 0; bpmSum = 0.0; low = Int.MAX_VALUE; high = Int.MIN_VALUE
        rmssd.clear(); stress.clear(); breaths.clear(); motion.clear()
        val d = dir ?: return
        m ?: return
        runCatching {
            val f = File(d, fileName(m.t))
            if (!f.exists()) f.writeText(ReadingTrend.MINUTE_HEADER + "\n")
            f.appendText(ReadingTrend.minuteLine(m) + "\n")
        }
    }

    fun fileName(t: Long): String = Instant.ofEpochMilli(t).atZone(zone).toLocalDate().toString() + ".csv"

    /** Every minute logged from [from] to [to], plus the one being filled. */
    fun read(from: Long, to: Long): List<ReadingTrend.Minute> {
        val d = dir ?: return emptyList()
        val out = mutableListOf<ReadingTrend.Minute>()
        var day = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
        val last = Instant.ofEpochMilli(to).atZone(zone).toLocalDate()
        while (!day.isAfter(last)) {
            File(d, "$day.csv").takeIf { it.exists() }?.let { f ->
                runCatching { f.useLines { ls -> ls.mapNotNull(ReadingTrend::parseMinute).filter { it.t in from..to }.forEach { out += it } } }
            }
            day = day.plusDays(1)
        }
        pending()?.takeIf { it.t in from..to && out.none { o -> o.t == it.t } }?.let { out += it }
        return out.sortedBy { it.t }
    }

    private fun prune(now: Long) {
        val oldest = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().minusDays(KEEP_DAYS)
        dir?.listFiles()?.forEach { f ->
            val day = runCatching { LocalDate.parse(f.name.removeSuffix(".csv")) }.getOrNull() ?: return@forEach
            if (day.isBefore(oldest)) f.delete()
        }
    }
}
