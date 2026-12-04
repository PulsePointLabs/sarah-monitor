package com.pulsepointlabs.sarahhome

import com.pulsepointlabs.sarahmonitor.core.EdrEstimator
import com.pulsepointlabs.sarahmonitor.hrv.HrvCalculator
import com.pulsepointlabs.sarahmonitor.hrv.RrSampleEntity
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import kotlin.math.roundToInt

/** CSV as the phone writes it: a header row, then one row per sample; an empty cell is "no value". */
object Csv {
    fun read(f: File): Pair<List<String>, List<List<String>>> {
        if (!f.exists()) return emptyList<String>() to emptyList()
        val lines = GZIPInputStream(f.inputStream()).bufferedReader().readLines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return emptyList<String>() to emptyList()
        return lines.first().split(',') to lines.drop(1).map { split(it) }
    }

    /** Splits one row; quoted cells (text with commas) are unquoted. */
    fun split(line: String): List<String> {
        if ('"' !in line) return line.split(',')
        val out = mutableListOf<String>(); val cur = StringBuilder(); var q = false; var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                q && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { cur.append('"'); i++ }
                c == '"' -> q = !q
                c == ',' && !q -> { out += cur.toString(); cur.clear() }
                else -> cur.append(c)
            }
            i++
        }
        out += cur.toString()
        return out
    }

    class Table(val header: List<String>, val rows: List<List<String>>) {
        private val at = header.withIndex().associate { it.value to it.index }
        fun d(r: List<String>, col: String): Double? = at[col]?.let { r.getOrNull(it) }?.takeIf { it.isNotEmpty() && it != "null" }?.toDoubleOrNull()
        fun l(r: List<String>, col: String): Long? = at[col]?.let { r.getOrNull(it) }?.takeIf { it.isNotEmpty() }?.toLongOrNull()
        fun s(r: List<String>, col: String): String? = at[col]?.let { r.getOrNull(it) }?.takeIf { it.isNotEmpty() && it != "null" }
        fun b(r: List<String>, col: String): Boolean? = s(r, col)?.let { it == "true" || it == "1" }
    }

    fun table(f: File): Table = read(f).let { Table(it.first, it.second) }
}

/**
 * Raw ECG as the phone sends it: chunk after chunk of [startMs i64][endMs i64][sampleCount i32][bytes i32][data], all
 * little-endian, where data is the app's own chunk format (per sample: int32 ms offset from startMs, int32 microvolts).
 */
object EcgFile {
    fun forEachSample(f: File, each: (Long, Int) -> Unit) {
        if (!f.exists()) return
        DataInputStream(GZIPInputStream(f.inputStream()).buffered()).use { inp ->
            val head = ByteArray(24)
            while (true) {
                try { inp.readFully(head) } catch (_: EOFException) { break }
                val h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
                val start = h.long; h.long; h.int; val len = h.int
                val data = ByteArray(len); inp.readFully(data)
                val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                repeat(len / 8) { each(start + b.int, b.int) }
            }
        }
    }
}

/**
 * What the home base works out for each session when it arrives, with the same code the phone runs (the :analysis
 * module compiles the app's own source files): whole-session HRV from every RR interval, breathing re-read from the
 * raw ECG with today's method (so a fix like 0.43.1's reaches old sessions too), and the time series for the web
 * pages, thinned to at most [POINTS] points.
 */
object Analysis {
    const val POINTS = 2_000

