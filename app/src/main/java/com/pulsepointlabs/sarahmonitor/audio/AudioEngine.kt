package com.pulsepointlabs.sarahmonitor.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.pulsepointlabs.sarahmonitor.core.HeartSnapshot
import com.pulsepointlabs.sarahmonitor.core.PelvicSnapshot
import com.pulsepointlabs.sarahmonitor.hrv.HrvCalculator
import com.pulsepointlabs.sarahmonitor.hrv.RrSampleEntity
import com.pulsepointlabs.sarahmonitor.session.FlagSeverity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * All of Sarah Monitor's sound: the heartbeat beep (following the real RR rhythm), alert tones and Sarah's spoken
 * alerts. Alerts queue instead of talking over each other, and the beeps duck while Sarah speaks.
 */
class AudioEngine(context: Context, private val isRecording: () -> Boolean) {
    private val app = context.applicationContext
    private val thread = HandlerThread("sarah-audio").apply { start() }
    private val handler = Handler(thread.looper)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val audioManager = app.getSystemService(AudioManager::class.java)
    private val beepAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
    private val pool = SoundPool.Builder().setMaxStreams(3).setAudioAttributes(beepAttributes).build()
    private val beatIds = mutableMapOf<BeatSound, Int>()
    private val toneIds = mutableMapOf<AlertTone, Int>()
    private val cueIds = mutableMapOf<Boolean, Int>()
    private val loaded = mutableSetOf<Int>()
    private val beepFocus = if (Build.VERSION.SDK_INT >= 26) {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(beepAttributes)
            .setOnAudioFocusChangeListener({ }, handler)
            .build()
    } else null

