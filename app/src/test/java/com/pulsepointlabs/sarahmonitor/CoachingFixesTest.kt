package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.Sentences
import com.pulsepointlabs.sarahmonitor.core.StressVoice
import com.pulsepointlabs.sarahmonitor.response.SarahChat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.76.8: what Sarah got wrong on the night of Dec 16. */
class CoachingFixesTest {
    @Test fun aTitleIsNotTheEndOfASentence() {
        assertEquals(listOf("You saw Dr. Fina today.", "Good."), Sentences.split("You saw Dr. Fina today. Good."))
        assertEquals(2, Sentences.split("It was 9 p.m. when he called. Then quiet.").size)
    }

    @Test fun aCutReplyNeverEndsOnDr() {
        val reply = "Weak as you are, you still got your people lined up today. Dr. Fina's team checking the valve around Christmas is real progress, and the psych team knows where you are now."
        val cut = SarahChat.fitWords(reply, 30)
        assertTrue(cut, !cut.endsWith("Dr."))
        assertEquals(reply, SarahChat.fitWords(reply, 60))
    }

    @Test fun heartRateAndHrvReadoutsAreDropped() {
        // The shape of the Dec 16 11:06 PM check-in he asked to stop.
        val line = "It's easing now. Your heart's come back down to 104 from 118 a few minutes ago. Your HRV is still holding tight near 5 milliseconds, but the rest of you is letting go a little."
        assertEquals("It's easing now.", StressVoice.noReadout(line))
        assertEquals("You're up around {stress|31}. That's the replay again; let it sit.", StressVoice.noReadout("You're up around {stress|31}. That's the replay again; let it sit."))
        assertNull(StressVoice.noReadout("Heart rate {hr|110}, HRV 6 milliseconds."))
    }

    @Test fun aLongOpenNoteGetsRoom() {
        assertEquals(60, SarahChat.replyWords("note", false, false, 20))
        assertEquals(130, SarahChat.replyWords("note", false, false, 280))
    }
}
