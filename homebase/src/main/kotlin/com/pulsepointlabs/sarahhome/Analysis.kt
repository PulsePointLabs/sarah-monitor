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

/** Raw accelerometer as the phone sends it: the same chunk framing as ECG; per sample int32 ms offset, x/y/z int16 milli-g. */
object AccFile {
    fun read(f: File): ChestBreathing.Acc? {
        if (!f.exists()) return null
        val t = ArrayList<Long>(); val x = ArrayList<Double>(); val y = ArrayList<Double>(); val z = ArrayList<Double>()
        DataInputStream(GZIPInputStream(f.inputStream()).buffered()).use { inp ->
            val head = ByteArray(24)
            while (true) {
                try { inp.readFully(head) } catch (_: EOFException) { break }
                val h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
                val start = h.long; h.long; h.int; val len = h.int
                val data = ByteArray(len); inp.readFully(data)
                val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                repeat(len / 10) { t += start + b.int; x += b.short.toDouble(); y += b.short.toDouble(); z += b.short.toDouble() }
            }
        }
        return if (t.isEmpty()) null else ChestBreathing.Acc(t.toLongArray(), x.toDoubleArray(), y.toDoubleArray(), z.toDoubleArray())
    }
}

/**
 * Breathing read a second, independent way: the chest rising and falling under the strap, from its accelerometer.
 * Each minute (stepping 10 s) the steadiest rhythm between 7 and 42 breaths a minute on any axis; a minute with
 * movement, or no clear rhythm, gives nothing (never a guess). Shown beside the phone's ECG-derived number so the two
 * can be checked against each other. Pure; unit-tested.
 */
object ChestBreathing {
    class Acc(val t: LongArray, val x: DoubleArray, val y: DoubleArray, val z: DoubleArray)
    data class Read(val centerMs: Long, val perMin: Double)

    const val WINDOW_MS = 60_000L
    const val STEP_MS = 10_000L
    /** The peak has to stand this far above the band's median power to count as a rhythm. */
    const val MIN_PROMINENCE = 4.0
    /** Moving more than this (mean mg of the fast part) swamps the chest's motion. */
    const val MAX_MOVEMENT_MG = 40.0

    fun reads(a: Acc): List<Read> {
        if (a.t.size < 100) return emptyList()
        val out = mutableListOf<Read>()
        var lo = 0
        var start = a.t.first()
        while (start + WINDOW_MS <= a.t.last()) {
            while (lo < a.t.size && a.t[lo] < start) lo++
            var hi = lo; while (hi < a.t.size && a.t[hi] < start + WINDOW_MS) hi++
            window(a, lo, hi, start)?.let { out += Read(start + WINDOW_MS / 2, it) }
            start += STEP_MS
        }
        return out
    }

    private fun window(a: Acc, lo: Int, hi: Int, start: Long): Double? {
        // 5 Hz bins (averaging also takes out the fast jiggle); a gap of over 2 s and the window is skipped.
        val n = (WINDOW_MS / 200).toInt()
        val sx = DoubleArray(n); val sy = DoubleArray(n); val sz = DoubleArray(n); val c = IntArray(n)
        var move = 0.0; var moveN = 0
        for (i in lo until hi) {
            val k = ((a.t[i] - start) / 200).toInt().coerceIn(0, n - 1)
            sx[k] += a.x[i]; sy[k] += a.y[i]; sz[k] += a.z[i]; c[k]++
            if (i > lo) { val d = kotlin.math.abs(kotlin.math.sqrt(a.x[i] * a.x[i] + a.y[i] * a.y[i] + a.z[i] * a.z[i]) - kotlin.math.sqrt(a.x[i - 1] * a.x[i - 1] + a.y[i - 1] * a.y[i - 1] + a.z[i - 1] * a.z[i - 1])); move += d; moveN++ }
        }
        var empty = 0
        for (k in 0 until n) if (c[k] == 0) { empty++; if (empty > 10) return null } else { empty = 0; sx[k] /= c[k]; sy[k] /= c[k]; sz[k] /= c[k] }
        if (moveN == 0 || move / moveN > MAX_MOVEMENT_MG) return null
        for (arr in listOf(sx, sy, sz)) for (k in 1 until n) if (c[k] == 0) arr[k] = arr[k - 1]
        var best: Pair<Double, Double>? = null
        for (arr in listOf(sx, sy, sz)) {
            val p = peak(arr) ?: continue
            if (best == null || p.second > best.second) best = p
        }
        return best?.takeIf { it.second >= MIN_PROMINENCE }?.first
    }

    /** Breaths a minute tried, 0.1 apart. */
    private val FREQS = (70..420).map { it / 10.0 }
    /** cos/sin of each tried rate at each sample, worked out once per window length (every window is the same). */
    private val tables = java.util.concurrent.ConcurrentHashMap<Pair<Int, Double>, Pair<Array<DoubleArray>, Array<DoubleArray>>>()
    private fun table(n: Int, rateHz: Double) = tables.getOrPut(n to rateHz) {
        val f = FREQS.map { it / 60.0 / rateHz * 2 * Math.PI }
        Array(f.size) { k -> DoubleArray(n) { i -> kotlin.math.cos(f[k] * i) } } to Array(f.size) { k -> DoubleArray(n) { i -> kotlin.math.sin(f[k] * i) } }
    }

