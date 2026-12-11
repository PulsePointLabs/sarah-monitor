package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.ble.ConnectionState
import com.pulsepointlabs.sarahmonitor.core.Seat
import com.pulsepointlabs.sarahmonitor.core.SensorInUse
import com.pulsepointlabs.sarahmonitor.overlay.StressChips
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.65: a sensor that isn't connected and in isn't on the overlays. */
class SensorInUseTest {
    @Test fun pairedIsntInUse() {
        // Paired once, nothing connected: no Pelvic reading on Stress (it used to sit there struck through).
        assertFalse(SensorInUse.pelvicNow(ConnectionState.Disconnected, Seat.Unknown, emgStreaming = false))
        assertFalse(SensorInUse.pelvicNow(ConnectionState.Reconnecting, Seat.Seated, emgStreaming = false))
        assertFalse(SensorInUse.pelvicNow(ConnectionState.Stale, Seat.Seated, emgStreaming = false))
        // Connected but out (on the table, not inflated): not in use either.
        assertFalse(SensorInUse.pelvicNow(ConnectionState.Connected, Seat.Out, emgStreaming = false))
        assertTrue(SensorInUse.pelvicNow(ConnectionState.Connected, Seat.Seated, emgStreaming = false))
        assertTrue(SensorInUse.pelvicNow(ConnectionState.Receiving, Seat.Unknown, emgStreaming = false))
        assertTrue(SensorInUse.pelvicNow(ConnectionState.NotConfigured, Seat.Unknown, emgStreaming = true))
        assertEquals(listOf("HRV", "Heart", "Breath", "Moving"), StressChips.labels(false))
    }

    @Test fun aDropoutDoesntMakeItJump() {
        assertTrue(SensorInUse.held(false, 1_000L, 1_000L + SensorInUse.HOLD_MS - 1))
        assertFalse(SensorInUse.held(false, 1_000L, 1_000L + SensorInUse.HOLD_MS))
        assertFalse(SensorInUse.held(false, null, 5_000L))
    }
}
