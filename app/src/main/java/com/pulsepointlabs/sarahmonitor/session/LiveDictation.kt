package com.pulsepointlabs.sarahmonitor.session

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pulsepointlabs.sarahmonitor.core.ClaudeText
import com.pulsepointlabs.sarahmonitor.core.TranscriptTidy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Talk-to-type for the chat (0.47.1): the words show up as he says them, and Claude puts the punctuation in each
 * time he pauses, so what he sees while talking already reads like a sentence. Same engines and settings as the
 * Mark event box: OpenAI live transcription when a key is saved (Whisper setting included, since that one can't
 * show words live), otherwise Android's recognizer.
 *
 * Compose state, so the UI just reads [text], [settled], [listening], [level], [status].
 */
class LiveDictation(private val context: Context, private val scope: CoroutineScope) {
    /** Everything in the box: what was there before plus what he has said, best punctuation so far. */
    var text by mutableStateOf("")
        private set
    /** How much of [text] Claude has already punctuated (the rest is still arriving). */
    var settled by mutableStateOf(0)
        private set
    var listening by mutableStateOf(false)
        private set
    /** Finishing the last words after he tapped stop. */
    var finishing by mutableStateOf(false)
        private set
    var level by mutableStateOf(0f)
        private set
    var status by mutableStateOf("")
        private set
    /** What went wrong last time (no speech, no mic), for a short note under the box. */
    var problem by mutableStateOf<String?>(null)
        private set
    /** 0.53: during a pause, ms left before it stops by itself (null while he's talking or auto-stop is off). */
    var stopsInMs by mutableStateOf<Int?>(null)
        private set
    /** Which mic is in use, e.g. "Phone mic" or a headset name. */
    var mic by mutableStateOf("")
        private set

    private val main = Handler(Looper.getMainLooper())
    private val android = VoiceNoteRecognizer(context)
    private val realtime = RealtimeTranscriber(context)
    private var live = false
    private var raw = ""
    private var polished: Pair<String, String>? = null
    private var tidyJob: Job? = null
    private var tidyBusy = false
    private var onDone: (String) -> Unit = {}
    private var base = 0
    private var before = ""
    private var holding = false

    private fun ui(block: () -> Unit) = main.post(block)

    /** Starts listening, adding to [existing]. [onDone] gets the final text when it stops by itself. */
    fun start(existing: String, onDone: (String) -> Unit = {}) {
        if (listening || finishing) return
        this.onDone = onDone
        raw = existing; polished = null; text = existing; base = existing.length; before = existing; settled = base
        status = "Listening…"; problem = null; listening = true
        hold(true)
        val key = VoiceSettings.apiKey(context)
        live = VoiceSettings.engine(context) != VoiceSettings.Engine.Android && key.isNotBlank()
        if (live) {
            realtime.start(
                key, existing,
                onText = { t -> ui { heard(t) } },
                onStatus = { s -> ui { if (listening || finishing) status = s } },
                onLevel = { l -> ui { level = l } },
                onError = { s -> ui { if (listening) { problem = s; listening = false; level = 0f; realtime.stop(); hold(false); status = ""; onDone(text) } } },
                onAutoStop = { ui { scope.launch { stop()?.let(onDone) } } },
                onQuiet = { left -> ui { stopsInMs = if (listening) left else null } },
                // 0.71.1: writing to her is thinking out loud. Three seconds of quiet ended his chat dictation mid-thought
                // (Dec 13, 12:20 AM, "I was interrupted trying to talk to you in the chat thread"). Send still ends it at once.
                minAutoStopMs = CHAT_MIN_AUTO_STOP_MS
            )
            mic = realtime.micLabel
        } else {
            mic = "Phone's recognizer"
            android.start(
                existing,
                onText = { heard(it) },
                onStatus = { if (it == "Listening...") status = "Listening…" },
                onError = { problem = it },
                onLevel = { level = it },
                onFinished = { if (listening) { listening = false; level = 0f; hold(false); scope.launch { settle(); onDone(text) } } }
            )
        }
    }

