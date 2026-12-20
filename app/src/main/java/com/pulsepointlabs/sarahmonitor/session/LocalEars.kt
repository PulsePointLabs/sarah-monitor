package com.pulsepointlabs.sarahmonitor.session

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * The offline English speech model (Vosk small, ~40 MB), downloaded once into the app's files and checked
 * against its published SHA-256 before use.
 */
object VoskModel {
    const val NAME = "vosk-model-small-en-us-0.15"
    private const val URL = "https://alphacephei.com/vosk/models/$NAME.zip"
    private const val SHA256 = "30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498"
    @Volatile private var model: org.vosk.Model? = null

    private fun dir(c: Context) = File(c.filesDir, "vosk/$NAME")
    private fun okFile(c: Context) = File(dir(c), ".verified")
    fun ready(c: Context) = okFile(c).exists()

    /** Downloads, verifies and unpacks the model if needed. [progress] gets 0–100. Throws on failure. */
    suspend fun ensure(c: Context, progress: (Int) -> Unit) = withContext(Dispatchers.IO) {
        if (ready(c)) return@withContext
        val tmp = File(c.cacheDir, "$NAME.zip.part")
        val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
        client.newCall(Request.Builder().url(URL).build()).execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("Model download failed (${r.code})")
            val body = r.body ?: throw IllegalStateException("Model download was empty")
            val total = body.contentLength().takeIf { it > 0 } ?: 41_000_000L
            val digest = MessageDigest.getInstance("SHA-256")
            body.byteStream().use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var last = -1
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        out.write(buf, 0, n); digest.update(buf, 0, n); done += n
                        val pct = (done * 100 / total).toInt().coerceIn(0, 99)
                        if (pct != last) { last = pct; progress(pct) }
                    }
                }
            }
            val hex = digest.digest().joinToString("") { "%02x".format(it) }
            if (hex != SHA256) { tmp.delete(); throw IllegalStateException("Model checksum didn't match; not using it") }
        }
        val target = dir(c)
        target.deleteRecursively(); target.mkdirs()
        ZipInputStream(tmp.inputStream()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val rel = e.name.substringAfter('/', "")
                if (rel.isEmpty() || rel.contains("..")) continue
                val f = File(target, rel)
                if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { zip.copyTo(it) } }
            }
        }
        tmp.delete()
        okFile(c).writeText(SHA256)
        progress(100)
    }

    /** Loads (once) and returns the model. Call off the main thread. */
    @Synchronized
    fun load(c: Context): org.vosk.Model = model ?: org.vosk.Model(dir(c).absolutePath).also { model = it }
}

/** The last [seconds] of 16 kHz mono PCM, addressable by absolute sample index. Pure; unit-tested. */
class PcmRing(seconds: Int, private val rate: Int = 16_000) {
    private val buf = ShortArray(seconds * rate)
    /** Samples written so far (absolute index of the next sample). */
    var written = 0L
        private set

    fun write(samples: ShortArray, n: Int) {
        for (i in 0 until n) { buf[((written + i) % buf.size).toInt()] = samples[i] }
        written += n
    }

    /** Samples [from, to), clipped to what's still held. */
    fun slice(from: Long, to: Long): ShortArray {
        val start = maxOf(from, written - buf.size, 0L)
        val end = minOf(to, written)
        if (end <= start) return ShortArray(0)
        return ShortArray((end - start).toInt()) { buf[((start + it) % buf.size).toInt()] }
    }
}

/**
 * Hands-free "ears", all on the phone: a continuous mic stream into a rolling buffer, an offline recogniser
 * that only has to notice "Sarah", and simple voice-activity detection for where a phrase starts and ends.
 *
 * The moment "Sarah" is heard, [onWake] fires once (she stops talking, media pauses, the listening tone plays).
 * Everything you say from there is one note, until you've clearly finished: [END_QUIET_MS] of quiet (a little more
 * for a long note), longer when the last words sound unfinished ("…and the", "…because"), and up to
 * [WAIT_FOR_START_MS] after a bare "Sarah". There's no time limit on a note; new words always count as talking.
 * Its audio goes to [onPhrase]; nothing else ever leaves the phone. A bare "Sarah" followed by silence calls
 * [onNothing].
 */
