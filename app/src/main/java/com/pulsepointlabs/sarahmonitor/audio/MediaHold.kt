package com.pulsepointlabs.sarahmonitor.audio

import android.content.ComponentName
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import com.pulsepointlabs.sarahmonitor.core.DiagLog

/**
 * The one place that decides what a video or music does while Sarah talks or listens, for everything she says
 * (alerts, stress check-ins, relaxation, replies, hands-free).
 *
 * Each holder says whether it pauses media or lets it keep playing under her voice (ducked). Holds are counted, so
 * hands-free, dictation and her lines can overlap; media comes back when the last one lets go.
 *
 * 0.79.0: resume is aimed at the exact app that was playing. When the hold starts it remembers which media sessions
 * were playing (needs Notification access, the same grant the climax mark uses). When the last hold ends, any of
 * those that isn't playing again within a moment is told to play, directly. Up to 0.78 the fallback was a bare
 * "play" media key, which Android routes to whichever app it picks (often not the movie, sometimes another
 * player), so a paused video stayed paused. Without Notification access it still falls back to that key.
 */
object MediaHold {
    private var app: Context? = null
    private var manager: AudioManager? = null
    private var request: AudioFocusRequest? = null
    /** The kind of focus held now: true = pausing, false = ducking, null = none. */
    private var focusPauses: Boolean? = null
    /** Who holds it, and whether that holder pauses (true) or ducks (false). */
    private val holders = HashMap<String, Boolean>()
    private val listener = AudioManager.OnAudioFocusChangeListener { }
    private val main = Handler(Looper.getMainLooper())
    /** Media was playing when the first hold started (so it should be playing again when the last one ends). */
    private var wasPlaying = false
    /** The exact sessions that were playing when the first hold started. */
    private var playing: List<MediaController> = emptyList()
    private var resumeCheck: Runnable? = null
    private var pauseCheck: Runnable? = null

    /**
     * Another app's music or video is playing right now. Sarah Monitor's own sounds don't count: heartbeat beeps are
     * media "sonification" and her voice is navigation speech.
     */
    private fun mediaPlaying(am: AudioManager): Boolean {
        if (Build.VERSION.SDK_INT < 26) return am.isMusicActive
        return runCatching {
            am.activePlaybackConfigurations.any { c ->
                val a = c.audioAttributes
                (a.usage == AudioAttributes.USAGE_MEDIA || a.usage == AudioAttributes.USAGE_GAME) &&
                    a.contentType != AudioAttributes.CONTENT_TYPE_SONIFICATION
            }
        }.getOrDefault(am.isMusicActive)
    }

    /** Other apps' media sessions that are playing right now (empty without Notification access). */
    private fun playingSessions(): List<MediaController> {
        val c = app ?: return emptyList()
        if (!com.pulsepointlabs.sarahmonitor.core.NowPlaying.granted(c)) return emptyList()
        return runCatching {
            val m = c.getSystemService(MediaSessionManager::class.java) ?: return emptyList()
            m.getActiveSessions(ComponentName(c, com.pulsepointlabs.sarahmonitor.core.NowPlayingListener::class.java))
                .filter { it.packageName != c.packageName && ResumePlan.isPlaying(it.playbackState?.state) }
        }.getOrDefault(emptyList())
    }

    fun init(c: Context) {
        if (manager == null) {
            app = c.applicationContext
            manager = c.applicationContext.getSystemService(AudioManager::class.java)
        }
    }

    /** Resume can be aimed at the exact app (Notification access granted). */
    fun canAimResume(): Boolean = app?.let { com.pulsepointlabs.sarahmonitor.core.NowPlaying.granted(it) } ?: false

    val held: Boolean @Synchronized get() = holders.isNotEmpty()

    /** Someone other than [except] holds it (0.69.1: Sarah's own hold while she speaks isn't him talking to her). */
    @Synchronized
    fun heldBy(except: String): Boolean = holders.keys.any { it != except }

