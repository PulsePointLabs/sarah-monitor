package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.ClimaxWatch
import com.pulsepointlabs.sarahmonitor.core.NowPlaying
import com.pulsepointlabs.sarahmonitor.core.ObsLink
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** Dec 11 ask: what he was watching at climax, from the phone's media and OBS on the PC. */
class ClimaxWatchTest {
    @Test fun positionIsWoundBackToTheMoment() {
        // He said it 20 s after the body's climax; the video has moved on 20 s since.
        assertEquals(100_000L, NowPlaying.positionAt(120_000L, 1_000_000L, 980_000L, playing = true, speed = 1f))
        assertEquals(110_000L, NowPlaying.positionAt(110_000L, 1_000_000L, 980_000L, playing = false, speed = 1f))
        assertEquals("0:12:34", ObsLink.timecode(754_000L))
    }

    @Test fun itReadsPlainly() {
        val snap = JSONObject()
            .put("watching_phone", JSONObject().put("title", "Some clip").put("app", "Chrome").put("position", "0:01:40"))
            .put("watching_obs", JSONObject().put("recording_timecode", "0:12:34").put("chapter_marked", true).put("screenshot", "D:\\Videos\\Sarah climax 2026-12-14_01-02-03.png"))
        assertEquals(listOf(
            "Watching: “Some clip” in Chrome at 0:01:40",
            "OBS recording at 0:12:34 (chapter marked)",
            "Screenshot on your PC: Sarah climax 2026-12-14_01-02-03.png"
        ), ClimaxWatch.lines(snap.toString()))
        assertEquals(emptyList<String>(), ClimaxWatch.lines("{}"))
    }
}