class LocalEars(
    private val context: Context,
    private val scope: CoroutineScope,
    /** pcm (16 kHz), when the phrase started (wall clock), what the offline recogniser heard, and whether it was
     *  picked up without her name (always-listening mode). */
    /** [words]: each word the phone heard with its clock time (0.59: play-by-play notes get times per sentence). */
    private val onPhrase: (pcm: ShortArray, startedAtMs: Long, offlineText: String, ambient: Boolean, words: List<PlayByPlay.Word>) -> Unit,
    private val onWake: (heard: String) -> Unit,
    private val onNothing: () -> Unit,
    private val onProblem: (String) -> Unit,
    /**
     * False while Sarah is talking or a note is being handled: the name-only recogniser then stays deaf (and for a
     * moment after), because it matched her own voice from the speaker and set off stray listening tones. The full
     * recogniser still works, so "Sarah" can still interrupt her.
     */
    private val nameOnlyAllowed: () -> Boolean = { true },
    /** 0.76.5: her question's answer may be taken now (she's quiet, nothing more to say, her voice has died away). */
    private val answerAllowed: () -> Boolean = { true },
    /** Always listening (0.45.0): his own close-mic speech starts a note without "Sarah". */
    private val ambient: () -> Boolean = { false },
    /**
     * He kept talking after a note ended. True when she hadn't answered or filed it yet and has let it go, so the rest
     * can join it; false when it's too late (it then starts a note of its own only the usual ways).
     */
    private val onResume: () -> Boolean = { false },
    /**
     * 0.60: a long note goes out in pieces while he's still talking ([MAX_PART_MS] of audio each, keyed by the note's
     * start time) so a ten-minute talk never has to sit in memory whole. The note's last piece comes via [onPhrase].
     */
    private val onPart: (pcm: ShortArray, startedAtMs: Long) -> Unit = { _, _ -> },
    /**
     * 0.70.1: the note was thrown away, not finished: he tapped the pill, said "stop listening" / "never mind", or
     * another app's audio (a video) was playing into the mic. [reason] in words; [quiet] = a note made without her name.
     */
    private val onCancel: (reason: String, quiet: Boolean) -> Unit = { _, _ -> }
) {
    /** The note that just ended, which he may still carry on with. */
    private class Ended(val start: Long, val text: String, val silent: Boolean, val atMs: Long, val loudDb: Double, val words: List<PlayByPlay.Word>, val partFrom: Long)

    companion object {
        const val RATE = 16_000
        private const val CHUNK = RATE / 10           // 100 ms
        private const val LEAD_IN = RATE * 3 / 10     // keep 0.3 s before the phrase
        /** An ordinary thought ends after this much quiet (0.50: was 1.5 s, which cut him off between sentences). */
        const val END_QUIET_MS = 2_000
        /** A longer note (you're thinking as you go) gets more room to pause between sentences. */
        const val LONG_NOTE_QUIET_MS = 2_800
        /** Sound with no new words for this long past the usual quiet (a fan, the TV hum) also ends a note. */
        const val WORDLESS_EXTRA_MS = 4_000
        /** …and one that trails off mid-sentence gets this long to carry on. */
        const val UNFINISHED_QUIET_MS = 4_000
        /**
         * After a note ends, he may only have paused: if he carries on within this long and she hasn't answered or
         * filed it yet, the rest joins the same note instead of becoming a second one.
         */
        const val RESUME_MS = 12_000L
        /** A carry-on must be at about his own loudness in that note (not the TV across the room): within this many dB. */
        const val RESUME_DB_BELOW = 12.0
        /** After "Sarah" on its own: how long she waits for you to start. */
        const val WAIT_FOR_START_MS = 6_000
        /**
         * Only a safety net for a stuck mic; a note normally ends on silence, never on the clock. 0.60: was 5 minutes,
         * which cut a long talk in two and lost the second half; long notes now go out in [MAX_PART_MS] pieces.
         */
        const val MAX_PHRASE_MS = 1_200_000
        /** A long note's audio is handed over this much at a time (2 minutes = about 4 MB), while he keeps talking. */
        const val MAX_PART_MS = 120_000
        private val WAKE = Regex("^(?:(?:ok|okay|hey|hi|so|um|uh)\\s+)?(sarah|sara|sarra|sera|serra|zara|zarah|sahra|sarai|sorah|serah)\\b", RegexOption.IGNORE_CASE)
        /** A tiny vocabulary for the second, wake-only recogniser: it listens for nothing but her name. */
        const val WAKE_GRAMMAR = "[\"sarah\", \"hey sarah\", \"okay sarah\", \"[unk]\"]"
        /** A thought that clearly ended ("…about a quart now.", "…a seven.", "that's it") needs less quiet. */
        const val FINISHED_QUIET_MS = 1_200
        /** The name-only recogniser stays deaf this long after Sarah stops talking (her voice tails off the speaker). */
        const val NAME_ONLY_TAIL_MS = 1_500L
        /** The name-only recogniser must hear "Sarah" this many chunks (100 ms each) in a row to count as agreeing. */
        const val NAME_HITS_NEEDED = 2
        /** How long the name-only recogniser's "heard the name" waits for the full one to agree. */
        const val NAME_AGREE_MS = 2_500L
        /** …within at least this much continuous speech (a cough is shorter). */
        const val MIN_NAME_SPEECH_MS = 450L
        private val FINISHED = setOf("now", "okay", "ok", "thanks", "it", "all", "done", "good", "great", "fine", "out", "ten", "please")
        /** Words a finished thought rarely ends on. */
        private val DANGLING = setOf(
            "and", "but", "or", "so", "because", "cause", "the", "a", "an", "to", "of", "with", "in", "on", "at", "for", "from", "into",
            "my", "his", "her", "your", "its", "it's", "is", "was", "are", "were", "be", "been", "it", "i", "i'm", "im", "that", "which",
            "like", "um", "uh", "er", "hmm", "then", "about", "just", "more", "less", "very", "really", "kind", "sort", "getting", "feeling",
            "feels", "feel", "starting", "still", "also", "when", "while", "if", "as", "than", "some", "this", "there", "where", "what", "how"
        )

        private val NUMBER_WORDS = setOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "twenty", "thirty", "forty", "fifty", "hundred")

        fun startsWithWake(text: String) = WAKE.containsMatchIn(text.trim())

        /** The wake-only recogniser heard her name at the start of what was said (not "[unk]"). Pure; unit-tested. */
        fun grammarWake(text: String): Boolean {
            val w = text.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
            val i = w.indexOfFirst { it == "sarah" }
            return i in 0..1 && w.take(i).all { it == "hey" || it == "okay" }
        }

        /** Quiet needed before a phrase counts as finished, given what's been heard so far. Pure; unit-tested. */
        fun quietNeededMs(heard: String): Int {
            val after = WAKE.find(heard.trim())?.let { heard.trim().substring(it.range.last + 1) } ?: heard
            val words = after.lowercase().split(Regex("[^a-z']+")).filter { it.isNotBlank() }
            val last = words.lastOrNull()
            return when {
                words.isEmpty() -> WAIT_FOR_START_MS
                words.size <= 2 || last in DANGLING -> UNFINISHED_QUIET_MS
                // Sounds finished: a closing word or a number ("…pressure's a six"): move on sooner. A long note
                // (thinking as he goes) still gets the normal pause even then.
                words.size >= 4 && (last in FINISHED || last!!.any { it.isDigit() } || last in NUMBER_WORDS) ->
                    if (words.size >= 20) LONG_NOTE_QUIET_MS else FINISHED_QUIET_MS
                words.size >= 20 -> LONG_NOTE_QUIET_MS
                else -> END_QUIET_MS
            }
        }

        fun wordCount(text: String) = text.lowercase().split(Regex("[^a-z0-9']+")).count { it.isNotBlank() }

        /**
         * Is the note over? [quietMs] = time since the mic last heard speech OR the recogniser last heard a new word
         * (a soft-spoken stretch still counts as talking). [wordlessMs] = time since the last new word at all, which
         * ends a note when steady noise keeps the mic "busy" but nobody's saying anything. Pure; unit-tested.
         */
        fun phraseOver(quietMs: Int, wordlessMs: Int, heard: String, lengthMs: Long, extraMs: Int = 0): Boolean {
            // 0.53: [extraMs] = more time he asked for by tapping the listening pill.
            val need = quietNeededMs(heard) + extraMs
            return quietMs >= need || wordlessMs >= need + WORDLESS_EXTRA_MS || lengthMs >= MAX_PHRASE_MS
        }

        /**
         * Brings a quiet clip up to a healthy level (peaks near −3 dBFS, at most ×8) before transcription. 0.60: in
         * place (the clip is already a copy); a second copy of a five-minute clip ran the phone out of memory.
         */
        fun normalized(pcm: ShortArray): ShortArray {
            var peak = 0
            for (v in pcm) { val a = kotlin.math.abs(v.toInt()); if (a > peak) peak = a }
            if (peak < 50) return pcm
            val gain = (23_000.0 / peak).coerceIn(1.0, 8.0)
            if (gain == 1.0) return pcm
            for (i in pcm.indices) pcm[i] = (pcm[i] * gain).toInt().coerceIn(-32768, 32767).toShort()
            return pcm
        }
        /**
         * Whether the full recogniser's [heard] wakes her: it starts with her name, and the name-only recogniser heard
         * it too ([grammarSaidName]). When the name-only one can't vouch ([grammarVouches] true without it hearing
         * the name: she's talking, or it's missing), only "sarah" or "sara" counts. Pure; unit-tested.
         */
        fun wakeAgreed(heard: String, grammarVouches: Boolean, grammarSaidName: Boolean): Boolean {
            if (!startsWithWake(heard)) return false
            if (grammarSaidName) return true
            return grammarVouches && STRICT_WAKE.containsMatchIn(heard.trim())
        }
        private val STRICT_WAKE = Regex("^(?:(?:ok|okay|hey|hi)\\s+)?sarah?\\b", RegexOption.IGNORE_CASE)

        /**
         * The full recogniser is clearly hearing someone say something else: two or more words that don't start with
         * her name. Pure; unit-tested.
         */
        fun otherSpeech(fullPartial: String): Boolean {
            val t = fullPartial.trim()
            return wordCount(t) >= 2 && !startsWithWake(t)
        }

        private val NOT_CONTENT = setOf("oh", "ah", "uh", "um", "mm", "mmm", "hmm", "huh", "ooh", "oo", "ow", "aah", "ahh", "the", "a", "an", "i", "and", "it", "to", "of", "in", "yeah", "yes", "no", "god", "fuck", "oh god", "[unk]", "hm", "her", "he", "but")

        /** Real words in what the offline recogniser hears (not "oh", "ah", fillers or a lone article). Pure; unit-tested. */
        fun contentWords(text: String) = text.lowercase().split(Regex("[^a-z0-9']+")).count { it.length >= 2 && it !in NOT_CONTENT }

        /**
         * Always-listening mode: a note starts only when the offline recogniser hears at least two real words, at
         * close-mic level (well above the room, so not the TV across the room), while Sarah isn't talking.
         * Moans, breathing and background sound never start one. Pure; unit-tested.
         */
        fun ambientStarts(partial: String, speechDbAboveRoom: Double): Boolean = contentWords(partial) >= 2 && speechDbAboveRoom >= AMBIENT_MIN_DB

        /** How far above the room his voice must be (dB) for always-listening to take it as him talking. */
        const val AMBIENT_MIN_DB = 18.0

        /**
         * What he says right after a note ended is him carrying on (not a new "Sarah, …", not a cough or a moan, not
         * the TV): two or more words with a real one in them, about as loud as he was in the note. Pure; unit-tested.
         */
        fun continues(heard: String, dbVsNote: Double): Boolean =
            !startsWithWake(heard) && wordCount(heard) >= 2 && contentWords(heard) >= 1 && dbVsNote >= -RESUME_DB_BELOW

        /** True when the phrase was only the wake word. */
        /** 0.70.1: he ended the note by asking her to stop ("stop listening", "Sarah stop", "never mind"). Pure; unit-tested. */
        // 0.70.5: mid-note, only "stop listening" (a plain "Sarah, stop" could be the start of "Sarah, stop the beep").
        // "Stop", "never mind", "cancel" still work once the note ends, as they always did (HandsFree.NEVER_MIND).
        fun stopAsked(heard: String): Boolean {
            val h = heard.lowercase().replace(Regex("[.,!?]"), " ").replace(Regex("\\s+"), " ").trim()
            return STOP_HARD.containsMatchIn(h)
        }
        private val STOP_HARD = Regex("(?:^|\\s)(?:stop|quit) listening$")
        const val STOP_PAUSE_MS = 700

        fun wakeOnly(text: String) = WAKE.find(text.trim())?.let { text.trim().substring(it.range.last + 1).isBlank() } ?: false
    }

    private var job: Job? = null
    @Volatile private var running = false
    /** Until when the next thing he says is taken as an answer (no "Sarah" needed): Sarah just asked him something. */
    @Volatile private var answerUntil = 0L
    @Volatile private var answering = false

    /** Sarah asked a question: for [ms], whatever he says next is the answer. */
    fun listenForAnswer(ms: Long) { answerUntil = System.currentTimeMillis() + ms }
    val active: Boolean get() = running

    fun start(model: org.vosk.Model) {
        if (running) return
        running = true
        job = scope.launch(Dispatchers.IO) { runCatching { loop(model) }.onFailure { onProblem(it.message ?: "microphone stopped") }; running = false }
    }

    fun stop() { running = false; job?.cancel(); job = null }

    /** 0.70.1: stop listening now (the pill was tapped): the note being taken is dropped. */
    @Volatile private var cancelAsk: String? = null
    fun cancelNote(reason: String) { cancelAsk = reason }

    @SuppressLint("MissingPermission") // checked by HandsFree before start()
    private suspend fun loop(model: org.vosk.Model) {
        // The phone's own mic unless asked otherwise: a headset mic would put the headset in call-quality mode
        // for the whole session (music and Sarah's voice would sound like a phone call).
        // Always-on listening must not take audio focus: that stopped other apps for the whole session (and cut off
        // voice chats). Media is paused only once she hears her name (MediaHold).
        val route = MicRoute.open(context, useHeadset = HandsFreeSettings.headsetMic.value, holdMedia = false)
        val source = if (route.headset) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, CHUNK * 2 * 4))
        route.input?.let { rec.preferredDevice = it }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); MicRoute.close(context, route); throw IllegalStateException("Couldn't open the microphone") }
        val recognizer = org.vosk.Recognizer(model, RATE.toFloat())
        runCatching { recognizer.setWords(true) }
        val wakeOnly = runCatching { org.vosk.Recognizer(model, RATE.toFloat(), WAKE_GRAMMAR) }.getOrNull()
        // Holds one piece plus the time a carry-on may take (it re-reads from that piece's start).
        val ring = PcmRing(MAX_PART_MS / 1000 + (RESUME_MS / 1000).toInt() + 20)
        val startedAt = System.currentTimeMillis()
        fun wallAt(sample: Long) = startedAt + sample * 1000 / RATE
        val pcm = ShortArray(CHUNK)
        val bytes = ByteArray(CHUNK * 2)
        var noiseFloor = -50.0
        var speechDb = -30.0                  // typical level of your speech, for the automatic gain
        var quietMs = 1_000
        var wordlessMs = 0
        var wakeHeld = 0L
        var nameBlocked = false
        var nameHits = 0
        // Both recognisers have to hear her name in the same utterance before she wakes: the name-only one forces
        // anything name-shaped into "sarah" (calling the dogs did it), and the full one alone can mishear too.
        var grammarNameAt = 0L
        var wordsSeen = 0
        var onsetSample = 0L
        var utteranceStart: Long? = null      // onset of the speech the recogniser is currently hearing
        var capturing: Long? = null           // start sample of a phrase being captured
        var partFrom = 0L                     // where the part not yet handed over starts (0.60)
        var captureText = StringBuilder()
        var captureWords = mutableListOf<PlayByPlay.Word>()
        var resetAt = 0L                      // ring sample when the recogniser was last reset
        // Word times from the recogniser: seconds since it was made or since its last reset (versions differ), so
        // the one that lands inside this note is used.
        // 0.71: a word whose time fits neither reading is dropped: it used to be put at "since the reset" anyway, which
        // landed minutes in the future (a 12:01 AM line inside an 11:47 PM note).
        fun wordsIn(json: String): List<PlayByPlay.Word> = runCatching {
            val arr = JSONObject(json).optJSONArray("result") ?: return@runCatching emptyList()
            val lo = (capturing ?: ring.written) - RATE * 5L
            (0 until arr.length()).map { arr.getJSONObject(it) }.mapNotNull { w ->
                val sample = (w.optDouble("start") * RATE).toLong()
                PlayByPlay.sampleIn(sample, resetAt, lo, ring.written)?.let { PlayByPlay.Word(wallAt(it), w.optString("word")) }
            }
        }.getOrDefault(emptyList())
        var partialNow = ""                   // what the recogniser is hearing right now (not yet final)
        var silent = false                    // this note began without her name (always listening): no tone, no media pause
        var lastPartial = ""                  // the recogniser's latest partial between notes (for the sound tracker)
        fun ambientOk() = ambient() && nameOnlyAllowed() && System.currentTimeMillis() - wakeHeld > NAME_ONLY_TAIL_MS
        var loudest = -100.0                  // loudest chunk of the speech now being heard (for the close-mic check)
        var noteLoud = -100.0                 // loudest he's been in the note being taken
        var ended: Ended? = null              // the note that just ended (he may carry on with it)
        var stopHeldMs = 0                    // 0.70.2: how long what he's said has ended on "stop listening" / "never mind"
        val external = route.external
        com.pulsepointlabs.sarahmonitor.session.BodySounds.setSource(external, route.label)
        // 0.71.1: [how] and [heard] are for the log only (what woke her, and the words at that moment): Dec 13 had four
        // lines cut off as "she heard her name" with nothing heard, and there was no telling which path did it.
        fun begin(from: Long, text: String, quietly: Boolean = false, how: String = "name", heard: String = text) {
            capturing = maxOf(0L, from - LEAD_IN); partFrom = capturing!!; captureText = StringBuilder(text); partialNow = ""; captureWords = mutableListOf()
            wordsSeen = wordCount(text); wordlessMs = 0; noteLoud = -100.0; ended = null
            silent = quietly
            com.pulsepointlabs.sarahmonitor.core.DiagLog.add("listen", if (quietly) "note started (no name)" else "wake", "how" to how, "heard" to heard.take(60))
            if (!quietly) onWake(text)
        }
        val ownId = rec.audioSessionId
        com.pulsepointlabs.sarahmonitor.audio.OtherAudio.ownRecording(ownId, true)
        rec.startRecording()
        try {
            while (scope.isActive && running) {
                val n = rec.read(pcm, 0, CHUNK)
                if (n <= 0) continue
                // The body-sound tracker gets the raw audio (before the gain below). It's told whether real words are
                // being heard right now, so speech isn't counted as moans or breathing.
                // 0.53.1: only in a sexual or exploration recording; otherwise the mic's sound isn't analyzed at all.
                if (com.pulsepointlabs.sarahmonitor.core.MonitorHub.bodySoundsWanted()) {
                    if (!BodySounds.state.value.active) BodySounds.begin(com.pulsepointlabs.sarahmonitor.core.MonitorHub.session.value?.startTimeMs)
                    BodySounds.feed(pcm, n, contentWords(partialNow.ifBlank { lastPartial }) >= 1, System.currentTimeMillis())
                } else if (BodySounds.state.value.active) BodySounds.stop()
                // Voice activity: clearly above the room's noise floor.
                var sum = 0.0
                for (i in 0 until n) { val s = pcm[i] / 32768.0; sum += s * s }
                val db = 10 * kotlin.math.log10(sum / n + 1e-12)
                // The floor follows quiet rooms down at once and drifts up slowly to a noisier room, but never while a
                // note is being taken: during a long note it used to creep up toward your own voice until your speech
                // counted as "quiet" and cut you off mid-sentence.
                noiseFloor = when {
                    db < noiseFloor -> db
                    capturing != null -> noiseFloor
                    else -> noiseFloor * 0.995 + db * 0.005
                }
                val speaking = db > maxOf(noiseFloor + 10, -50.0)
                // Automatic gain: a phone mic a few feet away is quiet, so speech is lifted toward −22 dBFS
                // (at most ×8) before the recogniser and the clip buffer see it.
                if (speaking) speechDb = speechDb * 0.9 + db * 0.1
                val gain = Math.pow(10.0, (-22.0 - speechDb) / 20.0).coerceIn(1.0, 8.0)
                if (gain > 1.01) for (i in 0 until n) pcm[i] = (pcm[i] * gain).toInt().coerceIn(-32768, 32767).toShort()
                ring.write(pcm, n)
                // 0.78.2: digital silence (a muted or borrowed mic hands over zeros) gets a 1-bit dither before the
                // recognizers. Vosk's native code aborted the whole app on flat audio on Dec 14 (SIGABRT in
                // SymPosSemiDefEig, sp-matrix.cc: a singular matrix); dither is Kaldi's own guard against that.
                val flat = Dither.isFlat(pcm, n)
                for (i in 0 until n) {
                    val v = if (flat) Dither.sample(pcm[i]) else pcm[i].toInt()
                    bytes[2 * i] = (v and 0xff).toByte(); bytes[2 * i + 1] = (v shr 8).toByte()
                }
                if (speaking) {
                    if (quietMs >= 300) { onsetSample = ring.written - n; loudest = db }
                    loudest = maxOf(loudest, db)
                    if (capturing != null) noteLoud = maxOf(noteLoud, db)
                    quietMs = 0
                } else quietMs += 100
                wordlessMs += 100

                // Sarah just asked him something: the next thing he says is the answer, no name needed.
                if (capturing == null && answerUntil > 0) {
                    if (System.currentTimeMillis() > answerUntil) answerUntil = 0
                    // 0.71.1: never while she's talking. Her own voice in the mic (open-ear headphones leak) counted as
                    // his answer and cut her off mid-line, logged as "she heard her name" with nothing heard.
                    else if (speaking && quietMs == 0 && nameOnlyAllowed() && answerAllowed()) { answerUntil = 0; answering = true; begin(onsetSample, "", how = "answer to her question") }
                }
                // Between notes, the name-only recogniser listens too: it catches a "Sarah" the full one misheard.
                val nameOk = nameOnlyAllowed()
                if (!nameOk) { if (!nameBlocked) wakeOnly?.reset(); nameBlocked = true; wakeHeld = System.currentTimeMillis() } else nameBlocked = false
                // Its "yes, the name" only counts briefly (a stale one mustn't pair with a later sound).
                var grammarSaidName = System.currentTimeMillis() - grammarNameAt < NAME_AGREE_MS
                val grammarListening = capturing == null && wakeOnly != null && nameOk && System.currentTimeMillis() - wakeHeld > NAME_ONLY_TAIL_MS
                if (grammarListening && wakeOnly != null) {
                    val wFinal = wakeOnly.acceptWaveForm(bytes, n * 2)
                    val heardName = if (wFinal) JSONObject(wakeOnly.result).optString("text") else JSONObject(wakeOnly.partialResult).optString("partial")
                    // A cough or a bump can flash "sarah" for one instant. Wake only when the name holds across
                    // NAME_HITS_NEEDED chunks in a row and there's been real speech that long.
                    nameHits = if (grammarWake(heardName)) nameHits + 1 else 0
                    val spokenMs = (ring.written - onsetSample) * 1000 / RATE
                    // (A bare "Sarah" followed by a pause arrives as a final result: that counts too, if it was long enough.)
                    val confirmed = (nameHits >= NAME_HITS_NEEDED && quietMs == 0) || (wFinal && nameHits >= NAME_HITS_NEEDED - 1)
                    if (confirmed && spokenMs >= MIN_NAME_SPEECH_MS) { grammarNameAt = System.currentTimeMillis(); grammarSaidName = true }
                    // Wake only when the full recogniser hears her name at the start too (if it hears other words,
                    // like the TV or calling the dogs, the name-only one was forcing noise into "sarah").
                    val fullHears = JSONObject(recognizer.partialResult).optString("partial")
                    if (grammarSaidName && startsWithWake(fullHears) && !otherSpeech(fullHears)) {
                        if (utteranceStart == null) utteranceStart = onsetSample
                        begin(utteranceStart ?: onsetSample, "", how = "name (both recognizers)", heard = fullHears)
                        wakeOnly.reset(); nameHits = 0; grammarNameAt = 0L; grammarSaidName = false
                    } else if (wFinal) { wakeOnly.reset(); nameHits = 0 }
                }
                // The name-only recogniser can't vouch while it's deaf (Sarah talking) or missing: then the full
                // one decides alone, and only on her name spelled right.
                val grammarVouches = !grammarListening || grammarSaidName
                val final = recognizer.acceptWaveForm(bytes, n * 2)
                val finalJson = if (final) recognizer.result else null
                val nowText = if (finalJson != null) JSONObject(finalJson).optString("text") else JSONObject(recognizer.partialResult).optString("partial")
                // He'd only paused: what he says next, before she's answered or filed the note, joins it (one note,
                // one reply), instead of her cutting in and the rest of the thought becoming a second note.
                ended?.let { e ->
                    if (capturing != null || System.currentTimeMillis() - e.atMs > RESUME_MS) ended = null
                    else if (continues(nowText, loudest - e.loudDb) && onResume()) {
                        ended = null
                        capturing = e.start; partFrom = e.partFrom; captureText = StringBuilder(e.text); partialNow = ""; captureWords = e.words.toMutableList()
                        silent = e.silent; wordsSeen = wordCount(e.text); wordlessMs = 0; quietMs = 0
                        noteLoud = e.loudDb; utteranceStart = null; lastPartial = ""
                    }
                }
                // Any change in what the recogniser hears while a note is open is proof he's still talking (a final
                // result can come back with fewer words than its last partial, so the count alone isn't enough).
                var heardChange = false
                if (final) {
                    val text = nowText
                    if (capturing != null) { heardChange = text.isNotBlank(); captureText.append(' ').append(text); partialNow = "" }
                    else if (wakeAgreed(text, grammarVouches, grammarSaidName)) begin(utteranceStart ?: onsetSample, text)
                    else if (ambientOk() && ambientStarts(text, loudest - noiseFloor)) begin(utteranceStart ?: onsetSample, text, quietly = true)
                    if (capturing != null && finalJson != null) captureWords += wordsIn(finalJson)
                    utteranceStart = null; grammarNameAt = 0L; lastPartial = ""
                } else {
                    val partial = nowText
                    lastPartial = partial
                    if (capturing != null) { heardChange = partial.isNotBlank() && partial != partialNow; partialNow = partial }
                    else {
                        if (partial.isNotBlank() && utteranceStart == null) utteranceStart = onsetSample
                        // Heard "Sarah" (both recognisers agree): react now, not when the sentence is over. A second
                        // "Sarah" inside the same note is just part of it (never a second listen).
                        if (wakeAgreed(partial, grammarVouches, grammarSaidName)) { begin(utteranceStart ?: onsetSample, "", how = "name (partial)", heard = partial); grammarNameAt = 0L }
                        // Always listening: him talking, up close, in real words, starts a note (no tone, nothing paused).
                        else if (ambientOk() && ambientStarts(partial, loudest - noiseFloor)) begin(utteranceStart ?: onsetSample, "", quietly = true)
                    }
                }

                // 0.70.1: a way out. Dropped (nothing sent, nothing filed): the pill was tapped, he asked her to stop,
                // or a video was playing into the mic the whole time (she sat "listening" to body cam footage for minutes).
                fun drop(reason: String) {
                    com.pulsepointlabs.sarahmonitor.core.DiagLog.add("listen", "note dropped", "why" to reason, "heardSoFar" to "$captureText $partialNow".trim().take(80))
                    recognizer.reset(); resetAt = ring.written
                    val quiet = silent
                    capturing = null; ended = null; utteranceStart = null; partialNow = ""; lastPartial = ""
                    silent = false; answering = false
                    if (!quiet) ListenState.off()
                    onCancel(reason, quiet)
                }
                val why = cancelAsk
                if (why != null) { cancelAsk = null; if (capturing != null || ended != null) { drop(why); continue } }
                if (capturing == null) continue
                val start = capturing!!
                // 0.70.5: the "another app's audio" guard (0.70.1/0.70.2) is gone: music that didn't pause made it throw
                // away his real notes mid-sentence. The pill's ✕ and "stop listening" are the way out instead.
                val lengthMs = (ring.written - start) * 1000 / RATE
                val heardSoFar = "$captureText $partialNow"
                // Only once he's paused after it (mid-sentence "...never mind that, ..." carries on).
                stopHeldMs = if (!silent && stopAsked(heardSoFar)) stopHeldMs + 100 else 0
                if (stopHeldMs >= STOP_PAUSE_MS) { stopHeldMs = 0; drop("you asked me to stop"); continue }
                // A new word is proof you're still talking, even if the mic level dipped.
                val words = wordCount(heardSoFar)
                if (words > wordsSeen || heardChange) { wordsSeen = maxOf(words, wordsSeen); wordlessMs = 0; quietMs = 0 }
                // A short answer with a number in it ("a four") is done after a brief pause.
                // 0.53: the listening pill shows he's being heard and how long a pause she'll wait through.
                if (!silent) ListenState.listening(
                    wallAt(start + LEAD_IN), quietMs, quietNeededMs(heardSoFar) + ListenState.extraMs,
                    ((db + 60) / 60).toFloat().coerceIn(0f, 1f), answering
                )
                val answered = answering && quietMs >= 1_200 && heardSoFar.split(Regex("\\s+")).any { it.lowercase() in NUMBER_WORDS || it.any { c -> c.isDigit() } }
                val over = answered || phraseOver(quietMs, wordlessMs, heardSoFar, lengthMs, ListenState.extraMs)
                // Still talking after two minutes: hand this piece over now and keep listening to the same note.
                if (!over && (ring.written - partFrom) * 1000 / RATE >= MAX_PART_MS) {
                    val upTo = ring.written
                    onPart(ring.slice(partFrom, upTo), wallAt(start + LEAD_IN))
                    partFrom = upTo
                }
                if (over) {
                    com.pulsepointlabs.sarahmonitor.core.DiagLog.add("listen", "note ended", "why" to (if (answered) "answer heard" else if (lengthMs >= MAX_PHRASE_MS) "too long" else "pause"),
                        "lengthS" to lengthMs / 1000, "quietMs" to quietMs, "words" to wordCount(heardSoFar), "noName" to silent)
                    answering = false
                    // Phrase over: everything up to a little after the last speech.
                    val end = ring.written - (quietMs - 300).coerceAtLeast(0) * RATE / 1000
                    val lastJson = recognizer.finalResult
                    captureWords += wordsIn(lastJson)
                    val heard = (captureText.toString() + " " + JSONObject(lastJson).optString("text")).trim().replace(Regex("\\s+"), " ")
                    recognizer.reset(); resetAt = ring.written
                    capturing = null; utteranceStart = null; partialNow = ""; lastPartial = ""
                    val wasSilent = silent; silent = false
                    if (wakeOnly(heard) || heard.isBlank()) { if (!wasSilent) { ListenState.off(); onNothing() } }
                    // A quiet start that turned out to be no real words (a moan the recogniser half-heard): dropped here,
                    // nothing sent anywhere.
                    else if (wasSilent && contentWords(heard) < 2) Unit
                    else {
                        if (!wasSilent) ListenState.heard()
                        val words = captureWords.toList()
                        ended = Ended(start, heard, wasSilent, System.currentTimeMillis(), noteLoud, words, partFrom)
                        onPhrase(ring.slice(partFrom, maxOf(end, partFrom)), wallAt(start + LEAD_IN), heard, wasSilent, words)
                    }
                }
            }
        } finally {
            if (ListenState.state.value.phase == ListenState.Phase.Listening) ListenState.off()
            runCatching { rec.stop() }; rec.release()
            com.pulsepointlabs.sarahmonitor.audio.OtherAudio.ownRecording(ownId, false)
            recognizer.close()
            runCatching { wakeOnly?.close() }
            com.pulsepointlabs.sarahmonitor.session.BodySounds.stop()
            MicRoute.close(context, route)
        }
    }
}


/** 0.78.2: keeps flat (digitally silent) audio from reaching the recognizers as exact zeros. Pure apart from the random. */
internal object Dither {
    private val rnd = java.util.Random()
    /** Every sample within one step of zero. */
    fun isFlat(pcm: ShortArray, n: Int): Boolean { for (i in 0 until n) if (kotlin.math.abs(pcm[i].toInt()) > 1) return false; return n > 0 }
    fun sample(v: Short): Int = v.toInt() + rnd.nextInt(3) - 1
}
