package com.pulsepointlabs.sarahhome

import com.pulsepointlabs.sarahmonitor.hrv.EctopyDetector
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream

class EctopyReplayCheck {
    /**
     * Replays every real recording through the ectopy detector (raw ECG and heart packets interleaved as they
     * arrived) and writes each named beat with the ECG around it, so the calls can be checked by eye.
     * Skipped unless SARAH_SESSIONS points at a sessions folder.
     */
    @Test
    fun ectopyOnRealSessions() {
        val root = System.getenv("SARAH_SESSIONS")?.let(::File)
        assumeTrue(root != null && root.isDirectory)
        val out = File(System.getenv("SARAH_OUT") ?: "build/real-data").apply { mkdirs() }
        val report = StringBuilder()
        val counts = java.util.TreeMap<String, Int>()
        var hours = 0.0
        val strips = StringBuilder("session,t,label,offsetMs,uv\n")
        root!!.walkTopDown().filter { it.name == "hr.csv.gz" }.sortedBy { it.parentFile.path }.forEach { hrFile ->
            val dir = hrFile.parentFile
            class Hp(val ms: Long, val contact: Boolean?, val rr: List<Int>)
            val rrBy = HashMap<Long, MutableList<Int>>()
            csv(File(dir, "rr.csv.gz")) { h, r ->
                val t = r[h.getValue("timestampMs")].toLongOrNull() ?: return@csv
                val raw = r[h.getValue("rawMs")].toIntOrNull() ?: return@csv
                rrBy.getOrPut(t) { mutableListOf() } += raw
            }
            val hp = ArrayList<Hp>()
            csv(hrFile) { h, r ->
                val t = r[h.getValue("timestampMs")].toLongOrNull() ?: return@csv
                val contact = r[h.getValue("contact")].let { if (it.isEmpty()) null else it == "true" }
                hp += Hp(t, contact, rrBy[t].orEmpty())
            }
            hp.sortBy { it.ms }
            if (hp.isEmpty()) return@forEach
            val et = LongList(); val ev = IntList()
            EcgFile.forEachSample(File(dir, "ecg.bin.gz")) { ms, uv -> et.add(ms); ev.add(uv) }
            hours += (hp.last().ms - hp.first().ms) / 3_600_000.0
            val d = EctopyDetector()
            var ie = 0
            for (p in hp) {
                while (ie < et.size && et[ie] <= p.ms) { d.onEcg(et[ie], ev[ie]); ie++ }
                d.onContact(p.ms, p.contact)
                d.onRr(p.ms, p.rr)
                d.poll(p.ms).forEach { e ->
                    counts.merge(e.short().replace(Regex(", \\d+/min"), "").replace(Regex("Run of \\d+"), "Run of N"), 1, Int::plus)
                    report.append("${dir.path.takeLast(28)} ${e.t} ${e.short()} via ${e.basis}; ${e.last10Min} in 10 min\n")
                    // 3 s of ECG around it for the strip picture.
                    var j = 0; while (j < et.size && et[j] < e.t - 1500) j++
                    while (j < et.size && et[j] <= e.t + 1500) { strips.append("${dir.name},${e.t},${e.short()},${et[j] - e.t},${ev[j]}\n"); j++ }
                }
            }
        }
        report.insert(0, "hours replayed: ${"%.1f".format(hours)}\n" + counts.entries.joinToString("\n") { "${it.key}: ${it.value}" } + "\n\n")
        File(out, "ectopy-replay.txt").writeText(report.toString())
        File(out, "ectopy-strips.csv").writeText(strips.toString())
        println(report.lineSequence().take(12).joinToString("\n"))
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