    val voice = SarahVoice(app).apply { onSound = { com.pulsepointlabs.sarahmonitor.session.ListenState.voiceStarted() } }
    val alerts = LiveAlertEngine {
        AlertLimits(AudioSettings.highHrLimit.value, AudioSettings.lowHrLimit.value, AudioSettings.longHoldSeconds.value)
    }
    private val scheduler = BeatScheduler()
    /** One voice at a time: alerts and Sarah's live feedback take turns. */
    private val speechLock = kotlinx.coroutines.sync.Mutex()
    private val queue = Channel<LiveAlert>(capacity = 6, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking
    private val _lastAlert = MutableStateFlow<LiveAlert?>(null)
    /** Most recent alert that was delivered (for an on-screen banner). */
    val lastAlert: StateFlow<LiveAlert?> = _lastAlert
    private val _voiceProblem = MutableStateFlow<String?>(null)
    val voiceProblem: StateFlow<String?> = _voiceProblem

    @Volatile private var latestHr: Int? = null
    @Volatile private var lastHeartAt = 0L
    @Volatile private var contact: Boolean? = null
    @Volatile private var running = false
    private var beatCounter = 0L

    init {
        AudioSettings.load(app)
        MediaHold.init(app)
        pool.setOnLoadCompleteListener { _, id, status -> if (status == 0) synchronized(loaded) { loaded += id } }
        handler.post {
            val dir = File(app.filesDir, "sounds").apply { mkdirs() }
            // Before 0.48.0 the sounds were kept as made, 30 dB apart in loudness.
            dir.listFiles { f -> f.name.endsWith("-v1.wav") }?.forEach { it.delete() }
            /** Every sound leveled to one loudness (see SoundLevels), made once and kept. */
            fun leveled(name: String, targetDb: Double, pcm: () -> Pair<ShortArray, Int>?): Int? {
                val f = File(dir, "$name-n1.wav")
                if (!f.exists()) {
                    val (p, rate) = pcm() ?: return null
                    val tmp = File(dir, "$name-n1.tmp")
                    tmp.writeBytes(BeatSynth.wav(Loudness.normalize(p, rate, targetDb), rate))
                    if (!tmp.renameTo(f)) return null
                }
                return pool.load(f.absolutePath, 1)
            }
            BeatSound.entries.forEach { s -> leveled(s.name.lowercase(), SoundLevels.BEATS_DB) { SoundSource.beat(app, s) }?.let { beatIds[s] = it } }
            listOf(true, false).forEach { start ->
                leveled("cue-${if (start) "listen" else "done"}", SoundLevels.ALERTS_DB) { BeatSynth.listenCue(start) to BeatSynth.SAMPLE_RATE }?.let { cueIds[start] = it }
            }
            AlertTone.entries.forEach { t -> leveled("tone-${t.name.lowercase()}", SoundLevels.ALERTS_DB) { SoundSource.tone(app, t) }?.let { toneIds[t] = it } }
        }
        OtherAudio.start(app, scope)
        scope.launch { for (alert in queue) deliver(alert) }
        // Catch HR data stopping altogether.
        scope.launch {
            while (true) {
                delay(3_000L)
                dispatch(alerts.tick(System.currentTimeMillis(), h10Connected()))
                handler.post { updateBeepLoop() }
            }
        }
    }

    /** Set by MonitorHub: whether the H10 is currently connected. */
    var h10Connected: () -> Boolean = { false }

    fun onHeart(s: HeartSnapshot, rr: List<RrSampleEntity>) {
        val t = s.updatedAtMs ?: System.currentTimeMillis()
        latestHr = s.heartRate
        lastHeartAt = System.currentTimeMillis()
        contact = s.contact
        scheduler.onHeart(s.heartRate, rr.map { it.rawIntervalMs }, AudioSettings.followRhythm.value)
        handler.post { updateBeepLoop() }
        dispatch(alerts.onHeart(t, s.heartRate, s.rmssdMs, s.load.score, s.contact, false))
        // 0.75.2: extra beats named (PVC, PAC, couplet, run), from the ECG shape and the pause after each.
        com.pulsepointlabs.sarahmonitor.hrv.EctopyWatch.onHeart(t, s.contact, rr).forEach { dispatch(alerts.onEctopy(it)) }
    }

    fun onPelvic(t: Long, p: PelvicSnapshot) = dispatch(alerts.onPelvic(t, p.holding, p.holdSeconds, p.pulseCount, p.lastPulse))

    fun onBp(t: Long, systolic: Int, diastolic: Int, where: String? = null) = dispatch(alerts.onBp(t, systolic, diastolic, where))

    fun onGlucose(t: Long, mgDl: Double) = dispatch(alerts.onGlucose(t, mgDl))

    fun onDisconnected(sensor: String) = dispatch(alerts.onDisconnected(System.currentTimeMillis(), sensor))

    fun resetSession() {
        alerts.reset()
        scheduler.reset()
    }

    private fun dispatch(list: List<LiveAlert>) {
        if (list.isEmpty()) return
        if (!AudioSettings.alertsEnabled.value) return
        if (AudioSettings.alertsOnlyRecording.value && !isRecording()) return
        // 0.53.1: a stopped session is stopped: nothing about the strap or his heart rate between recordings,
        // whatever the setting (only new BP and glucose readings he takes himself can still speak up).
        list.filter { isRecording() || it.kind !in LIVE_ONLY }.filter { AudioSettings.mode(it.kind) != AlertMode.Off || it.kind in AudioSettings.vibrate.value }
            .sortedByDescending { it.severity }
            .forEach { queue.trySend(it) }
    }

    private suspend fun deliver(alert: LiveAlert, test: Boolean = false) {
        // Queued while recording, but the session's been stopped since: dropped. (The ▶ sample in Settings always plays.)
        if (!test && alert.kind in LIVE_ONLY && !isRecording()) return
        // Stale by the time its turn came (a backlog): only high-severity ones still get said.
        // 0.70: an alert that isn't played says so in the voice log (no silent drops).
        fun dropped(why: String) = runCatching { VoiceLog.add(app, "alert · ${alert.kind.label}", "NOT PLAYED", why, null); com.pulsepointlabs.sarahmonitor.core.DiagLog.add("alert", "not played", "kind" to alert.kind.label, "why" to why) }
        com.pulsepointlabs.sarahmonitor.core.DiagLog.add("alert", "fired", "kind" to alert.kind.label, "severity" to alert.severity, "mode" to AudioSettings.mode(alert.kind), "text" to alert.spoken.take(70))
        if (System.currentTimeMillis() - alert.atMs > 30_000L && alert.severity != FlagSeverity.High) { dropped("over 30 s old by its turn"); return }
        _lastAlert.value = alert
        // 0.78.2: what the alert says must still be true of the reading on screen (a low heart rate alert
        // read out a number above the target; a "held" climb read out a small one). Over by her turn: not said, logged.
        val still: () -> String? = { alert.still?.let { st -> LiveSlots.live(st.key)?.takeIf { !st.holds(it) }?.let { v -> "over by her turn: ${st.key} ${Math.round(v)}" } } }
        if (!test) still()?.let { dropped(it); return }
        announce(alert.kind, alert.spoken, alert.severity, test = test, stillTrue = if (test) null else still)
    }

    /**
     * 0.79.0: the one way anything Sarah announces gets said: physiology alerts, stress check-ins and relaxation cues
     * alike. The kind's delivery (tone, voice, both), vibrate, her voice and the one media rule (pause and resume, or
     * keep playing under her) all come from the same settings. Returns null when it was said, else why not.
     * [stillTrue] is checked again once her clip is ready: a reading that has moved on by then isn't announced.
     */
    suspend fun announce(kind: AlertKind, text: String, severity: FlagSeverity = FlagSeverity.Notable, said: ((String) -> Unit)? = null,
                         test: Boolean = false, stillTrue: (() -> String?)? = null, force: AlertMode? = null): String? {
        val mode = force ?: if (test && AudioSettings.mode(kind) == AlertMode.Off) AlertMode.Both else AudioSettings.mode(kind)
        fun dropped(why: String): String { runCatching { VoiceLog.add(app, "alert · ${kind.label}", "NOT PLAYED", why, null); com.pulsepointlabs.sarahmonitor.core.DiagLog.add("alert", "not played", "kind" to kind.label, "why" to why) }; return why }
        // A call or voice chat going on: a buzz only (if set), never a sound over it.
        OtherAudio.busy.value?.let { if (kind in AudioSettings.vibrate.value) vibrate(severity); return dropped("a call or voice chat: $it") }
        if (kind in AudioSettings.vibrate.value) vibrate(severity)
        if (!mode.tone && !mode.voice) return null
        val began = System.currentTimeMillis()
        val tone: suspend () -> Unit = {
            playTone(AudioSettings.alertTone.value, AudioSettings.alertVolume.value)
            delay(if (AudioSettings.alertTone.value == AlertTone.Chime) 750L else 450L)
        }
        // 0.69.1: the tone goes inside her turn, right before her voice. Her clip is made first, before the movie
        // pauses and before the tone: tone, then her voice right after it.
        // 0.79.0: her HD voice waits up to ALERT_CLIP_MS for its clip (0.78.2's 4 s sent longer alerts to the phone's
        // voice every time); the reading is checked again once it's ready, so what she says is still true.
        val line = LiveSlots.now(text)
        val engine = AudioSettings.voiceEngine.value
        val ready = !mode.voice || voice.prepare(line, engine, ALERT_CLIP_MS)
        if (!ready) runCatching { com.pulsepointlabs.sarahmonitor.core.DiagLog.add("alert", "clip slow", "kind" to kind.label, "why" to "her clip not ready in ${ALERT_CLIP_MS / 1000} s; made as she speaks") }
        stillTrue?.invoke()?.let { return dropped(it) }
        val notSaid = AlertTurn.run(mode, tone) { before ->
            say(line, maxWaitMs = AlertTurn.waitMs(severity == FlagSeverity.High), said = said, before = before)
        }
        // 0.76.3: tone-only alerts are logged too (they left no trace, so a bare beep couldn't be traced).
        runCatching { VoiceLog.add(app, "alert · ${kind.label}", AlertTurn.outcome(mode, notSaid), null, System.currentTimeMillis() - began, "took") }
        return notSaid
    }

    /** The line being spoken right now, so it can be cut off when you say "Sarah". */
    @Volatile private var talking: kotlinx.coroutines.Job? = null
    /** Bumped by [hush]: anything queued before it isn't said. */
    @Volatile private var hushedAt = 0L

    /**
     * Speaks through the alert queue's voice, ducking the beeps. Also used for "Test voice".
     * While you're talking to Sarah (media held for listening) she waits her turn; a line that has waited more than
     * 20 s is stale and dropped. [urgent] lines (her reply to what you just said) go straight through.
     */
    /** Returns null when it was said, else why not (shown where it matters, e.g. the Stress voice page). */
    /** [said] gets the line as she said it (live numbers filled in as she reached them). */
    /** [before] runs inside her turn, right before she speaks (an alert's tone). [maxWaitMs]: how long it may wait for its turn. */
    /** 0.76.5: lines asked for and not yet done (waiting their turn or being said). */
    private val pendingLines = java.util.concurrent.atomic.AtomicInteger(0)
    /** When she last stopped talking. */
    @Volatile private var quietSince = 0L
    /** The line she's saying right now (for "tap the reply she's reading to stop her"). */
    @Volatile var nowSaying: String? = null; private set

    /**
     * 0.76.5: her question's answer window may open: she isn't talking, has nothing more queued to say, and stopped
     * at least [tailMs] ago (open-ear headphones leak her last words into the mic). Dec 15 1:35 AM: her next line
     * started in the gap between two of hers and was taken as his answer, cutting her off at once.
     */
    fun quietFor(tailMs: Long): Boolean = !_speaking.value && pendingLines.get() == 0 && System.currentTimeMillis() - quietSince > tailMs

    suspend fun say(text: String, urgent: Boolean = false, said: ((String) -> Unit)? = null, maxWaitMs: Long = 20_000L, before: (suspend () -> Unit)? = null, engine: VoiceEngine? = null): String? {
        val asked = System.currentTimeMillis()
        com.pulsepointlabs.sarahmonitor.core.DiagLog.add("speech", "asked", "text" to SpokenText.plain(text).take(70), "urgent" to urgent, "media" to (if (AudioSettings.pausesMedia()) "pause" else "keep playing"), "speakingNow" to _speaking.value)
        pendingLines.incrementAndGet()
        val why = try { sayOnce(text, urgent, said, maxWaitMs, before, asked, engine) } finally { pendingLines.decrementAndGet(); quietSince = System.currentTimeMillis() }
        com.pulsepointlabs.sarahmonitor.core.DiagLog.add("speech", if (why == null) "finished" else "not said", "why" to why, "path" to voice.lastPath, "ms" to (System.currentTimeMillis() - asked), "output" to runCatching { VoiceLog.output(app) }.getOrNull())
        // 0.69.2: a line she meant to say and didn't is written down (it used to vanish: "a lost output of hers").
        if (why != null) runCatching {
            val cut = why.startsWith("cut off")
            VoiceLog.add(app, (if (cut) "line CUT OFF: \"" else "line NOT SAID: \"") + SpokenText.plain(text).take(70) + "\"", if (cut) "stopped mid-line" else "dropped", why, System.currentTimeMillis() - asked, "after")
        }
        return why
    }

    private suspend fun sayOnce(text: String, urgent: Boolean, said: ((String) -> Unit)?, maxWaitMs: Long, before: (suspend () -> Unit)?, asked: Long, engine: VoiceEngine? = null): String? {
        // Him talking to Sarah or dictating: wait. Her own hold (she paused a movie to speak) isn't him talking (0.69.1:
        // it used to count, so a line waiting behind hers could be dropped as "you were talking to Sarah").
        // Never talk over a phone call or a voice chat (Claude / ChatGPT voice, live dictation).
        val others = { MediaHold.heldBy(except = SarahVoice.HOLD) }
        AlertTurn.waitFree(urgent, maxWaitMs, others, { OtherAudio.now(app) })?.let { return it }
        speechLock.withLock {
            if (!urgent && hushedAt >= asked) return "you started talking to her"
            // Waiting behind her last line: he may have started talking to her again in the meantime.
            if (!urgent) AlertTurn.waitFree(false, maxWaitMs, others, { OtherAudio.now(app) })?.let { return it }
            _speaking.value = true
            nowSaying = SpokenText.plain(LiveSlots.now(text))
            val pausing = AudioSettings.pausesMedia()
            var cut = false
            try {
                kotlinx.coroutines.coroutineScope {
                    var spokeFrom = 0L
                    val job = launch {
                        // 0.70.3: an alert's tone waits for the video to pause too (it used to play under it).
                        // 0.79.0: every line follows the one media rule (pause and resume, or keep playing under her).
                        MediaHold.acquire(LINE_HOLD, pausing)
                        if (pausing) delay(400L)
                        before?.invoke()
                        spokeFrom = System.currentTimeMillis()
                        // 0.70.5: her answers to him go the plain way (the whole line as one clip). On his phone the live-
                        // numbers way ended in 0 ms for every reply on Dec 12 (voice log: "ENDED EARLY ... live numbers"),
                        // and only the retry was heard. Alerts and stress check-ins keep live numbers (those played).
                        // 0.70.6: alerts and stress check-ins too: the live way ended in 2 ms for them on his phone as well
                        // (voice log, Dec 12 3:04 / 3:05 AM). Every line now goes the way that's heard; numbers are read
                        // the moment her clip is made, a couple of seconds before she says them.
                        _voiceProblem.value = voice.speakPlain(text, AudioSettings.voiceVolume.value, engine ?: AudioSettings.voiceEngine.value, pausing).also { said?.invoke(LiveSlots.now(text)) }
                    }
                    talking = job
                    try { job.join() } finally { MediaHold.release(LINE_HOLD) }
                    cut = job.isCancelled
                    // 0.70.3: a line can't be said in less time than its words take. One that "finished" that fast
                    // (Dec 12: her replies to him, filed and shown, never heard, and no trace why) is said again the
                    // plain way, and the voice log says which way it went first.
                    val words = SpokenText.plain(text).split(Regex("\\s+")).count { it.isNotBlank() }
                    val took = System.currentTimeMillis() - spokeFrom
                    if (!cut && spokeFrom > 0 && words >= 4 && took < LineTiming.minMs(words)) {
                        runCatching { VoiceLog.add(app, "line ENDED EARLY: \"" + SpokenText.plain(text).take(50) + "\"", "saying it again", "went by ${voice.lastPath}, $words words in $took ms", took, "took") }
                        val again = launch {
                            MediaHold.acquire(LINE_HOLD, pausing)
                            try { voice.speakPlain(text, AudioSettings.voiceVolume.value, engine ?: AudioSettings.voiceEngine.value, pausing) }
                            finally { MediaHold.release(LINE_HOLD) }
                        }
                        talking = again
                        again.join()
                        cut = again.isCancelled
                    }
                }
            } finally {
                talking = null
                nowSaying = null
                quietSince = System.currentTimeMillis()
                _speaking.value = false
            }
            if (cut) return "cut off: $hushWhy"
        }
        return null
    }

    /** 0.70.2: why she was last cut off, for the voice log (a reply cut short used to vanish without a trace). */
    @Volatile private var hushWhy = "stopped"

    /** Stop talking now (you said "Sarah"): cuts the current line and drops what was waiting. */
    fun hush(why: String = "you said Sarah") {
        hushWhy = why
        if (talking != null) com.pulsepointlabs.sarahmonitor.core.DiagLog.add("speech", "cut off", "why" to why)
        hushedAt = System.currentTimeMillis()
        talking?.cancel()
        while (queue.tryReceive().isSuccess) Unit
    }

    /** 0.79.0: the whole path once, as an alert would go: tone, her voice, and the media rule (pause and resume, or under her). */
    fun testSound() {
        scope.launch { announce(AlertKind.HighHr, "This is how an alert sounds: the tone, then my voice, and your video comes back when I'm done.", test = true, force = AlertMode.Both) }
    }

    fun testVoice() {
        scope.launch { say("Hi, it's Sarah. Heart rate 72, steady. I'll speak up if anything changes.") }
    }

    fun testAlert(kind: AlertKind) {
        val sample = when (kind) {
            AlertKind.HighHr -> "Heart rate 142, up 30 in the last minute. Above 130 for 30 seconds."
            AlertKind.HrSurge -> "Heart rate surge: up 28 to 121 in 40 seconds."
            AlertKind.HrDrop -> "Heart rate fell fast: down 22 to 58 in 35 seconds, under your rest."
            AlertKind.LowBp -> "Blood pressure is low, 86 over 52, semi-Fowler's."
            AlertKind.HighLoad -> "Load is elevated, 64, for a minute now."
            AlertKind.ContractionBurst -> "Contraction burst: 5 in a row, about 0.9 seconds apart."
            else -> kind.label + "."
        }
        scope.launch { deliver(LiveAlert(kind, FlagSeverity.Notable, sample, kind.label, System.currentTimeMillis()), test = true) }
    }

    // ---- heartbeat beep ----

    private fun shouldBeep(): Boolean {
        if (!AudioSettings.beepEnabled.value) return false
        if (latestHr == null || System.currentTimeMillis() - lastHeartAt > 5_000L) return false
        if (AudioSettings.beepOnlyRecording.value && !isRecording()) return false
        if (AudioSettings.muteOnContactLoss.value && contact == false) return false
        if (OtherAudio.busy.value != null) return false // quiet during calls and voice chats
        return true
    }

    private val beatLoop = object : Runnable {
        override fun run() {
            if (!running) return
            if (!shouldBeep()) { running = false; return }
            val n = AudioSettings.beepEveryN.value.coerceAtLeast(1)
            if (beatCounter++ % n == 0L) playBeat(AudioSettings.beepSound.value)
            handler.postDelayed(this, scheduler.nextIntervalMs())
        }
    }

    // 0.70.1: Bluetooth headphones (his Shokz) sleep between short clicks and clip or drop them: the beep came and went.
    // While the beep runs on a Bluetooth output, a silent loop underneath keeps the link awake. It's sonification, so
    // it never counts as "media playing" anywhere.
    private var keepAlive: android.media.AudioTrack? = null

    private fun bluetoothOut(): Boolean = runCatching {
        val bt = setOf(
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            android.media.AudioDeviceInfo.TYPE_BLE_HEADSET, android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER
        )
        if (android.os.Build.VERSION.SDK_INT >= 33) audioManager.getAudioDevicesForAttributes(beepAttributes).any { it.type in bt }
        else @Suppress("DEPRECATION") audioManager.isBluetoothA2dpOn
    }.getOrDefault(false)

    private fun syncKeepAlive(want: Boolean) {
        if (want == (keepAlive != null)) return
        if (!want) { keepAlive?.let { t -> runCatching { t.stop() }; t.release() }; keepAlive = null; return }
        keepAlive = runCatching {
            val rate = 8_000; val frames = rate / 2
            android.media.AudioTrack.Builder()
                .setAudioAttributes(beepAttributes)
                .setAudioFormat(android.media.AudioFormat.Builder().setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate).setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(android.media.AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(frames * 2)
                .build().apply {
                    write(ShortArray(frames), 0, frames)
                    setLoopPoints(0, frames, -1)
                    play()
                }
        }.getOrNull()
    }

    private fun updateBeepLoop() {
        syncKeepAlive(shouldBeep() && bluetoothOut())
        val should = shouldBeep()
        if (should && !running) {
            running = true
            beatCounter = 0
            handler.removeCallbacks(beatLoop)
            handler.post(beatLoop)
        } else if (!should && running) {
            running = false
            handler.removeCallbacks(beatLoop)
        }
    }

    private fun isLoaded(id: Int) = synchronized(loaded) { id in loaded }

    private fun playBeat(sound: BeatSound, preview: Boolean = false, followHr: Boolean = true) {
        val id = beatIds[sound]?.takeIf(::isLoaded) ?: return
        val duck = if (_speaking.value && !preview) 0.25f else 1f
        val volume = SoundLevels.gain(AudioSettings.beepVolume.value) * duck
        val follow = followHr && sound.canFollowHr && AudioSettings.beepFollowsHr.value
        val rate = BeatSynth.combinedRate(AudioSettings.beepPitch.value, if (follow) BeatSynth.hrPitch(latestHr) else null)
        val over = AudioSettings.beepOverOtherAudio.value && !preview
        if (over) requestBeepFocus()
        pool.play(id, volume, volume, 1, 0, rate)
        if (over) handler.postDelayed({ abandonBeepFocus() }, sound.durationMs)
    }

    /** One beat of [sound] at the current settings, for the Settings page. */
    fun previewBeat(sound: BeatSound, followHr: Boolean = true) = handler.post { playBeat(sound, preview = true, followHr = followHr) }

    fun previewTone(tone: AlertTone) = handler.post { playTone(tone, AudioSettings.alertVolume.value) }

    /** Voice notes: rising cue when listening starts, falling when it stops. */
    fun listenCue(start: Boolean) = handler.post {
        if (OtherAudio.busy.value != null) return@post
        val id = cueIds[start]?.takeIf(::isLoaded) ?: return@post
        val v = SoundLevels.gain(AudioSettings.alertVolume.value)
        pool.play(id, v, v, 3, 0, 1f)
    }

    /** [volume]: the alert slider's position. */
    private fun playTone(tone: AlertTone, volume: Float) {
        if (OtherAudio.busy.value != null) return
        val id = toneIds[tone]?.takeIf(::isLoaded) ?: return
        val g = SoundLevels.gain(volume)
        pool.play(id, g, g, 2, 0, 1f)
    }

    private fun requestBeepFocus() {
        if (Build.VERSION.SDK_INT >= 26) beepFocus?.let(audioManager::requestAudioFocus)
    }

    private fun abandonBeepFocus() {
        if (Build.VERSION.SDK_INT >= 26) beepFocus?.let(audioManager::abandonAudioFocusRequest)
    }

    private fun vibrate(severity: FlagSeverity) {
        val vibrator = if (Build.VERSION.SDK_INT >= 31) {
            app.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION") app.getSystemService(Vibrator::class.java)
        } ?: return
        val pattern = if (severity == FlagSeverity.High) longArrayOf(0, 250, 120, 250, 120, 250) else longArrayOf(0, 180, 120, 180)
        if (Build.VERSION.SDK_INT >= 26) vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
        else @Suppress("DEPRECATION") vibrator.vibrate(pattern, -1)
    }

    companion object {
        /** 0.79.0: how long an alert waits for her clip before the tone (past it, the clip is still made as she speaks, in her voice). */
        const val ALERT_CLIP_MS = 12_000L
        /** Alerts about the strap and his heart that only make sense while a session is recording. */
        val LIVE_ONLY = setOf(
            AlertKind.HighHr, AlertKind.LowHr, AlertKind.HrSurge, AlertKind.HrDrop, AlertKind.HrShift, AlertKind.HrvDrop,
            AlertKind.HighLoad, AlertKind.IrregularBeat, AlertKind.LongHold, AlertKind.StrongContraction,
            AlertKind.ContractionBurst, AlertKind.SignalLost
        )
    }

}

/** 0.70.3: the least time a line of [words] words can take to say (she speaks about 2.5 words a second). Pure; tested. */
private const val LINE_HOLD = "sarah-line"

object LineTiming {
    fun minMs(words: Int): Long = words * 120L
}
