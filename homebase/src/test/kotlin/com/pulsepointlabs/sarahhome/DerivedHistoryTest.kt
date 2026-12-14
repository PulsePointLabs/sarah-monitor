package com.pulsepointlabs.sarahhome

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Audit finding 10: re-analysis overwrote report.json and series.json with no record of what they replaced. */
class DerivedHistoryTest {
    @Test fun aNewAnalysisKeepsTheOldOneAndSaysWhereItCameFrom() {
        val dir = Files.createTempDirectory("sess").toFile()
        File(dir, "session.json").writeText(JSONObject().put("startTimeMs", 1_796_000_000_000L).toString())
        File(dir, "manifest.json").writeText(JSONObject().put("appVersion", "0.71.0").put("revision", 2).toString())
        Analysis.run(dir, "0.71.0")
        Analysis.run(dir, "0.71.1")
        val p = JSONObject(File(dir, "report.json").readText()).getJSONObject("provenance")
        assertEquals("0.71.1", p.getString("analysisVersion"))
        assertEquals("0.71.0", p.getString("recordedWithApp"))
        assertEquals(2, p.getInt("manifestRevision"))
        val kept = File(dir, "derived").listFiles()!!.single()
        assertTrue(kept.name.endsWith("_0.71.0"))
        assertEquals("0.71.0", JSONObject(File(kept, "report.json").readText()).getString("analysisVersion"))
        dir.deleteRecursively()
    }
}
