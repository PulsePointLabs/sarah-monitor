package com.pulsepointlabs.sarahmonitor.shot

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pulsepointlabs.sarahmonitor.core.BpEntry
import com.pulsepointlabs.sarahmonitor.core.HeartSnapshot
import com.pulsepointlabs.sarahmonitor.core.MonitorHub
import com.pulsepointlabs.sarahmonitor.core.PelvicSnapshot
import com.pulsepointlabs.sarahmonitor.core.StressComponent
import com.pulsepointlabs.sarahmonitor.core.StressReading
import com.pulsepointlabs.sarahmonitor.hrv.PhysiologicalStressReading
import com.pulsepointlabs.sarahmonitor.ui.Dashboard
import com.pulsepointlabs.sarahmonitor.ui.FitLayout
import com.pulsepointlabs.sarahmonitor.ui.GridLayoutEngine
import com.pulsepointlabs.sarahmonitor.ui.MonitorColors
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/**
 * Renders the monitor boards with realistic readings at phone portrait, phone landscape and DeX sizes, so
 * layout problems (overlap, clipping, stranded chips, tiny buttons) can be seen before a release.
 * Run: ./gradlew :app:testDebugUnitTest -Pshots --tests "*ShotTest*"  → PNGs in app/build/shots.
 * To check another screen, add a shot(...) call with that composable.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class BoardShotTest {
    private val dir = File(System.getProperty("shots.dir") ?: "build/shots")

    @Suppress("UNCHECKED_CAST")
    private fun <T> flow(name: String) = MonitorHub::class.java.getDeclaredField(name).apply { isAccessible = true }.get(MonitorHub) as MutableStateFlow<T>

    /** Sample readings like a real session (values from the user's own screenshots). */
    private fun feed() {
        val fresh = System.currentTimeMillis() + 600_000L // stays "live" for the whole run
        flow<HeartSnapshot>("_heart").value = HeartSnapshot(heartRate = 119, averageHr = 118.0, minHr = 83, maxHr = 167, rmssdMs = 74.2, sdnnMs = 59.4, pnn50Percent = 44.0,
            hrvQuality = "Poor", rrCoveragePercent = 100.0, latestRrMs = 505, load = PhysiologicalStressReading(), updatedAtMs = fresh)
        flow<StressReading>("_stress").value = StressReading(score = 24, breathsPerMin = 24.0, components = listOf(
            StressComponent("hrv", "HRV", 0, "", "74"), StressComponent("hr", "Heart", 44, "", "119"), StressComponent("breath", "Breathing", 80, "", "20"),
            StressComponent("tension", "Tension", 0, ""), StressComponent("restless", "Restless", 13, "")), updatedAtMs = fresh)
        flow<PelvicSnapshot>("_pelvic").value = PelvicSnapshot(pressureKpa = 3.0, aboveRestKpa = 1.4, average30s = -21.2, max30s = -16.8, sessionMax = 5.6,
            pulsesLastMinute = 1, message = "Sensor disconnected. Check pairing.")
        val t = System.currentTimeMillis()
        MonitorHub.bp.addAll(listOf(BpEntry(t - 4 * 3_600_000L, 148, 90, 92, false, "test", "arm", "sitting"), BpEntry(t - 3_600_000L, 127, 81, 94, false, "test", "arm", "sitting")))
    }

    private fun shot(name: String, wDp: Int, hDp: Int, content: @Composable () -> Unit) {
        val a = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val d = a.resources.displayMetrics.density
        a.setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = MonitorColors.background, surface = MonitorColors.panel)) {
                // The real app provides card actions (buttons); without them the shots would hide controls.
                androidx.compose.runtime.CompositionLocalProvider(com.pulsepointlabs.sarahmonitor.ui.LocalCardActions provides com.pulsepointlabs.sarahmonitor.ui.CardActions()) {
                    Box(Modifier.size(wDp.dp, hDp.dp).background(MonitorColors.background).padding(6.dp)) { content() }
                }
            }
        }
        val w = (wDp * d).toInt(); val h = (hDp * d).toInt()
        repeat(3) { shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(400)) }
        val v = a.window.decorView
        v.measure(android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(b))
        dir.mkdirs()
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun boards() {
        MonitorHub.init(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        feed()
        shot("monitor-phone", 411, 780) { Dashboard(FitLayout.monitorDefaults, false, {}, {}, Modifier.fillMaxSize(), compact = true) }
        shot("response-phone", 411, 780) { Dashboard(FitLayout.responseDefaults, false, {}, {}, Modifier.fillMaxSize(), compact = true) }
        shot("response-landscape", 891, 340) { Dashboard(FitLayout.responseDefaults, false, {}, {}, Modifier.fillMaxSize(), compact = true) }
        shot("monitor-landscape", 891, 340) { Dashboard(FitLayout.monitorDefaults, false, {}, {}, Modifier.fillMaxSize(), compact = true) }
        shot("monitor-dex", 1360, 700) { Dashboard(GridLayoutEngine.defaultLayout, false, {}, {}, Modifier.fillMaxSize(), compact = false, board = com.pulsepointlabs.sarahmonitor.ui.BoardTree.fromSlots(GridLayoutEngine.defaultLayout)) }
        pelvicStates()
        kegel()
        howl()
        overlays()
        eventPanel()
    }

    /** 0.67: Head to toe's All photos (by day) and a 13-photo tray, phone portrait, landscape and DeX. Synthetic pictures. */
    @Test fun photoGallery() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        MonitorHub.init(ctx)
        val day = 86_400_000L
        val base = System.currentTimeMillis() - 2 * day
        val names = (0 until 13).map { i ->
            val name = "${base + i * 60_000L}-shot$i.jpg"
            val bmp = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(bmp)
            c.drawColor(android.graphics.Color.HSVToColor(floatArrayOf(i * 27f, 0.35f, 0.75f)))
            c.drawText("$i", 180f, 160f, android.graphics.Paint().apply { textSize = 80f; color = android.graphics.Color.BLACK })
            File(com.pulsepointlabs.sarahmonitor.response.SarahPhotos.dir(ctx), name).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            val taken = if (i < 6) base else base + day + i * 60_000L
            com.pulsepointlabs.sarahmonitor.response.PhotoInfo.put(name, taken, "photo", i.toLong() * 0x0101_0101_0101L + 0x00FF_00FF_00FFL, "sha$i")
            name
        }
        com.pulsepointlabs.sarahmonitor.response.PhotoInfo.setAtlas(names, true)
        // 0.69: Sarah's findings on most of them (synthetic words), a concern and a change among them, a few not reviewed.
        val pel = com.pulsepointlabs.sarahmonitor.response.AnatomyLog.REGIONS.filter { it.scope == com.pulsepointlabs.sarahmonitor.response.AnatomyLog.Scope.Pelvic }
        com.pulsepointlabs.sarahmonitor.response.AnatomyLog.load(ctx)
        com.pulsepointlabs.sarahmonitor.response.AnatomyLog.add(names.take(10).mapIndexed { i, n ->
            com.pulsepointlabs.sarahmonitor.response.AnatomyLog.Finding("f$i", base + i * 60_000L, pel[i % 3].key, listOf("Even skin tone, no lesions", "Small pale papule near the midline", "Hair pattern, recently trimmed")[i % 3],
                "A sample detail sentence about what is visible in frame.", if (i == 4) com.pulsepointlabs.sarahmonitor.response.AnatomyLog.Status.Changed else if (i == 7) com.pulsepointlabs.sarahmonitor.response.AnatomyLog.Status.New else com.pulsepointlabs.sarahmonitor.response.AnatomyLog.Status.Baseline, concern = i == 7,
                pin = com.pulsepointlabs.sarahmonitor.response.AnatomyLog.Pin(n, 0.45f, 0.5f, 0.12f), n = 1,
                exam = "Located at the anterior surface, roughly a quarter inch across, round, uniform color, smooth surface and regular borders. No bleeding, ulceration or discharge.",
                versus = if (i == 4) "Slightly larger than on the first photo." else "First documented.")
        })
        com.pulsepointlabs.sarahmonitor.response.SarahMemory.add("ben", "For the pelvic & genital exam: foreskin.", "Anatomical photo", base + day, names)
        listOf("phone" to (411 to 780), "landscape" to (891 to 400), "dex" to (1360 to 700)).forEach { (n, wh) ->
            shot("gallery-$n", wh.first, wh.second) { com.pulsepointlabs.sarahmonitor.response.BodyAtlasPage(Modifier.fillMaxSize(), startInGallery = true) }
            shot("noteworthy-$n", wh.first, wh.second) { com.pulsepointlabs.sarahmonitor.response.BodyAtlasPage(Modifier.fillMaxSize(), startMode = com.pulsepointlabs.sarahmonitor.response.AtlasMode.Details) }
        }
        val draft = com.pulsepointlabs.sarahmonitor.response.PhotoDraft().apply {
            kind = com.pulsepointlabs.sarahmonitor.response.SarahPhotos.Kind.Anatomical
            names.forEach { files.add(com.pulsepointlabs.sarahmonitor.response.SarahPhotos.file(ctx, it)) }
        }
        shot("tray-13-phone", 411, 330) { com.pulsepointlabs.sarahmonitor.response.PhotoTray(draft, onAddMore = {}) }
        shot("tray-13-dialog", 560, 330) { com.pulsepointlabs.sarahmonitor.response.PhotoTray(draft, onAddMore = {}) }
    }

    /** 0.64.2: the overlays he uses most at the sizes a phone and DeX give them, live and trending. */
    @Test fun overlaySweep() {
        MonitorHub.init(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        feed(); feedHistory(); feedResponse()
        val kinds = listOf(com.pulsepointlabs.sarahmonitor.overlay.OverlayKind.Stress, com.pulsepointlabs.sarahmonitor.overlay.OverlayKind.HeartRate,
            com.pulsepointlabs.sarahmonitor.overlay.OverlayKind.Hrv, com.pulsepointlabs.sarahmonitor.overlay.OverlayKind.Respiration, com.pulsepointlabs.sarahmonitor.overlay.OverlayKind.Pelvic)
        listOf(150 to 95, 160 to 115, 140 to 100, 190 to 115, 230 to 150, 280 to 180, 340 to 220, 420 to 260, 330 to 120, 460 to 140, 220 to 240).forEach { (w, h) ->
            val perRow = maxOf(1, 1100 / (w + 8)); val rows = (kinds.size + perRow - 1) / perRow
            shot("sweep-${w}x$h", 1112, rows * (h + 8) + 12) {
                androidx.compose.runtime.CompositionLocalProvider(com.pulsepointlabs.sarahmonitor.ui.LocalOverlayMode provides true, com.pulsepointlabs.sarahmonitor.ui.LocalCardActions provides null) {
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                        kinds.forEach { k -> Box(Modifier.size(w.dp, h.dp)) { com.pulsepointlabs.sarahmonitor.overlay.TinyOverlay(k, Modifier.fillMaxSize()) } }
                    }
                }
            }
        }
        minimized("sweep-pills", compact = true)
    }

    /** 0.53: the listening pill in each state, phone and DeX sizes. */
    @Test fun listeningPill() {
        MonitorHub.init(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        val t = System.currentTimeMillis() - 42_000L
        val states = listOf(
            com.pulsepointlabs.sarahmonitor.session.ListenState.State(com.pulsepointlabs.sarahmonitor.session.ListenState.Phase.Listening, t, 0, 2_000, 0.7f),
            com.pulsepointlabs.sarahmonitor.session.ListenState.State(com.pulsepointlabs.sarahmonitor.session.ListenState.Phase.Listening, t, 900, 2_800, 0.05f),
            com.pulsepointlabs.sarahmonitor.session.ListenState.State(com.pulsepointlabs.sarahmonitor.session.ListenState.Phase.Listening, t, 2_200, 2_800, 0.02f),
            com.pulsepointlabs.sarahmonitor.session.ListenState.State(com.pulsepointlabs.sarahmonitor.session.ListenState.Phase.Listening, t, 0, 4_000, 0.4f, answering = true),
            com.pulsepointlabs.sarahmonitor.session.ListenState.State(com.pulsepointlabs.sarahmonitor.session.ListenState.Phase.Heard, t),
            com.pulsepointlabs.sarahmonitor.session.ListenState.State(com.pulsepointlabs.sarahmonitor.session.ListenState.Phase.Working, t),
            com.pulsepointlabs.sarahmonitor.session.ListenState.State(com.pulsepointlabs.sarahmonitor.session.ListenState.Phase.Working, t, step = "Sarah's thinking (home base)…", waitVoice = true),
            com.pulsepointlabs.sarahmonitor.session.ListenState.State(com.pulsepointlabs.sarahmonitor.session.ListenState.Phase.Done, t, doneText = "Activity + How I feel|Back to watching", step = "Getting her voice ready…", waitVoice = true),
            com.pulsepointlabs.sarahmonitor.session.ListenState.State(com.pulsepointlabs.sarahmonitor.session.ListenState.Phase.Done, t, doneText = "Activity|Back to watching", step = "No answer: the Anthropic account is out of credit", problem = true),
            com.pulsepointlabs.sarahmonitor.session.ListenState.State(com.pulsepointlabs.sarahmonitor.session.ListenState.Phase.Done, t, doneText = "Stimulation + Erection|Erection building, stroking lightly along the shaft with my fingers")
        )
        // 0.64: the in-app version in the top bar (labeled, DeX) and the icon-sized one (phone), each state.
        val L = com.pulsepointlabs.sarahmonitor.session.ListenState
        val steps = listOf<Pair<String, () -> Unit>>(
            "listening" to { L.listening(t, 900, 2_800, 0.4f, false) }, "heard" to { L.heard() }, "working" to { L.working() }, "done" to { L.done("Erection building") }
        )
        steps.forEach { (n, set) ->
            set()
            shot("inbar-$n", 520, 70) {
                androidx.compose.foundation.layout.Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    com.pulsepointlabs.sarahmonitor.overlay.ListeningInBar(true, 48.dp, animate = false)
                    com.pulsepointlabs.sarahmonitor.overlay.ListeningInBar(false, 48.dp, animate = false)
                    com.pulsepointlabs.sarahmonitor.overlay.ListeningInBar(true, 34.dp, animate = false)
                }
            }
        }
        L.off()
        listOf(false to ("pill-phone" to (411 to 800)), true to ("pill-dex" to (900 to 860))).forEach { (big, n) ->
            shot(n.first, n.second.first, n.second.second) {
                androidx.compose.foundation.layout.Column(Modifier.fillMaxSize(), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                    states.forEach { com.pulsepointlabs.sarahmonitor.overlay.ListeningPill(it, "Thinking…", big, animate = false) }
                }
            }
        }
    }

    /** Two minutes of live history climbing then settling, so trends, colors and arrows show. */
    private fun feedHistory() {
        val now = System.currentTimeMillis() + 600_000L
        fun series(f: (Int) -> Double) = (0 until 120).map { i -> com.pulsepointlabs.sarahmonitor.core.TimedValue(now - (120 - i) * 1000L, f(i)) }
        flow<com.pulsepointlabs.sarahmonitor.core.RecentHistory>("_recent").value = com.pulsepointlabs.sarahmonitor.core.RecentHistory(mapOf(
            com.pulsepointlabs.sarahmonitor.core.Metric.Hr to series { i -> 84.0 + i * 0.35 + kotlin.math.sin(i / 4.0) * 3 },
            com.pulsepointlabs.sarahmonitor.core.Metric.Rmssd to series { i -> 60.0 - i * 0.35 + kotlin.math.sin(i / 5.0) * 4 },
            com.pulsepointlabs.sarahmonitor.core.Metric.Sdnn to series { i -> 55.0 - i * 0.2 + kotlin.math.sin(i / 6.0) * 3 },
            com.pulsepointlabs.sarahmonitor.core.Metric.Pnn50 to series { i -> 40.0 - i * 0.25 },
            com.pulsepointlabs.sarahmonitor.core.Metric.Load to series { i -> 20.0 + i * 0.45 },
            com.pulsepointlabs.sarahmonitor.core.Metric.Stress to series { i -> 15.0 + i * 0.5 + kotlin.math.sin(i / 3.0) * 4 },
            com.pulsepointlabs.sarahmonitor.core.Metric.Pelvic to series { i -> 0.3 + (if (i % 20 < 6) 2.5 else 0.2) + i * 0.01 },
            com.pulsepointlabs.sarahmonitor.core.Metric.Breath to series { i -> 13.0 + i * 0.07 + kotlin.math.sin(i / 5.0) * 1.2 },
            com.pulsepointlabs.sarahmonitor.core.Metric.Approach to series { i -> 30.0 + i * 0.26 },
            com.pulsepointlabs.sarahmonitor.core.Metric.Emg to series { i -> 20.0 + (i % 30) }
        ))
    }

    /** The Mark event panel for a general session and an exploration session, phone and DeX. */
    private fun eventPanel() {
        val now = System.currentTimeMillis()
        listOf(com.pulsepointlabs.sarahmonitor.session.SessionCategory.General to "general", com.pulsepointlabs.sarahmonitor.session.SessionCategory.Exploration to "exploration").forEach { (cat, n) ->
            shot("event-$n-phone", 411, 891) { Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) { com.pulsepointlabs.sarahmonitor.review.MarkEventDialog(now, onSave = { _, _, _ -> }, onDismiss = {}, inOverlay = true, category = cat) } }
        }
        shot("event-general-dex", 1360, 700) { Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) { com.pulsepointlabs.sarahmonitor.review.MarkEventDialog(now, onSave = { _, _, _ -> }, onDismiss = {}, inOverlay = true, category = com.pulsepointlabs.sarahmonitor.session.SessionCategory.General) } }
    }

    /** A live moment for the response overlays (Phase, Near climax, Breathing) and the sensors behind them. */
    private fun feedResponse() {
        val now = System.currentTimeMillis() + 600_000L
        val phases = listOf(
            com.pulsepointlabs.sarahmonitor.response.ResponsePhase.Baseline to 20, com.pulsepointlabs.sarahmonitor.response.ResponsePhase.Warming to 25,
            com.pulsepointlabs.sarahmonitor.response.ResponsePhase.Building to 40, com.pulsepointlabs.sarahmonitor.response.ResponsePhase.Plateau to 35
        )
        var i = 0
        val timeline = phases.flatMap { (ph, n) -> (0 until n).map { k ->
            val a = when (ph) { com.pulsepointlabs.sarahmonitor.response.ResponsePhase.Baseline -> 6 + k / 4; com.pulsepointlabs.sarahmonitor.response.ResponsePhase.Warming -> 12 + k; com.pulsepointlabs.sarahmonitor.response.ResponsePhase.Building -> 36 + k * 3 / 4; else -> 64 + (k % 7) }
            com.pulsepointlabs.sarahmonitor.response.TimelinePoint(now - (120 - i++) * 5_000L, ph, (a * 0.8).toInt(), a)
        } }
        flow<com.pulsepointlabs.sarahmonitor.response.ResponseState>("_response").value = com.pulsepointlabs.sarahmonitor.response.ResponseState(
            phase = com.pulsepointlabs.sarahmonitor.response.ResponsePhase.Plateau, phaseSinceMs = now - 135_000L, arousal = 66, approach = 61, hrDelta = 24,
            nearClimaxBuilds = 2, plateau = 44, breathsPerMin = 21.0, rmssdPctOfRest = 64, stroking = true, strokesPerMin = 193.0, timeline = timeline
        )
        flow<com.pulsepointlabs.sarahmonitor.core.MotionRead?>("_motion").value = com.pulsepointlabs.sarahmonitor.core.MotionRead(
            3.0, com.pulsepointlabs.sarahmonitor.core.Activity.Still, null, com.pulsepointlabs.sarahmonitor.core.Posture.Back, 80.0, DoubleArray(3), now - 600_000L
        )
        flow<com.pulsepointlabs.sarahmonitor.emg.EmgSnapshot>("_emg").value = com.pulsepointlabs.sarahmonitor.emg.EmgSnapshot(
            channels = listOf(com.pulsepointlabs.sarahmonitor.emg.EmgChannel("Sensor 1", pct = 41.0), com.pulsepointlabs.sarahmonitor.emg.EmgChannel("Sensor 2", pct = 48.0)),
            lastSampleMs = now
        )
        flow<PelvicSnapshot>("_pelvic").value = PelvicSnapshot(pressureKpa = 5.2, aboveRestKpa = 1.9, sessionMax = 3.1, pulsesLastMinute = 7,
            trace = listOf(com.pulsepointlabs.sarahmonitor.core.PelvicPoint(now, 5.2, 1.9, false)), quality = com.pulsepointlabs.sarahmonitor.core.PressureQuality.Valid)
    }

    /**
     * Every overlay as it floats, at the sizes people use: its smallest, a small strip, a short wide strip, a
     * medium tile and a big DeX tile, then the minimized pills (DeX and phone). One look at every size.
     */
    private fun overlays() {
        feedHistory()
        feedResponse()
        val kinds = com.pulsepointlabs.sarahmonitor.overlay.OverlayKind.entries.filter { it.card != null }
        fun grid(name: String, wDp: Int, hDp: Int, cellW: Int, cellH: Int) = shot(name, wDp, hDp) {
            androidx.compose.runtime.CompositionLocalProvider(com.pulsepointlabs.sarahmonitor.ui.LocalOverlayMode provides true, com.pulsepointlabs.sarahmonitor.ui.LocalCardActions provides null) {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
                    kinds.forEach { k ->
                        Box(Modifier.size(maxOf(cellW, k.minWidthDp).dp, maxOf(cellH, k.minHeightDp).dp)) {
                            com.pulsepointlabs.sarahmonitor.overlay.TinyOverlay(k, Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }
        grid("overlay-1-smallest", 1000, 130, 76, 44)
        grid("overlay-2-small-150x60", 1000, 230, 150, 60)
        grid("overlay-3-wide-280x70", 1000, 360, 280, 70)
        grid("overlay-4-medium-200x120", 1000, 420, 200, 120)
        grid("overlay-5-large-320x220", 1360, 720, 320, 220)
        minimized("overlay-6-pills-dex", compact = true)
        minimized("overlay-7-pills-phone", compact = true)
        // A tenser moment: HRV down, load and stress up.
        val fresh = System.currentTimeMillis() + 600_000L
        flow<HeartSnapshot>("_heart").value = flow<HeartSnapshot>("_heart").value.copy(heartRate = 131, rmssdMs = 18.4, sdnnMs = 27.0,
            load = PhysiologicalStressReading(score = 68), updatedAtMs = fresh)
        flow<StressReading>("_stress").value = flow<StressReading>("_stress").value.copy(score = 81, level = null)
        minimized("overlay-8-pills-dex-tense", compact = true)
    }

    /** Minimized pills, one per overlay, stacked the way they sit in a corner (all sharing their columns). */
    private fun minimized(name: String, compact: Boolean) {
        val kinds = com.pulsepointlabs.sarahmonitor.overlay.OverlayKind.entries.filter { it.card != null }
        shot(name, if (compact) 411 else 520, 30 + kinds.size * 46) {
            androidx.compose.runtime.CompositionLocalProvider(com.pulsepointlabs.sarahmonitor.ui.LocalOverlayMode provides true) {
                androidx.compose.foundation.layout.Column(Modifier.fillMaxSize(), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                    kinds.forEach { k -> com.pulsepointlabs.sarahmonitor.overlay.MiniOverlay(k, compact, kinds, Modifier.fillMaxWidth().height(com.pulsepointlabs.sarahmonitor.overlay.PillLayout.C_HEIGHT.dp)) {} }
                }
            }
        }
    }
    /** Howl connected and playing: the full controls and the response board with its card. */
    private fun howl() {
        val now = System.currentTimeMillis() + 600_000L
        com.pulsepointlabs.sarahmonitor.howl.Howl.state.value = com.pulsepointlabs.sarahmonitor.howl.HowlState(connected = true, powerA = 34, powerB = 71, playing = true,
            activity = com.pulsepointlabs.sarahmonitor.howl.HowlActivity.MILKMASTER, updatedAtMs = now)
        com.pulsepointlabs.sarahmonitor.howl.Howl.history.value = (0 until 120).map { i -> Triple(now - (120 - i) * 1000L, 20 + i / 6, 40 + (i / 4)) }
        shot("howl-panel-phone", 411, 891) { com.pulsepointlabs.sarahmonitor.howl.HowlPanel(Modifier.fillMaxSize()) }
        shot("howl-panel-dex", 1360, 700) { com.pulsepointlabs.sarahmonitor.howl.HowlPanel(Modifier.fillMaxSize()) }
        shot("howl-response-phone", 411, 780) { Dashboard(FitLayout.responseDefaults, false, {}, {}, Modifier.fillMaxSize(), compact = true) }
    }

    /** A synthetic 6-rep hold set (target 70 %, last reps fading) for the Kegel review and the live Detail mode. */
    private fun kegel() {
        val ref = 4.0
        val start = System.currentTimeMillis() - 70_000L
        val session = com.pulsepointlabs.sarahmonitor.kegel.KegelSession(com.pulsepointlabs.sarahmonitor.kegel.KegelRoutine.Holds, 6, 5.0, 5.0, start)
        val windows = session.stepWindows().filter { it.first.targetPct != null }
        fun pct(t: Long): Double {
            val w = windows.indexOfFirst { t in it.second..it.third }
            if (w < 0) return 4.0 + 3 * kotlin.math.sin(t / 700.0)
            val strength = if (w < 4) 82.0 else 82.0 - (w - 3) * 18
            val into = (t - windows[w].second) / 1000.0
            return strength * (1 - kotlin.math.exp(-into * 3)) + 3 * kotlin.math.sin(t / 300.0)
        }
        val pts = (0 until 700).map { i -> val t = start + i * 100L; com.pulsepointlabs.sarahmonitor.kegel.KegelPoint(t, pct(t)) }
        val result = session.result(start + 70_000L)
        val rec = com.pulsepointlabs.sarahmonitor.kegel.KegelRecord.fromJson("shot", session.toJson(result, false, ref, 0.3), start + 70_000L)!!
            .copy(score = 74, strengthPct = 71, relaxPct = 83, repScores = (1..6).map { Triple(it, if (it < 5) 92 else 40, if (it < 5) 80 else 55) })
        shot("kegel-review-phone", 411, 891) { com.pulsepointlabs.sarahmonitor.kegel.KegelSetReviewContent(rec, pts) {} }
        shot("kegel-review-dex", 1360, 700) { com.pulsepointlabs.sarahmonitor.kegel.KegelSetReviewContent(rec, pts) {} }
        // Live Detail mode, 52 s into the same set.
        val now = start + 52_000L
        val trace = pts.filter { it.t <= now }.map { com.pulsepointlabs.sarahmonitor.core.PelvicPoint(it.t, 6.0 + it.v / 100 * ref, it.v / 100 * ref, false) }
        val snap = PelvicSnapshot(pressureKpa = trace.last().pressureKpa, aboveRestKpa = trace.last().aboveRestKpa, restKpa = 6.0, referenceKpa = ref, trace = trace, logging = true,
            quality = com.pulsepointlabs.sarahmonitor.core.PressureQuality.Valid)
        pts.filter { it.t <= now }.forEach { session.sample(it.t, it.v / 100 * ref, ref, 0.3) }
        shot("kegel-detail-phone", 411, 780) { com.pulsepointlabs.sarahmonitor.kegel.DetailTrainer(session, now, snap, com.pulsepointlabs.sarahmonitor.kegel.KegelRoutine.Holds, {}, {}, Modifier.fillMaxSize()) }
        shot("kegel-detail-dex", 1360, 700) { com.pulsepointlabs.sarahmonitor.kegel.DetailTrainer(session, now, snap, com.pulsepointlabs.sarahmonitor.kegel.KegelRoutine.Holds, {}, {}, Modifier.fillMaxSize()) }
    }

    /** The pressure card while previewing (logging off) and during a suspected displacement, with live pressure. */
    private fun pelvicStates() {
        @Suppress("UNCHECKED_CAST")
        val civetState = com.pulsepointlabs.sarahmonitor.ble.CivetClient::class.java.getDeclaredField("_state").apply { isAccessible = true }
            .get(MonitorHub.civet) as MutableStateFlow<com.pulsepointlabs.sarahmonitor.ble.ConnectionState>
        civetState.value = com.pulsepointlabs.sarahmonitor.ble.ConnectionState.Connected
        val live = System.currentTimeMillis() + 600_000L
        val trace = (0 until 200).map { i ->
            val t = live - (200 - i) * 100L
            com.pulsepointlabs.sarahmonitor.core.PelvicPoint(t, 6.0 + 0.4 * kotlin.math.sin(i / 6.0), 0.4 * kotlin.math.sin(i / 6.0), false)
        }
        val h10State = com.pulsepointlabs.sarahmonitor.ble.BluetoothHrClient::class.java.getDeclaredField("_state").apply { isAccessible = true }
            .get(MonitorHub.h10) as MutableStateFlow<com.pulsepointlabs.sarahmonitor.ble.ConnectionState>
        h10State.value = com.pulsepointlabs.sarahmonitor.ble.ConnectionState.Connected
        fun all(name: String) {
            shot("pelvic-$name-phone", 411, 780) { Dashboard(FitLayout.monitorDefaults, false, {}, {}, Modifier.fillMaxSize(), compact = true) }
            shot("pelvic-$name-landscape", 891, 340) { Dashboard(FitLayout.monitorDefaults, false, {}, {}, Modifier.fillMaxSize(), compact = true) }
            shot("pelvic-$name-dex", 1360, 700) { Dashboard(GridLayoutEngine.defaultLayout, false, {}, {}, Modifier.fillMaxSize(), compact = false, board = com.pulsepointlabs.sarahmonitor.ui.BoardTree.fromSlots(GridLayoutEngine.defaultLayout)) }
        }
        flow<PelvicSnapshot>("_pelvic").value = PelvicSnapshot(pressureKpa = 24.0, trace = trace, quality = com.pulsepointlabs.sarahmonitor.core.PressureQuality.Placement, seat = com.pulsepointlabs.sarahmonitor.core.Seat.Settling,
            message = "Inflated. Hold still a few seconds while it settles.")
        all("settling")
        flow<PelvicSnapshot>("_pelvic").value = PelvicSnapshot(pressureKpa = 25.6, aboveRestKpa = 1.4, restKpa = 24.2, max30s = 2.9, sessionMax = 5.6,
            restSource = com.pulsepointlabs.sarahmonitor.core.RestSource.Auto, trace = trace, logging = true, seat = com.pulsepointlabs.sarahmonitor.core.Seat.Seated,
            quality = com.pulsepointlabs.sarahmonitor.core.PressureQuality.Valid, toneKpa = 0.9, livePulses = 6)
        all("live")
        flow<PelvicSnapshot>("_pelvic").value = PelvicSnapshot(pressureKpa = 18.9, aboveRestKpa = -5.3, restKpa = 24.2, seat = com.pulsepointlabs.sarahmonitor.core.Seat.Seated,
            restSource = com.pulsepointlabs.sarahmonitor.core.RestSource.Captured, trace = trace, logging = true, sessionMax = 4.2, pulseCount = 7,
            quality = com.pulsepointlabs.sarahmonitor.core.PressureQuality.SuspectedDisplacement,
            message = "Pressure dropped and stayed down. Check the sensor, then tap New rest or Resume.")
        all("fault")
        val air = trace.map { it.copy(pressureKpa = -0.3, aboveRestKpa = null) }
        flow<PelvicSnapshot>("_pelvic").value = PelvicSnapshot(pressureKpa = -0.3, trace = air, quality = com.pulsepointlabs.sarahmonitor.core.PressureQuality.Placement, seat = com.pulsepointlabs.sarahmonitor.core.Seat.Out,
            message = "Sensor out or deflated: reading room pressure.")
        all("out")
    }
}
