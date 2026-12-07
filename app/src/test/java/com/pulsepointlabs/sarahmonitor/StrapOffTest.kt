package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.audio.AlertKind
import com.pulsepointlabs.sarahmonitor.audio.AudioEngine
import com.pulsepointlabs.sarahmonitor.audio.LiveAlertEngine
import com.pulsepointlabs.sarahmonitor.session.BodySounds
import com.pulsepointlabs.sarahmonitor.session.SessionCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.53.1: strap off the chest means no heart-rate alerts; a stopped session means no strap alerts; no moan listening outside sexual sessions. */
class StrapOffTest {
    @Test fun offTheChestTheHeartRateItStillSendsNeverRaisesAnAlert() {
        val e = LiveAlertEngine()
        // Two calm minutes on the chest.
        (0 until 120).forEach { e.onHeart(it * 1000L, 72, null, null, true, false) }
        // Off the chest: the strap keeps sending numbers that climb. Only "lost skin contact" may come of it.
        val off = (120 until 300).flatMap { e.onHeart(it * 1000L, 72 + (it - 120), null, null, false, false) }
        assertEquals(listOf(AlertKind.SignalLost), off.map { it.kind }.distinct())
        // Back on, at a different rate than before it came off: the gap isn't read as a climb.
        val back = (300 until 330).flatMap { e.onHeart(it * 1000L, 95, null, null, true, false) }
        assertTrue(back.none { it.kind in setOf(AlertKind.HrShift, AlertKind.HrSurge, AlertKind.HighHr) })
    }

    @Test fun strapAndHeartAlertsAreForRecordingsOnly() {
        assertTrue(AlertKind.SignalLost in AudioEngine.LIVE_ONLY)
        assertTrue(AlertKind.HrShift in AudioEngine.LIVE_ONLY)
        // Readings he takes himself can still speak up between recordings.
        assertFalse(AlertKind.HighBp in AudioEngine.LIVE_ONLY)
        assertFalse(AlertKind.Glucose in AudioEngine.LIVE_ONLY)
    }

    @Test fun moansAreOnlyListenedForInSexualOrExplorationSessions() {
        assertFalse(BodySounds.wanted(null, false))                          // nothing recording
        assertFalse(BodySounds.wanted(SessionCategory.General, false))
        assertTrue(BodySounds.wanted(SessionCategory.General, true))         // a general session with sexual activity in it
        assertTrue(BodySounds.wanted(SessionCategory.Masturbation, false))
        assertTrue(BodySounds.wanted(SessionCategory.Exploration, false))
        assertFalse(BodySounds.wanted(SessionCategory.Kegel, false))
    }
}
