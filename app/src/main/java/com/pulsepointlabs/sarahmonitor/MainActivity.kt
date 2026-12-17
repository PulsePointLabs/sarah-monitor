package com.pulsepointlabs.sarahmonitor

import androidx.compose.material.icons.filled.SpeakerNotes
import androidx.compose.material.icons.filled.SpeakerNotesOff
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.PictureInPictureAlt

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.SelfImprovement
import androidx.compose.material.icons.filled.MonitorWeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import com.pulsepointlabs.sarahmonitor.review.MarkEventDialog
import com.pulsepointlabs.sarahmonitor.review.ReviewScreen
import com.pulsepointlabs.sarahmonitor.review.SessionsScreen
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.LayersClear
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.health.connect.client.PermissionController
import com.pulsepointlabs.sarahmonitor.ble.ConnectionState
import com.pulsepointlabs.sarahmonitor.core.GlucoseEntry
import com.pulsepointlabs.sarahmonitor.core.MonitorHub
import com.pulsepointlabs.sarahmonitor.core.MonitorService
import com.pulsepointlabs.sarahmonitor.glucose.GlucoseCsv
import com.pulsepointlabs.sarahmonitor.glucose.HealthConnectImporter
import com.pulsepointlabs.sarahmonitor.overlay.OverlayDisplay
import com.pulsepointlabs.sarahmonitor.overlay.OverlayKind
import com.pulsepointlabs.sarahmonitor.overlay.OverlaySettings
import com.pulsepointlabs.sarahmonitor.ui.CardActions
import com.pulsepointlabs.sarahmonitor.ui.CardType
import com.pulsepointlabs.sarahmonitor.ui.Dashboard
import com.pulsepointlabs.sarahmonitor.ui.SensorsScreen
import com.pulsepointlabs.sarahmonitor.ui.SettingsScreen
import androidx.compose.material.icons.filled.Settings
import com.pulsepointlabs.sarahmonitor.ui.GridLayoutEngine
import com.pulsepointlabs.sarahmonitor.ui.LayoutStore
import com.pulsepointlabs.sarahmonitor.ui.LocalCardActions
import com.pulsepointlabs.sarahmonitor.ui.MonitorColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.withContext
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    private val healthImporter by lazy { HealthConnectImporter(this) }

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        MonitorService.start(this)
        MonitorHub.connectRemembered()
    }

    private val healthPermissionLauncher = registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
        val shared = granted.containsAll(com.pulsepointlabs.sarahmonitor.health.HealthShare.writePermissions)
        if (granted.containsAll(healthImporter.permissions)) importHealthConnect()
        else if (!shared) toast("Health Connect access wasn't granted.")
        if (shared) { com.pulsepointlabs.sarahmonitor.health.HealthShare.kick(); toast("Sharing heart rate, HRV and breathing to Health Connect now.") }
    }

    private var pendingCsv: String? = null
    private val csvExportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val text = pendingCsv
        pendingCsv = null
        if (uri != null && text != null) {
            runCatching { contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } }
                .onSuccess { toast("CSV saved") }.onFailure { toast("Couldn't save the CSV") }
        }
    }

    private val csvLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(::importCsv) }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Edge to edge, handled by insets: the screen content sits above the keyboard (safeDrawing includes it) instead
        // of Android panning the whole window up and leaving a black gap over the keyboard.
        // Dark app: light status/navigation icons whatever the phone's own theme.
        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        MonitorHub.init(this)
        OverlaySettings.load(this)
        com.pulsepointlabs.sarahmonitor.ui.PipSettings.load(this)
        // Keep the system's picture-in-picture settings (shape, auto-enter) in step with the user's choices.
        lifecycleScope.launch {
            kotlinx.coroutines.flow.combine(com.pulsepointlabs.sarahmonitor.ui.PipSettings.shape, com.pulsepointlabs.sarahmonitor.ui.PipSettings.autoEnter) { _, _ -> Unit }
                .collect { runCatching { setPictureInPictureParams(com.pulsepointlabs.sarahmonitor.ui.PipSettings.params(this@MainActivity)) } }
        }
        requestPermissions()
        val layoutStore = LayoutStore(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = MonitorColors.background, surface = MonitorColors.panel, primary = MonitorColors.pelvic)) {
                Box(Modifier.fillMaxSize()) {
                    MonitorScreen(
                        layoutStore = layoutStore,
                        onCsvImport = { csvLauncher.launch(arrayOf("text/*", "application/csv", "application/vnd.ms-excel", "*/*")) },
                        onHealthConnect = ::requestHealthConnect,
                        onExportCsv = { name, text -> pendingCsv = text; csvExportLauncher.launch(name) },
                        onMessage = ::toast
                    )
                    val notice by MonitorHub.notice.collectAsState()
                    com.pulsepointlabs.sarahmonitor.ui.NoticeHost(notice, MonitorHub::dismissNotice)
                    // 0.64: inside the app the listening state lives in the top bar's Sarah button (see ListenButton);
                    // the floating pill is only for when another app is in front.
                    // Focus mode has no bar: the same small pill sits in the top corner, clear of the readings.
                    if (com.pulsepointlabs.sarahmonitor.overlay.FocusModeNow.on.value) Box(Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(10.dp)) {
                        com.pulsepointlabs.sarahmonitor.overlay.ListeningInBar(labeled = true, height = 34.dp)
                    }
                    // Picture-in-picture: the chosen cards on top; the app keeps running underneath (sets, sessions, state).
                    val pip by com.pulsepointlabs.sarahmonitor.ui.PipSettings.active.collectAsState()
                    // 0.62: only while Android really has the window small; "active" outlived a closed window before
                    // (DeX), which left the app stuck showing two cards with no way back.
                    if (pip && isInPictureInPictureMode) com.pulsepointlabs.sarahmonitor.ui.PipContent()
                    // 0.73: the safety check covers everything while it's open, even over the lock screen.
                    val safety by com.pulsepointlabs.sarahmonitor.safety.SafetyAlarm.state.collectAsState()
                    androidx.compose.runtime.LaunchedEffect(safety != null) { showOverLock(safety != null) }
                    if (!isInPictureInPictureMode) com.pulsepointlabs.sarahmonitor.safety.SafetyCheckOverlay()
                }
            }
        }
        handleSharedExport(intent)
    }

    /** 0.73: while a safety check is open the app lights the screen and shows over the lock screen. */
    private fun showOverLock(on: Boolean) {
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(on); setTurnScreenOn(on) }
        else @Suppress("DEPRECATION") {
            val f = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            if (on) window.addFlags(f) else window.clearFlags(f)
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        com.pulsepointlabs.sarahmonitor.ui.PipSettings.active.value = isInPictureInPictureMode
    }

    /** 0.62: back from the window (or a new window on DeX): picture-in-picture is whatever Android says it is now. */
    private fun syncPip() { com.pulsepointlabs.sarahmonitor.ui.PipSettings.active.value = isInPictureInPictureMode }
    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); syncPip() }


    /** Before Android 12 there's no auto-enter flag: start picture-in-picture by hand when the user leaves. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (android.os.Build.VERSION.SDK_INT < 31 && com.pulsepointlabs.sarahmonitor.ui.PipSettings.autoEnter.value) com.pulsepointlabs.sarahmonitor.ui.PipSettings.enter(this)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == com.pulsepointlabs.sarahmonitor.ui.PipSettings.ACTION_CARDS) com.pulsepointlabs.sarahmonitor.ui.PipSettings.chooser.value = true
        handleSharedExport(intent)
    }

    /**
     * Glucose results shared to Sarah Monitor from another app (OneTouch Reveal's share/export, a file manager,
     * email…). Same behavior as Sarah's share target: a CSV file or shared text, parsed by the glucose importer.
     */
    private fun handleSharedExport(intent: android.content.Intent?) {
        if (intent?.action == android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            // The EMG Arduino was plugged in (phone or DeX dock).
            MonitorHub.emgClient.connect()
            return
        }
        if (intent == null || (intent.action != android.content.Intent.ACTION_SEND && intent.action != android.content.Intent.ACTION_VIEW)) return
        // The "Open in Sarah Monitor" link on the home base page.
        intent.data?.takeIf { it.scheme == "sarahmonitor" && it.host == "pair" }?.let { link ->
            setIntent(android.content.Intent(this, MainActivity::class.java))
            val host = link.getQueryParameter("host").orEmpty()
            val code = link.getQueryParameter("code").orEmpty()
            toast("Pairing with the home base…")
            lifecycleScope.launch {
                val problem = com.pulsepointlabs.sarahmonitor.home.HomeBase.pair(host, code)
                toast(problem ?: "Paired with the home base. Your sessions are on their way to the PC.")
            }
            return
        }
        @Suppress("DEPRECATION")
        val uri: Uri? = when (intent.action) {
            android.content.Intent.ACTION_SEND -> intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM) ?: intent.clipData?.getItemAt(0)?.uri
            else -> intent.data
        }
        val text = intent.getStringExtra(android.content.Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
        // Consume it so a rotation or resume doesn't import twice.
        setIntent(android.content.Intent(this, MainActivity::class.java))
        when {
            uri != null -> importCsv(uri)
            text != null -> importText(text, "shared text")
            else -> toast("The shared export didn't include a readable file.")
        }
    }

    /** Pulse-ox CSVs (EMAY etc.) go to SpO2; everything else to the glucose importer. */
    private fun importSpO2(text: String, source: String): Boolean {
        val kind = com.pulsepointlabs.sarahmonitor.vitals.VitalCsv.classify(text, source)
        // 0.76.2: a scale export (VeSync's Download Data) goes into the weigh-ins, filling in every measurement.
        if (kind == "body") {
            val r = com.pulsepointlabs.sarahmonitor.vitals.VitalCsv.parseBody(text, "CSV · $source")
            if (r.error != null) toast(r.error) else {
                val before = MonitorHub.body.items.value
                val added = MonitorHub.body.addAll(r.rows)
                val filled = MonitorHub.body.items.value.count { it !in before } - added
                toast("Weigh-ins: $added new, ${filled.coerceAtLeast(0)} filled in with every measurement${if (r.skipped > 0) " (${r.skipped} rows skipped)" else ""}.")
                com.pulsepointlabs.sarahmonitor.health.HealthShare.kick()
            }
            return true
        }
        if (kind != "spo2") return false
        val r = com.pulsepointlabs.sarahmonitor.vitals.VitalCsv.parseSpO2(text, source)
        if (r.error != null) toast(r.error) else {
            val added = MonitorHub.spo2.addAll(r.rows)
            toast("Imported $added new SpO2 readings${if (r.skipped > 0) " (${r.skipped} rows skipped)" else ""}.")
        }
        return true
    }

    private fun importText(text: String, source: String) {
        if (importSpO2(text, source)) return
        val result = GlucoseCsv.parse(text, source)
        if (result.error != null) toast(result.error) else {
            val added = MonitorHub.glucose.addAll(result.rows)
            toast("Imported $added new glucose readings${if (result.skipped > 0) " (${result.skipped} rows skipped)" else ""}.")
        }
    }

    // Overlays hide while the app is on screen. Phone: whenever it's resumed. Multi-window (DeX, split screen):
    // only while it's the active window, so they come back when you click into another app.
    private var resumedNow = false
    private var topResumed = true
    private fun updateAppInFront() = OverlaySettings.setAppInFront(resumedNow && (topResumed || !isInMultiWindowMode))

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        topResumed = isTopResumedActivity
        updateAppInFront()
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        updateAppInFront()
    }

    override fun onPause() {
        super.onPause()
        resumedNow = false
        updateAppInFront()
        // 0.62.1: the service floats the overlays once the app steps back; make sure it's up while we still may start it.
        if (!MonitorService.running) MonitorService.start(this)
    }

    override fun onStop() {
        super.onStop()
        resumedNow = false
        OverlaySettings.setAppInFront(false)
    }

    override fun onResume() {
        super.onResume()
        resumedNow = true
        // Back from the camera or photo picker: overlays never stay stepped aside (a lost result left them hidden).
        OverlaySettings.setLent(false)
        updateAppInFront()
        OverlayDisplay.recordActivityDisplay(this)
        MonitorHub.connectRemembered()
        // While on screen, let the service (re)claim microphone use for voice notes from the floating panel.
        MonitorService.start(this)
        syncPip()
        askHealthShareOnce()
    }

    /**
     * 0.75.2: the write access for heart rate, HRV and breathing was only asked for from the Health Connect button,
     * so on a phone that had read access already it never came up and nothing was shared. Now it's asked for on its
     * own, once per version, whenever Health Connect is on the phone and the write access is missing.
     */
    private fun askHealthShareOnce() {
        val prefs = getSharedPreferences("sarahmonitor_health_share", MODE_PRIVATE)
        val v = runCatching { packageManager.getPackageInfo(packageName, 0).longVersionCode }.getOrDefault(0L)
        // 0.76.7: once ever, not once per version: it came back after every update (Dec 17, "I keep having to toggle
        // this permission every time I open the app"). Health Connect access stays one tap away on Devices.
        if (prefs.getLong("asked_version", -1L) != -1L || !healthImporter.available()) return
        kotlinx.coroutines.MainScope().launch {
            val granted = runCatching { androidx.health.connect.client.HealthConnectClient.getOrCreate(this@MainActivity).permissionController.getGrantedPermissions() }.getOrNull() ?: return@launch
            prefs.edit().putLong("asked_version", v).apply()
            if (granted.containsAll(com.pulsepointlabs.sarahmonitor.health.HealthShare.writePermissions)) { com.pulsepointlabs.sarahmonitor.health.HealthShare.kick(); return@launch }
            runCatching { healthPermissionLauncher.launch(com.pulsepointlabs.sarahmonitor.health.HealthShare.writePermissions + com.pulsepointlabs.sarahmonitor.health.HealthShare.recordPermissions + healthImporter.requestPermissions) }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        OverlayDisplay.recordActivityDisplay(this)
        syncPip()
    }

    private fun requestPermissions() {
        val wanted = buildList {
            if (Build.VERSION.SDK_INT >= 31) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            add(Manifest.permission.RECORD_AUDIO)
        }
        permissionLauncher.launch(wanted.toTypedArray())
    }

    private fun displayName(uri: Uri): String = runCatching {
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "shared file"

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun requestHealthConnect() {
        if (!healthImporter.available()) {
            toast("Health Connect isn't available on this device.")
            return
        }
        kotlinx.coroutines.MainScope().launch {
            // 0.73: also asks to write heart rate, HRV and breathing when that isn't allowed yet.
            val wanted = healthImporter.requestPermissions + com.pulsepointlabs.sarahmonitor.health.HealthShare.writePermissions
            val granted = androidx.health.connect.client.HealthConnectClient.getOrCreate(this@MainActivity).permissionController.getGrantedPermissions()
            if (granted.containsAll(healthImporter.permissions + com.pulsepointlabs.sarahmonitor.health.HealthShare.writePermissions)) importHealthConnect()
            else healthPermissionLauncher.launch(wanted)
        }
    }

    private fun importHealthConnect() {
        kotlinx.coroutines.MainScope().launch {
            val glucose = runCatching { healthImporter.readGlucose() }.getOrDefault(emptyList())
            val bp = runCatching { healthImporter.readBloodPressure() }.getOrDefault(emptyList())
            val o = MonitorHub.spo2.addAll(runCatching { healthImporter.readSpO2() }.getOrDefault(emptyList()))
            val w = MonitorHub.body.addAll(runCatching { healthImporter.readBody() }.getOrDefault(emptyList()))
            val g = MonitorHub.glucose.addAll(glucose)
            val b = MonitorHub.bp.addAll(bp)
            toast("Health Connect: $g glucose, $b BP, $o SpO2, $w weigh-ins new.")
        }
    }

    private fun importCsv(uri: Uri) {
        kotlinx.coroutines.MainScope().launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = contentResolver.openInputStream(uri)?.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            require(out.size() <= 16 * 1024 * 1024) { "File is larger than 16 MB" }
                        }
                        out.toByteArray()
                    } ?: ByteArray(0)
                    GlucoseCsv.decode(bytes) to displayName(uri)
                }.getOrNull()
            }
            if (file == null) { toast("Couldn't read that file."); return@launch }
            val (text, name) = file
            if (importSpO2(text, name)) return@launch
            val result = GlucoseCsv.parse(text, name)
            if (result.error != null) toast(result.error) else {
                val added = MonitorHub.glucose.addAll(result.rows)
                toast("Imported $added new glucose readings${if (result.skipped > 0) " (${result.skipped} rows skipped)" else ""}.")
            }
        }
    }
}

