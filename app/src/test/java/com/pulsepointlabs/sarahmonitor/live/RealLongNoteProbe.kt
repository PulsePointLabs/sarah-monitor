package com.pulsepointlabs.sarahmonitor.live

import androidx.test.core.app.ApplicationProvider
import com.pulsepointlabs.sarahmonitor.home.HomeBase
import com.pulsepointlabs.sarahmonitor.response.SarahChat
import com.pulsepointlabs.sarahmonitor.response.SarahMemory
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.ZoneId

/**
 * Local only: replays one of Ben's real long notes (a copy, path in SARAH_LONG_NOTE_FILE) through capture, reopen, PC
 * wire format, restore and the next prompt. Skipped without the file, so nothing of his reaches the repo or CI.
 */
@RunWith(RobolectricTestRunner::class)
class RealLongNoteProbe {
    @Test fun hisRealNoteSurvivesEveryStep() {
        val path = System.getenv("SARAH_LONG_NOTE_FILE")
        assumeTrue(path != null && java.io.File(path).exists())
        val note = java.io.File(path!!).readText()
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val f = java.io.File(ctx.filesDir, "sarah_memory.json")
        SarahMemory.closeForTest(); f.delete(); SarahMemory.load(ctx)
        val t = System.currentTimeMillis() - 60_000L
        SarahMemory.add("ben", note, "Activity", t, via = "voice")
        SarahMemory.closeForTest(); SarahMemory.load(ctx)
        val kept = SarahMemory.all().single { it.t == t }
        assertEquals(note, kept.text)
        val wire = JSONObject(HomeBase.memoryJson(kept).toString())
        SarahMemory.closeForTest(); f.delete(); SarahMemory.load(ctx)
        SarahMemory.restore(listOf(HomeBase.memoryLine(wire)))
        val conv = SarahChat.conversationJson(SarahMemory.recent(30), emptyMap(), System.currentTimeMillis(), ZoneId.systemDefault())
        assertEquals(note, conv.getJSONObject(conv.length() - 1).getString("ben"))
        println("real note: ${note.length} characters kept through capture, reopen, sync, restore and prompt")
        SarahMemory.closeForTest(); f.delete()
    }
}
