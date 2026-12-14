package com.pulsepointlabs.sarahhome

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

/** Audit finding 5: the PC dropped voice/typed, replies and readings, so a restore couldn't give them back. */
class MemoryKeepsExtrasTest {
    @Test fun extrasSurviveStorageAndReload() {
        val dir = Files.createTempDirectory("mem").toFile()
        val f = java.io.File(dir, "conversation.jsonl")
        val o = JSONObject().put("t", 7L).put("who", "ben").put("text", "hi").put("tag", "Said").put("via", "voice").put("replyTo", 3L)
            .put("vitals", JSONObject().put("hr", 70))
        Memory(f).add(Memory.lineOf(o))
        val back = Memory.json(Memory(f).between(0, 10).single())
        assertEquals("voice", back.getString("via"))
        assertEquals(3L, back.getLong("replyTo"))
        assertEquals(70, back.getJSONObject("vitals").getInt("hr"))
        dir.deleteRecursively()
    }
}