    /** (breaths a minute, prominence) of the strongest rhythm, Hann-windowed, 0.1/min steps. */
    fun peak(v: DoubleArray, rateHz: Double = 5.0): Pair<Double, Double>? {
        val n = v.size; if (n < 50) return null
        // Remove the straight-line drift (posture), then taper.
        val mx = (n - 1) / 2.0; var sxy = 0.0; var sxx = 0.0; val mean = v.average()
        for (i in 0 until n) { sxy += (i - mx) * (v[i] - mean); sxx += (i - mx) * (i - mx) }
        val slope = sxy / sxx
        val w = DoubleArray(n) { i -> (v[i] - mean - slope * (i - mx)) * (0.5 - 0.5 * kotlin.math.cos(2 * Math.PI * i / (n - 1))) }
        val (cos, sin) = table(n, rateHz)
        val power = DoubleArray(FREQS.size) { k ->
            val c = cos[k]; val sn = sin[k]
            var re = 0.0; var im = 0.0
            for (i in 0 until n) { re += w[i] * c[i]; im -= w[i] * sn[i] }
            re * re + im * im
        }.toList()
        val freqs = FREQS
        val k = power.indices.maxByOrNull { power[it] } ?: return null
        // A "peak" on the band's edge is slow drift running into it, not a breath rhythm.
        if (k < 5 || k > power.size - 6) return null
        val med = power.sorted()[power.size / 2].coerceAtLeast(1e-9)
        return freqs[k] to power[k] / med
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

        // Breathing a second way, from the chest moving under the strap (0.59), for the side-by-side check.
        val chest = arrayOfNulls<Double>(t.size)
        AccFile.read(File(folder, "acc.bin.gz"))?.let { ChestBreathing.reads(it) }?.takeIf { it.isNotEmpty() }?.let { reads ->
            var j = 0
            for (i in t.indices) {
                while (j + 1 < reads.size && kotlin.math.abs(reads[j + 1].centerMs - t[i]) <= kotlin.math.abs(reads[j].centerMs - t[i])) j++
                if (kotlin.math.abs(reads[j].centerMs - t[i]) <= ChestBreathing.STEP_MS) chest[i] = reads[j].perMin
            }
        }
        val both = t.indices.filter { breaths[it] != null && chest[it] != null }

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
                .put("chestAvg", avg(chest.toList()))
                .put("chestCoveragePct", if (t.isEmpty()) null else r1(chest.count { it != null } * 100.0 / t.size))
                // Share of the time both had a read that the live number was within 3 breaths a minute of the chest's.
                .put("agreePct", if (both.size < 30) null else r1(both.count { kotlin.math.abs(breaths[it]!! - chest[it]!!) <= 3.0 } * 100.0 / both.size))
                .put("note", if (ecgSeen) "Re-read from the raw ECG on the home base with the current method." else "No raw ECG in this session, so nothing to re-read."))

