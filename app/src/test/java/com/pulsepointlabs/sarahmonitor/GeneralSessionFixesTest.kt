package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.ble.ConnectionState
import com.pulsepointlabs.sarahmonitor.core.PelvicPulse
import com.pulsepointlabs.sarahmonitor.core.connectionLogKind
import com.pulsepointlabs.sarahmonitor.response.ArousalEngine
import com.pulsepointlabs.sarahmonitor.response.ResponsePhase
import com.pulsepointlabs.sarahmonitor.session.LocalEars
import com.pulsepointlabs.sarahmonitor.session.VoiceCommand
import com.pulsepointlabs.sarahmonitor.session.WhisperTranscriber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.40.1: fixes from a General (non-sexual) evening session. Synthetic inputs only. */
class GeneralSessionFixesTest {
    @Test fun noBuildsOrSexualPhasesWithoutASexualActivity() {
        val e = ArousalEngine()
        e.setClimaxLogic(false)
        (0 until 400).forEach { s -> e.onHeart(s * 1000L, 64, 45.0, 30) }
        (400 until 700).forEach { s -> e.onHeart(s * 1000L, 64 + ((s - 400) / 8).coerceAtMost(36), (45.0 - (s - 400) / 10.0).coerceAtLeast(12.0), 30) }
        var count = 0
        val near = (700 until 820).map { s ->
            if (s % 5 == 0) { count++; e.onPelvic(s * 1000L, 2.0, true, count, PelvicPulse(s * 1000L - 900, s * 1000L - 300, 2.5)) }
            e.onHeart(s * 1000L, 101 + (s - 700) / 30, 12.0, 70)
        }
        val off = (820 until 900).map { s -> e.onHeart(s * 1000L, (104 - (s - 820) / 2).coerceAtLeast(78), 30.0, 30) }
        val all = near + off
        // Heart rate up reads as "warming", never building / plateau / approaching / easing off.
        assertTrue(all.all { it.phase == ResponsePhase.Baseline || it.phase == ResponsePhase.Warming })
        assertEquals(0, off.last().nearClimaxBuilds)
        assertTrue(off.last().builds.isEmpty())
        // "I'm close" doesn't open one either.
        e.onMarker(905_000L, setOf("near"))
        assertTrue(e.current().builds.isEmpty())
    }

    @Test fun transcriberWordListReadBackIsThrownAway() {
        assertTrue(WhisperTranscriber.isJunk(WhisperTranscriber.PROMPT))
        assertTrue(WhisperTranscriber.isJunk("Terms: HR, HRV, RMSSD, SDNN, pNN50, CIVET, H10, Omron."))
        assertTrue(WhisperTranscriber.isJunk("Thanks for watching!"))
        assertTrue(WhisperTranscriber.isJunk("  "))
        assertFalse(WhisperTranscriber.isJunk("Sarah, about a quart in and the cramping's easing."))
        assertFalse(WhisperTranscriber.isJunk("Sarah, heart rate's up, I just walked back from the shower."))
    }

    @Test fun nothingIsFiledUnlessItWasSaidToSarah() {
        // Cloud heard no name and the phone didn't hear "Sarah" either: a false wake, nothing filed.
        assertNull(VoiceCommand.commandFrom("Going to light up and watch a movie.", "going to light up"))
        assertNull(VoiceCommand.commandFrom("Event note for a monitoring session.", ""))
        // Her name, even misspelled, still works.
        assertEquals("cigarette break", VoiceCommand.commandFrom("Sarah, cigarette break.", "sarah cigarette break"))
        assertEquals("balloon inflated with ten mils", VoiceCommand.commandFrom("Zahra, balloon inflated with ten mils.", "sarah balloon inflated with ten mils"))
        // The phone clearly heard "Sarah" and the cloud dropped the name: kept.
        assertEquals("Urge is a seven", VoiceCommand.commandFrom("Urge is a seven.", "sarah urge is a seven"))
    }

    @Test fun nameOnlyWakeIsVetoedWhenOtherWordsAreClearlyHeard() {
        assertTrue(LocalEars.otherSpeech("light it up"))
        assertFalse(LocalEars.otherSpeech("sarah"))
        assertFalse(LocalEars.otherSpeech("sarah urge"))
        assertFalse(LocalEars.otherSpeech(""))
        assertFalse(LocalEars.otherSpeech("huh"))
    }

    @Test fun bothRecognisersMustHearTheName() {
        // Name-only recogniser listening but it didn't hear the name: the full one alone can't wake her.
        assertFalse(LocalEars.wakeAgreed("sarah", grammarVouches = false, grammarSaidName = false))
        assertFalse(LocalEars.wakeAgreed("sara come here", grammarVouches = false, grammarSaidName = false))
        // Both heard it (soundalikes from the full one are fine then).
        assertTrue(LocalEars.wakeAgreed("sarai urge is a seven", grammarVouches = true, grammarSaidName = true))
        // The full one hears other words first (calling the dogs): never, whatever the name-only one thinks.
        assertFalse(LocalEars.wakeAgreed("come here buddy", grammarVouches = true, grammarSaidName = true))
        // Name-only one deaf (she's talking): the full one decides, but only on "sarah" / "sara".
        assertTrue(LocalEars.wakeAgreed("sarah stop", grammarVouches = true, grammarSaidName = false))
        assertFalse(LocalEars.wakeAgreed("zara stop", grammarVouches = true, grammarSaidName = false))
    }

    @Test fun aSensorLeftOffLogsOnceNotEveryRetry() {
        val cycle = listOf(ConnectionState.Connecting, ConnectionState.Reconnecting, ConnectionState.Connecting, ConnectionState.Reconnecting, ConnectionState.Scanning)
        assertEquals(1, cycle.map { connectionLogKind(it) }.distinct().size)
        assertTrue(connectionLogKind(ConnectionState.Connected) != connectionLogKind(ConnectionState.Reconnecting))
    }
}
