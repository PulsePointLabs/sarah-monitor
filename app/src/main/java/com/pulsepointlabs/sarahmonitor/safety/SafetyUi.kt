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

/**
 * 0.76.7: the whole safety watch on one page, top to bottom: the switch and what it's doing right now, everything
 * Android has to allow (each with its own Fix), who gets a text, the check itself with a practice run and the page
 * his people would open, then every check so far. It used to be split: a switch on Quick controls that silently did
 * nothing when something was missing, and a Recent checks tab of its own.
 */
@Composable
fun SafetyPage() {
    SafetyWatchSection()
    SafetyPeopleSection()
    SafetyCheckSection()
    SafetyHistorySection()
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
    val needs = remember(resumed) { SafetyNeeds.state(context) }
    val locked = remember(resumed) { SafetyNeeds.smsLocked(context) }
    LaunchedEffect(needs) { SafetyNeeds.logIfChanged(context, "safety page") }
    var problem by remember { mutableStateOf<String?>(null) }
    // One button walks through every Android prompt in a row; each step continues when he comes back from it.
    var walking by remember { mutableStateOf(false) }
    var tried by remember { mutableStateOf(setOf<String>()) }
    var turnOnAfter by remember { mutableStateOf(false) }
    val next = remember { mutableStateOf<() -> Unit>({}) }
    val runtime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { next.value(); tick++ }
    val single = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { next.value(); tick++ }
    val screen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { next.value(); tick++ }
    fun open(i: Intent?) { if (i == null) return; runCatching { screen.launch(i) }.onFailure { problem = "Couldn't open Android's screen for that. Use App info, Permissions." } }
    fun fix(n: SafetyNeeds.Need) {
        problem = null
        when (n) {
            SafetyNeeds.Need.Texting -> if (locked) open(SafetyNeeds.screen(context, n)) else runtime.launch(arrayOf(Manifest.permission.SEND_SMS))
            SafetyNeeds.Need.Location -> runtime.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            SafetyNeeds.Need.LocationOff -> if (!SafetyNeeds.location(context)) problem = "Allow Location first." else single.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            SafetyNeeds.Need.Notifications -> if (Build.VERSION.SDK_INT >= 33 && !SafetyNeeds.notifications(context)) runCatching { single.launch(Manifest.permission.POST_NOTIFICATIONS) } else open(SafetyNeeds.screen(context, n))
            else -> open(SafetyNeeds.screen(context, n))
        }
    }
    next.value = step@{
        if (!walking) return@step
        fun once(id: String, go: () -> Unit): Boolean { if (id in tried) return false; tried = tried + id; runCatching(go).onFailure { problem = "Couldn't open Android's screen for that. Use App info, Permissions." }; return true }
        val c = context
        when {
            SafetyNeeds.smsLocked(c) && once("unlock") { screen.launch(SafetyNeeds.screen(c, SafetyNeeds.Need.Texting)!!) } -> Unit
            (!SafetyNeeds.sms(c) || !SafetyNeeds.location(c)) && once("runtime") {
                runtime.launch(arrayOf(Manifest.permission.SEND_SMS, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            } -> Unit
            SafetyNeeds.location(c) && !SafetyNeeds.background(c) && once("background") { single.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) } -> Unit
            !SafetyNeeds.fullScreen(c) && once("lock") { screen.launch(SafetyNeeds.screen(c, SafetyNeeds.Need.FullScreen)!!) } -> Unit
            !SafetyNeeds.popUp(c) && once("popup") { screen.launch(SafetyNeeds.screen(c, SafetyNeeds.Need.PopUp)!!) } -> Unit
            !SafetyNeeds.notifications(c) && once("notify") { screen.launch(SafetyNeeds.screen(c, SafetyNeeds.Need.Notifications)!!) } -> Unit
            else -> {
                walking = false
                tick++
                if (turnOnAfter && SafetyNeeds.sms(c) && contacts.isNotEmpty()) SafetySettings.setEnabled(true)
                turnOnAfter = false
            }
        }
    }
    fun allowEverything(thenTurnOn: Boolean) { problem = null; tried = emptySet(); walking = true; turnOnAfter = thenTurnOn; next.value() }
    val missing = needs.filterValues { !it }.keys
    val green = Color(0xFF22C55E)
    SettingsSection("Safety watch", SafetyRed, icon = Icons.Default.HealthAndSafety,
        subtitle = "A hard fall or a dangerous heart rhythm: Sarah asks if you're okay. No answer, and your people get a text with your address, a map link and a live page.") {
        SettingRow("Watch for falls and dangerous rhythms", null) {
            SettingSwitch(enabled) { on ->
                when {
                    !on -> SafetySettings.setEnabled(false)
                    contacts.isEmpty() -> problem = "Add at least one person under Who gets a text first."
                    !SafetyNeeds.sms(context) -> allowEverything(thenTurnOn = true)
                    else -> { SafetySettings.setEnabled(true); problem = null; if (missing.isNotEmpty()) allowEverything(thenTurnOn = false) }
                }
            }
        }
        val (word, color) = status(enabled, contacts.isNotEmpty(), needs[SafetyNeeds.Need.Texting] == true, tick)
        Text(word, color = color, fontSize = 16.sp, fontWeight = FontWeight.Bold, lineHeight = 22.sp,
            modifier = Modifier.fillMaxWidth().background(color.copy(alpha = 0.12f), RoundedCornerShape(10.dp)).border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(10.dp)).padding(horizontal = 14.dp, vertical = 10.dp))
        Text("What Android has to allow", color = MonitorColors.label, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        needs.forEach { (n, ok) ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(if (ok) Icons.Default.CheckCircle else Icons.Default.Error, contentDescription = if (ok) "allowed" else "not allowed", tint = if (ok) green else SafetyRed, modifier = Modifier.size(22.dp))
                Column(Modifier.weight(1f)) {
                    Text(n.label, color = MonitorColors.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(if (n == SafetyNeeds.Need.Texting && locked) "Locked by Android: in App info tap ⋮, then Allow restricted settings" else n.why,
                        color = if (ok) MonitorColors.label else MonitorColors.warn, fontSize = 13.sp, lineHeight = 18.sp)
                }
                if (!ok) Button(onClick = { fix(n) }, shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = SafetyRed, contentColor = Color.White)) { Text("Fix", color = Color.White, fontWeight = FontWeight.Bold) }
            }
        }
        if (missing.size > 1) Button(
            onClick = { allowEverything(thenTurnOn = false) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = SafetyRed, contentColor = Color.White)
        ) { Text("Fix all ${missing.size}", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White) }
        problem?.let { Text(it, color = MonitorColors.warn, fontSize = 13.sp, lineHeight = 18.sp) }
    }
}

