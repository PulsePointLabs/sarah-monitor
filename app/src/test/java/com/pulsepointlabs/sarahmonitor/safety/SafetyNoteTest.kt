package com.pulsepointlabs.sarahmonitor.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The alert page's note: only health sentences go to Claude, and nothing personal or sexual ever comes back out. */
class SafetyNoteTest {
    private val said = listOf(
        1_000L to "My chest feels tight and I'm a little dizzy. Anyway the video was great.",
        2_000L to "I'm so aroused right now, my heart is pounding.",
        3_000L to "Took my blood pressure pill around nine.",
        4_000L to "Talked to my brother about money, felt sick after.",
        5_000L to "What should we watch tonight?",
        6_000L to "The plug is in and I feel lightheaded."
    )

    @Test fun onlyHealthSentencesWithNothingBlockedAreKept() {
        val picked = SafetyNote.candidates(said).map { it.second }
        assertEquals(listOf("My chest feels tight and I'm a little dizzy.", "Took my blood pressure pill around nine."), picked)
    }

    @Test fun noteWithAnythingBlockedIsThrownOut() {
        assertNull(SafetyNote.accept("At 1:14 AM he said his chest felt tight during a session."))
        assertNull(SafetyNote.accept("He felt dizzy while aroused."))
        assertNull(SafetyNote.accept("He told his partner he felt faint."))
        assertNull(SafetyNote.accept("NONE"))
        assertNull(SafetyNote.accept("  "))
        assertNull(SafetyNote.accept(null))
    }

    @Test fun cleanNoteIsKept() {
        val n = "At 1:14 AM he said his chest felt tight and he was a little dizzy. At 9:00 PM he took a blood pressure pill."
        assertEquals(n, SafetyNote.accept(n))
    }

    @Test fun promptCarriesOnlyThePickedLines() {
        val p = SafetyNote.prompt("Ben", "Hard fall", { "t$it" }, SafetyNote.candidates(said))
        assertTrue(p.contains("t1000: My chest feels tight"))
        assertTrue(!p.contains("video") && !p.contains("aroused") && !p.contains("brother") && !p.contains("plug"))
    }
}
