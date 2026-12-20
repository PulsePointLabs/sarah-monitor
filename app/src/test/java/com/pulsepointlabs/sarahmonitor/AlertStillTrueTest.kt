package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.audio.AlertKind
import com.pulsepointlabs.sarahmonitor.audio.AlertLimits
import com.pulsepointlabs.sarahmonitor.audio.LiveAlertEngine
import com.pulsepointlabs.sarahmonitor.audio.Still
import com.pulsepointlabs.sarahmonitor.core.SarahControls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.78.2: alerts only say what's still true, low heart rate doesn't nag, and settings inside longer messages. */
class AlertStillTrueTest {
    @Test fun stillChecksTheReadingOnScreen() {
        val low = Still("hr", max = 74.0)
        assertTrue(low.holds(73.0))
        assertFalse(low.holds(77.0))   // above the target: not "under" it
        assertFalse(low.holds(75.0))   // at the target: not "under" it
        assertTrue(low.holds(null))    // reading gone: not cancelled
        assertFalse(Still("hr", min = 95.0).holds(90.0))
    }

    @Test fun lowHeartRateCarriesItsConditionAndWaitsTenMinutes() {
        val e = LiveAlertEngine { AlertLimits(lowHr = 75) }
        var t = 0L
        val fired = mutableListOf<com.pulsepointlabs.sarahmonitor.audio.LiveAlert>()
        // Hovering 70-80 around a 75 target for 30 minutes, once a second.
        repeat(1_800) { i ->
            val bpm = if ((i / 90) % 2 == 0) 71 else 81
            fired += e.onHeart(t, bpm, 40.0, 20, true, false).filter { it.kind == AlertKind.LowHr }
            t += 1_000L
        }
        assertTrue(fired.isNotEmpty())
        assertNotNull(fired.first().still)
        assertEquals(74.0, fired.first().still!!.max!!, 0.0)
        // 30 minutes: at most three (it was every few minutes before).
        assertTrue("fired ${fired.size}", fired.size <= 3)
    }

    @Test fun aSettingInsideALongerMessageStillGetsAnswered() {
        assertFalse(SarahControls.moreThanASetting("turn on stress announcements"))
        assertFalse(SarahControls.moreThanASetting("Sarah, hide the overlays please"))
        assertTrue(SarahControls.moreThanASetting("Quick update on my afternoon, I got a few things done around the house and now I'm taking it easy. I'm gonna turn on stress announcements."))
        assertTrue(SarahControls.moreThanASetting("Can you reply to my last message, and turn on relaxation coaching"))
    }
}
