package com.pulsepointlabs.sarahhome

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

/** Audit finding 3: the PC keeps a long note whole, through a restart, and hands it back whole on restore. */
class LongNotePcTest {
    @Test fun aLongNoteIsKeptWholeAndComesBackWhole() {
        val last = "Last thing, and this is the part I really want answered: what should I check first on the porch light tomorrow?"
        val note = "Part of the evening, the chores, the dogs and the show. ".repeat(110).take(5_601 - last.length - 1) + " " + last
        assertEquals(5_601, note.length)
        val dir = Files.createTempDirectory("home").toFile()
        val t = 1_796_000_000_000L
        Archive(dir).memory.add(Memory.lineOf(JSONObject().put("t", t).put("who", "ben").put("text", note).put("tag", "Activity")))
        // The server restarts: the file is read back.
        val back = Archive(dir).memory.between(t, t)
        assertEquals(note, back.single().text)
        assertEquals(note, JSONObject(Memory.json(back.single()).toString()).getString("text"))
        dir.deleteRecursively()
    }
}
