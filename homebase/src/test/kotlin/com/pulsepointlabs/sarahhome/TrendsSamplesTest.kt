package com.pulsepointlabs.sarahhome

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Audit finding 6: the PC's Trends returned all 33 sessions, the "Sample exploration (synthetic)" one included, with
 * no title on the points. Samples are left out by one rule (marked sample, or an old one by title), a renamed sample
 * stays a sample, and the response says how many sessions the charts use.
 */
class TrendsSamplesTest {
    private fun put(root: File, id: String, title: String, details: String?) {
        val d = File(root, "sessions/2026/12/$id").apply { mkdirs() }
        File(d, "manifest.json").writeText(JSONObject().put("sessionId", id).put("files", org.json.JSONArray()).toString())
        File(d, "session.json").writeText(JSONObject().put("id", id).put("title", title).put("category", "General").put("startTimeMs", 1_796_000_000_000L)
            .put("endTimeMs", 1_796_000_600_000L).put("averageHr", 80.0).apply { details?.let { put("details", it) } }.toString())
    }

    @Test fun samplesAreLeftOutOfHisTrends() {
        val root = Files.createTempDirectory("home").toFile()
        put(root, "real0001", "Session · Mon Dec 7", null)
        put(root, "olds0001", "Sample exploration (synthetic)", """{"v":1,"activities":["Foley"]}""")
        put(root, "newx0001", "Porch evening", """{"v":1,"sample":true}""")   // a sample he renamed
        val a = Archive(root)
        val t = Views.trends(a)
        val ids = (0 until t.getJSONArray("sessions").length()).map { t.getJSONArray("sessions").getJSONObject(it).getString("id") }
        assertEquals(listOf("real0001"), ids)
        assertEquals(1, t.getInt("eligibleSessions"))
        assertEquals(2, t.getInt("samplesExcluded"))
        // The session list still shows them, marked, so they're easy to open.
        val rows = Views.sessionRows(a).associateBy { it.getString("id") }
        assertTrue(rows.getValue("newx0001").getBoolean("sample"))
        assertTrue(rows.getValue("olds0001").getBoolean("sample"))
        assertFalse(rows.getValue("real0001").getBoolean("sample"))
        root.deleteRecursively()
    }
}
