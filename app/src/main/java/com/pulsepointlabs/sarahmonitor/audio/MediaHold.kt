package com.pulsepointlabs.sarahmonitor.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent

/**
 * Pauses whatever is playing (music, a video) while you talk to Sarah, and lets it carry on afterwards.
 *
 * It takes Android's exclusive "transient" audio focus: players pause on that and resume by themselves when it's
 * handed back, so only what was actually playing starts again (nothing that was already paused). Holds are
 * counted, so hands-free and the Mark event dictation can overlap; media resumes when the last one lets go.
 */
object MediaHold {
    private var manager: AudioManager? = null
    private var request: AudioFocusRequest? = null
    private val holders = HashSet<String>()
    private val listener = AudioManager.OnAudioFocusChangeListener { }
    private val main = Handler(Looper.getMainLooper())
    /** Media was playing when the first hold started (so it should be playing again when the last one ends). */
    private var wasPlaying = false
    private var resumeCheck: Runnable? = null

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

    /** 0.70.1: another app's music or video is playing right now (not Sarah Monitor's own sounds). */
    fun othersPlaying(): Boolean = manager?.let { mediaPlaying(it) } ?: false

    /** 0.70.2: presses pause for a player that didn't pause when she took focus. [release] presses play again. */
    @Synchronized
    fun pressPause() {
        val am = manager ?: return
        if (holders.isEmpty()) return
        wasPlaying = true
        runCatching {
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
        }
    }

    fun init(c: Context) {
        if (manager == null) manager = c.applicationContext.getSystemService(AudioManager::class.java)
    }

    val held: Boolean @Synchronized get() = holders.isNotEmpty()

    /** Someone other than [except] holds it (0.69.1: Sarah's own hold while she speaks isn't him talking to her). */
    @Synchronized
    fun heldBy(except: String): Boolean = holders.any { it != except }

    /** Pauses media for [who] (no-op if [who] already holds it). */
    @Synchronized
    fun acquire(who: String) {
        val am = manager ?: return
        val first = holders.isEmpty()
        if (!holders.add(who) || !first) return
        // Pausing music is fine; taking focus from a call or a voice chat is not.
        if (OtherAudio.busy.value != null) return
        // A hold right after another one ended (her reply just after listening): media may still be on its way
        // back, so it still counts as playing.
        val resuming = resumeCheck != null
        resumeCheck?.let(main::removeCallbacks); resumeCheck = null
        wasPlaying = resuming || mediaPlaying(am)
        if (Build.VERSION.SDK_INT >= 26) {
            val r = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener(listener)
                .build()
            request = r
            am.requestAudioFocus(r)
        } else @Suppress("DEPRECATION") am.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
    }

    /** [who] is done; media resumes once nobody holds it. */
    @Synchronized
    fun release(who: String) {
        val am = manager ?: return
        if (!holders.remove(who) || holders.isNotEmpty()) return
        if (Build.VERSION.SDK_INT >= 26) request?.let(am::abandonAudioFocusRequest)
        else @Suppress("DEPRECATION") am.abandonAudioFocus(listener)
        request = null
        // Safety net: most players resume by themselves when focus comes back, but some (browser video, a few
        // apps) stay paused. If something was playing before and nothing is playing a moment later, press play.
        if (wasPlaying) {
            wasPlaying = false
            val check = Runnable {
                synchronized(this) {
                    resumeCheck = null
                    if (holders.isEmpty() && OtherAudio.busy.value == null && !mediaPlaying(am)) {
                        runCatching {
                            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
                            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
                        }
                    }
                }
            }
            resumeCheck = check
            main.postDelayed(check, RESUME_CHECK_MS)
        }
    }

    /** How long players get to resume by themselves before the safety net presses play. */
    private const val RESUME_CHECK_MS = 1_200L
}