internal enum class Screen(val label: String) { Monitor("Monitor"), Response("Response"), Kegel("Kegels"), Health("Health"), Sessions("Sessions"), Gear("Gear"), Sensors("Sensors"), Settings("Settings") }

@Composable
private fun MonitorScreen(
    layoutStore: LayoutStore,
    onCsvImport: () -> Unit,
    onHealthConnect: () -> Unit,
    onExportCsv: (String, String) -> Unit,
    onMessage: (String) -> Unit
) {
    var slots by remember { mutableStateOf(layoutStore.load()) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val responseStore = remember { LayoutStore(context, "response_v1", GridLayoutEngine.responseLayout) }
    var responseSlots by remember { mutableStateOf(responseStore.load()) }
    // DeX / tablet boards: tiles that always fill the screen (made from the old grid layouts the first time).
    val boardStore = remember { com.pulsepointlabs.sarahmonitor.ui.BoardStore(context, "board_monitor_v2", layoutStore) }
    var board by remember { mutableStateOf(boardStore.load()) }
    val responseBoardStore = remember { com.pulsepointlabs.sarahmonitor.ui.BoardStore(context, "board_response_v2", responseStore) }
    var responseBoard by remember { mutableStateOf(responseBoardStore.load()) }
    // Phones (portrait or landscape) have their own card sets, laid out to fit one screen.
    val compact = com.pulsepointlabs.sarahmonitor.ui.isCompactWindow()
    val fitStore = remember { LayoutStore(context, "fit_monitor_v1", com.pulsepointlabs.sarahmonitor.ui.FitLayout.monitorDefaults) }
    var fitSlots by remember { mutableStateOf(fitStore.load()) }
    val fitResponseStore = remember { LayoutStore(context, "fit_response_v1", com.pulsepointlabs.sarahmonitor.ui.FitLayout.responseDefaults) }
    var fitResponseSlots by remember { mutableStateOf(fitResponseStore.load()) }
    var arranging by remember { mutableStateOf(false) }
    var screen by rememberSaveable { mutableStateOf(Screen.Monitor) }
    var reviewId by rememberSaveable { mutableStateOf<String?>(null) }
    var showCards by remember { mutableStateOf(false) }
    var showAddGlucose by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var confirmStop by remember { mutableStateOf(false) }
    var chooseCategory by remember { mutableStateOf(false) }
    // Sexual / exploration sessions open the setup sheet first (check-in + devices).
    var setupFor by remember { mutableStateOf<com.pulsepointlabs.sarahmonitor.session.SessionCategory?>(null) }
    val pending by MonitorHub.pendingSetup.collectAsState()
    var pendingAsk by remember { mutableStateOf(false) }
    val wrapUpId by MonitorHub.wrapUp.collectAsState()
    // "Start new" on the Continuing banner.
    val askStart by MonitorHub.askStart.collectAsState()
    LaunchedEffect(askStart) { if (askStart) { MonitorHub.askStart.value = false; chooseCategory = true } }
    val obsOn by com.pulsepointlabs.sarahmonitor.core.ObsSettings.enabled.collectAsState()
    var markAt by remember { mutableStateOf<Long?>(null) }
    val session by MonitorHub.session.collectAsState()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    fun mark() {
        if (session == null) onMessage("Start recording (● Record) to mark events.") else markAt = System.currentTimeMillis()
    }
    BackHandler(enabled = reviewId != null || screen != Screen.Monitor) {
        if (reviewId != null) reviewId = null else screen = Screen.Monitor
    }
    // Focus mode: only the monitor (or the Kegel trainer), full screen, no bars. F enters; Esc, X or Back leaves.
    var focusMode by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = focusMode) { focusMode = false }
    LaunchedEffect(focusMode) {
        com.pulsepointlabs.sarahmonitor.overlay.FocusModeNow.on.value = focusMode
        val w = (context as? android.app.Activity)?.window ?: return@LaunchedEffect
        val bars = androidx.core.view.WindowCompat.getInsetsController(w, w.decorView)
        if (focusMode) {
            bars.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        } else bars.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        runCatching { focus.requestFocus() }
    }
    // Shortcuts only where there are no text boxes to type into (typing "r" in a note must not start a recording).
    // ...and never while the chat is open over everything.
    val chatOpen by com.pulsepointlabs.sarahmonitor.response.SarahThread.open.collectAsState()
    val shortcuts = !chatOpen && reviewId == null && screen in setOf(Screen.Monitor, Screen.Response, Screen.Kegel)
    val pipSettings by com.pulsepointlabs.sarahmonitor.ui.PipSettings.chooser.collectAsState()
    fun startPip() { (context as? android.app.Activity)?.let { com.pulsepointlabs.sarahmonitor.ui.PipSettings.enter(it) } }
    val actions = remember {
        CardActions(
            onAddGlucose = { showAddGlucose = true },
            onImportGlucose = onCsvImport,
            onOpenDevices = { screen = Screen.Settings; reviewId = null },
            onMessage = onMessage
        )
    }
    CompositionLocalProvider(LocalCardActions provides actions) {
        Column(
            Modifier
                .fillMaxSize()
                .background(MonitorColors.background)
                .safeDrawingPadding()
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .focusRequester(focus)
                .focusable()
                // DeX / keyboard: M marks an event, R starts or stops recording.
                .onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown || markAt != null) return@onPreviewKeyEvent false
                    when {
                        focusMode && (e.key == Key.Escape || e.key == Key.X) -> { focusMode = false; true }
                        !shortcuts -> false
                        e.key == Key.F -> { focusMode = true; true }
                        e.key == Key.P -> { startPip(); true }
                        e.key == Key.M -> { mark(); true }
                        e.key == Key.R -> { if (session == null) MonitorHub.startSession() else confirmStop = true; true }
                        else -> false
                    }
                }
        ) {
            if (!focusMode) TopBar(
                screen = if (reviewId != null) Screen.Sessions else screen,
                recording = session,
                arranging = arranging,
                onScreen = { screen = it; reviewId = null },
                onRecord = { if (session != null) confirmStop = true else if (pending != null) pendingAsk = true else MonitorHub.recordPressed { chooseCategory = true } },
                onMark = ::mark,
                onDevices = { screen = Screen.Settings; reviewId = null },
                onCards = { showCards = true },
                onOverlays = { screen = Screen.Settings; reviewId = null },
                onArrange = { arranging = !arranging },
                onReset = { confirmReset = true },
                onFocus = { reviewId = null; if (screen !in setOf(Screen.Monitor, Screen.Response, Screen.Kegel)) screen = Screen.Monitor; focusMode = true },
                onPip = ::startPip,
                onPipSettings = { com.pulsepointlabs.sarahmonitor.ui.PipSettings.chooser.value = true }
            )
            if (!focusMode) Spacer(Modifier.size(8.dp))
            val openReview = reviewId
            // 0.58: strap off = one banner with a Connect button, and the live boards dim (instead of every card
            // saying something different).
            val strap = com.pulsepointlabs.sarahmonitor.ui.rememberStrap()
            val liveBoard = openReview == null && screen in setOf(Screen.Monitor, Screen.Response)
            if (liveBoard) com.pulsepointlabs.sarahmonitor.ui.StrapBanner(strap, onSetUp = { screen = Screen.Settings; reviewId = null },
                Modifier.padding(bottom = if (strap == com.pulsepointlabs.sarahmonitor.ui.Strap.Live) 0.dp else 8.dp))
            val boardAlpha = if (liveBoard && strap != com.pulsepointlabs.sarahmonitor.ui.Strap.Live) 0.55f else 1f
            when {
                focusMode && screen == Screen.Kegel -> com.pulsepointlabs.sarahmonitor.kegel.KegelScreen(Modifier.fillMaxSize(), focusOnly = true)
                !focusMode && openReview != null -> ReviewScreen(
                    sessionId = openReview,
                    onBack = { reviewId = null },
                    onExportCsv = onExportCsv,
                    onMessage = onMessage,
                    modifier = Modifier.fillMaxSize()
                )
                screen == Screen.Response -> com.pulsepointlabs.sarahmonitor.response.ResponseScreen(
                    slots = if (compact) fitResponseSlots else responseSlots,
                    arranging = arranging,
                    onArrangingChange = { arranging = it },
                    onChange = { if (compact) { fitResponseSlots = it; fitResponseStore.save(it) } else { responseSlots = it; responseStore.save(it) } },
                    modifier = Modifier.fillMaxSize().alpha(boardAlpha),
                    compact = compact,
                    board = responseBoard,
                    onBoardChange = { responseBoard = it; responseBoardStore.save(it) }
                )
                screen == Screen.Kegel -> com.pulsepointlabs.sarahmonitor.kegel.KegelScreen(Modifier.fillMaxSize())
                focusMode && screen != Screen.Response -> Dashboard(
                    slots = if (compact) fitSlots else slots,
                    arranging = false, onArrangingChange = {}, onChange = { if (compact) { fitSlots = it; fitStore.save(it) } else { slots = it; layoutStore.save(it) } },
                    modifier = Modifier.fillMaxSize(), compact = compact,
                    board = board, onBoardChange = { board = it; boardStore.save(it) }
                )
                screen == Screen.Health -> com.pulsepointlabs.sarahmonitor.vitals.HealthScreen(onCsvImport, onHealthConnect, Modifier.fillMaxSize()) { m -> com.pulsepointlabs.sarahmonitor.sleep.SleepScreen(m) }
                screen == Screen.Sessions -> SessionsScreen(onOpen = { reviewId = it }, modifier = Modifier.fillMaxSize())
                screen == Screen.Gear -> com.pulsepointlabs.sarahmonitor.gear.GearScreen(Modifier.fillMaxSize())
                screen == Screen.Sensors -> SensorsScreen(onHealthConnect, onCsvImport, onMessage, Modifier.fillMaxSize())
                screen == Screen.Settings -> SettingsScreen(onMessage, Modifier.fillMaxSize(), onHealthConnect = onHealthConnect, onCsvImport = onCsvImport)
                else -> Dashboard(
                    slots = if (compact) fitSlots else slots,
                    arranging = arranging,
                    onArrangingChange = { arranging = it },
                    onChange = { if (compact) { fitSlots = it; fitStore.save(it) } else { slots = it; layoutStore.save(it) } },
                    modifier = Modifier.fillMaxSize().alpha(boardAlpha),
                    compact = compact,
                    board = board,
                    onBoardChange = { board = it; boardStore.save(it) }
                )
            }
        }
        // Howl: its controls over everything, and in focus mode its button stays on screen while it's connected.
        val howlOpen by com.pulsepointlabs.sarahmonitor.howl.HowlSheetState.open.collectAsState()
        if (howlOpen) com.pulsepointlabs.sarahmonitor.howl.HowlSheet { com.pulsepointlabs.sarahmonitor.howl.HowlSheetState.open.value = false }
        // Chat with Sarah: full screen over everything, Back closes it.
        if (chatOpen) com.pulsepointlabs.sarahmonitor.response.SarahChatScreen { com.pulsepointlabs.sarahmonitor.response.SarahThread.open.value = false }
        if (focusMode) Box(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp), contentAlignment = Alignment.BottomStart) {
            com.pulsepointlabs.sarahmonitor.howl.HowlButton({ com.pulsepointlabs.sarahmonitor.howl.HowlSheetState.open.value = true })
        }
        // Focus mode: a way out that shows for a few seconds, then fades so it never covers a card (Esc, X or Back always work).
        var showExit by remember { mutableStateOf(false) }
        LaunchedEffect(focusMode) { showExit = focusMode; if (focusMode) { delay(5_000L); showExit = false } }
        androidx.compose.animation.AnimatedVisibility(showExit && focusMode, enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut()) { Box(Modifier.fillMaxSize().safeDrawingPadding().padding(10.dp), contentAlignment = Alignment.TopEnd) {
            Text(
                "✕  Exit focus", color = MonitorColors.text.copy(alpha = 0.85f), fontSize = 13.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.background(MonitorColors.panel.copy(alpha = 0.85f), RoundedCornerShape(16.dp))
                    .border(1.dp, MonitorColors.panelBorder, RoundedCornerShape(16.dp)).clickable { focusMode = false }
                    .padding(horizontal = 12.dp, vertical = 7.dp)
            )
        } }
    }
    markAt?.let { t ->
        MarkEventDialog(
            pressedAtMs = t,
            onSave = { types, note, checkIn ->
                MonitorHub.markEvent(t, types, note, checkIn) { ok -> if (!ok) onMessage("Not recording; event not saved.") }
                markAt = null
            },
            onDismiss = { markAt = null }
        )
    }
    if (chooseCategory) StartSessionDialog(onStart = { cat ->
        chooseCategory = false
        if (cat.sexual) setupFor = cat else MonitorHub.startSession(cat)
    }, onResume = { s ->
        chooseCategory = false
        MonitorHub.resumeSession(s.id) { r -> if (r != null) onMessage("Continuing \"${r.title}\"") }
    }, onDismiss = { chooseCategory = false })
    setupFor?.let { cat ->
        com.pulsepointlabs.sarahmonitor.review.SessionDetailsDialog(
            mode = com.pulsepointlabs.sarahmonitor.review.DetailsMode.Setup, category = cat,
            initial = com.pulsepointlabs.sarahmonitor.session.SessionDetails(),
            lastGear = com.pulsepointlabs.sarahmonitor.session.LastSetup.lastGear(context, cat),
            onDismiss = { setupFor = null },
            onSave = { d -> setupFor = null; com.pulsepointlabs.sarahmonitor.session.LastSetup.remember(context, cat, d); MonitorHub.startSession(cat, details = d) },
            onArmObs = if (obsOn) { d ->
                setupFor = null
                com.pulsepointlabs.sarahmonitor.session.LastSetup.remember(context, cat, d)
                MonitorHub.pendingSetup.value = MonitorHub.PendingSetup(cat, d)
                onMessage("Ready: the session starts when OBS starts recording.")
            } else null
        )
    }
    if (pendingAsk) pending?.let { p ->
        AlertDialog(
            onDismissRequest = { pendingAsk = false },
            containerColor = MonitorColors.panel,
            title = { Text("Waiting for OBS", color = MonitorColors.text) },
            text = { Text("${p.category.label} is set up and starts when OBS starts recording.", color = MonitorColors.label) },
            confirmButton = { TextButton(onClick = { pendingAsk = false; MonitorHub.pendingSetup.value = null; MonitorHub.startSession(p.category, details = p.details) }) { Text("Start now") } },
            dismissButton = { TextButton(onClick = { pendingAsk = false; MonitorHub.pendingSetup.value = null }) { Text("Cancel setup", color = MonitorColors.alarm) } }
        )
    }
    // 0.58: a recording with nothing coming in. Ends on its own if nobody answers.
    val endAsk by MonitorHub.endAsk.collectAsState()
    endAsk?.let { a ->
        val fmt = remember { java.time.format.DateTimeFormatter.ofPattern("h:mm a") }
        fun at(t: Long) = java.time.Instant.ofEpochMilli(t).atZone(java.time.ZoneId.systemDefault()).format(fmt)
        AlertDialog(
            onDismissRequest = {},
            containerColor = MonitorColors.panel,
            title = { Text("End the session?", color = MonitorColors.text) },
            text = { Text("Nothing has come in since ${at(a.lastDataAt)}. If you don't answer, it ends on its own at ${at(a.endsAt)}, saved up to ${at(a.lastDataAt)}.", color = MonitorColors.label) },
            confirmButton = { TextButton(onClick = { MonitorHub.endOrphan() }) { Text("End it") } },
            dismissButton = { TextButton(onClick = { MonitorHub.keepRecording() }) { Text("Keep going") } }
        )
    }
    // Wrap-up after a sexual / exploration session stops.
    wrapUpId?.let { id ->
        var loaded by remember(id) { mutableStateOf<com.pulsepointlabs.sarahmonitor.session.SessionEntity?>(null) }
        LaunchedEffect(id) { loaded = withContext(kotlinx.coroutines.Dispatchers.IO) { MonitorHub.recorder.dao.getSession(id) } }
        loaded?.let { s ->
            com.pulsepointlabs.sarahmonitor.review.SessionDetailsDialog(
                mode = com.pulsepointlabs.sarahmonitor.review.DetailsMode.WrapUp,
                category = com.pulsepointlabs.sarahmonitor.session.SessionCategory.of(s.category),
                initial = com.pulsepointlabs.sarahmonitor.session.SessionDetails.parse(s.details),
                onDismiss = { MonitorHub.wrapUp.value = null },
                onSave = { d -> MonitorHub.saveDetails(id, d) { MonitorHub.wrapUp.value = null; reviewId = id; screen = Screen.Sessions } }
            )
        }
    }
    // The app crashed last time: say so once, and let him copy the details to send.
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var crash by remember { mutableStateOf(com.pulsepointlabs.sarahmonitor.core.CrashLog.pending(ctx)) }
    crash?.let { note ->
        AlertDialog(
            onDismissRequest = { com.pulsepointlabs.sarahmonitor.core.CrashLog.dismiss(ctx); crash = null },
            containerColor = MonitorColors.panel,
            title = { Text("The app closed unexpectedly last time", color = MonitorColors.text) },
            text = { Text(com.pulsepointlabs.sarahmonitor.core.CrashLog.summary(note) + "\n\nCopy the details and send them to Claude so it can be fixed.", color = MonitorColors.label) },
            confirmButton = {
                TextButton(onClick = {
                    ctx.getSystemService(android.content.ClipboardManager::class.java)
                        ?.setPrimaryClip(android.content.ClipData.newPlainText("Sarah Monitor crash", note))
                    com.pulsepointlabs.sarahmonitor.core.CrashLog.dismiss(ctx); crash = null
                }) { Text("Copy details") }
            },
            dismissButton = { TextButton(onClick = { com.pulsepointlabs.sarahmonitor.core.CrashLog.dismiss(ctx); crash = null }) { Text("Dismiss") } }
        )
    }
    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            containerColor = MonitorColors.panel,
            title = { Text("Stop recording?", color = MonitorColors.text) },
            text = { Text("The session is saved and opens for review. Sensors stay connected.", color = MonitorColors.label) },
            confirmButton = {
                TextButton(onClick = {
                    confirmStop = false
                    MonitorHub.stopSession { stopped -> stopped?.let { reviewId = it.id; screen = Screen.Sessions } }
                }) { Text("Stop & review") }
            },
            dismissButton = { TextButton(onClick = { confirmStop = false }) { Text("Keep recording") } }
        )
    }
    if (showCards) {
        if (compact && screen == Screen.Response) CardsDialog(
            slots = fitResponseSlots,
            types = GridLayoutEngine.responseLayout.map { it.type },
            onToggle = { type, on -> fitResponseSlots = GridLayoutEngine.setVisible(fitResponseSlots, type, on); fitResponseStore.save(fitResponseSlots) },
            onResetLayout = { fitResponseSlots = com.pulsepointlabs.sarahmonitor.ui.FitLayout.responseDefaults; fitResponseStore.save(fitResponseSlots) },
            onDismiss = { showCards = false }
        ) else if (compact) CardsDialog(
            slots = fitSlots,
            types = GridLayoutEngine.defaultLayout.map { it.type },
            onToggle = { type, on -> fitSlots = GridLayoutEngine.setVisible(fitSlots, type, on); fitStore.save(fitSlots) },
            onResetLayout = { fitSlots = com.pulsepointlabs.sarahmonitor.ui.FitLayout.monitorDefaults; fitStore.save(fitSlots) },
            onDismiss = { showCards = false }
        ) else if (screen == Screen.Response) CardsDialog(
            slots = com.pulsepointlabs.sarahmonitor.ui.BoardTree.asSlots(responseBoard, responseBoardStore.types),
            types = responseBoardStore.types.filter { it != com.pulsepointlabs.sarahmonitor.ui.CardType.SarahLive },
            onToggle = { type, on ->
                responseBoard = if (on) com.pulsepointlabs.sarahmonitor.ui.BoardTree.add(responseBoard, type, shown = { t -> t.sensor == null || t.sensor in MonitorHub.sensorsInUse.value }) else com.pulsepointlabs.sarahmonitor.ui.BoardTree.remove(responseBoard, type)
                responseBoardStore.save(responseBoard)
            },
            onResetLayout = { responseBoard = responseBoardStore.defaults(); responseBoardStore.save(responseBoard) },
            onDismiss = { showCards = false }
        ) else CardsDialog(
            slots = com.pulsepointlabs.sarahmonitor.ui.BoardTree.asSlots(board, boardStore.types),
            types = boardStore.types,
            onToggle = { type, on ->
                board = if (on) com.pulsepointlabs.sarahmonitor.ui.BoardTree.add(board, type, shown = { t -> t.sensor == null || t.sensor in MonitorHub.sensorsInUse.value }) else com.pulsepointlabs.sarahmonitor.ui.BoardTree.remove(board, type)
                boardStore.save(board)
            },
            onResetLayout = { board = boardStore.defaults(); boardStore.save(board) },
            onDismiss = { showCards = false }
        )
    }
    if (showAddGlucose) AddGlucoseDialog(onDismiss = { showAddGlucose = false }, onMessage = onMessage)
    if (pipSettings) com.pulsepointlabs.sarahmonitor.ui.PipSettingsDialog(
        onStart = { com.pulsepointlabs.sarahmonitor.ui.PipSettings.chooser.value = false; startPip() },
        onDismiss = { com.pulsepointlabs.sarahmonitor.ui.PipSettings.chooser.value = false })
    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Start fresh?") },
            text = { Text("Clears the live HR/HRV/Load statistics, pressure counts and trend graphs. Sensors stay connected; recorded sessions, BP and glucose are kept.") },
            confirmButton = { TextButton(onClick = { MonitorHub.resetSession(); confirmReset = false }) { Text("Reset") } },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } }
        )
    }
}