        // Series for the web pages, thinned to POINTS buckets (average in each; a bucket with no value stays empty).
        // 0.71.1 (audit finding 2): pressure goes through the phone's quality rule. Only usable samples make numbers;
        // a fault (reported problem, displacement, placement, preview) is kept as the raw trace for inspection and
        // its time is marked with the reason. A pressure-only recording gets its series too.
        val pelvicRows = pelvic.rows.filter { pelvic.l(it, "timestampMs") != null }
        val pelvicT = pelvicRows.map { pelvic.l(it, "timestampMs")!! }.toLongArray()
        val pelvicRaw = pelvicRows.map { r -> pelvic.d(r, "aboveRestKpa")?.let { it * 7.50062 } } // kPa above rest -> mmHg
        val pelvicQ = pelvicRows.map { r -> com.pulsepointlabs.sarahmonitor.core.PressureQuality.of(pelvic.s(r, "quality")) ?: com.pulsepointlabs.sarahmonitor.core.PressureQuality.Unknown }
        val pelvicV = pelvicRaw.mapIndexed { i, v -> v?.takeIf { pelvicQ[i].usable } }
        if (pelvicT.isNotEmpty()) report.put("pressure", pressureSummary(pelvicQ, pelvicT))
        val series = JSONObject()
        val span = listOfNotNull(t.firstOrNull(), pelvicT.firstOrNull()).minOrNull() to listOfNotNull(t.lastOrNull(), pelvicT.lastOrNull()).maxOrNull()
        if (span.first != null && span.second != null) {
            val buckets = bucketEdges(span.first!!, span.second!!, POINTS)
            series.put("t", JSONArray(buckets.map { it }))
            fun thin(ts: LongArray, v: List<Double?>) = JSONArray(bucket(ts, v, buckets).map { it?.let { x -> r1(x) } ?: JSONObject.NULL })
            series.put("hr", thin(t, bpm)).put("rmssd", thin(t, col("rmssdMs"))).put("sdnn", thin(t, col("sdnnMs")))
                .put("stress", thin(t, stress)).put("load", thin(t, col("load"))).put("breaths", thin(t, breaths))
                .put("breathsReRead", thin(t, reRead.toList())).put("breathsChest", thin(t, chest.toList())).put("motion", thin(t, col("motionMg")))
            if (pelvicT.isNotEmpty()) {
                series.put("pelvic", thin(pelvicT, pelvicV))
                    .put("pelvicMin", JSONArray(bucketBy(pelvicT, pelvicV, buckets) { it.min() }.map { it?.let { x -> r1(x) } ?: JSONObject.NULL }))
                    .put("pelvicMax", JSONArray(bucketBy(pelvicT, pelvicV, buckets) { it.max() }.map { it?.let { x -> r1(x) } ?: JSONObject.NULL }))
                    .put("pelvicRaw", thin(pelvicT, pelvicRaw))
                    .put("pelvicExcluded", JSONArray(excludedReasons(pelvicT, pelvicQ, buckets).map { it ?: JSONObject.NULL }))
            }
        }
        // 0.71.1 (audit finding 10): where these conclusions came from, and the ones they replace kept, so a newer
        // method never silently rewrites what was shown before.
        val manifestFile = File(folder, "manifest.json").takeIf { it.exists() }
        val manifest = manifestFile?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
        report.put("provenance", JSONObject()
            .put("analysisVersion", version)
            .put("generatedAt", java.time.Instant.now().toString())
            .put("recordedWithApp", manifest?.optString("appVersion")?.ifBlank { null } ?: JSONObject.NULL)
            .put("manifestRevision", manifest?.optInt("revision", 0) ?: JSONObject.NULL)
            .put("manifestSha256", manifestFile?.let { Archive.sha256(it) } ?: JSONObject.NULL)
            .put("pressureRule", "phone PressureQuality: only Usable samples are readings"))
        keepPrevious(folder)
        File(folder, "report.json").writeText(report.toString(2))
        File(folder, "series.json").writeText(series.toString())
        return report
    }

    /**
     * The report and series about to be replaced go to derived/<when>_<their version>/ (the last 10 kept), so what he
     * was shown before can always be seen again.
     */
    fun keepPrevious(folder: File) {
        val old = File(folder, "report.json").takeIf { it.exists() } ?: return
        val was = runCatching { JSONObject(old.readText()).optString("analysisVersion") }.getOrNull()?.ifBlank { null } ?: "unknown"
        val stamp = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.ofEpochMilli(old.lastModified()))
        val dest = File(folder, "derived/${stamp}_${was.replace(Regex("[^A-Za-z0-9._-]"), "_")}").apply { mkdirs() }
        old.copyTo(File(dest, "report.json"), overwrite = true)
        File(folder, "series.json").takeIf { it.exists() }?.copyTo(File(dest, "series.json"), overwrite = true)
        File(folder, "derived").listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.name }?.drop(10)?.forEach { it.deleteRecursively() }
    }

    /** How much pressure was usable, and why the rest wasn't (by the phone's quality names). Pure; unit-tested. */
    fun pressureSummary(q: List<com.pulsepointlabs.sarahmonitor.core.PressureQuality>, ts: LongArray): JSONObject {
        val usable = q.count { it.usable }
        return JSONObject().put("samples", q.size).put("usableSamples", usable)
            .put("usablePct", if (q.isEmpty()) null else r1(usable * 100.0 / q.size))
            .put("excluded", JSONObject().apply { q.filter { !it.usable }.groupingBy { it }.eachCount().forEach { (k, n) -> put(k.label, n) } })
            .put("firstMs", ts.firstOrNull()).put("lastMs", ts.lastOrNull())
    }

    /** Per bucket: null when it holds usable pressure or none, else the reason most of its samples weren't usable. */
    fun excludedReasons(ts: LongArray, q: List<com.pulsepointlabs.sarahmonitor.core.PressureQuality>, edges: List<Long>): List<String?> {
        val bad = Array(edges.size) { HashMap<String, Int>() }; val good = IntArray(edges.size)
        var b = 0
        for (i in ts.indices) {
            if (ts[i] < edges.first()) continue
            while (b + 1 < edges.size && ts[i] >= edges[b + 1]) b++
            if (q[i].usable) good[b]++ else bad[b].merge(q[i].label, 1, Int::plus)
        }
        return edges.indices.map { if (good[it] > 0 || bad[it].isEmpty()) null else bad[it].maxByOrNull { e -> e.value }!!.key }
    }

    /** Like [bucket], with [f] in place of the average (min, max). */
    fun bucketBy(ts: LongArray, v: List<Double?>, edges: List<Long>, f: (List<Double>) -> Double): List<Double?> {
        val vals = Array(edges.size) { ArrayList<Double>() }
        var b = 0
        for (i in ts.indices) {
            val x = v.getOrNull(i) ?: continue
            if (x.isNaN() || ts[i] < edges.first()) continue
            while (b + 1 < edges.size && ts[i] >= edges[b + 1]) b++
            vals[b] += x
        }
        return vals.map { if (it.isEmpty()) null else f(it) }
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
