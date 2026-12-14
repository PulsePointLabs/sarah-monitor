package com.pulsepointlabs.sarahmonitor.core

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import org.json.JSONObject

/**
 * Needed only so Android lets the app read which media is playing (Settings → Notification access). It reads no
 * notifications.
 */
class NowPlayingListener : NotificationListenerService()

/**
 * 0.71.1: what's playing on the phone at a moment, for the climax mark (Dec 11 he asked for the video time at climax).
 * Title, app and where in it, wound back to the moment itself. Needs Notification access, granted once.
 */
object NowPlaying {
    fun granted(c: Context): Boolean = runCatching {
        android.provider.Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners").orEmpty()
            .contains(ComponentName(c, NowPlayingListener::class.java).flattenToString())
    }.getOrDefault(false)

    /** Where the media was at [atMs], given where it is now. Pure; unit-tested. */
    fun positionAt(positionNowMs: Long, nowMs: Long, atMs: Long, playing: Boolean, speed: Float): Long =
        if (!playing) positionNowMs else (positionNowMs - ((nowMs - atMs) * speed).toLong()).coerceAtLeast(0L)

    fun snapshot(c: Context, atMs: Long): JSONObject? {
        if (!granted(c)) return null
        return runCatching {
            val m = c.getSystemService(MediaSessionManager::class.java) ?: return null
            val sessions = m.getActiveSessions(ComponentName(c, NowPlayingListener::class.java))
            val ctl: MediaController = sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: sessions.firstOrNull() ?: return null
            val st = ctl.playbackState
            val playing = st?.state == PlaybackState.STATE_PLAYING
            val wall = System.currentTimeMillis()
            // The position reported at lastPositionUpdateTime, carried forward to now while playing.
            val posNow = st?.let { s -> if (playing) s.position + ((SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong() else s.position }
            val md = ctl.metadata
            val app = runCatching { c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(ctl.packageName, 0)).toString() }.getOrDefault(ctl.packageName)
            JSONObject()
                .put("app", app)
                .put("title", md?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE) ?: md?.getString(android.media.MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: JSONObject.NULL)
                .put("artist", md?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST) ?: JSONObject.NULL)
                .put("playing", playing)
                .apply {
                    posNow?.takeIf { it >= 0 }?.let { p ->
                        val at = positionAt(p, wall, atMs, playing, st.playbackSpeed)
                        put("position_ms", at).put("position", ObsLink.timecode(at))
                    }
                    md?.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 }?.let { put("duration_ms", it) }
                }
        }.getOrNull()
    }
}

/** 0.71.1: a climax mark's "what he was watching", as plain lines for the review and for Sarah. Pure; unit-tested. */
object ClimaxWatch {
    fun lines(snapshot: String?): List<String> {
        val o = runCatching { JSONObject(snapshot ?: return emptyList()) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<String>()
        o.optJSONObject("watching_phone")?.let { p ->
            val title = p.optString("title").takeIf { it.isNotBlank() && it != "null" }
            val at = p.optString("position").takeIf { it.isNotBlank() }
            out += "Watching: " + listOfNotNull(title?.let { "“$it”" }, p.optString("app").takeIf { it.isNotBlank() }?.let { "in $it" }, at?.let { "at $it" }).joinToString(" ")
        }
        o.optJSONObject("watching_obs")?.let { w ->
            w.optString("recording_timecode").takeIf { it.isNotBlank() }?.let { out += "OBS recording at $it" + if (w.optBoolean("chapter_marked")) " (chapter marked)" else "" }
            w.optString("screenshot").takeIf { it.isNotBlank() }?.let { out += "Screenshot on your PC: " + it.substringAfterLast('\\').substringAfterLast('/') }
        }
        return out
    }
}
