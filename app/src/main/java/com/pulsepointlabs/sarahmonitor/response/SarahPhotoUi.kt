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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.LaunchedEffect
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
    if (open) SarahPhotoDialog(onDismiss = { open = false })
}

/**
 * Quick photos from the top bar (0.47.0): take or choose up to six, say whether they're general or anatomical, add
 * a word if he likes, Send. The window then shows the exchange like the chat does (it is the same conversation), so
 * he can answer her follow-up right there, or open the full chat.
 */
@Composable
fun SarahPhotoDialog(onDismiss: () -> Unit, kind: SarahPhotos.Kind = SarahPhotos.Kind.General, region: AnatomyLog.Region? = null, fromAtlas: Boolean = false, scope: AnatomyLog.Scope = AnatomyLog.Scope.Body) {
    val draft = remember { PhotoDraft().apply { this.kind = kind; forAtlas = fromAtlas } }
    var sentAt by remember { mutableStateOf<Long?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val (openCamera, openGallery) = rememberPhotoPickers(draft) { problem = it }
    LaunchedEffect(problem) { if (problem != null) { kotlinx.coroutines.delay(4_000L); problem = null } }
    // Photos he took but never sent aren't kept.
    fun close() { draft.discard(); onDismiss() }
    androidx.compose.ui.window.Dialog(onDismissRequest = ::close, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.padding(16.dp).widthIn(max = 560.dp).fillMaxWidth()
                .background(MonitorColors.panel, RoundedCornerShape(16.dp))
                .border(1.dp, ClimaxPink.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                .padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (sentAt != null) { SarahAvatar(32.dp); Spacer(Modifier.width(10.dp)) }
                Text(if (sentAt != null) "Sarah" else if (fromAtlas) "Photo for ${region?.label?.lowercase() ?: scope.label.lowercase()}" else "Send Sarah photos", color = MonitorColors.text, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (sentAt != null) Text(
                    "Open chat", color = ClimaxPink, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable { draft.discard(); onDismiss(); SarahThread.show() }.padding(horizontal = 12.dp, vertical = 8.dp)
                )
                Text(
                    if (sentAt == null) "Cancel" else "Done", color = MonitorColors.label, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = ::close).padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
            val since = sentAt
            if (since == null && fromAtlas) Text(
                "Sarah circles and numbers what she sees, compares it with what's on file, and files it under the right region.",
                color = MonitorColors.label, fontSize = 14.sp, lineHeight = 19.sp, modifier = Modifier.padding(horizontal = 16.dp)
            )
            if (since != null) MiniThread(since, Modifier.fillMaxWidth().heightIn(max = 440.dp).padding(horizontal = 10.dp))
            else if (draft.files.isEmpty()) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigChoice("Take a photo", Icons.Default.PhotoCamera, Modifier.weight(1f), openCamera)
                BigChoice("Choose photos", Icons.Default.PhotoLibrary, Modifier.weight(1f), openGallery)
            }
            problem?.let { Text(it, color = MonitorColors.warn, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 16.dp)) }
            // Before sending: what he picked and the message box. After: the box answers her.
            ChatComposer(
                draft = draft,
                placeholder = if (since == null) "Add a note (optional)" else "Reply to Sarah",
                background = MonitorColors.panel,
                initialText = if (fromAtlas) atlasNote(region, scope) else "",
                defaultKind = kind,
                onSent = { if (sentAt == null) sentAt = System.currentTimeMillis() - 1 }
            )
        }
    }
}

/** What a head-to-toe photo says to Sarah unless he changes it: which exam and which region it's for. */
fun atlasNote(region: AnatomyLog.Region?, scope: AnatomyLog.Scope = AnatomyLog.Scope.Body): String = when {
    region == null && scope == AnatomyLog.Scope.Pelvic -> "For the pelvic & genital exam."
    region == null -> "For head to toe."
    region.scope == AnatomyLog.Scope.Pelvic -> "For the pelvic & genital exam: ${region.label.lowercase()}."
    else -> "For head to toe: ${region.label.lowercase()}."
}

@Composable
private fun BigChoice(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier, onClick: () -> Unit) {
    val c = ClimaxPink
    Column(
        modifier.heightIn(min = 104.dp).clip(RoundedCornerShape(14.dp)).background(c.copy(alpha = 0.08f))
            .border(1.dp, c.copy(alpha = 0.5f), RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)
    ) {
        Icon(icon, contentDescription = null, tint = c, modifier = Modifier.size(32.dp))
        Text(label, color = c, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
