package com.pulsepointlabs.sarahmonitor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsepointlabs.sarahmonitor.ble.ConnectionState
import com.pulsepointlabs.sarahmonitor.core.MonitorHub
import kotlinx.coroutines.delay

/** What the heart strap is doing, in one word everywhere (0.58: cards said Not set up / Unavailable / Collecting / Learning). */
enum class Strap { Live, Connecting, Off, NotSetUp }

/** Pure; unit-tested. Live only when beats arrived in the last [freshMs]. */
fun strapOf(state: ConnectionState, lastBeatAgoMs: Long?, freshMs: Long = 5_000L): Strap = when {
    state == ConnectionState.NotConfigured -> Strap.NotSetUp
    (state == ConnectionState.Connected || state == ConnectionState.Stale) && lastBeatAgoMs != null && lastBeatAgoMs < freshMs -> Strap.Live
    state == ConnectionState.Scanning || state == ConnectionState.Connecting || state == ConnectionState.Reconnecting -> Strap.Connecting
    // Connected but no beats: the strap is off his chest (or dry).
    else -> Strap.Off
}

/** The one word a card shows when the strap isn't live. */
fun Strap.word(): String = when (this) { Strap.NotSetUp -> "Not set up"; Strap.Connecting -> "Connecting…"; else -> "Strap off" }

@Composable
fun rememberStrap(): Strap {
    val state by MonitorHub.h10.state.collectAsState()
    val heart by MonitorHub.heart.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(2_000L); now = System.currentTimeMillis() } }
    return strapOf(state, heart.updatedAtMs?.let { now - it })
}

/**
 * One line across the top of a board when the heart strap isn't sending: what's wrong and one button to fix it. The
 * cards below dim instead of each saying something different.
 */
@Composable
fun StrapBanner(strap: Strap, onSetUp: () -> Unit, modifier: Modifier = Modifier) {
    if (strap == Strap.Live) return
    val (title, sub, button) = when (strap) {
        Strap.NotSetUp -> Triple("Heart strap not set up", "Pair your Polar H10 to see live readings", "Set up")
        Strap.Connecting -> Triple("Connecting to the H10…", "Wet the strap and put it on", null)
        else -> Triple("H10 not connected", "Readings are paused until the strap is on", "Connect")
    }
    val color = if (strap == Strap.Connecting) MonitorColors.warn else MonitorColors.alarm
    Row(
        modifier.fillMaxWidth().heightIn(min = 40.dp)
            .background(color.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(Modifier.size(9.dp).background(color, CircleShape))
        Text(title, color = MonitorColors.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(sub, color = MonitorColors.label, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (button != null) Text(
            button, color = MonitorColors.text, fontSize = 14.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.background(color.copy(alpha = 0.28f), RoundedCornerShape(16.dp))
                .clickable { if (strap == Strap.NotSetUp) onSetUp() else MonitorHub.connectRemembered() }
                .padding(horizontal = 14.dp, vertical = 6.dp)
        )
    }
}
