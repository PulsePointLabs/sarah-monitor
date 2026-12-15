package com.pulsepointlabs.sarahmonitor.safety

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsepointlabs.sarahmonitor.ui.MonitorColors
import com.pulsepointlabs.sarahmonitor.ui.SettingRow
import com.pulsepointlabs.sarahmonitor.ui.SettingSwitch
import com.pulsepointlabs.sarahmonitor.ui.SettingsSection
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val SafetyRed = Color(0xFFFF4D5E)

/** Rechecked whenever he comes back from Android's settings. */
@Composable
private fun rememberOnResume(read: () -> Boolean): Boolean {
    var v by remember { mutableStateOf(read()) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycle) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) v = read() }
        lifecycle.lifecycle.addObserver(o); onDispose { lifecycle.lifecycle.removeObserver(o) }
    }
    return v
}

@Composable
fun SafetyWatchSection() {
    val context = LocalContext.current
    val enabled by SafetySettings.enabled.collectAsState()
    val contacts by SafetySettings.contacts.collectAsState()
    val smsOk = rememberOnResume { SafetyAlarm.smsAllowed(context) }
    var problem by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { delay(2_000L); tick++ } }
    val smsAsk = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok && contacts.isNotEmpty()) { SafetySettings.setEnabled(true); problem = null }
        else if (!ok) problem = BLOCKED_HINT
    }
    SettingsSection("Safety watch", SafetyRed, icon = Icons.Default.HealthAndSafety,
        subtitle = "Watches for a hard fall or a heart rhythm that can kill, only while your strap is on with a clean signal. " +
            "Sarah asks out loud first. Nobody is texted unless you don't answer.") {
        SettingRow("Watch for falls and dangerous rhythms", status(enabled, contacts.isNotEmpty(), smsOk, tick)) {
            SettingSwitch(enabled) { on ->
                when {
                    !on -> SafetySettings.setEnabled(false)
                    contacts.isEmpty() -> problem = "Add at least one person below first."
                    !smsOk -> smsAsk.launch(Manifest.permission.SEND_SMS)
                    else -> { SafetySettings.setEnabled(true); problem = null }
                }
            }
        }
        problem?.let { Text(it, color = MonitorColors.warn, fontSize = 13.sp) }
    }
}

private fun status(enabled: Boolean, hasPeople: Boolean, smsOk: Boolean, @Suppress("UNUSED_PARAMETER") tick: Long): String = when {
    !enabled -> "Off"
    !hasPeople -> "On, but nobody to text: add someone below"
    !smsOk -> "On, but texting is blocked: allow SMS below"
    SafetyWatch.watchingNow() -> "Watching: strap on, clean signal"
    System.currentTimeMillis() - SafetyWatch.lastHeartAt < 10_000L -> "Paused: the strap isn't reading your skin"
    else -> "Paused: the strap isn't connected"
}

@Composable
fun SafetyPeopleSection() {
    val context = LocalContext.current
    val contacts by SafetySettings.contacts.collectAsState()
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var askTest by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val smsOk = rememberOnResume { SafetyAlarm.smsAllowed(context) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data ?: return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { c ->
                if (c.moveToFirst()) { name = c.getString(0).orEmpty(); phone = c.getString(1).orEmpty() }
            }
        }.onFailure { note = "Couldn't read that contact. Type the number instead." }
    }
    SettingsSection("Who gets a text", SafetyRed, icon = Icons.Default.Groups,
        subtitle = "Each gets what happened, your location from the phone's GPS, and a live link to your heart rate. It never calls 911.") {
        if (contacts.isEmpty()) Text("Nobody yet.", color = MonitorColors.label, fontSize = 14.sp)
        contacts.forEach { c ->
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(c.name, color = MonitorColors.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text(c.phone, color = MonitorColors.label, fontSize = 13.sp)
                }
                IconButton(onClick = { SafetySettings.removeContact(c) }) { Icon(Icons.Default.Close, contentDescription = "Remove ${c.name}", tint = MonitorColors.label) }
            }
        }
        OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(phone, { phone = it }, label = { Text("Mobile number") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    if (name.isBlank() || !SafetySettings.validPhone(phone)) { note = "Give a name and a full mobile number." }
                    else { SafetySettings.addContact(SafetySettings.Contact(name.trim(), phone.trim())); name = ""; phone = ""; note = null }
                },
                colors = ButtonDefaults.buttonColors(containerColor = SafetyRed, contentColor = Color.White)
            ) { Text("Add", color = Color.White, fontWeight = FontWeight.Bold) }
            OutlinedButton(onClick = {
                runCatching { pick.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)) }
                    .onFailure { note = "No contacts app to pick from." }
            }) { Text("Pick from contacts") }
        }
        if (contacts.isNotEmpty()) OutlinedButton(onClick = { if (smsOk) askTest = true else note = "Allow SMS (Permissions, below) first." }) { Text("Send them a test text") }
        note?.let { Text(it, color = MonitorColors.warn, fontSize = 13.sp) }
    }
    if (askTest) AlertDialog(
        onDismissRequest = { askTest = false },
        title = { Text("Send a test text?") },
        text = { Text("Sends a short heads-up to ${contacts.joinToString(", ") { it.name }} saying they're your safety contacts and that no action is needed.") },
        confirmButton = { TextButton(onClick = { askTest = false; SafetyAlarm.sendTest(); note = "Test text sent. Check Recent checks for how it went." }) { Text("Send") } },
        dismissButton = { TextButton(onClick = { askTest = false }) { Text("Cancel") } }
    )
}

