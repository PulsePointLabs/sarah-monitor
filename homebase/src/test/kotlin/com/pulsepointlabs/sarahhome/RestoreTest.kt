package com.pulsepointlabs.sarahhome

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** 0.62: a reinstalled phone can't wipe what the PC kept, and gets its records, photos and conversation back. */
class RestoreTest {
    private fun entry(id: String, t: Long, text: String, retired: Long? = null) =
        JSONObject().put("id", id).put("t", t).put("kind", "fact").put("text", text).apply { retired?.let { put("retired", it) } }

    @Test fun aNearlyEmptyPhoneCopyKeepsEverythingThePcHad() {
        val dir = Files.createTempDirectory("home").toFile()
        val a = Archive(dir)
        a.putRecord("sarah_notebook.json", JSONArray(listOf(entry("a", 1, "one"), entry("b", 2, "two"), entry("c", 3, "three"))).toString().toByteArray())
        // The fresh install sends only its one new entry.
        a.putRecord("sarah_notebook.json", JSONArray(listOf(entry("d", 4, "new"))).toString().toByteArray())
        val kept = a.record("sarah_notebook.json")
        assertEquals(listOf("a", "b", "c", "d"), (0 until kept.length()).map { kept.getJSONObject(it).getString("id") })
        // A removal on the phone still counts (it's sent marked, same id).
        a.putRecord("sarah_notebook.json", JSONArray(listOf(entry("b", 2, "two", retired = 9))).toString().toByteArray())
        val after = a.record("sarah_notebook.json")
        assertEquals(9L, (0 until after.length()).map { after.getJSONObject(it) }.first { it.getString("id") == "b" }.getLong("retired"))
        assertEquals(4, after.length())
        dir.deleteRecursively()
    }

    // 0.71.1: replaced whole only by a phone that has restored (replace=1); otherwise merged (RecordsNeverDroppedTest).
    @Test fun readingsAreReplacedWholeOnlyByARestoredPhone() {
        val dir = Files.createTempDirectory("home").toFile()
        val a = Archive(dir)
        a.putRecord("bp_readings.json", "[{\"t\":1,\"sys\":120,\"dia\":80}]".toByteArray())
        a.putRecord("bp_readings.json", "[]".toByteArray())
        assertEquals(1, a.record("bp_readings.json").length())
        a.putRecord("bp_readings.json", "[]".toByteArray(), replace = true)
        assertEquals(0, a.record("bp_readings.json").length())
        dir.deleteRecursively()
    }

    @Test fun photosAreKeptByNameAndOnlyJpegs() {
        val dir = Files.createTempDirectory("home").toFile()
        val a = Archive(dir)
        val jpeg = ByteArray(500) { if (it == 0) 0xFF.toByte() else if (it == 1) 0xD8.toByte() else 7 }
        a.putPhoto("1796884224589-ab12cd34.jpg", jpeg)
        assertEquals(listOf("1796884224589-ab12cd34.jpg"), a.photoNames())
        assertTrue(runCatching { a.putPhoto("../evil.jpg", jpeg) }.isFailure)
        assertTrue(runCatching { a.putPhoto("1796884224589-ab12cd35.jpg", ByteArray(500)) }.isFailure)
        assertEquals(null, a.photo("../../x.jpg"))
        dir.deleteRecursively()
    }

    @Test fun conversationKeepsPhotoNames() {
        val f = Files.createTempFile("conv", ".jsonl").toFile().apply { delete() }
        val m = Memory(f)
        m.add(Memory.lineOf(JSONObject().put("t", 5).put("who", "ben").put("text", "[Sent you a photo, anatomical] look").put("photos", JSONArray(listOf("1-a.jpg")))))
        assertEquals(listOf("1-a.jpg"), Memory(f).between(0, 10).single().photos)
        f.delete()
    }
}
