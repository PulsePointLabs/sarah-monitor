package com.pulsepointlabs.sarahhome

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

/** Audit finding 4: a phone that hadn't restored sent its few readings and the PC's whole history was replaced. Made-up readings. */
class RecordsNeverDroppedTest {
    private fun bp(t: Long) = JSONObject().put("t", t).put("sys", 120).put("dia", 80)

    @Test fun aFreshPhoneCantWipeTheHistory() {
        val dir = Files.createTempDirectory("rec").toFile()
        val a = Archive(dir)
        a.putRecord("bp_readings.json", JSONArray(listOf(bp(1), bp(2), bp(3))).toString().toByteArray())
        a.putRecord("bp_readings.json", JSONArray(listOf(bp(4))).toString().toByteArray())
        assertEquals(listOf(1L, 2L, 3L, 4L), (0 until a.record("bp_readings.json").length()).map { a.record("bp_readings.json").getJSONObject(it).getLong("t") })
        dir.deleteRecursively()
    }

    @Test fun aRestoredPhonesCopyIsTheWholeStory() {
        val dir = Files.createTempDirectory("rec").toFile()
        val a = Archive(dir)
        a.putRecord("bp_readings.json", JSONArray(listOf(bp(1), bp(2))).toString().toByteArray())
        a.putRecord("bp_readings.json", JSONArray(listOf(bp(2))).toString().toByteArray(), replace = true)
        assertEquals(1, a.record("bp_readings.json").length())
        dir.deleteRecursively()
    }
}