    /**
     * Stops listening and returns the final text once the last words and punctuation are in. Null if it wasn't
     * listening.
     */
    suspend fun stop(): String? {
        if (!listening) return null
        listening = false; level = 0f; stopsInMs = null
        hold(false)
        if (live) {
            finishing = true; status = "Finishing…"
            raw = realtime.finish()
            if (raw.trim() == before.trim()) problem = realtime.lastProblem ?: "No speech recognized"
            show()
        } else android.stop()
        settle()
        return text
    }

    /** Drops listening without waiting for anything (the box is closing). */
    fun cancel() {
        listening = false; finishing = false; level = 0f; stopsInMs = null
        tidyJob?.cancel()
        android.stop(); realtime.stop()
        hold(false)
    }

    /**
     * While he talks the mic is his: hands-free steps aside, Sarah stops mid-line, music or video pauses, and the
     * listening tones play. All put back when he stops.
     */
    private fun hold(on: Boolean) {
        if (on == holding) return
        holding = on
        val recording = com.pulsepointlabs.sarahmonitor.core.MonitorHub.session.value != null
        if (on) {
            com.pulsepointlabs.sarahmonitor.core.MonitorHub.handsFree.pause(true, recording)
            com.pulsepointlabs.sarahmonitor.core.MonitorHub.audio.hush("live dictation started")
            com.pulsepointlabs.sarahmonitor.audio.MediaHold.acquire("chat-dictation")
        } else {
            com.pulsepointlabs.sarahmonitor.audio.MediaHold.release("chat-dictation")
            com.pulsepointlabs.sarahmonitor.core.MonitorHub.handsFree.pause(false, recording)
        }
        com.pulsepointlabs.sarahmonitor.core.MonitorHub.audio.listenCue(on)
    }

    fun release() { cancel(); realtime.release() }

    private fun heard(t: String) {
        if (!listening) return
        raw = t
        show()
        // Each time the words pause for a moment, Claude re-punctuates everything said so far (same words).
        tidyJob?.cancel()
        if (!canTidy()) return
        tidyJob = scope.launch {
            delay(700)
            if (tidyBusy) return@launch
            tidyBusy = true
            // Not cancelled by new words: the answer still applies to the part he'd said by then.
            scope.launch {
                try { tidy(raw) } finally { tidyBusy = false }
            }
        }
    }

    private suspend fun tidy(src: String) {
        if (src.isBlank() || polished?.first == src) return
        val out = TranscriptTidy.tidy(src) ?: return
        if (raw.startsWith(stem(src))) { polished = src to out; show() }
    }

    /** The last pass: punctuate whatever the live passes didn't reach. */
    private suspend fun settle() {
        tidyJob?.cancel()
        if (raw.isNotBlank() && polished?.first != raw && canTidy()) {
            status = "Adding punctuation…"
            finishing = true
            tidy(raw)
        }
        show()
        finishing = false
        status = ""
        settled = text.length
    }

    private fun show() {
        val (t, s) = merge(raw, polished)
        text = t; settled = maxOf(s, base).coerceAtMost(t.length)
    }

    private fun canTidy() = VoiceSettings.tidyWithClaude(context) && ClaudeText.available

    companion object {
        const val CHAT_MIN_AUTO_STOP_MS = 10_000
        /** Ignores trailing punctuation: when he keeps talking, the end of the earlier part can change ("." → ","). */
        fun stem(t: String) = t.trimEnd { it in ".,…!?;: " }

        /**
         * What to show for [raw] words so far, given Claude's punctuated version of an earlier part ([polished] =
         * source to result): that version, then the words said since. Also how many characters of it are settled.
         * Pure; unit-tested.
         */
        fun merge(raw: String, polished: Pair<String, String>?): Pair<String, Int> {
            val (src, out) = polished ?: return raw to 0
            val k = stem(src)
            if (!raw.startsWith(k)) return raw to 0
            val head = stem(out)
            return (head + raw.removePrefix(k)) to head.length
        }
    }
}
