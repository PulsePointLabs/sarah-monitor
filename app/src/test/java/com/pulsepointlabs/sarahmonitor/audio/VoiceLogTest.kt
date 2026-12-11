package com.pulsepointlabs.sarahmonitor.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.66.1: when the phone's voice stands in for hers, the log says why and on what connection. */
class VoiceLogTest {
    @Test fun aLineSaysWhatHappenedAndOnWhatConnection() {
        val l = VoiceLog.line(0L, "0.66.1", "live line", "PHONE VOICE", "Sarah's voice: timed out", 9_400L,
            VoiceLog.describe(wifi = false, cellular = true, vpn = true, validated = true, downKbps = 800), java.time.ZoneOffset.UTC)
        assertEquals("1970-01-01 00:00:00 · app 0.66.1 · live line · PHONE VOICE · why: timed out · tried 9.4 s · cellular + VPN, internet OK, ~800 kbps", l)
    }

    @Test fun aStoreWiFiWithASignInPageIsCalledOut() {
        assertTrue(VoiceLog.describe(wifi = true, cellular = false, vpn = false, validated = false, downKbps = 0).contains("NO INTERNET"))
        assertEquals("Wi-Fi, internet OK, ~40 Mbps", VoiceLog.describe(wifi = true, cellular = false, vpn = false, validated = true, downKbps = 40_000))
    }

    @Test fun clipsGoInTheRightLane() {
        assertEquals(ClipQueue.Lane.Now, LivePlan.lane(LivePlan.Fetch("Stress is rising, now", urgent = true, line = true)))
        assertEquals(ClipQueue.Lane.Soon, LivePlan.lane(LivePlan.Fetch("54", urgent = true, line = false)))
        assertEquals(ClipQueue.Lane.Spare, LivePlan.lane(LivePlan.Fetch("61", urgent = false, line = false)))
    }
}