    fun run(folder: File, version: String): JSONObject {
        val session = File(folder, "session.json").takeIf { it.exists() }?.let { JSONObject(it.readText()) } ?: JSONObject()
        val start = session.optLong("startTimeMs", 0L)
        val hr = Csv.table(File(folder, "hr.csv.gz"))
        val rr = Csv.table(File(folder, "rr.csv.gz"))
        val pelvic = Csv.table(File(folder, "pelvic.csv.gz"))

        // Heart rate rows, one a second or so.
        val t = hr.rows.mapNotNull { hr.l(it, "timestampMs") }.toLongArray()
        fun col(name: String) = hr.rows.map { hr.d(it, name) }
        val bpm = col("bpm"); val stress = col("stress"); val breaths = col("breathsPerMin")

        // Breathing re-read from the raw ECG, sampled at each heart-rate row.
        val reRead = arrayOfNulls<Double>(t.size)
        val ecg = File(folder, "ecg.bin.gz")
        var ecgSeen = false
        if (ecg.exists() && t.isNotEmpty()) {
            val e = EdrEstimator()
            var i = 0; var last = Long.MIN_VALUE
            EcgFile.forEachSample(ecg) { ms, uv ->
                ecgSeen = true
                if (last != Long.MIN_VALUE && ms - last > 3_000L) e.reset() // a dropout: start fresh, like the live read
                last = ms
                e.add(ms, uv)
                while (i < t.size && t[i] <= ms) { reRead[i] = e.latest?.perMin?.takeIf { ms - t[i] < 2_000L }; i++ }
            }
        }

        // Whole-session HRV from every RR interval (the same calculator the phone uses).
        val rrSamples = rr.rows.mapIndexedNotNull { i, r ->
            val ts = rr.l(r, "timestampMs") ?: return@mapIndexedNotNull null
            val raw = rr.d(r, "rawMs")?.toInt() ?: return@mapIndexedNotNull null
            val clean = rr.d(r, "cleanMs")?.toInt()
            RrSampleEntity("rr$i", session.optString("id"), ts, ts - start, raw, clean, clean != null, rr.s(r, "rejectionReason"),
                rr.b(r, "artifact") ?: false, rr.b(r, "accepted") ?: (clean != null))
        }
        val hrv = if (rrSamples.isNotEmpty()) HrvCalculator.calculate(rrSamples, t.size, elapsedMs = rrSamples.last().timestampMs - start) else null

        val gapMs = if (t.size > 1) ((t.last() - t.first()) / (t.size - 1)).coerceIn(250L, 5_000L) else 1_000L
        val report = JSONObject()
            .put("analysisVersion", version)
            .put("hr", JSONObject().put("avg", avg(bpm)).put("min", bpm.filterNotNull().minOrNull()).put("max", bpm.filterNotNull().maxOrNull()))
            .put("hrv", hrv?.let { h -> JSONObject().put("rmssd", r1(h.rmssdMs)).put("sdnn", r1(h.sdnnMs)).put("pnn50", r1(h.pnn50Percent))
                .put("quality", h.quality).put("coveragePct", r1(h.rrCoveragePercent)).put("ectopic", h.ectopicCount) })
            .put("stress", stress.filterNotNull().takeIf { it.isNotEmpty() }?.let { s ->
                JSONObject().put("avg", avg(stress)).put("max", s.max().roundToInt())
                    .put("minutesElevated", r1(s.count { it >= 50 } * gapMs / 60_000.0)) })
            .put("breathing", if (!ecgSeen && breaths.all { it == null }) null else JSONObject()
                .put("recordedAvg", avg(breaths))
                .put("reReadAvg", avg(reRead.toList()))
                .put("reReadCoveragePct", if (t.isEmpty()) null else r1(reRead.count { it != null } * 100.0 / t.size))
                .put("note", if (ecgSeen) "Re-read from the raw ECG on the home base with the current method." else "No raw ECG in this session, so nothing to re-read."))

        // Series for the web pages, thinned to POINTS buckets (average in each; a bucket with no value stays empty).
        val pelvicT = pelvic.rows.mapNotNull { pelvic.l(it, "timestampMs") }.toLongArray()
        val pelvicV = pelvic.rows.map { r -> pelvic.d(r, "aboveRestKpa")?.let { it * 7.50062 } } // kPa above rest -> mmHg
        val series = JSONObject()
        if (t.isNotEmpty()) {
            val buckets = bucketEdges(t.first(), t.last(), POINTS)
            series.put("t", JSONArray(buckets.map { it }))
            fun thin(ts: LongArray, v: List<Double?>) = JSONArray(bucket(ts, v, buckets).map { it?.let { x -> r1(x) } ?: JSONObject.NULL })
            series.put("hr", thin(t, bpm)).put("rmssd", thin(t, col("rmssdMs"))).put("sdnn", thin(t, col("sdnnMs")))
                .put("stress", thin(t, stress)).put("load", thin(t, col("load"))).put("breaths", thin(t, breaths))
                .put("breathsReRead", thin(t, reRead.toList())).put("motion", thin(t, col("motionMg")))
            if (pelvicT.isNotEmpty()) series.put("pelvic", thin(pelvicT, pelvicV))
        }
        File(folder, "report.json").writeText(report.toString(2))
        File(folder, "series.json").writeText(series.toString())
        return report
    }

    /** [n] evenly spaced bucket start times from [from] to [to]. */
    fun bucketEdges(from: Long, to: Long, n: Int): List<Long> {
        val span = (to - from).coerceAtLeast(1)
        val count = minOf(n.toLong(), span / 1_000L + 1).toInt().coerceAtLeast(1)
        return (0 until count).map { from + span * it / count }
    }

    /** The average of [v] within each bucket (a bucket runs from its edge to the next). Pure; unit-tested. */
    fun bucket(ts: LongArray, v: List<Double?>, edges: List<Long>): List<Double?> {
        val sum = DoubleArray(edges.size); val n = IntArray(edges.size)
        var b = 0
        for (i in ts.indices) {
            val x = v.getOrNull(i) ?: continue
            if (x.isNaN()) continue
            if (ts[i] < edges.first()) continue
            while (b + 1 < edges.size && ts[i] >= edges[b + 1]) b++
            sum[b] += x; n[b]++
        }
        return edges.indices.map { if (n[it] == 0) null else sum[it] / n[it] }
    }

    private fun avg(v: List<Double?>): Double? = v.filterNotNull().filter { !it.isNaN() }.takeIf { it.isNotEmpty() }?.average()?.let { r1(it) }
    private fun r1(v: Double?): Double? = v?.takeIf { !it.isNaN() }?.let { (it * 10).roundToInt() / 10.0 }
}
