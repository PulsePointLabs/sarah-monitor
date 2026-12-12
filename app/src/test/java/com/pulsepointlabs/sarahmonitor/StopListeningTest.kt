package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.overlay.STOPPABLE
import com.pulsepointlabs.sarahmonitor.session.ListenState
import com.pulsepointlabs.sarahmonitor.session.LocalEars
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.70.1: a way out of listening (she sat listening to a body cam video with no off switch). */
class StopListeningTest {

    @Test fun saidStopEndsTheNote() {
        listOf("sarah stop listening", "okay stop listening", "Stop listening.", "the officer said something, stop listening", "quit listening")
            .forEach { assertTrue(it, LocalEars.stopAsked(it)) }
    }

    @Test fun ordinaryNotesAndCommandsDoNot() {
        listOf(
            "sarah stop", "sarah stop the beep", "never mind", "cancel that", "the stop sign was missing",
            "i need to stop at the store later", "cancel my appointment friday", "sarah i'm starting the second joint"
        ).forEach { assertFalse(it, LocalEars.stopAsked(it)) }
    }

    @Test fun pillStopsWhileListeningAndBeforeSheActs() {
        assertTrue(ListenState.Phase.Listening in STOPPABLE)
        assertTrue(ListenState.Phase.Working in STOPPABLE)
        assertFalse("nothing to stop once it's filed", ListenState.Phase.Done in STOPPABLE)
    }

    @Test fun stopNeedsAPauseAfterIt() {
        assertTrue(LocalEars.STOP_PAUSE_MS >= 500)
    }
}

/** 0.70.3: a reply that "finished" faster than its words could be said is caught and said again. */
class LineTimingTest {
    @Test fun aRealReplyTakesLongerThanTheFloor() {
        // 40 words at 2.5 words a second is 16 s; the floor is well under that, and well over "under a second".
        val floor = com.pulsepointlabs.sarahmonitor.audio.LineTiming.minMs(40)
        assertTrue(floor in 2_000L..8_000L)
        assertTrue(com.pulsepointlabs.sarahmonitor.audio.LineTiming.minMs(4) < 1_000L)
    }
}

/** 0.70.3: the pill says what she's doing after "Saving" and stays until she talks. */
class PillStepsTest {
    @Test fun stepsShowAndHerVoiceClearsThem() {
        val L = ListenState
        L.off(); L.listening(1L, 0, 2_000, 0.5f, false); L.heard(); Thread.sleep(5); L.working()
        L.step("Sarah's thinking…")
        assertTrue(L.state.value.waitVoice)
        assertTrue(com.pulsepointlabs.sarahmonitor.overlay.InBarWords.of(L.state.value, null) == "Sarah's thinking…")
        L.done(); L.step("Getting her voice ready…")
        L.voiceStarted()
        assertTrue("her voice started: pill gone", L.state.value.phase == ListenState.Phase.Off)
    }

    @Test fun aProblemStaysToBeRead() {
        val L = ListenState
        L.off(); L.listening(2L, 0, 2_000, 0.5f, false); L.heard(); L.working()
        L.step("No answer: the Anthropic account is out of credit", problem = true)
        L.voiceStarted()
        assertTrue(L.state.value.phase != ListenState.Phase.Off)
        assertFalse(L.state.value.waitVoice)
        L.off()
    }
}

/** 0.70.6: the problem report's lines read cleanly (one event per line, no pipes or newlines inside a value). */
class DiagLogLineTest {
    @Test fun oneCleanLine() {
        val l = com.pulsepointlabs.sarahmonitor.core.DiagLog.line(0L, "speech", "not said", listOf("why" to "a call | or\nchat", "ms" to 12, "skip" to null), java.time.ZoneOffset.UTC)
        org.junit.Assert.assertEquals("1970-01-01 00:00:00.000 | speech | not said | why=\"a call / or chat\" ms=12", l)
    }
}
