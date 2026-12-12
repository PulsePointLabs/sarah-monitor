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
        listOf(
            "sarah stop listening", "okay stop listening", "sarah stop", "stop sarah", "never mind", "sarah nevermind",
            "cancel that", "Stop listening.", "okay sarah forget it", "the officer said something, stop listening"
        ).forEach { assertTrue(it, LocalEars.stopAsked(it)) }
    }

    @Test fun ordinaryNotesDoNot() {
        listOf(
            "the stop sign was missing", "i need to stop at the store later", "cancel my appointment friday",
            "never mind the dogs they're fine and walking", "sarah i'm starting the second joint",
            "sarah the lab prep is going slowly and the protein shake helped, never mind"
        ).forEach { assertFalse(it, LocalEars.stopAsked(it)) }
    }

    @Test fun pillStopsWhileListeningAndBeforeSheActs() {
        assertTrue(ListenState.Phase.Listening in STOPPABLE)
        assertTrue(ListenState.Phase.Working in STOPPABLE)
        assertFalse("nothing to stop once it's filed", ListenState.Phase.Done in STOPPABLE)
    }

    @Test fun otherAppsAudioLimitIsShort() {
        assertTrue(LocalEars.OTHER_MEDIA_MS in 5_000..10_000)
        assertTrue("pause is pressed before anything is dropped", LocalEars.PAUSE_PRESS_MS < LocalEars.OTHER_MEDIA_MS)
    }
}
