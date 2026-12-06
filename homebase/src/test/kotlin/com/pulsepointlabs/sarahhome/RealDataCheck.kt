package com.pulsepointlabs.sarahhome

import com.pulsepointlabs.sarahmonitor.core.BodyMotion
import com.pulsepointlabs.sarahmonitor.core.EdrEstimator
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream

/**
 * Runs the phone's body-motion and breathing code over real recordings on this PC and writes one row a second
 * (activity, posture, chest breathing, ECG breathing) for checking the thresholds. Skipped unless SARAH_SESSIONS
 * points at a sessions folder; no recording data lives in the repo. Output goes to SARAH_OUT (a folder).
 */
class RealDataCheck {
    @Test
    fun bodyMotionOnRealSessions() {
        val root = System.getenv("SARAH_SESSIONS")?.let(::File)
        assumeTrue(root != null && root.isDirectory)
        val out = File(System.getenv("SARAH_OUT") ?: "build/real-data").apply { mkdirs() }
        root!!.walkTopDown().filter { it.name == "acc.bin.gz" }.sortedBy { it.parentFile.name }.forEach { acc ->
            val dir = acc.parentFile
            val ecgRate = HashMap<Long, Pair<Double?, Boolean>>()
            val edr = EdrEstimator()
            var last = Long.MIN_VALUE
            EcgFile.forEachSample(File(dir, "ecg.bin.gz")) { ms, uv ->
                if (last != Long.MIN_VALUE && ms - last > 3_000L) edr.reset()
                last = ms
                edr.add(ms, uv)
                edr.latest?.let { ecgRate[ms / 1000] = it.perMin to it.holding }
            }
            val body = BodyMotion()
            File(out, dir.name + ".csv").bufferedWriter().use { w ->
                w.write("sec,activityMg,activity,cadence,posture,incline,chestRate,chestHold,chestDepth,chestUsable,depthPct,ecgRate,ecgHold\n")
                var lastSec = Long.MIN_VALUE
                forEachAcc(acc) { ms, x, y, z ->
                    val m = body.add(ms, x, y, z) ?: return@forEachAcc
                    val sec = ms / 1000
                    if (sec == lastSec) return@forEachAcc
                    lastSec = sec
                    val b = body.breath
                    val e = ecgRate[sec]
                    w.write("$sec,${"%.1f".format(m.activityMg)},${m.activity},${m.cadence?.let { "%.0f".format(it) } ?: ""},${m.posture},${"%.0f".format(m.inclineDeg)}," +
                        "${b?.perMin?.let { "%.1f".format(it) } ?: ""},${b?.holding ?: ""},${b?.depthMg?.let { "%.1f".format(it) } ?: ""},${b?.usable ?: ""},${b?.depthPct ?: ""}," +
                        "${e?.first?.let { "%.1f".format(it) } ?: ""},${e?.second ?: ""}\n")
                }
            }
            println("done ${dir.name}")
        }
    }

    private fun forEachAcc(f: File, each: (Long, Int, Int, Int) -> Unit) {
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
