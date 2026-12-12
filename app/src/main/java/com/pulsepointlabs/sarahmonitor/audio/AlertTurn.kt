package com.pulsepointlabs.sarahmonitor.audio

/**
 * 0.69.1: one alert's turn. Up to 0.69.0 the tone played the moment an alert fired, and only then did her voice wait for
 * its turn (him talking to Sarah, her reading a reply). Past 20 s the line was dropped without a word, so he heard a
 * tone and then nothing. Now, when an alert has a voice, the tone goes inside her turn, right before she speaks: tone
 * and voice together, or neither (and the log says why). Pure; unit-tested with fakes.
 */
object AlertTurn {
    /**
     * [voiceTurn] waits for her voice to be free and runs the block it's given right before she speaks; it returns
     * null when she said it, or why she couldn't. Returns that.
     */
    suspend fun run(mode: AlertMode, tone: suspend () -> Unit, voiceTurn: suspend (before: suspend () -> Unit) -> String?): String? {
        if (!mode.voice) {
            if (mode.tone) tone()
            return null
        }
        return voiceTurn { if (mode.tone) tone() }
    }

    /** How long an alert's voice waits for its turn: a high one is still worth saying a minute late. */
    fun waitMs(high: Boolean): Long = if (high) 60_000L else 30_000L

    /** The voice log's line for one alert. Pure; unit-tested. */
    fun outcome(mode: AlertMode, notSaid: String?): String = when {
        notSaid != null -> "NOT SAID (no tone either): $notSaid"
        mode.tone && mode.voice -> "tone + voice"
        mode.voice -> "voice"
        mode.tone -> "tone"
        else -> "vibrate only"
    }

    /**
     * Waits for her voice to be free: nobody else holding the media for talking to her or dictating ([othersHolding]),
     * nothing else in a conversation ([otherAudio]). Null when free, else why not after [maxWaitMs]. Pure; unit-tested.
     */
    suspend fun waitFree(
        urgent: Boolean, maxWaitMs: Long, othersHolding: () -> Boolean, otherAudio: () -> String?,
        clock: () -> Long = System::currentTimeMillis, sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) }
    ): String? {
        val asked = clock()
        if (!urgent) {
            while (othersHolding() && clock() - asked < maxWaitMs) sleep(150)
            if (othersHolding()) return "you were talking to Sarah or dictating"
        }
        // Never talk over a phone call or a voice chat: she'd take audio focus and cut it off.
        var other = otherAudio()
        while (other != null && clock() - asked < maxWaitMs) { sleep(500); other = otherAudio() }
        return other
    }
}
