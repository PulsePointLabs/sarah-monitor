package com.pulsepointlabs.sarahmonitor.ui

import androidx.compose.material.icons.filled.*
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsepointlabs.sarahmonitor.home.LiveShare
import android.content.Intent as AndroidIntent

/** 0.77.0: the public live dashboard link: one switch, the link, and Share / Copy / Open. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun LiveShareSection(onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val on by LiveShare.on.collectAsState()
    val url by LiveShare.url.collectAsState()
    val status by LiveShare.status.collectAsState()
    SettingsSection("Live dashboard link", MonitorColors.hr, icon = androidx.compose.material.icons.Icons.Default.Share,
        subtitle = "Anyone with this link sees your live numbers full screen, like focus mode: heart rate, ECG, HRV, stress, breathing, posture. No sign-in, nothing to install. The phone sends straight to the hosted page, so it works with your PC off. Never anything sexual.") {
        SettingRow("Share live numbers", status) { SettingSwitch(on) { LiveShare.setOn(context, it) } }
        val u = url
        if (u == null) Text("The link shows here after the phone's first visit to the home base (one time only).", color = MonitorColors.label, fontSize = 13.sp)
        else {
            Text(u, color = MonitorColors.text, fontSize = 13.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("Share link", Intent.Go, filled = true) {
                    val send = AndroidIntent(AndroidIntent.ACTION_SEND).setType("text/plain").putExtra(AndroidIntent.EXTRA_TEXT, u)
                    runCatching { context.startActivity(AndroidIntent.createChooser(send, "Share live dashboard").addFlags(AndroidIntent.FLAG_ACTIVITY_NEW_TASK)) }
                }
                ActionButton("Copy", Intent.Primary) {
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Live dashboard", u)); onMessage("Link copied")
                }
                ActionButton("Open", Intent.Primary) {
                    runCatching { context.startActivity(AndroidIntent(AndroidIntent.ACTION_VIEW, Uri.parse(u)).addFlags(AndroidIntent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }
        }
    }
}
