package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.audio.AlertMode
import com.pulsepointlabs.sarahmonitor.audio.AlertTurn
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.69.1: an alert set to Tone + voice never plays its tone without its voice. */
class AlertTurnTest {
    /** A fake clock and voice: he's talking to Sarah until [freeAt] ms. */
    private class World(val freeAt: Long) {
        var t = 0L
        val heard = mutableListOf<String>()
        val clock = { t }
        val sleep: suspend (Long) -> Unit = { t += it }
        val holding = { t < freeAt }
        /** The real turn: wait for her voice (as AudioEngine.say does), then [before], then her words. */
        suspend fun voiceTurn(maxWait: Long, before: suspend () -> Unit): String? {
            AlertTurn.waitFree(false, maxWait, holding, { null }, clock, sleep)?.let { return it }
            before()
            heard += "voice@$t"
            return null
        }
    }

    @Test fun witnessOldOrderGaveAToneAndNoVoice() = runBlocking {
        // Up to 0.69.0: tone first, then the voice waited 20 s for him to finish talking to Sarah, then gave up.
        val w = World(freeAt = 25_000L)
        w.heard += "tone@${w.t}"
        val why = AlertTurn.waitFree(false, 20_000L, w.holding, { null }, w.clock, w.sleep)
        if (why == null) w.heard += "voice@${w.t}"
        assertEquals(listOf("tone@0"), w.heard)
        assertEquals("you were talking to Sarah or dictating", why)
    }

    @Test fun toneAndVoiceComeTogetherOnceSheIsFree() = runBlocking {
        val w = World(freeAt = 25_000L)
        val why = AlertTurn.run(AlertMode.Both, { w.heard += "tone@${w.t}" }) { before -> w.voiceTurn(AlertTurn.waitMs(false), before) }
        assertNull(why)
        assertEquals(2, w.heard.size)
        assertTrue(w.heard[0].startsWith("tone@")); assertTrue(w.heard[1].startsWith("voice@"))
        // Tone right before the voice, not 25 s ahead of it.
        assertEquals(w.heard[0].substringAfter('@'), w.heard[1].substringAfter('@'))
        assertTrue(w.t >= 25_000L)
    }

    @Test fun whenSheCantSpeakThereIsNoLoneTone() = runBlocking {
        val w = World(freeAt = Long.MAX_VALUE)
        val why = AlertTurn.run(AlertMode.Both, { w.heard += "tone" }) { before -> w.voiceTurn(AlertTurn.waitMs(false), before) }
        assertEquals(emptyList<String>(), w.heard)
        assertEquals("NOT SAID (no tone either): you were talking to Sarah or dictating", AlertTurn.outcome(AlertMode.Both, why))
    }

    @Test fun toneOnlyAndVoiceOnlyStillWork() = runBlocking {
        val w = World(freeAt = 0L)
        AlertTurn.run(AlertMode.Tone, { w.heard += "tone" }) { error("no voice for a tone-only alert") }
        AlertTurn.run(AlertMode.Voice, { w.heard += "tone" }) { before -> w.voiceTurn(30_000L, before) }
        assertEquals(listOf("tone", "voice@0"), w.heard)
        assertEquals("tone + voice", AlertTurn.outcome(AlertMode.Both, null))
    }

    @Test fun aHighAlertWaitsLonger() {
        assertEquals(60_000L, AlertTurn.waitMs(true)); assertEquals(30_000L, AlertTurn.waitMs(false))
    }

    @Test fun callsStillWinAndUrgentSkipsTheTalkWait() = runBlocking {
        var t = 0L
        val why = AlertTurn.waitFree(false, 30_000L, { false }, { "phone call" }, { t }, { t += it })
        assertEquals("phone call", why)
        assertNull(AlertTurn.waitFree(true, 30_000L, { true }, { null }, { t }, { t += it }))
    }
}
