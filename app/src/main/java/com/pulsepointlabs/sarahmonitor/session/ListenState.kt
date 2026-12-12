package com.pulsepointlabs.sarahmonitor.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 0.53: what Sarah's ears are doing after he says her name, for the little pill at the bottom of the screen:
 * listening (and how long she'll wait through a pause before she takes it as done), "got it", working on it, done,
 * gone. Written by [LocalEars] and [HandsFree]; read by the listening pill. Never shown for always-listening notes
 * (those are made without her name and would flash at every sentence).
 */
object ListenState {
    enum class Phase { Off, Listening, Heard, Working, Done }

    data class State(
        val phase: Phase = Phase.Off,
        /** When this note started (wall clock), for the elapsed time. */
        val startedAt: Long = 0L,
        /** How long he's been quiet, and how long a pause she'll wait through right now (ms). */
        val quietMs: Int = 0,
        val needMs: Int = 0,
        /** 0–1 mic level, for the pulse. */
        val level: Float = 0f,
        /** Answering her question (no name needed) rather than a note. */
        val answering: Boolean = false,
        /** Done: what happened ("Logged · Activity"), or null for just a check. */
        val doneText: String? = null,
        /** Bumped on every change of phase, so the pill can time its own fade. */
        val seq: Int = 0,
        /** 0.70.3: what she's doing after "Saving" ("Sarah's thinking…"), or what went wrong, in plain words. */
        val step: String? = null,
        val problem: Boolean = false,
        /** 0.70.3: she's going to answer out loud: the pill stays until she starts talking (or a problem shows). */
        val waitVoice: Boolean = false
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** Extra wait he asked for by tapping the pill (ms), cleared when a new note starts. */
    @Volatile var extraMs: Int = 0
        private set

    /** Tapped "keep listening": a longer pause is fine this time (up to [MAX_EXTRA_MS] in all). */
    fun keepListening() {
        if (_state.value.phase != Phase.Listening) return
        extraMs = (extraMs + EXTRA_PER_TAP_MS).coerceAtMost(MAX_EXTRA_MS)
    }

    @Synchronized
    fun listening(startedAt: Long, quietMs: Int, needMs: Int, level: Float, answering: Boolean) {
        val s = _state.value
        val fresh = s.phase != Phase.Listening
        if (fresh && s.startedAt != startedAt) extraMs = 0
        _state.value = s.copy(
            phase = Phase.Listening, startedAt = startedAt, quietMs = quietMs, needMs = needMs, level = level,
            answering = answering, doneText = null, seq = if (fresh) s.seq + 1 else s.seq,
            step = if (fresh) null else s.step, problem = if (fresh) false else s.problem, waitVoice = if (fresh) false else s.waitVoice
        )
    }

    /** The note ended: she has all of it. */
    @Synchronized
    fun heard() { val s = _state.value; _state.value = s.copy(phase = Phase.Heard, quietMs = 0, level = 0f, seq = s.seq + 1) }

    /** She's transcribing, filing or thinking about her answer. */
    @Synchronized
    fun working() {
        val s = _state.value
        // Only from "got it": if he carried on talking it's listening again, and that wins.
        if (s.phase != Phase.Heard) return
        _state.value = s.copy(phase = Phase.Working, seq = s.seq + 1)
    }

    /** Finished (she's about to answer out loud, or it's filed). The pill shows a check briefly, then goes. */
    @Synchronized
    fun done(text: String? = null) {
        val s = _state.value
        if (s.phase == Phase.Off || s.phase == Phase.Listening) return
        _state.value = s.copy(phase = Phase.Done, doneText = text ?: s.doneText, seq = s.seq + 1)
    }

    /**
     * What was filed, if the pill is still up for this note (it replaces the old "Sarah logged" toast). False when the
     * pill has already gone, so the caller can decide what else to show.
     */
    @Synchronized
    fun filed(text: String): Boolean {
        val s = _state.value
        if (s.phase !in setOf(Phase.Heard, Phase.Working, Phase.Done)) return false
        _state.value = s.copy(phase = Phase.Done, doneText = text, seq = s.seq + 1)
        return true
    }

    /**
     * 0.70.3: what she's doing now, shown under the pill's title until she starts talking. [waitVoice]: she will answer
     * out loud, so the pill waits for her voice; a [problem] stays a few seconds so it can be read, then goes.
     */
    @Synchronized
    fun step(text: String, problem: Boolean = false, waitVoice: Boolean = !problem) {
        val s = _state.value
        if (s.phase == Phase.Off || s.phase == Phase.Listening) return
        _state.value = s.copy(step = text, problem = problem, waitVoice = waitVoice, seq = s.seq + 1)
    }

    /** 0.70.3: her voice has started: the pill has done its job. */
    @Synchronized
    fun voiceStarted() { val s = _state.value; if (s.phase != Phase.Listening && s.phase != Phase.Off && s.waitVoice && !s.problem) off() }

    /** How long the pill waits for her voice before going anyway. */
    const val VOICE_WAIT_MS = 45_000L
    /** A problem stays this long. */
    const val PROBLEM_MS = 7_000L

    /** Nothing to show (a bare "Sarah" and silence, a false wake, the mic stopped). */
    @Synchronized
    fun off() { val s = _state.value; if (s.phase != Phase.Off) _state.value = s.copy(phase = Phase.Off, level = 0f, seq = s.seq + 1, step = null, problem = false, waitVoice = false) }

    /** Off, if the pill is still showing the change numbered [seq] (used for the pill's own timers). */
    @Synchronized
    fun offIfStill(seq: Int) { if (_state.value.seq == seq) off() }

    /**
     * Seconds left before she takes a pause as the end, for the pill: null while he's talking (or barely paused).
     * Pure; unit-tested.
     */
    fun secondsLeft(quietMs: Int, needMs: Int): Double? {
        if (quietMs < SHOW_COUNTDOWN_AFTER_MS || needMs <= 0) return null
        return ((needMs - quietMs).coerceAtLeast(0) / 1000.0)
    }

    /** How full the ring is: 1 while talking, draining to 0 over the pause she'll wait through. Pure; unit-tested. */
    fun ringFraction(quietMs: Int, needMs: Int): Float =
        if (needMs <= 0) 1f else (1f - quietMs.toFloat() / needMs).coerceIn(0f, 1f)

    /** "0:42", "12:05". Pure; unit-tested. */
    fun elapsed(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "${s / 60}:${(s % 60).toString().padStart(2, '0')}" }

    /** The countdown shows once a pause is longer than a breath between words. */
    const val SHOW_COUNTDOWN_AFTER_MS = 500
    const val EXTRA_PER_TAP_MS = 6_000
    const val MAX_EXTRA_MS = 20_000
    /** "Got it" stays at least this long before "working", so it can be read. */
    const val HEARD_MS = 700L
    /** The check (and what was filed) stays this long, then the pill fades. */
    const val DONE_MS = 1_800L
    /** 0.58: what was saved and its tags stay long enough to read at a glance. */
    const val SAVED_MS = 4_000L
    /** 0.58: "Saving…" never sits on screen (it stayed up to 90 s while she wrote, covering things). */
    const val WORKING_MAX_MS = 10_000L

    /** "Stimulation + Erection|the note" → the tags and the note, for the pill. Pure. */
    fun savedParts(doneText: String?): Pair<String, String?>? = doneText?.let { t ->
        val i = t.indexOf('|'); if (i < 0) t to null else t.substring(0, i) to t.substring(i + 1).ifBlank { null }
    }
}
