package com.pulsepointlabs.sarahmonitor.live

import com.pulsepointlabs.sarahmonitor.response.ArousalEngine
import com.pulsepointlabs.sarahmonitor.response.ResponsePhase
import com.pulsepointlabs.sarahmonitor.session.MarkerTypes
import org.json.JSONArray
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * Local only: replays a copy of real sessions (folders listed in SARAH_SESSION_DIRS, separated by ';') heart rate and
 * markers through the engine, and prints when the first sexual phase and first numbered build appeared against his
 * first "started" mark. Skipped without the copies; prints only seconds, nothing he said.
 */
class RealBuildOnsetProbe {
    @Test fun firstBuildAgainstHisStart() {
        val dirs = System.getenv("SARAH_SESSION_DIRS")?.split(';')?.map(::File)?.filter { it.isDirectory }.orEmpty()
        assumeTrue(dirs.isNotEmpty())
        val sexual = setOf(ResponsePhase.Building, ResponsePhase.Plateau, ResponsePhase.Approaching, ResponsePhase.EasingOff)
        dirs.forEach { d ->
            val rows = GZIPInputStream(File(d, "hr.csv.gz").inputStream()).bufferedReader().readLines()
            val h = rows.first().split(','); val iT = h.indexOf("timestampMs"); val iB = h.indexOf("bpm"); val iR = h.indexOf("rmssdMs"); val iL = h.indexOf("load")
            val hr = rows.drop(1).map { it.split(',') }.filter { it.size > iB && it[iB].isNotBlank() }
            val marks = JSONArray(File(d, "markers.json").readText()).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.sortedBy { it.getLong("timestampMs") }
            val t0 = hr.first()[iT].toLong()
            val e = ArousalEngine()
            var mi = 0; var firstSexual: Long? = null; var firstBuild: Long? = null
            hr.forEach { r ->
                val t = r[iT].toLong()
                while (mi < marks.size && marks[mi].getLong("timestampMs") <= t) { val m = marks[mi]; e.onMarker(m.getLong("timestampMs"), MarkerTypes.split(m.optString("types")) - setOf("orgasm", "ejaculation")); mi++ }
                val s = e.onHeart(t, r[iB].toInt(), r.getOrNull(iR)?.toDoubleOrNull(), r.getOrNull(iL)?.toIntOrNull())
                if (firstSexual == null && s.phase in sexual) firstSexual = t
                if (firstBuild == null && e.current().builds.isNotEmpty()) firstBuild = t
            }
            val started = marks.firstOrNull { MarkerTypes.split(it.optString("types")).any { x -> x in setOf("stimulation", "arousal", "plateau", "near", "orgasm", "ejaculation") } }?.getLong("timestampMs")
            fun s(x: Long?) = x?.let { "${(it - t0) / 1000} s" } ?: "never"
            println("PROBE ${d.name}: his first start mark ${s(started)}; first sexual phase ${s(firstSexual)}; first build ${s(firstBuild)}")
        }
    }
}