@Composable
fun SafetyRulesSection() {
    val kinds by SafetySettings.kinds.collectAsState()
    SettingsSection("What it watches for", SafetyRed, icon = Icons.Default.MonitorHeart,
        subtitle = "Each one needs the strap on your skin and a clean signal just before. The heart ones need the strap and a second read of the raw ECG to agree.") {
        RULES.forEach { (k, detail) -> SettingRow(k.title, detail) { SettingSwitch(k in kinds) { SafetySettings.setKind(k, it) } } }
    }
}

private val RULES = listOf(
    SafetyKind.Fall to "A drop and a hard landing, then lying still afterward with the strap still on you and your heart beating",
    SafetyKind.NoBeat to "No beats for 8 seconds and the ECG goes flat",
    SafetyKind.Chaotic to "12 seconds of busy ECG with no real beats while you're lying still (VF)",
    SafetyKind.VeryFast to "Over 180 a minute for 30 seconds, steady, while you're at rest",
    SafetyKind.VerySlow to "Under 30 a minute for 20 seconds, at rest, with a strong ECG"
)

@Composable
fun SafetyCheckSection() {
    val secs by SafetySettings.countdownSec.collectAsState()
    val name by SafetySettings.name.collectAsState()
    val loc by SafetySettings.includeLocation.collectAsState()
    var nameEdit by remember(name) { mutableStateOf(name) }
    SettingsSection("Before anyone is texted", SafetyRed, icon = Icons.Default.RecordVoiceOver,
        subtitle = "Sarah says what she picked up and asks if you're okay. The alarm sounds and the screen shows a big I'm okay button. Say \"I'm okay\" or tap it and nobody is texted. Say \"help\" to send right away.") {
        SettingRow("Countdown", "$secs seconds to answer") {}
        Slider(secs.toFloat(), { SafetySettings.setCountdown((it / 5).toInt() * 5) },
            valueRange = SafetySettings.MIN_COUNTDOWN_S.toFloat()..SafetySettings.MAX_COUNTDOWN_S.toFloat())
        OutlinedTextField(nameEdit, { nameEdit = it; SafetySettings.setName(it) }, label = { Text("Your name in the texts") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        SettingRow("Include my location", "From the phone's GPS, as a map link") { SettingSwitch(loc) { SafetySettings.setLocation(it) } }
        OutlinedButton(onClick = { SafetyAlarm.practice() }) { Text("Practice run (nothing is sent)") }
    }
}

@Composable
fun SafetyPermissionsSection() {
    val context = LocalContext.current
    val sms = rememberOnResume { SafetyAlarm.smsAllowed(context) }
    val loc = rememberOnResume { SafetyAlarm.locationAllowed(context) }
    val bg = rememberOnResume { SafetyAlarm.backgroundLocationAllowed(context) }
    val full = rememberOnResume { Build.VERSION.SDK_INT < 34 || context.getSystemService(android.app.NotificationManager::class.java)?.canUseFullScreenIntent() == true }
    val paired = com.pulsepointlabs.sarahmonitor.home.HomeBase.host.collectAsState().value != null
    var hint by remember { mutableStateOf<String?>(null) }
    val smsAsk = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (!it) hint = BLOCKED_HINT }
    val locAsk = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r -> if (r.values.none { it }) hint = "Location was refused. Allow it in App info, Permissions, Location." }
    fun appInfo() = runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    SettingsSection("Permissions", SafetyRed, icon = Icons.Default.Lock) {
        PermRow("Send texts", "Needed to text your people", sms) { smsAsk.launch(Manifest.permission.SEND_SMS) }
        PermRow("Location", "So the text says where you are", loc) {
            locAsk.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
        PermRow("Location with the app in the background", "Choose \"Allow all the time\" so it works when the screen is off", bg) { appInfo() }
        PermRow("Show the check over the lock screen", "So the I'm okay button comes up even when the phone is locked", full) {
            if (Build.VERSION.SDK_INT >= 34) runCatching {
                context.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { appInfo() }
        }
        SettingRow("Live page for your people", if (paired) "Ready: texts include a link to your heart rate and location, live" else "Pair the home base to add a live link (texts still include your location)") {
            Text(if (paired) "●" else "○", color = if (paired) MonitorColors.good else MonitorColors.dim, fontSize = 18.sp)
        }
        hint?.let { Text(it, color = MonitorColors.warn, fontSize = 13.sp); TextButton(onClick = { appInfo() }) { Text("Open App info", color = SafetyRed) } }
    }
}

@Composable
private fun PermRow(label: String, detail: String, ok: Boolean, ask: () -> Unit) {
    SettingRow(label, detail) {
        if (ok) Text("●", color = MonitorColors.good, fontSize = 18.sp)
        else TextButton(onClick = ask) { Text("Allow", color = SafetyRed) }
    }
}

@Composable
fun SafetyHistorySection() {
    val log by SafetyAlarm.log.collectAsState()
    val fmt = remember { SimpleDateFormat("MMM d, h:mm a", Locale.US) }
    SettingsSection("Recent checks", SafetyRed, icon = Icons.Default.History,
        subtitle = "Every time it asked, texted, or was tested. What it can't do: one chest lead can't tell VT from SVT or catch short runs of beats, and it won't catch a slow slump or a fall out of bed.") {
        if (log.isEmpty()) Text("Nothing yet.", color = MonitorColors.label, fontSize = 14.sp)
        log.take(12).forEach { e ->
            Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                Text("${fmt.format(Date(e.t))} · ${e.kind}", color = MonitorColors.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(e.outcome, color = MonitorColors.label, fontSize = 13.sp)
            }
        }
    }
}

private const val BLOCKED_HINT = "Android blocked texting for this app. Open App info, tap the ⋮ menu at the top right, choose \"Allow restricted settings\", then come back and tap Allow again."

/** The full-screen check: over everything, as long as an alert is open. */
@Composable
fun SafetyCheckOverlay() {
    val inc = SafetyAlarm.state.collectAsState().value ?: return
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(inc.id) { while (true) { now = System.currentTimeMillis(); delay(250L) } }
    val green = Color(0xFF22C55E)
    Box(Modifier.fillMaxSize().background(Color(0xF2140306)).clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) {}, contentAlignment = Alignment.Center) {
        Column(
            Modifier.safeDrawingPadding().widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            when (inc.phase) {
                SafetyAlarm.Phase.Asking, SafetyAlarm.Phase.Sending -> {
                    if (inc.practice) Text("PRACTICE", color = MonitorColors.warn, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text("Are you okay?", color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    Text(inc.event.kind.title, color = SafetyRed, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    val left = ((inc.endsAt - now) / 1000).coerceAtLeast(0)
                    Text(if (inc.phase == SafetyAlarm.Phase.Sending) "Sending…" else "$left", color = Color.White, fontSize = 88.sp, fontWeight = FontWeight.Bold)
                    Text(if (inc.practice) "Practice. Nothing will be sent." else "Texting ${SafetySettings.contacts.value.joinToString(", ") { it.name }} when this reaches zero.",
                        color = MonitorColors.label, fontSize = 15.sp, textAlign = TextAlign.Center)
                    Button(onClick = { SafetyAlarm.imOk("tapped I'm okay") }, colors = ButtonDefaults.buttonColors(containerColor = green),
                        shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth().height(96.dp)) {
                        Text("I'm okay", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                    OutlinedButton(onClick = { SafetyAlarm.sendNow("he tapped Send help now") }, modifier = Modifier.fillMaxWidth().height(56.dp),
                        shape = RoundedCornerShape(16.dp)) { Text("Send help now", color = SafetyRed, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
                }
                SafetyAlarm.Phase.Sent -> {
                    Text("Your people were texted", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    inc.sends.forEach { s ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(when (s.ok) { true -> "✓"; false -> "✕"; null -> "…" }, color = when (s.ok) { true -> green; false -> SafetyRed; null -> MonitorColors.label }, fontSize = 22.sp)
                            Spacer(Modifier.size(10.dp))
                            Column { Text(s.name, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold); Text(s.detail, color = MonitorColors.label, fontSize = 13.sp) }
                        }
                    }
                    Text(if (inc.location != null) "Your location was included." else "No location: the phone couldn't get a GPS fix.", color = MonitorColors.label, fontSize = 14.sp)
                    if (inc.okAt == null) Button(onClick = { SafetyAlarm.imOk("tapped I'm okay after the texts") }, colors = ButtonDefaults.buttonColors(containerColor = green),
                        shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth().height(80.dp)) {
                        Text("I'm okay, tell them", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    } else Text(inc.outcome.orEmpty(), color = green, fontSize = 15.sp, textAlign = TextAlign.Center)
                    TextButton(onClick = { SafetyAlarm.dismiss() }) { Text("Close", color = MonitorColors.label, fontSize = 16.sp) }
                }
                SafetyAlarm.Phase.Cancelled, SafetyAlarm.Phase.PracticeDone -> {
                    Text(if (inc.phase == SafetyAlarm.Phase.PracticeDone) "Practice done" else "Glad you're okay", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    Text(inc.outcome.orEmpty(), color = MonitorColors.label, fontSize = 15.sp, textAlign = TextAlign.Center)
                    inc.messagePreview?.let {
                        Text("The text would have said:", color = MonitorColors.label, fontSize = 13.sp)
                        Text(it, color = Color.White, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().background(Color(0x22FFFFFF), RoundedCornerShape(10.dp))
                            .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(10.dp)).padding(12.dp))
                    }
                    Button(onClick = { SafetyAlarm.dismiss() }, colors = ButtonDefaults.buttonColors(containerColor = MonitorColors.panelBorder)) { Text("Close", color = Color.White) }
                }
            }
        }
    }
}
