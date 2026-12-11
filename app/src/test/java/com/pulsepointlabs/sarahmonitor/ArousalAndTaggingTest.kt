package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.ArousalContext
import com.pulsepointlabs.sarahmonitor.overlay.StateWord
import com.pulsepointlabs.sarahmonitor.overlay.StateWords
import com.pulsepointlabs.sarahmonitor.session.ListenState
import com.pulsepointlabs.sarahmonitor.session.MarkerTypes
import com.pulsepointlabs.sarahmonitor.session.SessionCategory
import com.pulsepointlabs.sarahmonitor.session.VoiceCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.58: Sarah knows arousal isn't stress, and spoken notes get every tag that fits (like the old video-review tagging). */
class ArousalAndTaggingTest {
    @Test fun readsWhatHeSays() {
        assertEquals(true, ArousalContext.read("Watching porn right now to unwind."))
        assertEquals(true, ArousalContext.read("I'm pretty turned on at the moment"))
        assertEquals(true, ArousalContext.read("Stroking slowly, getting hard"))
        assertNull(ArousalContext.read("I'll masturbate later tonight"))
        assertNull(ArousalContext.read("I'm not watching porn, just reading"))
        assertNull(ArousalContext.read("Long day at work, my shoulders are tight"))
        assertEquals(false, ArousalContext.read("Okay I turned it off"))
        assertEquals(false, ArousalContext.read("I just came"))
        assertEquals(false, ArousalContext.read("Done watching porn for tonight"))
    }

    @Test fun holdsUntilHeSaysItsOverOrItGoesStale() {
        val t0 = 1_000_000_000L
        val said = listOf(t0 to "watching porn to relax before bed", t0 + 60_000 to "what's my heart rate doing?")
        assertNotNull(ArousalContext.state(said, t0 + 10 * 60_000))
        assertNull(ArousalContext.state(said, t0 + ArousalContext.HOLD_MS + 61_000))
        assertNull(ArousalContext.state(said + (t0 + 120_000 to "okay I'm done watching, turned it off"), t0 + 5 * 60_000))
        // Nothing he said in the future counts.
        assertNull(ArousalContext.state(listOf(t0 + 60_000 to "watching porn"), t0))
    }

    /** 0.64: talking about the label isn't arousal, and saying he's doing something else ends it. */
    @Test fun labelTalkAndNewActivity() {
        assertNull(ArousalContext.read("Funny, the stress overlay says aroused right now"))
        assertNull(ArousalContext.read("Interesting to see arousal considered stress here"))
        assertEquals(true, ArousalContext.read("Reading and stroking a bit"))
        assertEquals(false, ArousalContext.read("I'm organizing the kitchen now"))
        assertEquals(true, ArousalContext.read("I'm back to watching porn while I clean up"))
        val t0 = 1_000_000_000L
        val said = listOf(t0 to "watching porn for a bit", t0 + 5 * 60_000 to "I'm cleaning the kitchen now")
        assertNull(ArousalContext.state(said, t0 + 6 * 60_000))
        assertNotNull(ArousalContext.state(said.take(1), t0 + 25 * 60_000))
        assertNull(ArousalContext.state(said.take(1), t0 + 31 * 60_000))
    }

    @Test fun stressReadsAsArousedWhenHeSaidSo() {
        assertEquals(StateWord.AROUSED, StateWords.stress(72, aroused = true)?.level)
        assertEquals("High", StateWords.stress(72, aroused = false)?.text)
        assertNull(StateWords.stress(null, aroused = true))
    }

    private val sexual = MarkerTypes.offered(SessionCategory.Sexual.groups).map { it.id }.toSet()
    private fun tags(said: String) = VoiceCommand.parseLocal(said, sexual, emptyList()).types

    @Test fun tagsEveryPartOfANote() {
        val stroke = tags("Erection starting to build, stroking gently along the shaft with my fingertips")
        assertTrue(stroke.toString(), "stimulation" in stroke)
        assertTrue(stroke.toString(), "erection" in stroke)
        assertFalse(stroke.toString(), "symptom" in stroke)

        val table = tags("Positioning myself on the table to get comfortable")
        assertTrue(table.toString(), "position" in table)
        assertFalse(table.toString(), "symptom" in table)
    }

    @Test fun keywordTaggingHandlesTheHardCases() {
        assertFalse("stimulation" in tags("Haven't started masturbating yet, just getting set up."))
        assertTrue("stimulation" in tags("Settled in, starting masturbation."))
        val pre = tags("Getting firm, some pre-ejaculate showing at the tip.")
        assertTrue(pre.toString(), "finding" in pre)
        assertTrue(pre.toString(), pre.none { it in setOf("near", "orgasm", "ejaculation") })
        assertTrue("erection" in tags("Using the sleeve now with a moderate erection."))
        assertTrue("resolution" in tags("Coming down now, breathing slowing."))
        // 0.59: voiding is its own tag, not a plain event.
        assertTrue("void" in tags("Stand by. Stream started. Still going. Last few dribbles, and done."))
        assertTrue("void" in tags("Urinating now."))
        assertFalse("void" in tags("Pressure is steady, no urge."))
    }

    @Test fun playByPlayKeepsWhenEachPartWasSaid() {
        val t0 = 1_800_000_000_000L
        val words = listOf("stand" to 0, "by" to 400, "stream" to 6_000, "started" to 6_400, "still" to 14_000, "going" to 14_300,
            "and" to 22_000, "done" to 22_300).map { (w, ms) -> com.pulsepointlabs.sarahmonitor.session.PlayByPlay.Word(t0 + ms, w) }
        val lines = com.pulsepointlabs.sarahmonitor.session.PlayByPlay.lines("Stand by. Stream started. Still going. And done.", words)
        assertEquals(listOf(0L, 6_000L, 14_000L, 22_000L), lines.map { it.atMs - t0 })
        // The cloud heard a word the phone didn't: placed in order, not dropped.
        val fuzzy = com.pulsepointlabs.sarahmonitor.session.PlayByPlay.lines("Stand by. Okay, the stream started. And done.", words)
        assertEquals(3, fuzzy.size)
        assertTrue(fuzzy.zipWithNext().all { (a, b) -> a.atMs <= b.atMs })
        // A short note gets no times.
        assertNull(com.pulsepointlabs.sarahmonitor.session.PlayByPlay.stamps("One. Two.", words.take(4)))
        val stamped = com.pulsepointlabs.sarahmonitor.session.PlayByPlay.stamps("Stand by. Stream started. And done.", words, java.time.ZoneOffset.UTC)!!
        assertTrue(stamped, stamped.lines()[1].endsWith("  Stream started."))
    }

    @Test fun pillSaysWhatWasSaved() {
        assertEquals("Stimulation + Erection" to "the note", ListenState.savedParts("Stimulation + Erection|the note"))
        assertEquals("Event" to null, ListenState.savedParts("Event"))
        assertNull(ListenState.savedParts(null))
    }
}
