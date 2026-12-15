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

/** Live checks of what Safety needs from Android, read fresh each time. */
private object SafetyNeeds {
    fun sms(c: android.content.Context) = SafetyAlarm.smsAllowed(c)
    fun location(c: android.content.Context) = SafetyAlarm.locationAllowed(c)
    fun background(c: android.content.Context) = SafetyAlarm.backgroundLocationAllowed(c)
    fun lockScreen(c: android.content.Context) = Build.VERSION.SDK_INT < 34 || c.getSystemService(android.app.NotificationManager::class.java)?.canUseFullScreenIntent() == true
    /**
     * Android locks texting for apps installed outside the Play Store ("restricted settings") until he allows it once
     * in App info. Asking while it's locked only shows "App was denied access to SMS", so this is checked first.
     */
    fun smsLocked(c: android.content.Context): Boolean = !sms(c) && runCatching {
        c.getSystemService(android.app.AppOpsManager::class.java)
            .unsafeCheckOpNoThrow("android:access_restricted_settings", android.os.Process.myUid(), c.packageName) != android.app.AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)
    fun allReady(c: android.content.Context) = sms(c) && location(c) && background(c) && lockScreen(c)
}

/** Counts each time the app comes back to the front (from Android's settings screens, for one). */
@Composable
private fun rememberResumeCount(): Int {
    var n by remember { mutableStateOf(0) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycle) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) n++ }
        lifecycle.lifecycle.addObserver(o); onDispose { lifecycle.lifecycle.removeObserver(o) }
    }
    return n
}

