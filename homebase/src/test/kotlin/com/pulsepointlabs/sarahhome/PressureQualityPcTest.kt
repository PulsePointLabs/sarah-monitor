package com.pulsepointlabs.sarahhome

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPOutputStream

/**
 * Audit finding 2: on Dec 7 every one of 1,372 pressure samples was marked ReportedProblem and the PC still charted 69
 * numeric bins; a Dec 10 placement-only recording charted 88; a pressure-only recording lost its chart. Made-up
 * numbers here; only the shape matches. The PC now uses the phone's own quality rule.
 */
class PressureQualityPcTest {
    private val t0 = 1_796_000_000_000L

    private fun gz(f: File, text: String) = GZIPOutputStream(f.outputStream()).bufferedWriter().use { it.write(text) }

    private fun folder(quality: (Int) -> String, n: Int = 1_372, withHr: Boolean = true): File {
        val d = Files.createTempDirectory("s").toFile()
        File(d, "session.json").writeText(JSONObject().put("startTimeMs", t0).put("category", "Masturbation").toString())
        gz(File(d, "pelvic.csv.gz"), "timestampMs,pressureKpa,aboveRestKpa,holding,quality\n" +
            (0 until n).joinToString("\n") { i -> "${t0 + i * 100L},2.17,${if (quality(i) == "Valid") 0.8 else -21.4},false,${quality(i)}" })
        if (withHr) gz(File(d, "hr.csv.gz"), "timestampMs,bpm,rmssdMs\n" + (0 until 140).joinToString("\n") { i -> "${t0 + i * 1000L},80,20.0" })
        return d
    }
    private fun nums(a: JSONArray) = (0 until a.length()).count { !a.isNull(it) }

    @Test fun allFaultPressureMakesNoNumbers() {
        val d = folder({ "ReportedProblem" })
        val rep = Analysis.run(d, "test")
        val s = JSONObject(File(d, "series.json").readText())
        assertEquals(0, nums(s.getJSONArray("pelvic")))
        assertTrue("raw kept for inspection", nums(s.getJSONArray("pelvicRaw")) > 0)
        assertTrue("reason marked", nums(s.getJSONArray("pelvicExcluded")) > 0)
        assertEquals("Sensor problem reported", (0 until s.getJSONArray("pelvicExcluded").length()).map { s.getJSONArray("pelvicExcluded").opt(it) }.first { it is String })
        assertEquals(0, rep.getJSONObject("pressure").getInt("usableSamples"))
        assertEquals(1_372, rep.getJSONObject("pressure").getJSONObject("excluded").getInt("Sensor problem reported"))
        d.deleteRecursively()
    }

    @Test fun placementOnlyMakesNoNumbers() {
        val d = folder({ "Placement" })
        Analysis.run(d, "test")
        assertEquals(0, nums(JSONObject(File(d, "series.json").readText()).getJSONArray("pelvic")))
        d.deleteRecursively()
    }

    @Test fun usablePressureKeepsItsNumbersAndBriefSqueezes() {
        val d = folder({ i -> if (i in 600..604) "Valid" else if (i < 300) "Placement" else "Valid" })
        Analysis.run(d, "test")
        val s = JSONObject(File(d, "series.json").readText())
        assertTrue(nums(s.getJSONArray("pelvic")) > 0)
        assertTrue(nums(s.getJSONArray("pelvicMax")) > 0)
        d.deleteRecursively()
    }

    @Test fun aPressureOnlyRecordingStillGetsItsChart() {
        val d = folder({ "Valid" }, withHr = false)
        Analysis.run(d, "test")
        val s = JSONObject(File(d, "series.json").readText())
        assertTrue(s.has("pelvic"))
        assertTrue(nums(s.getJSONArray("pelvic")) > 0)
        d.deleteRecursively()
    }
}
