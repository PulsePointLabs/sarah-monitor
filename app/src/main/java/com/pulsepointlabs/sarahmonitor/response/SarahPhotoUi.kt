package com.pulsepointlabs.sarahmonitor.response

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsepointlabs.sarahmonitor.core.MonitorHub
import com.pulsepointlabs.sarahmonitor.overlay.OverlaySettings
import com.pulsepointlabs.sarahmonitor.ui.MonitorColors
import kotlinx.coroutines.launch
import java.io.File

/** Top-bar button on every screen: send Sarah a photo. */
@Composable
fun SarahPhotoButton(labeled: Boolean, height: Dp) {
    var open by remember { mutableStateOf(false) }
    val c = ClimaxPink
    Row(
        Modifier.height(height)
            .border(1.dp, c.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
            .clickable { open = true }
            .padding(horizontal = if (labeled) 10.dp else 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(androidx.compose.material.icons.Icons.Default.PhotoCamera, contentDescription = "Send Sarah a photo", tint = c, modifier = Modifier.size(18.dp))
        if (labeled) Text("Photo", color = c, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
    if (open) SarahPhotoDialog { open = false }
}

/**
 * Take or pick a photo, say whether it's general or anatomical, add a word about it if he likes, Send. She looks and
 * answers here (and out loud).
 */
@Composable
fun SarahPhotoDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var photo by remember { mutableStateOf<File?>(null) }
    var kind by remember { mutableStateOf(SarahPhotos.Kind.General) }
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var reply by remember { mutableStateOf<String?>(null) }
    var sent by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    fun take(uri: Uri?) {
        OverlaySettings.setLent(false)
        if (uri == null) return
        scope.launch {
            val f = SarahPhotos.import(context, uri)
            if (f == null) status = "Couldn't open that photo" else { photo?.let { old -> if (!sent) old.delete() }; photo = f; reply = null; sent = false; status = null }
        }
    }
    val captureUri = remember {
        val f = File(context.cacheDir, "shared").apply { mkdirs() }.let { File(it, "sarah-capture.jpg") }
        androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> take(if (ok) captureUri else null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { take(it) }
    // A photo he took but never sent isn't kept.
    fun close() { if (!sent && !busy) photo?.delete(); onDismiss() }

    androidx.compose.ui.window.Dialog(onDismissRequest = ::close) {
        Column(
            Modifier.widthIn(max = 540.dp).fillMaxWidth()
                .background(MonitorColors.panel, RoundedCornerShape(14.dp))
                .border(1.dp, ClimaxPink.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Send Sarah a photo", color = MonitorColors.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            val shown = remember(photo) { photo?.let { SarahPhotos.thumbnail(it, 900)?.asImageBitmap() } }
            if (shown != null) Image(
                shown, contentDescription = "The photo", contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp).clip(RoundedCornerShape(10.dp))
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice(if (photo == null) "Take a photo" else "Retake", false, Modifier.weight(1f)) {
                    // Overlays step aside while the camera is open (they'd cover its shutter).
                    OverlaySettings.setLent(true)
                    runCatching { camera.launch(captureUri) }.onFailure { OverlaySettings.setLent(false); status = "No camera app available" }
                }
                Choice("Choose a photo", false, Modifier.weight(1f)) {
                    OverlaySettings.setLent(true)
                    pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SarahPhotos.Kind.entries.forEach { k -> Choice(k.label, kind == k, Modifier.weight(1f)) { kind = k } }
            }
            Box(
                Modifier.fillMaxWidth().heightIn(min = 46.dp)
                    .border(1.dp, MonitorColors.label.copy(alpha = 0.5f), RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (note.isEmpty()) Text("What should she look at? (optional)", color = MonitorColors.dim, fontSize = 15.sp)
                BasicTextField(
                    note, { note = it }, Modifier.fillMaxWidth(),
                    textStyle = TextStyle(color = MonitorColors.text, fontSize = 15.sp), cursorBrush = SolidColor(ClimaxPink), maxLines = 4
                )
            }
            reply?.let {
                Text(
                    it, color = MonitorColors.text, fontSize = 15.sp, lineHeight = 21.sp,
                    modifier = Modifier.fillMaxWidth().background(ClimaxPink.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
                        .border(1.dp, ClimaxPink.copy(alpha = 0.4f), RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
            status?.let { Text(it, color = MonitorColors.warn, fontSize = 14.sp) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                com.pulsepointlabs.sarahmonitor.ui.ActionButton(if (reply != null) "Done" else "Cancel", com.pulsepointlabs.sarahmonitor.ui.Intent.Quiet, onClick = ::close)
                val f = photo
                Box(
                    Modifier.heightIn(min = 46.dp)
                        .background(if (f != null && !busy) ClimaxPink else ClimaxPink.copy(alpha = 0.25f), RoundedCornerShape(23.dp))
                        .clickable(enabled = f != null && !busy) {
                            if (f == null) return@clickable
                            if (!com.pulsepointlabs.sarahmonitor.core.ClaudeText.available) { status = "She needs your Anthropic key (Settings) to see photos"; return@clickable }
                            busy = true; sent = true; status = "Sarah is looking…"; reply = null
                            scope.launch {
                                val r = SarahPhotos.send(f, kind, note)
                                busy = false
                                if (r == null) status = "She couldn't answer: ${SarahChat.problem ?: "no reply"}"
                                else {
                                    reply = r; status = null; note = ""
                                    // Said aloud like her other replies (never over a call or voice chat).
                                    launch { MonitorHub.audio.say(r, urgent = true) }
                                }
                            }
                        }
                        .padding(horizontal = 22.dp, vertical = 11.dp),
                    contentAlignment = Alignment.Center
                ) { Text(if (busy) "Sending…" else if (reply != null) "Send again" else "Send", color = MonitorColors.background, fontSize = 15.sp, fontWeight = FontWeight.Bold) }
            }
        }
    }
}

@Composable
private fun Choice(label: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = ClimaxPink
    Box(
        modifier.heightIn(min = 44.dp).background(if (on) c else c.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
            .border(1.dp, c.copy(alpha = if (on) 1f else 0.5f), RoundedCornerShape(12.dp)).clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) { Text(label, color = if (on) MonitorColors.background else c, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
}