private val clockFormat = DateTimeFormatter.ofPattern("h:mm a")

@Composable
internal fun TopBar(
    screen: Screen,
    recording: com.pulsepointlabs.sarahmonitor.session.SessionEntity?,
    arranging: Boolean,
    onScreen: (Screen) -> Unit,
    onRecord: () -> Unit,
    onMark: () -> Unit,
    onDevices: () -> Unit,
    onCards: () -> Unit,
    onOverlays: () -> Unit,
    onArrange: () -> Unit,
    onReset: () -> Unit,
    onFocus: () -> Unit = {},
    onPip: () -> Unit = {},
    onPipSettings: () -> Unit = {}
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1_000L); now = System.currentTimeMillis() } }
    val h10 by MonitorHub.h10.state.collectAsState()
    val civet by MonitorHub.civet.state.collectAsState()
    val omron by MonitorHub.omron.state.collectAsState()
    var menu by remember { mutableStateOf(false) }
    var photo by remember { mutableStateOf(false) }
    if (photo) com.pulsepointlabs.sarahmonitor.response.SarahPhotoDialog(onDismiss = { photo = false })
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Widths: full desktop bar (a wide DeX window), medium (DeX window / tablet), landscape phone, and portrait phone.
        // Full labeled bar only when everything fits (tabs, record, mark, Sarah, overlays, sensors, card tools).
        val full = maxWidth >= 1360.dp
        val narrow = maxWidth < 600.dp
        // 0.58: below this the bar keeps only Record, Mark, Sarah and ⋮ (a landscape phone ran off the edge and lost ⋮).
        val tight = maxWidth < 1100.dp
        // Phone-sized windows use the fit-to-screen board (no free arranging).
        val fit = com.pulsepointlabs.sarahmonitor.ui.isCompactWindow()
        val moreMenu: @Composable () -> Unit = {
            Box {
                BarIcon(Icons.Default.MoreVert, "More", { menu = true })
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = MonitorColors.panel) {
                    val board = screen == Screen.Response
                    if (tight) {
                        // What the bar had no room for.
                        val listen by com.pulsepointlabs.sarahmonitor.session.HandsFreeSettings.enabled.collectAsState()
                        val overlays by OverlaySettings.on.collectAsState()
                        val ctx = androidx.compose.ui.platform.LocalContext.current
                        DropdownMenuItem(text = { Text("Hands-free Sarah: ${if (listen) "on" else "off"}") }, onClick = { menu = false; com.pulsepointlabs.sarahmonitor.session.HandsFreeSettings.setEnabled(!listen) })
                        DropdownMenuItem(text = { Text("Send Sarah a photo") }, onClick = { menu = false; photo = true })
                        DropdownMenuItem(text = { Text("Overlays: ${if (overlays) "on" else "off"}") }, onClick = { menu = false; OverlaySettings.toggle(ctx); MonitorService.start(ctx) })
                        val popups by com.pulsepointlabs.sarahmonitor.session.HandsFreeSettings.popups.collectAsState()
                        DropdownMenuItem(text = { Text("Sarah's pop-ups: ${if (popups) "on" else "off"}") }, onClick = { menu = false; com.pulsepointlabs.sarahmonitor.session.HandsFreeSettings.setPopups(!popups) })
                        androidx.compose.material3.HorizontalDivider(color = MonitorColors.panelBorder)
                    }
                    run {
                        val rctx = androidx.compose.ui.platform.LocalContext.current
                        DropdownMenuItem(text = { Text("Copy problem report") }, onClick = {
                            menu = false
                            com.pulsepointlabs.sarahmonitor.ui.ProblemReport.copy(rctx, com.pulsepointlabs.sarahmonitor.core.DiagLog.report(rctx))
                            com.pulsepointlabs.sarahmonitor.home.HomeBase.pushDiagLog()
                            android.widget.Toast.makeText(rctx, "Problem report copied: paste it to Claude", android.widget.Toast.LENGTH_LONG).show()
                        })
                    }
                    DropdownMenuItem(text = { Text("Focus mode (F)") }, onClick = { menu = false; onFocus() })
                    DropdownMenuItem(text = { Text("Picture-in-picture (P)") }, onClick = { menu = false; onPip() })
                    DropdownMenuItem(text = { Text("Picture-in-picture cards…") }, onClick = { menu = false; onPipSettings() })
                    DropdownMenuItem(text = { Text("Cards") }, onClick = { menu = false; if (!board) onScreen(Screen.Monitor); onCards() })
                    if (!fit) DropdownMenuItem(text = { Text(if (arranging) "Done arranging" else "Arrange cards") }, onClick = { menu = false; if (!board) onScreen(Screen.Monitor); onArrange() })
                    DropdownMenuItem(text = { Text("Start fresh") }, onClick = { menu = false; onReset() })
                }
            }
        }
        val howlOn = com.pulsepointlabs.sarahmonitor.howl.Howl.state.collectAsState().value.connected
        if (narrow) {
            // Phone portrait: tabs get the full width on top; then the clock and the four things he reaches for.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Tabs(screen, compact = true, fill = true, onScreen = onScreen)
                Row(Modifier.fillMaxWidth().height(38.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // With Howl connected its button takes the clock's place (the row has no room for both).
                    if (howlOn) com.pulsepointlabs.sarahmonitor.howl.HowlButton({ com.pulsepointlabs.sarahmonitor.howl.HowlSheetState.open.value = true })
                    // On the Response screen Sarah's live feedback takes the clock's place (no room for both).
                    else if (screen == Screen.Response) com.pulsepointlabs.sarahmonitor.response.SarahLiveButton(labeled = false, height = BAR_BUTTON_H)
                    else Text(java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).toLocalTime().format(clockFormat), color = MonitorColors.label, fontSize = 14.sp, fontFamily = FontFamily.Monospace, maxLines = 1)
                    Spacer(Modifier.weight(1f))
                    RecordButton(recording, now, compact = false, onClick = onRecord)
                    MarkButton(enabled = recording != null, compact = true, onClick = onMark)
                    com.pulsepointlabs.sarahmonitor.response.SarahChatButton(labeled = true, height = BAR_BUTTON_H)
                    moreMenu()
                }
            }
            return@BoxWithConstraints
        }
        Row(Modifier.fillMaxWidth().height(if (full) 44.dp else 50.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (full) Text("Sarah Monitor", color = MonitorColors.text, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            if (!tight) Text(java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).toLocalTime().format(clockFormat), color = MonitorColors.label, fontSize = 14.sp, fontFamily = FontFamily.Monospace, maxLines = 1)
            if (full) recording?.let { SessionClock(it.startTimeMs, now) }
            // 0.58: icons with their names under them on DeX and landscape (seven bare icons said nothing).
            // Tabs on the left, everything else pushed to the right edge.
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { Tabs(screen, compact = !full, labeled = !full, onScreen = onScreen) }
            if (tight) {
                if (howlOn) com.pulsepointlabs.sarahmonitor.howl.HowlButton({ com.pulsepointlabs.sarahmonitor.howl.HowlSheetState.open.value = true })
                RecordButton(recording, now, compact = false, onClick = onRecord)
                MarkButton(enabled = recording != null, compact = true, onClick = onMark)
                com.pulsepointlabs.sarahmonitor.response.SarahChatButton(labeled = false, height = BAR_BUTTON_H)
                if (screen == Screen.Response) com.pulsepointlabs.sarahmonitor.response.SarahLiveButton(labeled = false, height = BAR_BUTTON_H)
                moreMenu()
                return@Row
            }
            com.pulsepointlabs.sarahmonitor.howl.HowlButton({ com.pulsepointlabs.sarahmonitor.howl.HowlSheetState.open.value = true })
            if (full) {
                BarIcon(androidx.compose.material.icons.Icons.Default.Fullscreen, "Focus mode (F)", onFocus)
                // Picture-in-picture: 0.62 opens the chooser straight away (cards, shape, then Start); P starts it directly.
                BarIcon(androidx.compose.material.icons.Icons.Default.PictureInPictureAlt, "Picture-in-picture (P)", onPipSettings)
            }
            RecordButton(recording, now, compact = false, onClick = onRecord)
            MarkButton(enabled = recording != null, compact = !full, onClick = onMark)
            com.pulsepointlabs.sarahmonitor.response.SarahPhotoButton(labeled = full, height = BAR_BUTTON_H)
            com.pulsepointlabs.sarahmonitor.response.SarahChatButton(labeled = full, height = BAR_BUTTON_H)
            ListenButton(labeled = full)
            if (screen == Screen.Response) com.pulsepointlabs.sarahmonitor.response.SarahLiveButton(labeled = full, height = BAR_BUTTON_H)
            PopupsToggle()
            OverlayToggle()
            if (full) {
                DevicePill("H10", h10, onDevices)
                DevicePill("CIVET", civet, onDevices)
                DevicePill("BP", omron, onDevices)
                if (screen == Screen.Monitor || screen == Screen.Response) {
                    BarIcon(Icons.Default.Dashboard, "Cards", onCards)
                    BarIcon(Icons.Default.OpenWith, if (arranging) "Done arranging" else "Arrange cards", onArrange, highlighted = arranging)
                    BarIcon(Icons.Default.RestartAlt, "Start fresh", onReset)
                }
            } else moreMenu()
        }
    }
}