    /** [who] wants media paused ([pause]) or ducked under her voice while it holds. No-op if nothing changes. */
    @Synchronized
    fun acquire(who: String, pause: Boolean = true) {
        val am = manager ?: return
        val first = holders.isEmpty()
        val had = holders.put(who, pause)
        if (had == pause) return
        if (!first) DiagLog.add("media", "hold added", "who" to who, "pause" to pause, "holders" to holders.keys.joinToString(","))
        if (first) {
            DiagLog.add("media", if (pause) "pause asked" else "duck asked", "who" to who, "callOrVoiceChat" to OtherAudio.busy.value)
            // A hold right after another one ended (her reply just after listening): media may still be on its way
            // back, so it still counts as playing, and the same sessions are still the ones to bring back.
            val resuming = resumeCheck != null
            resumeCheck?.let(main::removeCallbacks); resumeCheck = null
            // Pausing music is fine; taking focus from a call or a voice chat is not.
            if (OtherAudio.busy.value != null) { if (!resuming) { wasPlaying = false; playing = emptyList() }; return }
            val now = playingSessions()
            wasPlaying = resuming || mediaPlaying(am) || now.isNotEmpty()
            playing = if (resuming) (playing + now).distinctBy { it.sessionToken } else now
            if (playing.isNotEmpty()) DiagLog.add("media", "playing", "apps" to playing.joinToString(",") { it.packageName })
        }
        if (OtherAudio.busy.value != null) return
        val wantPause = holders.values.any { it }
        if (focusPauses != wantPause) takeFocus(am, wantPause)
        // Some players (a browser video, a few apps) ignore losing focus and keep going: told to pause, directly.
        if (wantPause && playing.isNotEmpty()) {
            pauseCheck?.let(main::removeCallbacks)
            val check = Runnable {
                synchronized(this) {
                    pauseCheck = null
                    if (holders.values.none { it }) return@synchronized
                    playing.filter { ResumePlan.isPlaying(it.playbackState?.state) }.forEach { c ->
                        DiagLog.add("media", "told to pause", "app" to c.packageName)
                        runCatching { c.transportControls.pause() }
                    }
                }
            }
            pauseCheck = check
            main.postDelayed(check, PAUSE_CHECK_MS)
        }
    }

    private fun takeFocus(am: AudioManager, pause: Boolean) {
        val gain = if (pause) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        if (Build.VERSION.SDK_INT >= 26) {
            request?.let(am::abandonAudioFocusRequest)
            val r = AudioFocusRequest.Builder(gain)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener(listener)
                .build()
            request = r
            am.requestAudioFocus(r)
        } else @Suppress("DEPRECATION") am.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, gain)
        focusPauses = pause
    }

    /** [who] is done; media comes back once nobody holds it. */
    @Synchronized
    fun release(who: String) {
        val am = manager ?: return
        if (holders.remove(who) == null) return
        if (holders.isNotEmpty()) { DiagLog.add("media", "hold released", "who" to who, "stillHeldBy" to holders.keys.joinToString(",")); return }
        DiagLog.add("media", "resume", "who" to who, "wasPlaying" to wasPlaying, "apps" to playing.joinToString(",") { it.packageName })
        pauseCheck?.let(main::removeCallbacks); pauseCheck = null
        if (Build.VERSION.SDK_INT >= 26) request?.let(am::abandonAudioFocusRequest)
        else @Suppress("DEPRECATION") am.abandonAudioFocus(listener)
        request = null
        focusPauses = null
        if (!wasPlaying && playing.isEmpty()) return
        val sessions = playing
        val keyFallback = wasPlaying && sessions.isEmpty()
        wasPlaying = false
        // Most players come back by themselves when focus is handed back. Any that didn't, a moment later, are told to
        // play; checked once more after that (a slow app), then let go.
        fun check(attempt: Int): Runnable = Runnable {
            synchronized(this) {
                if (holders.isNotEmpty() || OtherAudio.busy.value != null) { resumeCheck = null; return@synchronized }
                val toPlay = sessions.filter { !ResumePlan.isPlaying(it.playbackState?.state) }
                toPlay.forEach { c ->
                    DiagLog.add("media", "told to play", "app" to c.packageName, "attempt" to attempt)
                    runCatching { c.transportControls.play() }
                }
                if (keyFallback && attempt == 1 && !mediaPlaying(am)) {
                    DiagLog.add("media", "play key", "why" to "no Notification access: can't tell which app to resume")
                    runCatching {
                        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
                        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
                    }
                }
                if (attempt == 1 && toPlay.isNotEmpty()) {
                    val again = check(2)
                    resumeCheck = again
                    main.postDelayed(again, RESUME_RETRY_MS)
                } else {
                    resumeCheck = null
                    if (attempt == 2 && toPlay.isNotEmpty()) DiagLog.add("media", "didn't resume", "apps" to toPlay.joinToString(",") { it.packageName })
                    playing = emptyList()
                }
            }
        }
        val first = check(1)
        resumeCheck = first
        main.postDelayed(first, RESUME_CHECK_MS)
    }

    /** How long players get to resume by themselves before they're told to. */
    private const val RESUME_CHECK_MS = 900L
    /** The second look, for an app slow to come back. */
    private const val RESUME_RETRY_MS = 1_500L
    /** How long a player gets to pause by itself on losing focus before it's told to. */
    private const val PAUSE_CHECK_MS = 500L
}

/** Pure rules for MediaHold; unit-tested. */
object ResumePlan {
    // PlaybackState's values (STATE_PLAYING 3, FAST_FORWARDING 4, REWINDING 5, BUFFERING 6, CONNECTING 8).
    private val PLAYING = setOf(3, 4, 5, 6, 8)
    /** Playing, or about to (buffering, connecting), counts as playing. */
    fun isPlaying(state: Int?): Boolean = state in PLAYING
}
