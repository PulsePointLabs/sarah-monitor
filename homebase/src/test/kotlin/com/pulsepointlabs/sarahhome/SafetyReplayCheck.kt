package com.pulsepointlabs.sarahhome

import com.pulsepointlabs.sarahmonitor.safety.SafetyDetector
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream

/**
 * Replays every real recording on this PC through the phone's safety watch, in time order (heart packets, raw ECG
 * and raw motion interleaved as they arrived), and writes what fired and what came close. The bar: nothing fires on
 * real sessions. Skipped unless SARAH_SESSIONS points at a sessions folder; no recording data lives in the repo.
 */
class SafetyReplayCheck {
    @Test
    fun safetyWatchOnRealSessions() {
        val root = System.getenv("SARAH_SESSIONS")?.let(::File)
        assumeTrue(root != null && root.isDirectory)
        val out = File(System.getenv("SARAH_OUT") ?: "build/real-data").apply { mkdirs() }
        val report = StringBuilder()
        var fired = 0
        var hours = 0.0
        root!!.walkTopDown().filter { it.name == "hr.csv.gz" }.sortedBy { it.parentFile.name }.forEach { hrFile ->
            val dir = hrFile.parentFile
            class Hp(val ms: Long, val bpm: Int, val contact: Boolean?, val rr: List<Int>, val ok: List<Boolean>)
            val rrBy = HashMap<Long, MutableList<Pair<Int, Boolean>>>()
            csv(File(dir, "rr.csv.gz")) { h, r ->
                val t = r[h.getValue("timestampMs")].toLongOrNull() ?: return@csv
                val raw = r[h.getValue("rawMs")].toIntOrNull() ?: return@csv
                rrBy.getOrPut(t) { mutableListOf() } += raw to (r[h.getValue("accepted")] == "true")
            }
            val hp = ArrayList<Hp>()
            csv(hrFile) { h, r ->
                val t = r[h.getValue("timestampMs")].toLongOrNull() ?: return@csv
                val bpm = r[h.getValue("bpm")].toIntOrNull() ?: return@csv
                val contact = r[h.getValue("contact")].let { if (it.isEmpty()) null else it == "true" }
                val rr = rrBy[t].orEmpty()
                hp += Hp(t, bpm, contact, rr.map { it.first }, rr.map { it.second })
            }
            hp.sortBy { it.ms }
            val et = LongList(); val ev = IntList()
            EcgFile.forEachSample(File(dir, "ecg.bin.gz")) { ms, uv -> et.add(ms); ev.add(uv) }
            val at = LongList(); val ax = IntList(); val ay = IntList(); val az = IntList()
            forEachAcc(File(dir, "acc.bin.gz")) { ms, x, y, z -> at.add(ms); ax.add(x); ay.add(y); az.add(z) }
            if (hp.isEmpty()) return@forEach
            hours += (hp.last().ms - hp.first().ms) / 3_600_000.0
            val d = SafetyDetector()
            var ie = 0; var ia = 0
            fun report(list: List<com.pulsepointlabs.sarahmonitor.safety.SafetyEvent>) = list.forEach { s ->
                fired++
                report.append("FIRED ${dir.name} ${s.kind} at ${s.atMs}: ${s.evidence}\n")
            }
            for (p in hp) {
                while (ie < et.size && et[ie] <= p.ms) { d.onEcg(et[ie], ev[ie]); ie++ }
                while (ia < at.size && at[ia] <= p.ms) { report(d.onAcc(at[ia], ax[ia], ay[ia], az[ia])); ia++ }
                report(d.onHeart(p.ms, p.bpm, p.contact, p.rr, p.ok))
            }
            d.nearMisses.forEach { report.append("near  ${dir.name} $it\n") }
        }
        report.insert(0, "sessions replayed: ${"%.1f".format(hours)} hours, fired: $fired\n")
        File(out, "safety-replay.txt").writeText(report.toString())
        println(report.lineSequence().first())
    }

    private class LongList { var a = LongArray(1 shl 16); var size = 0
        fun add(v: Long) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        operator fun get(i: Int) = a[i] }
    private class IntList { var a = IntArray(1 shl 16); var size = 0
        fun add(v: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        operator fun get(i: Int) = a[i] }

    private fun csv(f: File, each: (Map<String, Int>, List<String>) -> Unit) {
        if (!f.exists()) return
        GZIPInputStream(f.inputStream()).bufferedReader().useLines { lines ->
            var head: Map<String, Int>? = null
            lines.forEach { line ->
                val cells = line.split(',')
                if (head == null) head = cells.withIndex().associate { it.value to it.index } else if (cells.size >= head!!.size - 1) each(head!!, cells + List(head!!.size) { "" })
            }
        }
    }

    private fun forEachAcc(f: File, each: (Long, Int, Int, Int) -> Unit) {
        if (!f.exists()) return
        DataInputStream(GZIPInputStream(f.inputStream()).buffered(1 shl 16)).use { inp ->
            val head = ByteArray(24)
            while (true) {
                try { inp.readFully(head) } catch (_: EOFException) { break }
                val h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
                val start = h.long; h.long; h.int; val len = h.int
                val data = ByteArray(len); inp.readFully(data)
                val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                repeat(len / 10) { each(start + b.int, b.short.toInt(), b.short.toInt(), b.short.toInt()) }
            }
        }
    }
}
