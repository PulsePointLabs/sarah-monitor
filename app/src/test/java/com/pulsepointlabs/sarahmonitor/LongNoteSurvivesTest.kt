package com.pulsepointlabs.sarahmonitor

import androidx.test.core.app.ApplicationProvider
import com.pulsepointlabs.sarahmonitor.home.HomeBase
import com.pulsepointlabs.sarahmonitor.response.SarahChat
import com.pulsepointlabs.sarahmonitor.response.SarahMemory
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.ZoneId

/**
 * Audit finding 3 (Dec 14): a 5,601-character voice note (Dec 13, 1:14 AM) was kept whole in the session marker but
 * cut to exactly 4,000 characters in Sarah's memory, so she answered the start and never saw the end. The words here
 * are made up; only the length and shape match the real note. The last sentence is a distinct request: it must come
 * through capture, reopen, PC sync, restore and the next prompt, every character, at the same time stamp.
 */
@RunWith(RobolectricTestRunner::class)
class LongNoteSurvivesTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val last = "Last thing, and this is the part I really want answered: what should I check first on the porch light tomorrow?"
    private val note: String = buildString {
        var i = 1
        while (length < 5_601 - last.length - 1) { append("Part $i of the evening, the chores, the dogs, the show and what I was thinking about. "); i++ }
        setLength(5_601 - last.length - 1); append(' '); append(last)
    }
    private val t = System.currentTimeMillis() - 60_000L

    @Before fun fresh() { SarahMemory.closeForTest(); java.io.File(ctx.filesDir, "sarah_memory.json").delete(); SarahMemory.load(ctx) }
    @After fun clean() { SarahMemory.closeForTest(); java.io.File(ctx.filesDir, "sarah_memory.json").delete() }

    private fun kept() = SarahMemory.all().single { it.t == t && it.who == "ben" }

    @Test fun theFixtureIsTheRealNotesSize() {
        assertEquals(5_601, note.length)
        assertTrue(note.endsWith(last))
    }

    @Test fun captureKeepsEveryWord() {
        SarahMemory.add("ben", note, "Activity + How I feel", t, via = "voice")
        assertEquals(note, kept().text)
    }

    @Test fun reopeningTheAppKeepsEveryWord() {
        SarahMemory.add("ben", note, "Activity + How I feel", t, via = "voice")
        SarahMemory.closeForTest(); SarahMemory.load(ctx)
        assertEquals(note, kept().text)
        assertEquals(t, kept().t)
    }

    @Test fun whatThePcIsSentAndWhatItSendsBackKeepEveryWord() {
        SarahMemory.add("ben", note, "Activity + How I feel", t, via = "voice")
        val wire = JSONObject(HomeBase.memoryJson(kept()).toString())
        assertEquals(note, wire.getString("text"))
        // A reinstall: the phone is empty and the PC's copy comes back.
        SarahMemory.closeForTest(); java.io.File(ctx.filesDir, "sarah_memory.json").delete(); SarahMemory.load(ctx)
        assertEquals(1, SarahMemory.restore(listOf(HomeBase.memoryLine(wire))))
        assertEquals(note, kept().text)
        assertEquals(t, kept().t)
        assertEquals("Activity + How I feel", kept().tag)
    }

    @Test fun herNextPromptHasTheLastSentence() {
        SarahMemory.add("ben", note, "Activity + How I feel", t, via = "voice")
        val conv = SarahChat.conversationJson(SarahMemory.recent(30), emptyMap(), System.currentTimeMillis(), ZoneId.systemDefault())
        val his = conv.getJSONObject(conv.length() - 1).getString("ben")
        assertEquals(note, his)
        assertTrue(his.endsWith(last))
    }
}