/**
 * Hands-free Sarah, always in the top bar: off (outline), on and waiting for a recording (amber), listening
 * (filled). Tap to switch. With a label on wider screens; the icon alone on a phone.
 */
@Composable
private fun ListenButton(labeled: Boolean) {
    val enabled by com.pulsepointlabs.sarahmonitor.session.HandsFreeSettings.enabled.collectAsState()
    val status by MonitorHub.handsFree.status.collectAsState()
    val color = when {
        status.listening -> MonitorColors.pelvic
        enabled -> MonitorColors.warn
        else -> MonitorColors.label
    }
    // 0.64: while she's taking a note, the button itself shows it (the floating pill only shows over other apps now).
    if (com.pulsepointlabs.sarahmonitor.overlay.ListeningInBar(labeled, BAR_BUTTON_H)) return
    val label = when {
        status.listening -> "Sarah listening"
        enabled -> "Sarah: on"
        else -> "Sarah"
    }
    Row(
        Modifier.height(BAR_BUTTON_H)
            .background(if (status.listening) color.copy(alpha = 0.18f) else Color.Transparent, RoundedCornerShape(8.dp))
            .border(1.dp, color.copy(alpha = if (enabled) 0.9f else 0.5f), RoundedCornerShape(8.dp))
            .clickable { com.pulsepointlabs.sarahmonitor.session.HandsFreeSettings.setEnabled(!enabled) }
            .padding(horizontal = if (labeled) 10.dp else 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(if (enabled) Icons.Default.Hearing else Icons.Default.MicOff, contentDescription = "Hands-free Sarah: ${status.message}", tint = color, modifier = Modifier.size(18.dp))
        if (labeled) Text(label, color = color, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** Sarah's pop-ups (what she logged and her reply) on or off. Events are stored either way. */
@Composable
private fun PopupsToggle() {
    val on by com.pulsepointlabs.sarahmonitor.session.HandsFreeSettings.popups.collectAsState()
    BarIcon(
        if (on) Icons.Default.SpeakerNotes else Icons.Default.SpeakerNotesOff,
        "Sarah's pop-ups: ${if (on) "on" else "off"}",
        { com.pulsepointlabs.sarahmonitor.session.HandsFreeSettings.setPopups(!on) },
        highlighted = on
    )
}

/** Quick on/off for the floating overlays on this screen (phone or DeX each remember their own). */
@Composable
private fun OverlayToggle() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val on by OverlaySettings.on.collectAsState()
    val profile by OverlaySettings.profile.collectAsState()
    BarIcon(
        if (on) Icons.Default.Layers else Icons.Default.LayersClear,
        "Overlays on ${profile.label}: ${if (on) "on" else "off"}",
        {
            // 0.60: without Android's permission the toggle did nothing visible. Ask for it first.
            if (!OverlaySettings.canDraw(context)) {
                if (!on) OverlaySettings.setOn(context, true)
                context.startActivity(OverlaySettings.permissionIntent(context))
            } else OverlaySettings.toggle(context)
            MonitorService.start(context)
        },
        highlighted = on
    )
}

/** Elapsed session time shown beside the clock. */
@Composable
private fun SessionClock(startMs: Long, now: Long) {
    Row(
        Modifier
            .background(MonitorColors.alarm.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
            .border(1.dp, MonitorColors.alarm.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(Modifier.size(8.dp).background(MonitorColors.alarm, CircleShape))
        Text("Session", color = MonitorColors.label, fontSize = 12.sp)
        Text(com.pulsepointlabs.sarahmonitor.session.SessionAnalysis.elapsed(now - startMs), color = MonitorColors.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun Tabs(screen: Screen, compact: Boolean, fill: Boolean = false, labeled: Boolean = false, onScreen: (Screen) -> Unit) {
    Row((if (fill) Modifier.fillMaxWidth() else Modifier).border(1.dp, MonitorColors.panelBorder, RoundedCornerShape(8.dp))) {
        // Devices now live in Settings (dropdowns), so there's no Sensors tab.
        Screen.entries.filter { it != Screen.Sensors }.forEach { s ->
            val on = s == screen
            val tint = if (on) MonitorColors.background else MonitorColors.label
            Box(
                (if (fill) Modifier.weight(1f) else Modifier)
                    .background(if (on) MonitorColors.label else Color.Transparent, RoundedCornerShape(8.dp))
                    .clickable { onScreen(s) }
                    .padding(horizontal = if (labeled) 8.dp else 10.dp, vertical = if (labeled) 2.dp else 5.dp),
                contentAlignment = Alignment.Center
            ) {
                if (compact) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        when (s) {
                            Screen.Monitor -> Icons.Default.MonitorHeart
                            Screen.Sessions -> Icons.Default.History
                            Screen.Gear -> Icons.Default.Inventory2
                            Screen.Response -> Icons.Default.Favorite
                            Screen.Kegel -> Icons.Default.SelfImprovement
                            Screen.Health -> Icons.Default.MonitorWeight
                            Screen.Sensors -> Icons.Default.Bluetooth
                            Screen.Settings -> Icons.Default.Settings
                        },
                        contentDescription = s.label, tint = tint, modifier = Modifier.size(if (labeled) 17.dp else 18.dp)
                    )
                    if (labeled) Text(s.label, color = tint, fontSize = 13.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                } else {
                    Text(s.label, color = tint, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }
    }
}

private val BAR_BUTTON_H = 32.dp

@Composable
private fun RecordButton(recording: com.pulsepointlabs.sarahmonitor.session.SessionEntity?, now: Long, compact: Boolean, onClick: () -> Unit) {
    val active = recording != null
    val armed = !active && MonitorHub.pendingSetup.collectAsState().value != null
    if (armed) {
        // Set up and waiting for OBS to start recording.
        val pink = Color(0xFFFF7AB6)
        Box(
            Modifier.height(BAR_BUTTON_H).background(pink.copy(alpha = 0.15f), RoundedCornerShape(8.dp)).border(1.dp, pink, RoundedCornerShape(8.dp))
                .clickable(onClick = onClick).padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center
        ) { Text("◉ OBS ready", color = pink, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
        return
    }
    Row(
        Modifier
            .height(BAR_BUTTON_H)
            .background(if (active) MonitorColors.alarm else Color.Transparent, RoundedCornerShape(8.dp))
            .border(1.dp, MonitorColors.alarm, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            if (active) "■ " + com.pulsepointlabs.sarahmonitor.session.SessionAnalysis.elapsed(now - recording!!.startTimeMs) else if (compact) "● Rec" else "● Record",
            color = if (active) Color.White else MonitorColors.alarm,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = if (active) FontFamily.Monospace else FontFamily.Default
        )
    }
}

@Composable
private fun MarkButton(enabled: Boolean, compact: Boolean, onClick: () -> Unit) {
    val color = if (enabled) MonitorColors.warn else MonitorColors.dim
    Box(
        Modifier
            .height(BAR_BUTTON_H)
            .border(1.dp, color.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(if (compact) "★" else "★ Mark", color = color, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun BarIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit, highlighted: Boolean = false) {
    // Same height and corner as the Record / Mark buttons; the highlight stays inside its own box.
    Box(
        Modifier
            .size(BAR_BUTTON_H)
            .then(
                if (highlighted) Modifier.background(MonitorColors.pelvic.copy(alpha = 0.16f), RoundedCornerShape(8.dp))
                    .border(1.dp, MonitorColors.pelvic.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                else Modifier
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = label, tint = if (highlighted) MonitorColors.pelvic else MonitorColors.label, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun DevicePill(label: String, state: ConnectionState, onClick: () -> Unit) {
    val color = when (state) {
        ConnectionState.Connected, ConnectionState.Receiving, ConnectionState.WaitingForCuff, ConnectionState.ReadingSaved -> MonitorColors.good
        ConnectionState.Connecting, ConnectionState.Reconnecting, ConnectionState.Scanning, ConnectionState.Stale -> MonitorColors.warn
        ConnectionState.NotConfigured -> MonitorColors.dim
        else -> MonitorColors.alarm
    }
    Row(
        Modifier
            .border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Text(label, color = MonitorColors.text, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun CardsDialog(
    slots: List<com.pulsepointlabs.sarahmonitor.ui.CardSlot>,
    types: List<CardType>,
    onToggle: (CardType, Boolean) -> Unit,
    onResetLayout: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MonitorColors.panel,
        title = { Text("Cards", color = MonitorColors.text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                types.forEach { type ->
                    val on = slots.firstOrNull { it.type == type }?.visible ?: false
                    // The whole row toggles (tapping the name used to do nothing).
                    Row(Modifier.fillMaxWidth().clickable { onToggle(type, !on) }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = on, onCheckedChange = { onToggle(type, it) })
                        Text(type.title, color = MonitorColors.text)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        dismissButton = { TextButton(onClick = onResetLayout) { Text("Default layout") } }
    )
}

@Composable
private fun AddGlucoseDialog(onDismiss: () -> Unit, onMessage: (String) -> Unit) {
    var value by remember { mutableStateOf("") }
    var mmol by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MonitorColors.panel,
        title = { Text("Add glucose reading", color = MonitorColors.text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it.filter { c -> c.isDigit() || c == '.' } },
                    label = { Text(if (mmol) "mmol/L" else "mg/dL") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = mmol, onCheckedChange = { mmol = it })
                    Text("Value is in mmol/L", color = MonitorColors.label)
                }
                Text("Saved with the current time.", color = MonitorColors.label, fontSize = 12.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val number = value.toDoubleOrNull()
                val mgDl = number?.let { if (mmol) it * 18.0182 else it }
                if (mgDl == null || mgDl < 20 || mgDl > 700) {
                    onMessage("Enter a glucose value between 20 and 700 mg/dL.")
                } else {
                    MonitorHub.glucose.addAll(listOf(GlucoseEntry(System.currentTimeMillis(), Math.round(mgDl * 10) / 10.0, "Manual")))
                    onDismiss()
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}


/** Pick what this recording is; tap to start. The last choice is highlighted. */
@Composable
internal fun StartSessionDialog(
    onStart: (com.pulsepointlabs.sarahmonitor.session.SessionCategory) -> Unit,
    onResume: (com.pulsepointlabs.sarahmonitor.session.SessionEntity) -> Unit,
    onDismiss: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val last = remember { com.pulsepointlabs.sarahmonitor.session.SessionCategory.last(context) }
    // The most recent session, if it stopped within the last day: it can be continued instead of starting over.
    val recent by androidx.compose.runtime.produceState<com.pulsepointlabs.sarahmonitor.session.SessionEntity?>(null) {
        value = withContext(kotlinx.coroutines.Dispatchers.IO) { MonitorHub.recorder.dao.latestFinished() }
            ?.takeIf { (it.endTimeMs ?: 0L) > System.currentTimeMillis() - 24 * 3_600_000L && com.pulsepointlabs.sarahmonitor.session.SessionCategory.of(it.category)?.pickable != false }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MonitorColors.panel,
        title = { Text("Start recording", color = MonitorColors.text, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                recent?.let { r ->
                    val mins = ((System.currentTimeMillis() - (r.endTimeMs ?: 0L)) / 60_000L).toInt()
                    Column(
                        Modifier.fillMaxWidth().background(MonitorColors.pelvic.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
                            .border(1.dp, MonitorColors.pelvic.copy(alpha = 0.8f), RoundedCornerShape(12.dp)).clickable { onResume(r) }
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        Text("↻ Continue last session", color = MonitorColors.pelvic, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        Text(
                            r.title + " · stopped " + when { mins < 1 -> "just now"; mins < 60 -> "$mins min ago"; else -> "${mins / 60} h ${mins % 60} min ago" },
                            color = MonitorColors.label, fontSize = 13.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                    }
                    Text("or start a new one", color = MonitorColors.label, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
                }
                com.pulsepointlabs.sarahmonitor.session.SessionCategory.entries.filter { it.pickable }.forEach { c ->
                    val on = c == last
                    val color = if (c.sexual && c != com.pulsepointlabs.sarahmonitor.session.SessionCategory.Hybrid) Color(0xFFFF7AB6) else if (c == com.pulsepointlabs.sarahmonitor.session.SessionCategory.Hybrid) MonitorColors.pnn50 else MonitorColors.hr
                    Text(
                        "● " + c.label, color = if (on) MonitorColors.background else color, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (on) color else color.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
                            .border(1.dp, color.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                            .clickable { onStart(c) }
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
