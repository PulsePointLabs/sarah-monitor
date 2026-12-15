package com.pulsepointlabs.sarahmonitor.ui

import androidx.compose.material.icons.filled.*
import android.content.Intent as AndroidIntent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsepointlabs.sarahmonitor.home.HomeBase
import kotlinx.coroutines.launch

/**
 * Settings, Home base: whether this phone is paired with the PC, how the last sync went, Sarah thinking there, and
 * pairing (normally the link on the PC's page; typing the address and code works too).
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun HomeBaseSection(onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host by HomeBase.host.collectAsState()
    val status by HomeBase.status.collectAsState()
    val syncing by HomeBase.syncing.collectAsState()
    val acked by HomeBase.acked.collectAsState()
    val lastSync by HomeBase.lastSyncAt.collectAsState()
    val brainOn by HomeBase.brainOn.collectAsState()
    val lastBrain by HomeBase.lastBrain.collectAsState()

    SettingsSection("Home base", MonitorColors.good, icon = androidx.compose.material.icons.Icons.Default.Computer, subtitle = "Your PC keeps every session for good, Sarah's whole memory, and her brain. Recording never waits on it: if the PC is off or Tailscale is down, the phone catches up later.") {
        val h = host
        if (h != null) {
            SettingRow("Paired with", h) {}
            SettingRow(if (syncing) "Sending…" else "Last sync", status + (lastSync?.let { "  ·  " + ago(it) } ?: "")) {}
            SettingRow("Sessions on the PC", "${acked.size} kept there") {}
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("Send now", Intent.Go, filled = true, enabled = !syncing) { HomeBase.kick("button"); onMessage("Sending to the home base") }
                ActionButton("Send everything again", Intent.Primary, enabled = !syncing) {
                    scope.launch { HomeBase.syncNow("button", everything = true) }; onMessage("Checking every session with the home base")
                }
                ActionButton("Open the PC's page", Intent.Primary) {
                    runCatching { context.startActivity(AndroidIntent(AndroidIntent.ACTION_VIEW, Uri.parse("https://$h/")).addFlags(AndroidIntent.FLAG_ACTIVITY_NEW_TASK)) }
                }
                ActionButton("Unpair", Intent.Danger) { HomeBase.unpair(); onMessage("Unpaired from the home base") }
            }
        } else {
            Text("To pair: on the PC's home base page, open Home base and tap Get a pairing code, then Open in Sarah Monitor on this phone. " +
                "Or type the page's address and the code here.", color = MonitorColors.label, fontSize = 13.sp, lineHeight = 17.sp)
            var address by remember { mutableStateOf("") }
            var code by remember { mutableStateOf("") }
            var busy by remember { mutableStateOf(false) }
            val colors = OutlinedTextFieldDefaults.colors(focusedTextColor = MonitorColors.text, unfocusedTextColor = MonitorColors.text, focusedBorderColor = MonitorColors.good)
            OutlinedTextField(address, { address = it.trim() }, label = { Text("Address, like your-pc.your-tailnet.ts.net:8459") }, singleLine = true,
                colors = colors, modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(code, { code = it.uppercase() }, label = { Text("Code") }, singleLine = true, colors = colors,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters), modifier = Modifier.weight(1f))
                ActionButton(if (busy) "Pairing…" else "Pair", Intent.Go, filled = true, enabled = !busy && address.isNotBlank() && code.length >= 8) {
                    busy = true
                    scope.launch { val p = HomeBase.pair(address, code); busy = false; onMessage(p ?: "Paired with the home base") }
                }
            }
            Text(status, color = MonitorColors.label, fontSize = 13.sp)
        }
    }
    SettingsSection("Sarah on the home base", Color(0xFFFF7AB6), icon = androidx.compose.material.icons.Icons.Default.Psychology) {
        SettingRow("Sarah thinks on the PC", "Her chat replies are worked out on the home base, where she can look back over every session and conversation, not just 90 days. If it can't be reached she answers from the phone as before.") {
            SettingSwitch(brainOn) { HomeBase.setBrainOn(it) }
        }
        Text("Last reply came from: ${lastBrain ?: "nothing yet this run"}", color = MonitorColors.label, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Text("Live coaching and stress check-ins still go straight from the phone (they're short and need to be quick).", color = MonitorColors.label, fontSize = 13.sp)
    }
}

private fun ago(t: Long): String {
    val m = (System.currentTimeMillis() - t) / 60_000L
    return when { m < 1 -> "just now"; m < 60 -> "$m min ago"; m < 48 * 60 -> "${m / 60} h ago"; else -> "${m / 1440} days ago" }
}