@Composable
fun SafetyWatchSection() {
    val context = LocalContext.current
    val enabled by SafetySettings.enabled.collectAsState()
    val contacts by SafetySettings.contacts.collectAsState()
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { delay(2_000L); tick++ } }
    // Re-read on every tick and on coming back from Android's screens.
    val resumed = rememberResumeCount() to tick
    val sms = remember(resumed) { SafetyNeeds.sms(context) }
    val loc = remember(resumed) { SafetyNeeds.location(context) }
    val bg = remember(resumed) { SafetyNeeds.background(context) }
    val lock = remember(resumed) { SafetyNeeds.lockScreen(context) }
    val locked = remember(resumed) { SafetyNeeds.smsLocked(context) }
    val paired = com.pulsepointlabs.sarahmonitor.home.HomeBase.host.collectAsState().value != null
    var problem by remember { mutableStateOf<String?>(null) }
    // One button walks through every Android prompt in a row; each step continues when he comes back from it.
    var walking by remember { mutableStateOf(false) }
    var tried by remember { mutableStateOf(setOf<String>()) }
    var turnOnAfter by remember { mutableStateOf(false) }
    val next = remember { mutableStateOf<() -> Unit>({}) }
    val runtime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { next.value() }
    val single = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { next.value() }
    val screen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { next.value() }
    fun appInfo() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    next.value = step@{
        if (!walking) return@step
        fun once(id: String, go: () -> Unit): Boolean { if (id in tried) return false; tried = tried + id; runCatching(go).onFailure { problem = "Couldn't open Android's screen for that. Use App info, Permissions." }; return true }
        val c = context
        when {
            SafetyNeeds.smsLocked(c) && once("unlock") { screen.launch(appInfo()) } -> Unit
            (!SafetyNeeds.sms(c) || !SafetyNeeds.location(c)) && once("runtime") {
                runtime.launch(arrayOf(Manifest.permission.SEND_SMS, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            } -> Unit
            SafetyNeeds.location(c) && !SafetyNeeds.background(c) && once("background") { single.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) } -> Unit
            !SafetyNeeds.lockScreen(c) && Build.VERSION.SDK_INT >= 34 && once("lock") {
                screen.launch(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", c.packageName, null)))
            } -> Unit
            else -> {
                walking = false
                tick++
                problem = when {
                    SafetyNeeds.smsLocked(c) -> null
                    !SafetyNeeds.sms(c) -> "Texting is still off. Tap Allow everything again and choose Allow."
                    !SafetyNeeds.location(c) -> "Location is still off, so texts won't say where you are."
                    !SafetyNeeds.background(c) -> "Location works with the app open. Pick \"Allow all the time\" so it works with the screen off."
                    else -> null
                }
                if (turnOnAfter && SafetyNeeds.sms(c) && contacts.isNotEmpty()) SafetySettings.setEnabled(true)
                turnOnAfter = false
            }
        }
    }
    fun allowEverything(thenTurnOn: Boolean) { problem = null; tried = emptySet(); walking = true; turnOnAfter = thenTurnOn; next.value() }
    val ready = sms && loc && bg && lock
    SettingsSection("Safety watch", SafetyRed, icon = Icons.Default.HealthAndSafety,
        subtitle = "Watches for a hard fall or a heart rhythm that can kill, only while your strap is on with a clean signal. " +
            "Sarah asks out loud first. Nobody is texted unless you don't answer. It never calls 911.") {
        SettingRow("Watch for falls and dangerous rhythms", status(enabled, contacts.isNotEmpty(), sms, tick)) {
            SettingSwitch(enabled) { on ->
                when {
                    !on -> SafetySettings.setEnabled(false)
                    contacts.isEmpty() -> problem = "Add at least one person under Who gets a text first."
                    !ready -> allowEverything(thenTurnOn = true)
                    else -> { SafetySettings.setEnabled(true); problem = null }
                }
            }
        }
        com.pulsepointlabs.sarahmonitor.ui.SettingHeading("What it needs from your phone")
        Need("Text your people", "Sends the alert by SMS from this phone", sms)
        Need("Your location", "Puts a map link in the text", loc)
        Need("Location with the screen off", "Android calls this \"Allow all the time\"", bg)
        Need("Check over the lock screen", "The I'm okay button comes up even when the phone is locked", lock)
        Need("Live page for your people", if (paired) "Texts include a link to your heart rate and location, live" else "Pair the home base to add it (texts still include your location)", paired)
        if (locked) Column(
            Modifier.fillMaxWidth().background(MonitorColors.warn.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
                .border(1.dp, MonitorColors.warn.copy(alpha = 0.4f), RoundedCornerShape(12.dp)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("Android locks texting until you allow it once", color = MonitorColors.warn, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text("It does this for any app installed outside the Play Store. In App info, tap the ⋮ at the top right, then Allow restricted settings, then come back here.",
                color = MonitorColors.text, fontSize = 14.sp, lineHeight = 20.sp)
        }
        if (!ready) Button(
            onClick = { allowEverything(thenTurnOn = false) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = SafetyRed, contentColor = Color.White)
        ) { Text(if (locked) "Open App info to unlock texting" else "Allow everything", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White) }
        problem?.let { Text(it, color = MonitorColors.warn, fontSize = 13.sp, lineHeight = 18.sp) }
    }
}

/** One thing Safety needs: a green check when it's there. */
@Composable
private fun Need(label: String, detail: String, ok: Boolean) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(if (ok) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked, contentDescription = if (ok) "Ready" else "Not yet",
            tint = if (ok) MonitorColors.good else MonitorColors.dim, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(label, color = if (ok) MonitorColors.text else MonitorColors.label, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(detail, color = MonitorColors.label, fontSize = 13.sp, lineHeight = 17.sp)
        }
    }
}

private fun status(enabled: Boolean, hasPeople: Boolean, smsOk: Boolean, @Suppress("UNUSED_PARAMETER") tick: Long): String = when {
    !enabled -> "Off"
    !hasPeople -> "On, but nobody to text: add someone below"
    !smsOk -> "On, but texting is blocked: tap Allow everything"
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
        if (contacts.isNotEmpty()) OutlinedButton(onClick = { if (smsOk) askTest = true else note = "Allow texting in Safety watch first." }) { Text("Send them a test text") }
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
        com.pulsepointlabs.sarahmonitor.ui.SettingSlider("Time to answer", "$secs s", secs.toFloat(),
            SafetySettings.MIN_COUNTDOWN_S.toFloat()..SafetySettings.MAX_COUNTDOWN_S.toFloat()) { SafetySettings.setCountdown((it / 5).toInt() * 5) }
        OutlinedTextField(nameEdit, { nameEdit = it; SafetySettings.setName(it) }, label = { Text("Your name in the texts") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        SettingRow("Include my location", "From the phone's GPS, as a map link") { SettingSwitch(loc) { SafetySettings.setLocation(it) } }
        OutlinedButton(onClick = { SafetyAlarm.practice() }) { Text("Practice run (nothing is sent)") }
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
