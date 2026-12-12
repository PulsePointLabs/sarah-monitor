package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.StressVoice
import com.pulsepointlabs.sarahmonitor.response.SarahNotebook
import com.pulsepointlabs.sarahmonitor.response.SarahNotebook.Entry
import com.pulsepointlabs.sarahmonitor.response.SarahNotebook.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.69.2: what he teaches her in the chat reaches her stress check-ins, and they stop blaming what he's watching. */
class StressLessonsTest {
    private val lesson = Entry("l1", Kind.Lesson, "Don't put his stress climbs down to what he's watching.", 1L)
    private val fact = Entry("f1", Kind.Fact, "The dogs are called Rex and Bo.", 2L)
    private val gone = Entry("l2", Kind.Lesson, "An undone lesson.", 3L, retired = 4L)
    private val flag = Entry("x1", Kind.Flag, "An app bug report.", 5L)

    @Test fun witnessCheckInsUsedToGetNoLessons() {
        // Up to 0.69.1 the check-in's system prompt was the stress rules plus her personality: no notebook at all.
        val old = StressVoice.SYSTEM_PROMPT + "\n\nVOICE"
        assertFalse(old.contains(lesson.text))
        assertTrue(StressVoice.system("VOICE", SarahNotebook.voiceBlock(listOf(lesson), true)).contains(lesson.text))
    }

    @Test fun voiceBlockCarriesActiveLessonsAndFactsOnly() {
        val b = SarahNotebook.voiceBlock(listOf(lesson, fact, gone, flag), lessonsOn = true)
        assertTrue(b.contains(lesson.text)); assertTrue(b.contains(fact.text))
        assertFalse(b.contains(gone.text)); assertFalse(b.contains(flag.text))
        assertTrue(b.contains("Follow every one"))
        // Lessons switched off in Settings: facts still go, lessons don't.
        val off = SarahNotebook.voiceBlock(listOf(lesson, fact), lessonsOn = false)
        assertFalse(off.contains(lesson.text)); assertTrue(off.contains(fact.text))
        assertEquals("", SarahNotebook.voiceBlock(listOf(flag), true))
    }

    @Test fun stressRulesNoLongerStartFromWhatHesWatching() {
        val p = StressVoice.SYSTEM_PROMPT
        assertFalse(p.contains("Start from what he is doing"))
        assertTrue(p.contains("never the reason a reading moved"))
        assertTrue(p.contains("Most check-ins are statements"))
        assertTrue(p.contains("sitting around"))
        // Empty notebook: no empty section tacked on.
        assertEquals(StressVoice.SYSTEM_PROMPT + "\n\nVOICE", StressVoice.system("VOICE", ""))
    }
}
