package com.pulsepointlabs.sarahmonitor.core

import com.pulsepointlabs.sarahmonitor.ble.ConnectionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 0.65: whether the pelvic sensors are in use right now, the one test the overlays, cards and Sarah's stress number go
 * by. It used to be "a CIVET has ever been paired", so the Stress overlay kept a dead Pelvic reading with nothing
 * connected or in. In use = the CIVET connected and not reading as out (the EMG: streaming), and for a couple of minutes
 * after, so a dropout mid-session doesn't make overlays come and go.
 */
object SensorInUse {
    const val HOLD_MS = 120_000L

    /** Pure: the CIVET right now. */
    fun civetNow(state: ConnectionState, seat: Seat): Boolean =
        (state == ConnectionState.Connected || state == ConnectionState.Receiving) && seat != Seat.Out

    /** Pure: the CIVET or EMG right now (what counts for pelvic tension). */
    fun pelvicNow(civet: ConnectionState, seat: Seat, emgStreaming: Boolean): Boolean = civetNow(civet, seat) || emgStreaming

    /** Pure: in use now, or within [HOLD_MS] of last being. */
    fun held(inUseNow: Boolean, lastInUseMs: Long?, now: Long): Boolean = inUseNow || lastInUseMs != null && now - lastInUseMs < HOLD_MS

    @Volatile private var lastCivetMs: Long? = null
    @Volatile private var lastEmgMs: Long? = null

    private val _civet = MutableStateFlow(false)
    /** The CIVET is in use (with the hold): the Pelvic overlay floats only then. Kept current by [refresh]. */
    val civet: StateFlow<Boolean> = _civet
    private val _emg = MutableStateFlow(false)
    /** The EMG is streaming (with the hold): the EMG overlay floats only then. */
    val emg: StateFlow<Boolean> = _emg

    /** Re-reads the sensors (called every few seconds and as they change). */
    fun refresh(now: Long = System.currentTimeMillis()) {
        val hub = MonitorHub
        val c = runCatching { civetNow(hub.civet.state.value, hub.pelvic.value.seat) }.getOrDefault(false)
        val e = runCatching { hub.emgClient.state.value == com.pulsepointlabs.sarahmonitor.emg.EmgLink.Streaming && hub.emg.value.fresh }.getOrDefault(false)
        if (c) lastCivetMs = now
        if (e) lastEmgMs = now
        _civet.value = held(c, lastCivetMs, now)
        _emg.value = held(e, lastEmgMs, now)
    }

    /** The pelvic sensors (either one) are in use, with the hold: Stress's Pelvic reading shows only then. */
    fun pelvic(now: Long = System.currentTimeMillis()): Boolean { refresh(now); return _civet.value || _emg.value }

    /** Overlays that need a sensor that isn't in use: they wait instead of floating with nothing in them. */
    fun waiting(kind: com.pulsepointlabs.sarahmonitor.overlay.OverlayKind): Boolean = when (kind) {
        com.pulsepointlabs.sarahmonitor.overlay.OverlayKind.Pelvic -> !_civet.value
        com.pulsepointlabs.sarahmonitor.overlay.OverlayKind.Emg -> !_emg.value
        else -> false
    }
}
