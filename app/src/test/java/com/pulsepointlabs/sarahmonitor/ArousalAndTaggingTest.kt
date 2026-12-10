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
    }

    @Test fun pillSaysWhatWasSaved() {
        assertEquals("Stimulation + Erection" to "the note", ListenState.savedParts("Stimulation + Erection|the note"))
        assertEquals("Event" to null, ListenState.savedParts("Event"))
        assertNull(ListenState.savedParts(null))
    }
}