/** The status line: what the watch is doing right now, in words, with its color. */
private fun status(enabled: Boolean, hasPeople: Boolean, smsOk: Boolean, @Suppress("UNUSED_PARAMETER") tick: Long): Pair<String, Color> = when {
    !enabled -> "Off: nothing is being watched" to MonitorColors.label
    !hasPeople -> "On, but nobody to text: add someone below" to MonitorColors.warn
    !smsOk -> "On, but texting is blocked: tap Fix next to Send texts" to SafetyRed
    SafetyWatch.watchingNow() -> "Watching now: strap on, reading your skin" to Color(0xFF22C55E)
    System.currentTimeMillis() - SafetyWatch.lastHeartAt < 10_000L -> "Paused: the strap isn't reading your skin" to MonitorColors.warn
    else -> "Paused: the heart strap isn't connected" to MonitorColors.warn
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
        subtitle = "What happened, your street address with a map link, and a live page with your heart rate and Sarah's note on how you've been feeling.") {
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
fun SafetyCheckSection() {
    val secs by SafetySettings.countdownSec.collectAsState()
    val name by SafetySettings.name.collectAsState()
    var nameEdit by remember(name) { mutableStateOf(name) }
    SettingsSection("The check", SafetyRed, icon = Icons.Default.RecordVoiceOver,
        subtitle = "Say \"I'm okay\" or tap it and nobody is texted. Say \"help\" to send right away.") {
        com.pulsepointlabs.sarahmonitor.ui.SettingSlider("Time to answer", "$secs s", secs.toFloat(),
            SafetySettings.MIN_COUNTDOWN_S.toFloat()..SafetySettings.MAX_COUNTDOWN_S.toFloat()) { SafetySettings.setCountdown((it / 5).toInt() * 5) }
        OutlinedTextField(nameEdit, { nameEdit = it; SafetySettings.setName(it) }, label = { Text("Your name in the texts") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        val context = LocalContext.current
        val page by SafetyAlarm.lastPage.collectAsState()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { SafetyAlarm.practice() }) { Text("Practice run") }
            if (page != null) OutlinedButton(onClick = { openLink(context, page!!) }) { Text("See the page they'd get") }
        }
        if (page == null) Text("Run a practice to see the live page your people would open.", color = MonitorColors.label, fontSize = 13.sp)
    }
}

/** Opens a link in the browser. */
private fun openLink(c: android.content.Context, url: String) {
    runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

@Composable
fun SafetyHistorySection() {
    val log by SafetyAlarm.log.collectAsState()
    val fmt = remember { SimpleDateFormat("MMM d, h:mm a", Locale.US) }
    SettingsSection("Recent checks", SafetyRed, icon = Icons.Default.History,
        subtitle = "Every check, text and test.") {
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
                    // 0.76.7: open what they'd open: the live page and the map.
                    val ctx = LocalContext.current
                    inc.pageUrl?.let { url -> Button(onClick = { openLink(ctx, url) }, colors = ButtonDefaults.buttonColors(containerColor = SafetyRed), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = RoundedCornerShape(14.dp)) {
                        Text("Open the live page they'd get", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp) } }
                    inc.location?.let { l -> OutlinedButton(onClick = { openLink(ctx, l.mapsLink()) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp)) {
                        Text("Open the map link", fontSize = 15.sp) } }
                    if (inc.pageUrl == null) Text("No live page: the home base couldn't be reached.", color = MonitorColors.warn, fontSize = 13.sp)
                    Button(onClick = { SafetyAlarm.dismiss() }, colors = ButtonDefaults.buttonColors(containerColor = MonitorColors.panelBorder)) { Text("Close", color = Color.White) }
                }
            }
        }
    }
}
