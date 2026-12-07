package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.StressVoice
import com.pulsepointlabs.sarahmonitor.response.SarahMemory
import com.pulsepointlabs.sarahmonitor.response.SarahThread
import com.pulsepointlabs.sarahmonitor.session.ListenState
import com.pulsepointlabs.sarahmonitor.session.ListenState.Phase
import com.pulsepointlabs.sarahmonitor.session.LocalEars
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.53: the listening pill, more time on a tap, quick double messages, and no stress line on top of a chat reply. */
class ListeningPillTest {
    @Test fun thePillGoesListeningThenGotItThenWorkingThenDoneThenGone() {
        ListenState.off()
        ListenState.listening(1_000L, 0, 2_000, 0.5f, false)
        assertEquals(Phase.Listening, ListenState.state.value.phase)
        ListenState.heard()
        assertEquals(Phase.Heard, ListenState.state.value.phase)
        ListenState.working()
        assertEquals(Phase.Working, ListenState.state.value.phase)
        // What was filed replaces the old toast while the pill is up.
        assertTrue(ListenState.filed("Logged · Activity"))
        assertEquals(Phase.Done, ListenState.state.value.phase)
        assertEquals("Logged · Activity", ListenState.state.value.doneText)
        val seq = ListenState.state.value.seq
        ListenState.offIfStill(seq)
        assertEquals(Phase.Off, ListenState.state.value.phase)
        // Gone: filing later doesn't bring it back.
        assertFalse(ListenState.filed("Logged · Activity"))
    }

    @Test fun carryingOnTalkingWinsOverWorking() {
        ListenState.off()
        ListenState.listening(1_000L, 0, 2_000, 0.5f, false)
        ListenState.heard()
        // He kept talking before the "working" step: listening again, and the late "working" doesn't override it.
        ListenState.listening(1_000L, 0, 2_000, 0.5f, false)
        ListenState.working()
        assertEquals(Phase.Listening, ListenState.state.value.phase)
        // A stale timer from an earlier state doesn't close it.
        ListenState.offIfStill(-1)
        assertEquals(Phase.Listening, ListenState.state.value.phase)
        ListenState.off()
    }

    @Test fun tappingThePillGivesMoreTimeUpToACap() {
        ListenState.off()
        ListenState.listening(5_000L, 0, 2_000, 0f, false)
        ListenState.keepListening()
        assertEquals(ListenState.EXTRA_PER_TAP_MS, ListenState.extraMs)
        repeat(10) { ListenState.keepListening() }
        assertEquals(ListenState.MAX_EXTRA_MS, ListenState.extraMs)
        // A new note starts fresh.
        ListenState.off()
        ListenState.listening(9_000L, 0, 2_000, 0f, false)
        assertEquals(0, ListenState.extraMs)
        ListenState.off()
        // The ears honor it: 3 s of quiet would end an ordinary note, not one he asked more time for.
        val heard = "sarah I was thinking about the drive down tomorrow"
        assertTrue(LocalEars.phraseOver(3_000, 3_000, heard, 20_000L))
        assertFalse(LocalEars.phraseOver(3_000, 3_000, heard, 20_000L, extraMs = 6_000))
    }

    @Test fun countdownAndRingNumbers() {
        assertNull(ListenState.secondsLeft(200, 2_000))          // a breath between words: no countdown
        assertEquals(1.2, ListenState.secondsLeft(800, 2_000)!!, 1e-9)
        assertEquals(0.0, ListenState.secondsLeft(2_500, 2_000)!!, 1e-9)
        assertEquals(1f, ListenState.ringFraction(0, 2_000))
        assertEquals(0.5f, ListenState.ringFraction(1_000, 2_000))
        assertEquals(0f, ListenState.ringFraction(5_000, 2_000))
        assertEquals("0:42", ListenState.elapsed(42_000L))
        assertEquals("12:05", ListenState.elapsed(725_000L))
    }

    @Test fun aSecondMessageRightBehindTheFirstGetsTheOneReply() {
        val lines = listOf(
            SarahMemory.Line(1_000L, "ben", "Here's what I wrote to a friend -", "Chat", via = "chat"),
            SarahMemory.Line(3_000L, "ben", "The whole message, pasted.", "Chat", via = "chat")
        )
        assertTrue(SarahThread.newerFromHim(lines, 1_000L))      // the first reply is dropped
        assertFalse(SarahThread.newerFromHim(lines, 3_000L))     // the second answers both
    }

    @Test fun noStressLineRightOnTopOfAChatReply() {
        val now = 1_000_000L
        val chat = listOf(SarahMemory.Line(now - 20_000L, "sarah", "Glad that eased off.", null))
        assertTrue(StressVoice.justTalked(chat, now))
        assertFalse(StressVoice.justTalked(chat, now + StressVoice.JUST_TALKED_MS))
        // Her own earlier stress line doesn't hold the next one.
        assertFalse(StressVoice.justTalked(listOf(SarahMemory.Line(now - 5_000L, "sarah", "Easing down now.", "Stress")), now))
    }
}
