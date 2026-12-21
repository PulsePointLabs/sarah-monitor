package com.pulsepointlabs.sarahmonitor.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.pulsepointlabs.sarahmonitor.session.VoiceSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.resume

/**
 * Sarah's voice: OpenAI TTS with Sarah's "HD Crisp" preset (model tts-1-hd, voice nova, speed 0.96). Spoken
 * clips are cached by text, so repeated phrases play instantly and cost nothing. Falls back to Android's
 * offline voice when there's no key or no network.
 */
class SarahVoice(context: Context) {
    private val app = context.applicationContext
    private val audioManager = app.getSystemService(AudioManager::class.java)
    // Navigation-guidance speech (what map apps use): plays at media volume and is meant to be heard over a
    // movie or music. (Sonification followed the much quieter system volume, so Sarah got lost under playback.)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private fun focusRequest(gain: Int) = if (Build.VERSION.SDK_INT >= 26) {
        AudioFocusRequest.Builder(gain)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { }
            .build()
    } else null
    private val duckFocus = focusRequest(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
    private val pauseFocus = focusRequest(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
    private var focus: AudioFocusRequest? = null
    private val cacheDir = File(app.cacheDir, "sarah-voice").apply { mkdirs() }
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    /** Speaks [line] and returns when it has finished (or failed). Never throws. */
    /** 0.70.3: she's making sound: the listening pill's "what's happening" line can go. */
    var onSound: (() -> Unit)? = null
    private fun heard() { runCatching { onSound?.invoke() } }

    /** 0.70.3: which way the last line went (for the voice log when a line ends impossibly fast). */
    @Volatile var lastPath = ""
    /** 0.70.3: this line pauses other audio (alerts and replies to him), whatever the "lower or pause" setting says. */
    @Volatile private var pauseNow = false

    suspend fun speak(line: String, volume: Float, engine: VoiceEngine, said: ((String) -> Unit)? = null, pause: Boolean = false): String? {
        pauseNow = pause
        // Emoji are for reading; she never says them.
        val text = SpokenText.plain(line)
        if (text.isBlank()) { lastPath = "blank text"; return null }
        // 0.65: a line with live numbers fills each one in as she reaches it.
        val parts = LiveSlots.parse(text)
        if (parts.any { it is LiveSlots.Part.Live }) { lastPath = "live numbers"; return speakLive(text, parts, volume, engine, said) }
        lastPath = if (engine == VoiceEngine.Sarah && VoiceSettings.apiKey(app).isNotBlank()) "whole line" else "phone voice (engine $engine)"
        said?.invoke(text)
        val key = VoiceSettings.apiKey(app)
        var problem: String? = null
        if (engine == VoiceEngine.Sarah && key.isNotBlank()) {
            // 0.50.1: one slow or failed request used to switch her to the phone's voice for that line (she drifted
            // between the two). Now a failed request is tried again, with more time, before falling back; a key OpenAI
            // rejects isn't retried. Being cut off ("Sarah, …") is never a failure: she just stops.
            val started = System.currentTimeMillis()
            val clip = runCatching { wholeClip(text, key) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            clip.getOrNull()?.let { f ->
                playFile(f, volume)
                // 0.70.2: proof she said it, and where it played (replies left no trace, so "she never spoke" couldn't be checked).
                runCatching { VoiceLog.add(app, "line", "said: \"" + text.take(50) + "\"", null, System.currentTimeMillis() - started, "done in") }
                return null
            }
            problem = clip.exceptionOrNull()?.message ?: "Sarah's voice: no connection"
            noteFallback(problem)
            VoiceLog.add(app, "line", "PHONE VOICE", problem, System.currentTimeMillis() - started)
        } else if (engine == VoiceEngine.Sarah) {
            problem = "No OpenAI key saved — using the Android voice"
        }
        speakAndroid(text, volume)
        return problem
    }

    /**
     * The whole of [text] as one clip in her voice, tried again with more time before giving up (0.50.1); a key OpenAI
     * rejects isn't retried. Throws the last problem.
     */
    private suspend fun wholeClip(text: String, key: String): File {
        var last: Exception? = null
        for (attempt in 1..ATTEMPTS) {
            try { return clip(text, key, attempt) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                last = e
                if (e is Rejected) break
                // A dropped name lookup on cellular + VPN or a rate limit clears in a second or two.
                if (attempt < ATTEMPTS) kotlinx.coroutines.delay(VoiceRetry.backoffMs(attempt))
            }
        }
        throw last ?: IllegalStateException("Sarah's voice: no connection")
    }

    /**
     * 0.69.1: makes [line]'s clips before an alert's tone, so her voice follows the tone straight away instead of
     * 4–9 s later (the voice log showed live lines starting that late while the words were fetched). Waits at most
     * [PREPARE_MS]; whatever isn't ready by then is fetched as she speaks, as before. Never throws.
     */
    /** 0.78.2: true when her clip is ready (made within [maxMs]); false if it isn't, so an alert can use the phone voice. */
    suspend fun prepare(line: String, engine: VoiceEngine, maxMs: Long = PREPARE_MS): Boolean {
        if (engine != VoiceEngine.Sarah) return true
        val key = VoiceSettings.apiKey(app).takeIf { it.isNotBlank() } ?: return true
        // 0.76.3: the clip she'll actually play. Since 0.70.6 every line is said as one whole clip with its numbers
        // filled in, but this still made the live-number pieces, so a line with numbers (heart rate settled, high
        // heart rate, load) was fetched from scratch after the tone: 5-17 s of silence after it on Dec 15.
        val text = SpokenText.plain(LiveSlots.now(line)).takeIf { it.isNotBlank() } ?: return true
        return try {
            // 0.76.5: the first piece (what she says first; a long line is said in pieces).
            withTimeoutOrNull(maxMs) { runCatching { wholeClip(SpeechChunks.split(text)[0], key) }.isSuccess } ?: false
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
    }

    /** OpenAI turned the key down: trying again won't help. */
    private class Rejected(message: String) : IllegalStateException(message)

    private suspend fun clip(text: String, apiKey: String, attempt: Int = 1, format: String = "mp3", dir: File = cacheDir): File = withContext(Dispatchers.IO) {
        val name = clipName(text, format)
        val file = File(dir, "$name.$format")
        if (file.length() > 0) return@withContext file.also { it.setLastModified(System.currentTimeMillis()) }
        val body = JSONObject()
            .put("model", MODEL)
            .put("voice", VOICE)
            .put("input", text)
            .put("speed", SPEED)
            .put("response_format", format)
            .toString()
        val c = URL(ENDPOINT).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            // The second try gets more time (a long reply on a busy connection).
            c.connectTimeout = if (attempt == 1) 8_000 else 12_000
            c.readTimeout = if (attempt == 1) 20_000 else 35_000
            c.doOutput = true
            c.setRequestProperty("Authorization", "Bearer $apiKey")
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            if (code == 401) throw Rejected("Sarah's voice: OpenAI key rejected")
            if (code !in 200..299) {
                // 0.79.0: OpenAI says which 429 it is. Out of credit is final; a rate limit (too many clips at once) or a
                // busy server is worth another try. Up to 0.78 every 429 read "no credit", which was usually wrong.
                val err = runCatching { c.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull().orEmpty()
                if ("insufficient_quota" in err) throw Rejected("Sarah's voice: the OpenAI account is out of credit")
                throw IllegalStateException(
                    when (code) {
                        429 -> "Sarah's voice: OpenAI rate limit (too many at once)"
                        else -> "Sarah's voice: OpenAI error $code"
                    }
                )
            }
            val tmp = File(dir, "$name.$format.part${System.nanoTime()}")
            c.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            if (!tmp.renameTo(file)) tmp.delete()
            if (dir == cacheDir) trimCache()
            file
        } finally {
            c.disconnect()
        }
    }

    private fun trimCache() {
        val files = cacheDir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: return
        files.drop(MAX_CACHED).forEach { it.delete() }
    }

    private suspend fun playFile(file: File, volume: Float, ownFocus: Boolean = true) {
        if (ownFocus) requestFocus()
        try {
            // 0.76.5: it used to give up after 60 s whatever the clip's length: every reply longer than a minute was
            // cut off mid-sentence and the movie came back (Dec 12 and Dec 14, logged as "said"). Now the clip's own
            // length (plus slack) is the limit; the outer one only catches a player that never reports anything.
            withTimeoutOrNull(30 * 60_000L) {
                suspendCancellableCoroutine { cont ->
                    val player = MediaPlayer()
                    val watchdog = android.os.Handler(android.os.Looper.getMainLooper())
                    fun done() {
                        watchdog.removeCallbacksAndMessages(null)
                        runCatching { player.release() }
                        if (cont.isActive) cont.resume(Unit)
                    }
                    runCatching {
                        player.setAudioAttributes(attributes)
                        player.setDataSource(file.absolutePath)
                        player.setVolume(volume.coerceAtMost(1f), volume.coerceAtMost(1f))
                        // Above 100 %: a loudness boost on the player's own audio (up to about +9 dB).
                        val boost = if (volume > 1f) runCatching {
                            android.media.audiofx.LoudnessEnhancer(player.audioSessionId).apply {
                                setTargetGain((2000 * kotlin.math.log10(volume.toDouble())).toInt().coerceIn(0, 900)); enabled = true
                            }
                        }.getOrNull() else null
                        player.setOnCompletionListener { runCatching { boost?.release() }; done() }
                        player.setOnErrorListener { _, what, extra -> runCatching { VoiceLog.add(app, "line", "NOT HEARD: the player failed", "error $what/$extra", null) }; done(); true }
                        player.prepare()
                        player.start()
                        heard()
                        val ms = player.duration.toLong()
                        if (ms > 0) watchdog.postDelayed({ runCatching { VoiceLog.add(app, "line", "player never said it was done", "stopped ${ms / 1000 + 15} s in", null) }; done() }, ms + 15_000L)
                    }.onFailure { e -> runCatching { VoiceLog.add(app, "line", "NOT HEARD: the player couldn't start", e.message, null) }; done() }
                    cont.invokeOnCancellation { watchdog.removeCallbacksAndMessages(null); runCatching { player.release() } }
                }
            }
        } finally {
            if (ownFocus) abandonFocus()
        }
    }

    private suspend fun speakAndroid(text: String, volume: Float) {
        requestFocus()
        try { utterAndroid(text, volume) } finally { abandonFocus() }
    }

    /** The phone's voice says [text] and returns when it's done (no audio focus handling: the caller holds it). */
    private suspend fun utterAndroid(text: String, volume: Float) {
        val engine = tts ?: withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                var created: TextToSpeech? = null
                created = TextToSpeech(app) { status ->
                    ttsReady = status == TextToSpeech.SUCCESS
                    if (cont.isActive) cont.resume(created)
                }
            }
        }?.also { tts = it }
        // 0.70.3: the phone's voice not ready used to return in silence, with no trace.
        if (engine == null || !ttsReady) { runCatching { VoiceLog.add(app, "line", "NOT HEARD: the phone's voice isn't ready", "Android text-to-speech didn't start", null) }; return }
        heard()
        run {
            // 0.76.5: sized to the line (it was 30 s flat: a long reply in the phone's voice was cut off).
            val words = text.split(Regex("\\s+")).count { it.isNotBlank() }
            withTimeoutOrNull(30_000L + words * 700L) {
                suspendCancellableCoroutine { cont ->
                    val id = "sarah-${System.nanoTime()}"
                    cont.invokeOnCancellation { runCatching { engine.stop() } }
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) = Unit
                        override fun onDone(utteranceId: String?) { if (utteranceId == id && cont.isActive) cont.resume(Unit) }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) { if (utteranceId == id && cont.isActive) cont.resume(Unit) }
                    })
                    engine.setAudioAttributes(attributes)
                    engine.setSpeechRate(SPEED.toFloat())
                    engine.speak(text, TextToSpeech.QUEUE_FLUSH, android.os.Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceIn(0f, 1f)) }, id)
                }
            }
        }
    }

    // ---- 0.65: live numbers ----

    /** Number and word clips: small, reused for good, so kept apart from the line cache (which is trimmed). */
    private val numberDir = File(cacheDir, "live").apply { mkdirs() }
    /** Fetches clips ahead (the readings either side of now) without holding up the line. */
    private val warm = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    private val clips = ClipQueue(warm, SOON_SLOTS, QUEUE_SLOTS)

    private fun clipName(text: String, format: String) = MessageDigest.getInstance("SHA-1")
        .digest((if (format == "mp3") "$MODEL|$VOICE|$SPEED|$text" else "$MODEL|$VOICE|$SPEED|$format|$text").toByteArray())
        .joinToString("") { "%02x".format(it) }

    private suspend fun fetchPcm(text: String, apiKey: String, dir: File): File {
        var last: Exception? = null
        for (attempt in 1..ATTEMPTS) {
            try { return clip(text, apiKey, attempt, "pcm", dir) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { last = e; if (e is Rejected) break; if (attempt < ATTEMPTS) kotlinx.coroutines.delay(400L) }
        }
        throw last ?: IllegalStateException("Sarah's voice: no connection")
    }

    /**
     * Raw audio of [text] in her voice: from the cache, a fetch already going, or a new one (tried twice), in [lane]
     * (see [ClipQueue]). A clip needed now that is still waiting in a lane is fetched straight away instead (0.65.1: she
     * paused about a second on a stress word stuck behind spare numbers).
     */
    private fun pcm(text: String, apiKey: String, dir: File, lane: ClipQueue.Lane = ClipQueue.Lane.Now): kotlinx.coroutines.Deferred<File> =
        clips.get(File(dir, "${clipName(text, "pcm")}.pcm"), lane) { fetchPcm(text, apiKey, dir) }

    private fun shorts(f: File): ShortArray {
        val b = f.readBytes()
        val out = ShortArray(b.size / 2)
        java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(out)
        return out
    }

    /**
     * A line with live numbers. Her voice: the words are made first (all at once, so she starts no later than a whole
     * line did), then played back to back; each number is read from the screen as the audio before it runs out (about a
     * tenth of a second ahead) and its clip goes in right there. The phone's voice: said a piece at a time, each number
     * read as the piece before it finishes. [said] gets the line as it was actually said.
     */
    private suspend fun speakLive(text: String, parts: List<LiveSlots.Part>, volume: Float, engine: VoiceEngine, said: ((String) -> Unit)?): String? {
        val key = VoiceSettings.apiKey(app)
        var problem: String? = null
        if (engine == VoiceEngine.Sarah && key.isNotBlank()) {
            val started = System.currentTimeMillis()
            try {
                said?.invoke(playLive(parts, key, volume))
                return null
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: NotStarted) { problem = e.message ?: "Sarah's voice: no connection" }
            // 0.67: the pieces couldn't be made (a weak signal in a store): her voice the way it was before live
            // numbers, the whole line as one clip, numbers as they read now. Only if that fails too, the phone's voice.
            val whole = LiveSlots.now(text)
            val clip = runCatching { wholeClip(whole, key) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            clip.getOrNull()?.let { f ->
                VoiceLog.add(app, "live line", "her voice, whole line (pieces failed)", problem, System.currentTimeMillis() - started)
                said?.invoke(whole)
                playFile(f, volume)
                return null
            }
            problem = clip.exceptionOrNull()?.message ?: problem
            noteFallback(problem ?: "Sarah's voice: no connection")
            VoiceLog.add(app, "live line", "PHONE VOICE", problem, System.currentTimeMillis() - started)
        } else if (engine == VoiceEngine.Sarah) problem = "No OpenAI key saved — using the Android voice"
        val reading = LiveSlots.Reading(LiveSlots::live)
        val out = StringBuilder()
        requestFocus()
        try {
            val piece = StringBuilder()
            for (p in parts) when (p) {
                is LiveSlots.Part.Text -> piece.append(p.text)
                is LiveSlots.Part.Live -> {
                    if (piece.isNotBlank()) utterAndroid(piece.toString(), volume)
                    out.append(piece); piece.clear()
                    piece.append(reading.say(p))
                }
            }
            if (piece.isNotBlank()) utterAndroid(piece.toString(), volume)
            out.append(piece)
        } finally { abandonFocus() }
        said?.invoke(out.toString())
        return problem
    }

    /** Her voice couldn't make the words, before anything was played: the phone's voice says the line instead. */
    private class NotStarted(message: String) : Exception(message)

    private suspend fun playLive(parts: List<LiveSlots.Part>, apiKey: String, volume: Float): String = kotlinx.coroutines.coroutineScope {
        val asked = System.currentTimeMillis()
        // 0.67: what each number cost, logged for every live line, so the joins on his phone can be read back.
        val notes = mutableListOf<LivePlan.NumberNote>()
        var firstSoundAt: Long? = null
        // The words and each reading as it is now (and close by) all go out at once; the rest of the spread is queued,
        // the slot she reaches first first, so nothing she's about to say waits behind a spare.
        LivePlan.prefetch(parts) { LiveSlots.live(it) }.forEach { f -> pcm(f.text, apiKey, if (f.line) cacheDir else numberDir, LivePlan.lane(f)) }
        val words = parts.map { p -> (p as? LiveSlots.Part.Text)?.let { LivePlan.words(it.text) }?.takeIf { it.isNotEmpty() }?.let { pcm(it, apiKey, cacheDir) } }
        val pauses = LivePlan.pauses(parts)
        val audio = try { words.map { it?.await()?.let(::shorts) } }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { throw NotStarted(e.message ?: "Sarah's voice: no connection") }
        val reading = LiveSlots.Reading(LiveSlots::live)
        val text = StringBuilder()
        requestFocus()
        val track = android.media.AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(android.media.AudioFormat.Builder().setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(LivePlan.RATE).setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO).build())
            // A short buffer: a number is read no more than this far ahead of being heard.
            .setBufferSizeInBytes(maxOf(android.media.AudioTrack.getMinBufferSize(LivePlan.RATE, android.media.AudioFormat.CHANNEL_OUT_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT), LivePlan.RATE * 2 / 10))
            .setTransferMode(android.media.AudioTrack.MODE_STREAM)
            .build()
        val boost = if (volume > 1f) runCatching {
            android.media.audiofx.LoudnessEnhancer(track.audioSessionId).apply { setTargetGain((2000 * kotlin.math.log10(volume.toDouble())).toInt().coerceIn(0, 900)); enabled = true }
        }.getOrNull() else null
        var frames = 0L
        try {
            track.setVolume(volume.coerceAtMost(1f))
            track.play()
            heard()
            suspend fun write(a: ShortArray) = withContext(Dispatchers.IO) {
                var off = 0
                while (off < a.size) {
                    ensureActive()
                    val n = track.write(a, off, minOf(1_200, a.size - off))
                    if (n <= 0) break
                    off += n
                }
                frames += a.size
                if (firstSoundAt == null) firstSoundAt = System.currentTimeMillis()
            }
            // The pause before a piece comes from the punctuation at the join (LivePlan.pauses: one per join), written
            // before a number is read, so the reading is as late as it can be.
            suspend fun pause(i: Int) { pauses[i]?.takeIf { it > 0 }?.let { write(LivePlan.silence(it)) } }
            parts.forEachIndexed { i, p ->
                when (p) {
                    is LiveSlots.Part.Text -> {
                        audio[i]?.let { pause(i); write(LivePlan.trim(it)) }
                        text.append(p.text)
                    }
                    is LiveSlots.Part.Live -> {
                        pause(i)
                        // Right now: what the screen shows.
                        val v = reading.say(p)
                        text.append(v)
                        val pending = pcm(LivePlan.numberClip(v, LivePlan.after(parts, i)), apiKey, numberDir, ClipQueue.Lane.Now)
                        val ready = pending.isCompleted
                        // What's still queued to play: a wait longer than this is silence he hears.
                        val bufferedMs = ((frames - track.playbackHeadPosition) * 1000L / LivePlan.RATE).coerceAtLeast(0L)
                        val waitFrom = System.currentTimeMillis()
                        val clip = runCatching { pending.await() }
                            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull()
                        notes += LivePlan.NumberNote(v, ready, System.currentTimeMillis() - waitFrom, bufferedMs, clip != null)
                        if (clip != null) write(LivePlan.trim(shorts(clip)))
                        else {
                            // No clip for it (no connection): the phone's voice says the number, after what's playing.
                            withTimeoutOrNull(3_000L) { while (track.playbackHeadPosition < frames) kotlinx.coroutines.delay(10L) }
                            VoiceLog.add(app, "live number", "phone voice for \"$v\"", "no clip for it", null)
                            utterAndroid(v, volume)
                        }
                    }
                }
            }
            // Let the last of it play out.
            withTimeoutOrNull(15_000L) { while (track.playbackHeadPosition < frames) kotlinx.coroutines.delay(15L) }
            runCatching { VoiceLog.add(app, "live line", LivePlan.report(notes), null, (firstSoundAt ?: asked) - asked, "started in") }
        } finally {
            runCatching { track.pause(); track.flush(); track.stop() }
            runCatching { boost?.release() }
            track.release()
            abandonFocus()
        }
        text.toString()
    }

    /** This line paused media (through [MediaHold]) rather than ducking it. */
    private var pausedMedia = false

    /** 0.70.3: the whole line as one clip in her voice (no live pieces), or the phone's voice. The retry path. */
    suspend fun speakPlain(line: String, volume: Float, engine: VoiceEngine, pause: Boolean): String? {
        pauseNow = pause
        val text = SpokenText.plain(LiveSlots.now(line)).ifBlank { return "nothing to say" }
        val key = VoiceSettings.apiKey(app)
        val started = System.currentTimeMillis()
        var problem: String? = null
        if (engine == VoiceEngine.Sarah && key.isNotBlank()) {
            lastPath = "whole line"
            // 0.76.5: a long reply goes in pieces at sentence ends, the next one made while she says this one.
            val pieces = SpeechChunks.split(text)
            var said = 0
            // One focus for the whole reply: letting go between pieces let the movie blip back up.
            if (pieces.size > 1) requestFocus()
            val failed = try { kotlinx.coroutines.coroutineScope {
                var next = async(Dispatchers.IO) { runCatching { wholeClip(pieces[0], key) } }
                for (i in pieces.indices) {
                    val clip = next.await()
                    if (i + 1 < pieces.size) next = async(Dispatchers.IO) { runCatching { wholeClip(pieces[i + 1], key) } }
                    val f = clip.getOrNull() ?: run { clip.exceptionOrNull()?.let { if (it is kotlinx.coroutines.CancellationException) throw it }; next.cancel(); return@coroutineScope clip.exceptionOrNull() ?: IllegalStateException("Sarah's voice: no connection") }
                    playFile(f, volume, ownFocus = pieces.size == 1)
                    said++
                }
                null
            } } finally { if (pieces.size > 1) abandonFocus() }
            if (failed == null) {
                runCatching { VoiceLog.add(app, "line", "said: \"" + text.take(50) + "\"" + if (pieces.size > 1) " (${pieces.size} parts)" else "", null, System.currentTimeMillis() - started, "done in") }
                return null
            }
            problem = failed.message ?: "Sarah's voice: no connection"
            // What she hadn't said yet goes in the phone's voice (not the whole reply again).
            if (said > 0) {
                noteFallback(problem)
                runCatching { VoiceLog.add(app, "line", "PHONE VOICE for the rest", problem, System.currentTimeMillis() - started) }
                lastPath = "phone voice"
                speakAndroid(pieces.drop(said).joinToString(" "), volume)
                return problem
            }
            noteFallback(problem)
            runCatching { VoiceLog.add(app, "line", "PHONE VOICE", problem, System.currentTimeMillis() - started) }
        } else if (engine == VoiceEngine.Sarah) problem = "No OpenAI key saved — using the Android voice"
        lastPath = "phone voice"
        speakAndroid(text, volume)
        return problem
    }

    private fun requestFocus() {
        // 0.79.0: pausing and keeping media playing under her both go through MediaHold, the one place for the media
        // rule: it remembers which app was playing and brings exactly that one back when she's done. (Ducking used
        // to take focus here on its own, with no resume at all, so a video that paused on it stayed paused.)
        pausedMedia = true
        MediaHold.acquire(HOLD, AudioSettings.pausesMedia())
    }

    private fun abandonFocus() {
        if (pausedMedia) { pausedMedia = false; MediaHold.release(HOLD) }
    }

    /** When she last had to use the phone's voice instead, and why (kept, so Settings can show it). */
    private fun noteFallback(why: String) {
        val time = java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(java.util.Date())
        lastFallback.value = "Used the phone's voice at $time: ${why.removePrefix("Sarah's voice: ")}"
        com.pulsepointlabs.sarahmonitor.session.ListenState.step("Her voice didn't load, using the phone's voice", problem = true)
    }

    fun release() {
        tts?.shutdown()
        tts = null
    }

    companion object {
        private const val ENDPOINT = "https://api.openai.com/v1/audio/speech"
        /** Sarah's "HD Crisp" preset. */
        const val MODEL = "tts-1-hd"
        const val VOICE = "nova"
        const val SPEED = 0.96
        private const val MAX_CACHED = 300
        /** Tries at the HD voice before the phone's voice stands in. */
        private const val ATTEMPTS = 3
        /** Spare (far) clip fetches at once; the timing test models the same numbers. */
        const val QUEUE_SLOTS = 6
        /** Likely readings fetched at once: a whole line's worth (the timing test proves less than that brings back pauses), capped so overlapping lines can't pile up. */
        const val SOON_SLOTS = 28
        /** The last time (and reason) the phone's voice stood in for hers. */
        val lastFallback = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
        /** Her MediaHold name while she's speaking with media paused. */
        const val HOLD = "sarah-voice"
        /** How long an alert waits for its clips before the tone (0.69.1). */
        /** The tone waits this long for her clip (slow cellular took up to 12 s), so it isn't followed by silence. */
        const val PREPARE_MS = 15_000L
    }
}

/** 0.79.0: the wait before each retry of her HD clip. Pure; unit-tested. */
object VoiceRetry {
    fun backoffMs(attempt: Int): Long = if (attempt <= 1) 700L else 1_800L
}
