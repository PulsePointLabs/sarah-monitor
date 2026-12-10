package com.pulsepointlabs.sarahmonitor.session

/**
 * 0.58: a recording nobody is in. One ran 263 hours after the app restarted mid-session, and alerts kept coming after
 * he thought it had ended. After [QUIET_MS] with nothing arriving (no beats, no pressure, no note) Sarah asks "End the
 * session?"; if nobody answers it ends on its own [GRACE_MS] later, at the moment the data stopped. A recording that's
 * been empty for [STALE_MS] (an app restart hours later) ends right away. Pure; unit-tested.
 */
object OrphanWatch {
    const val QUIET_MS = 10 * 60_000L
    const val GRACE_MS = 5 * 60_000L
    const val STALE_MS = 6 * 60 * 60_000L
    /** "Keep going" holds the question off this long. */
    const val KEEP_MS = 30 * 60_000L

    data class Ask(val sessionId: String, val lastDataAt: Long, val askedAt: Long) {
        val endsAt: Long get() = askedAt + GRACE_MS
    }

    sealed interface Step {
        data object Fine : Step
        data class AskNow(val ask: Ask) : Step
        data class EndNow(val at: Long) : Step
    }

    fun step(sessionId: String, startedAt: Long, lastDataAt: Long?, now: Long, asked: Ask?, keptUntil: Long): Step {
        val last = maxOf(lastDataAt ?: startedAt, startedAt)
        val quiet = now - last
        if (quiet < QUIET_MS) return Step.Fine
        // Nothing for hours: there's nobody to ask.
        if (quiet >= STALE_MS) return Step.EndNow(last)
        if (now < keptUntil) return Step.Fine
        val a = asked?.takeIf { it.sessionId == sessionId } ?: return Step.AskNow(Ask(sessionId, last, now))
        return if (now >= a.endsAt) Step.EndNow(last) else Step.AskNow(a.copy(lastDataAt = last))
    }
}
