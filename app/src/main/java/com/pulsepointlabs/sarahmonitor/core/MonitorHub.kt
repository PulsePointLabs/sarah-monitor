package com.pulsepointlabs.sarahmonitor.core

import android.content.Context
import android.util.Log
import com.pulsepointlabs.sarahmonitor.audio.AudioEngine
import com.pulsepointlabs.sarahmonitor.ble.BluetoothHrClient
import com.pulsepointlabs.sarahmonitor.ble.ConnectionState
import com.pulsepointlabs.sarahmonitor.response.ArousalEngine
import com.pulsepointlabs.sarahmonitor.response.ResponseSettings
import com.pulsepointlabs.sarahmonitor.response.ResponseState
import com.pulsepointlabs.sarahmonitor.response.SarahCoach
import com.pulsepointlabs.sarahmonitor.ble.CivetClient
import com.pulsepointlabs.sarahmonitor.ble.OmronBleClient
import com.pulsepointlabs.sarahmonitor.session.MarkerPreferences
import com.pulsepointlabs.sarahmonitor.session.MarkerTypes
import com.pulsepointlabs.sarahmonitor.core.LivePelvicSignal
import com.pulsepointlabs.sarahmonitor.core.EdrEstimator
import com.pulsepointlabs.sarahmonitor.core.StrokeDetector
import com.pulsepointlabs.sarahmonitor.session.SessionEntity
import com.pulsepointlabs.sarahmonitor.session.SessionRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

object DiagnosticsStore {
    fun breadcrumb(context: Context, category: String, message: String) {
        Log.i("SarahMonitor", "[$category] $message")
    }
}

/**
 * Owns every sensor link and the live processing. The activity, the foreground service and the floating
 * overlays all read the same flows, so a reading shows up everywhere at once.
 */
object MonitorHub {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var initialized = false

    lateinit var h10: BluetoothHrClient; private set
    lateinit var civet: CivetClient; private set
    lateinit var omron: OmronBleClient; private set
    lateinit var bp: BpStore; private set
    lateinit var glucose: GlucoseStore; private set
    lateinit var recorder: SessionRecorder; private set
    lateinit var spo2: com.pulsepointlabs.sarahmonitor.vitals.SpO2Store; private set
    lateinit var body: com.pulsepointlabs.sarahmonitor.vitals.BodyStore; private set
    /** Etekcity ESF-551 direct reads. */
    lateinit var scale: com.pulsepointlabs.sarahmonitor.vitals.ScaleClient; private set
    /** Heartbeat beep, alert tones and Sarah's spoken alerts. */
    lateinit var audio: AudioEngine; private set

    /** The session being recorded, or null. */
    val session: StateFlow<SessionEntity?> get() = recorder.active

    private lateinit var heartEngine: HeartEngine
    private val pelvicProcessor = PelvicProcessor().apply { autoSeat = true }
    /** Contractions of the last 20 minutes (what Sarah reads); from [LivePelvicSignal]. */
    private val pelvicPeaks = ArrayDeque<com.pulsepointlabs.sarahmonitor.core.PelvicPulsePeak>()
    private val trendRecorder = TrendRecorder()

    private val arousal = ArousalEngine()
    private val _response = MutableStateFlow(ResponseState())
    /** Live sexual-response read: phase, arousal, approach to climax. */
    val response: StateFlow<ResponseState> = _response
    /** Sarah's live spoken feedback (Claude brain, Sarah's voice). */
    lateinit var coach: SarahCoach; private set
    lateinit var stressVoice: StressVoice; private set

    /** Details (check-in, devices, video) of the session being recorded. */
    private val _sessionDetails = MutableStateFlow(com.pulsepointlabs.sarahmonitor.session.SessionDetails())
    val sessionDetails: StateFlow<com.pulsepointlabs.sarahmonitor.session.SessionDetails> = _sessionDetails
    /** Set when a session stops that should get a wrap-up (sexual / exploration): the stopped session's id. */
    val wrapUp = MutableStateFlow<String?>(null)
    /** 0.58: a recording with nothing arriving: "End the session?" (see [com.pulsepointlabs.sarahmonitor.session.OrphanWatch]). */
    val endAsk = MutableStateFlow<com.pulsepointlabs.sarahmonitor.session.OrphanWatch.Ask?>(null)
    @Volatile private var keptUntil = 0L
    /** He answered "Keep going". */
    fun keepRecording() { keptUntil = System.currentTimeMillis() + com.pulsepointlabs.sarahmonitor.session.OrphanWatch.KEEP_MS; endAsk.value = null }
    /** He answered "End it": ends where the data stopped. */
    fun endOrphan() { val a = endAsk.value; endAsk.value = null; if (recorder.active.value != null) stopSession(false, a?.lastDataAt?.let { maxOf(it, recorder.active.value?.startTimeMs ?: it) }) {} }
    /** Setup prepared ahead of an OBS recording: the session starts with it when OBS starts recording. */
    data class PendingSetup(val category: com.pulsepointlabs.sarahmonitor.session.SessionCategory, val details: com.pulsepointlabs.sarahmonitor.session.SessionDetails)
    val pendingSetup = MutableStateFlow<PendingSetup?>(null)

    lateinit var obs: ObsLink; private set
    lateinit var handsFree: com.pulsepointlabs.sarahmonitor.session.HandsFree; private set

    /**
     * Recording, or prepared and waiting for OBS to start. Everything you hear (beep, alerts, Sarah live, stress
     * voice) treats the two the same, so nothing goes quiet while you settle in before pressing Record in OBS.
     */
    private fun liveOrArmed() = recorder.active.value != null || pendingSetup.value != null
    /** The running session's kind, or the prepared one's while waiting for OBS. */
    /**
     * 0.53.1: moans and breathing are listened for only while a sexual, masturbation, body exploration or hybrid
     * session is recording (or a general one with sexual activity in it). Any other time the mic's sound isn't
     * analyzed at all.
     */
    fun bodySoundsWanted(): Boolean {
        val c = currentCategory() ?: return false
        return com.pulsepointlabs.sarahmonitor.session.BodySounds.wanted(c, com.pulsepointlabs.sarahmonitor.session.Activity.climaxLogic(c, _sessionDetails.value))
    }

    fun currentCategory() = com.pulsepointlabs.sarahmonitor.session.SessionCategory.of(recorder.active.value?.category)
        ?: pendingSetup.value?.category
    private fun liveCategory() = currentCategory() ?: com.pulsepointlabs.sarahmonitor.session.SessionCategory.Hybrid
    private var startedByObs = false

    /** OBS started recording: start the prepared (or default) session with the video linked, or link it to the running one. */
    private fun obsStarted(at: Long) {
        val video = com.pulsepointlabs.sarahmonitor.session.VideoLink(startedAtMs = at)
        if (recorder.active.value == null) {
            val prepared = pendingSetup.value
            pendingSetup.value = null
            startedByObs = true
            startSession(prepared?.category ?: ObsSettings.category.value, details = (prepared?.details ?: com.pulsepointlabs.sarahmonitor.session.SessionDetails()).copy(video = video))
        } else updateVideo { video }
    }

    private fun updateVideo(onDone: () -> Unit = {}, change: (com.pulsepointlabs.sarahmonitor.session.VideoLink?) -> com.pulsepointlabs.sarahmonitor.session.VideoLink?) {
        val id = recorder.active.value?.id ?: return onDone()
        saveDetails(id, _sessionDetails.value.copy(video = change(_sessionDetails.value.video)), onDone)
    }

    private fun obsStopped(at: Long, path: String?) {
        val stop = startedByObs || ObsSettings.autoStop.value
        startedByObs = false
        // Save the video end first, then stop, so the two writes can't cross.
        updateVideo(onDone = { if (stop && recorder.active.value != null) stopSession() }) { it?.copy(stoppedAtMs = at, path = path ?: it.path) }
    }

    /** Saves details on any session (live or past); the live one updates everywhere at once. */
    fun saveDetails(sessionId: String, details: com.pulsepointlabs.sarahmonitor.session.SessionDetails, onDone: () -> Unit = {}) {
        if (recorder.active.value?.id == sessionId) _sessionDetails.value = details
        scope.launch {
            recorder.updateDetails(sessionId, details.toJson())
            launch(Dispatchers.Main) { onDone() }
        }
    }

    val emgProcessor = com.pulsepointlabs.sarahmonitor.emg.EmgProcessor()
    /** Pelvic tone, pulses and the expulsion pattern, live (Phase 3). E-stim pulses are flagged. */
    private val livePelvic = LivePelvicSignal { t ->
        val h = com.pulsepointlabs.sarahmonitor.howl.Howl.state.value
        h.connected && h.playing && !h.muted && (h.powerA > 0 || h.powerB > 0) && kotlin.math.abs(h.updatedAtMs - t) < 5_000L
    }
    private val _sensorsInUse = MutableStateFlow(emptySet<String>())
    /**
     * Optional sensors in use: connected now, or recorded something this session ("civet", "emg", "bp", "howl").
     * A sensor not in use gets no card, chart, tile or report line anywhere.
     */
    val sensorsInUse: StateFlow<Set<String>> = _sensorsInUse
    @Volatile private var pelvicSeen = false
    @Volatile private var emgSeen = false

    /** Breathing from the ECG; stroking from the chest accelerometer. */
    private val edr = EdrEstimator()
    private val strokes = StrokeDetector()
    /** Movement, posture and chest-wall breathing from the strap accelerometer (0.49). */
    private val bodyMotion = BodyMotion()
    /** 0.64: the strap's movement over the last second (mg), or null without a live strap. For the Kegel trainer. */
    fun moveNowMg(now: Long = System.currentTimeMillis()): Double? =
        bodyMotion.recentMoveMg?.takeIf { kotlin.math.abs(now - bodyMotion.recentAtMs) <= 10_000L }
    private val _motion = MutableStateFlow<MotionRead?>(null)
    /** What he's doing and how he's positioned, refreshed once a second; null without the accelerometer. */
    val motion: StateFlow<MotionRead?> = _motion
    private val _chest = MutableStateFlow<ChestBreath?>(null)
    /** Breathing from the chest wall (rate, hold, depth vs his usual), when he's still enough to read it. */
    val chest: StateFlow<ChestBreath?> = _chest
    /** His rest in each posture, so stress compares like with like. */
    private val postureRest = PostureRest()
    /** 0.50: lifts the arousal baseline when he sits up on the table (posture, not arousal). */
    private val postureShift = PostureShift()

    /**
     * His usual rest for an exam-table session: his own reclined (then lying) rest from the strap's still minutes when
     * there's enough, else the rests of earlier exam-table sessions.
     */
    private fun tableRest(): Double? = postureRest.restOf(1)?.hr ?: postureRest.restOf(2)?.hr
        ?: com.pulsepointlabs.sarahmonitor.response.ResponseSettings.restHistory()
    private var postureRestPrefs: android.content.SharedPreferences? = null
    private var postureRestSavedAt = 0L
    /** Arduino + MyoWare EMG over USB. */
    lateinit var emgClient: com.pulsepointlabs.sarahmonitor.emg.EmgClient; private set
    private val _emg = MutableStateFlow(com.pulsepointlabs.sarahmonitor.emg.EmgSnapshot())
    val emg: StateFlow<com.pulsepointlabs.sarahmonitor.emg.EmgSnapshot> = _emg

    private val sleepEngine = com.pulsepointlabs.sarahmonitor.sleep.SleepEngine()
    lateinit var sleepStore: com.pulsepointlabs.sarahmonitor.sleep.SleepStore; private set
    private val _sleeping = MutableStateFlow<Long?>(null)
    /** When sleep mode started, or null. */
    val sleeping: StateFlow<Long?> = _sleeping
    private val _sleepLive = MutableStateFlow<List<com.pulsepointlabs.sarahmonitor.sleep.SleepEpoch>>(emptyList())
    /** Tonight's epochs so far (staged on the fly). */
    val sleepLive: StateFlow<List<com.pulsepointlabs.sarahmonitor.sleep.SleepEpoch>> = _sleepLive

    private val stressTracker = StressTracker()
    private val _stress = MutableStateFlow(StressReading())
    /** Estimated overall stress (HRV, unexplained HR, breathing, tension, restlessness vs your resting baseline). */
    val stress: StateFlow<StressReading> = _stress
    @Volatile private var restingBaseline: com.pulsepointlabs.sarahmonitor.hrv.PhysiologicalStressBaseline? = null

    private val _heart = MutableStateFlow(HeartSnapshot())
    val heart: StateFlow<HeartSnapshot> = _heart

    private val _pelvic = MutableStateFlow(PelvicSnapshot())
    val pelvic: StateFlow<PelvicSnapshot> = _pelvic

    /**
     * 0.59: what the CIVET showed, for Sarah (she said she could only see the chest strap). The last 10 minutes in
     * 30-second rows with clock times, each contraction, and right now. Null when the sensor hasn't sent anything in
     * that time.
     */
    fun pelvicForSarah(now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): org.json.JSONObject? {
        val p = _pelvic.value
        val (bins, _) = pelvicProcessor.history()
        val since = now - 10 * 60_000L
        val recentBins = bins.filter { it.startMs >= since }
        val fresh = p.trace.lastOrNull()?.let { now - it.timestampMs < 5_000L } == true
        if (!fresh && recentBins.isEmpty()) return null
        val clock = java.time.format.DateTimeFormatter.ofPattern("h:mm:ss a", java.util.Locale.US)
        fun at(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).format(clock)
        fun mm(kpa: Double?) = kpa?.let { Math.round(it * 7.50062 * 10) / 10.0 }
        val peaks = synchronized(pelvicPeaks) { pelvicPeaks.filter { it.peakMs >= since } }
        return org.json.JSONObject().apply {
            put("what_it_is", "CIVET rectal pressure probe; mmHg above his relaxed rest (pelvic floor and abdominal pressure)")
            put("sensor", if (fresh) (if (p.quality.usable) "in and reading" else p.seat.label.lowercase() + ", " + p.quality.label.lowercase()) else "not sending right now")
            if (fresh && p.quality.usable) {
                put("now_above_rest_mmhg", mm(p.aboveRestKpa))
                p.toneKpa?.let { put("tone_now_mmhg", mm(it)) }
                put("contractions_last_minute", p.livePulses)
                if (p.restingFloorKpa > 0) put("resting_level_crept_up_mmhg", mm(p.restingFloorKpa))
                if (p.restingFloorKpa < 0) put("resting_level_slid_down_mmhg", mm(-p.restingFloorKpa))
                if (p.expelling) put("expulsion_pattern_now", true)
            }
            p.restKpa?.let { put("rest_mmhg", Math.round(it * 7.50062)) }
            // 30 s rows: peak and average above rest, and the contractions in each.
            put("last_10_minutes", org.json.JSONArray().apply {
                recentBins.groupBy { (it.startMs - since) / 30_000L }.toSortedMap().values.forEach { g ->
                    val start = g.first().startMs; val end = start + 30_000L
                    val usable = g.filter { it.usable }
                    put(org.json.JSONObject().put("at", at(start)).apply {
                        if (usable.isEmpty()) put("sensor", g.last().seat.label.lowercase())
                        else {
                            put("peak_mmhg", mm(usable.mapNotNull { it.maxAboveKpa }.maxOrNull()))
                            put("average_mmhg", mm(usable.mapNotNull { it.meanAboveKpa }.average().takeIf { !it.isNaN() }))
                            put("contractions", peaks.count { it.peakMs in start until end })
                        }
                    })
                }
            })
            if (peaks.isNotEmpty()) put("contractions_last_10_minutes", org.json.JSONArray().apply {
                peaks.takeLast(40).forEach { put(org.json.JSONObject().put("at", at(it.peakMs)).put("height_mmhg", mm(it.amplitudeKpa))) }
            })
        }
    }

    private val recentRecorder = RecentHistoryRecorder()
    private val _recent = MutableStateFlow(RecentHistory())
    /** Last 2 minutes of each metric, for trend lines and trend colors. */
    val recent: StateFlow<RecentHistory> = _recent

    private val _trends = MutableStateFlow<List<TrendPoint>>(emptyList())
    val trends: StateFlow<List<TrendPoint>> = _trends

    /** Wall-clock time of the last BP reading that arrived live from the cuff (for the "new" highlight). */
    private val _lastLiveBpAt = MutableStateFlow<Long?>(null)
    val lastLiveBpAt: StateFlow<Long?> = _lastLiveBpAt

    private val _notice = MutableStateFlow<com.pulsepointlabs.sarahmonitor.ui.Notice?>(null)
    /** The in-app banner currently showing (what Sarah heard and how she filed it). */
    val notice: StateFlow<com.pulsepointlabs.sarahmonitor.ui.Notice?> = _notice
    fun dismissNotice(n: com.pulsepointlabs.sarahmonitor.ui.Notice) { _notice.compareAndSet(n, null) }

    @Synchronized
    fun init(context: Context) {
        CrashLog.install(context)
        DiagLog.init(context)
        if (initialized) return
        initialized = true
        val startedInit = android.os.SystemClock.elapsedRealtime()
        val app = context.applicationContext
        appContext = app
        h10 = BluetoothHrClient(app)
        civet = CivetClient(app)
        omron = OmronBleClient(app)
        bp = BpStore(app)
        glucose = GlucoseStore(app)
        spo2 = com.pulsepointlabs.sarahmonitor.vitals.SpO2Store(app)
        body = com.pulsepointlabs.sarahmonitor.vitals.BodyStore(app)
        com.pulsepointlabs.sarahmonitor.vitals.BodyProfile.load(app)
        scale = com.pulsepointlabs.sarahmonitor.vitals.ScaleClient(app) { body.addAll(listOf(it)) }
        recorder = SessionRecorder(app, scope)
        com.pulsepointlabs.sarahmonitor.session.HandsFreeSettings.load(app)
        com.pulsepointlabs.sarahmonitor.response.SarahMemory.load(app)
        com.pulsepointlabs.sarahmonitor.response.SarahThread.load(app)
        com.pulsepointlabs.sarahmonitor.response.SarahNotebook.load(app)
        com.pulsepointlabs.sarahmonitor.response.AnatomyLog.load(app)
        com.pulsepointlabs.sarahmonitor.response.PhotoInfo.load(app)
        com.pulsepointlabs.sarahmonitor.response.ReplyLog.load(app)
        // The home base (his PC over Tailscale): finished sessions, memory and records go there; never on the live path.
        com.pulsepointlabs.sarahmonitor.home.HomeBase.load(app, scope)
        com.pulsepointlabs.sarahmonitor.response.SarahPersonality.load(app)
        com.pulsepointlabs.sarahmonitor.gear.GearCatalog.load(app)
        com.pulsepointlabs.sarahmonitor.safety.SafetyAlarm.init(app)
        handsFree = com.pulsepointlabs.sarahmonitor.session.HandsFree(
            app, scope,
            mark = { at, e, raw, heardBy ->
                val voice = org.json.JSONObject().put("raw", raw).put("bucket", e.bucket).put("parsed_by", e.parsedBy).put("heard_by", heardBy)
                    .put("intensity", e.intensity ?: org.json.JSONObject.NULL).put("site", e.site ?: org.json.JSONObject.NULL)
                    .put("measures", e.measures.toJson()).put("question", e.question).put("answer", e.answer ?: org.json.JSONObject.NULL)
                    .apply { if (e.answer != null) com.pulsepointlabs.sarahmonitor.response.SarahChat.lastTiming?.let { put("reply_timing", it) } }
                val plainClimax = com.pulsepointlabs.sarahmonitor.session.VoiceCommand.explicitClimax(raw) || com.pulsepointlabs.sarahmonitor.session.VoiceCommand.explicitClimax(e.note)
                markEvent(at, e.types, e.note, com.pulsepointlabs.sarahmonitor.session.CheckIn(gearId = e.gearId), extra = "voice" to voice, climaxConfirmed = plainClimax, banner = false)
                // Her memory of the conversation: what he said (and how it was filed), then what she said back.
                com.pulsepointlabs.sarahmonitor.response.SarahMemory.add("ben", e.note, com.pulsepointlabs.sarahmonitor.session.MarkerTypes.label(e.types), at, via = "voice")
                e.answer?.let { com.pulsepointlabs.sarahmonitor.response.SarahMemory.add("sarah", it) }
                // Show what she understood and how she filed it.
                val typeLabel = com.pulsepointlabs.sarahmonitor.session.MarkerTypes.label(e.types)
                val bucket = e.bucket.replace('_', ' ')
                val bucketChip = bucket.takeUnless { it == "general" || typeLabel.contains(it, ignoreCase = true) }
                val numbers = e.measures.short().takeIf { it.isNotBlank() } ?: e.intensity?.let { "$it/10" }
                val filed = typeLabel + (bucketChip?.let { " · $it" } ?: "") + (numbers?.let { " · $it" } ?: "")
                val how = when {
                    heardBy == "offline" && e.parsedBy != "claude" -> "\n(offline: no network for the transcript or Claude)"
                    heardBy == "offline" -> "\n(phone's own transcript)"
                    e.parsedBy != "claude" -> "\n(sorted by keywords: Claude ${com.pulsepointlabs.sarahmonitor.core.ClaudeText.lastProblem ?: "unavailable"})"
                    else -> ""
                }
                val askClimax = (e.types.any { it in CLIMAX_TYPES }) && !plainClimax
                // "I reached orgasm" after the fact: it's placed at the climax; offer the wrap-up instead of Undo.
                val wrapUpOffer = e.types.any { it in CLIMAX_TYPES } && com.pulsepointlabs.sarahmonitor.session.VoiceCommand.afterTheFact(raw)
                // 0.58: the small pill at the bottom says what was saved and how it was tagged, then goes. The big banner
                // covered the screen mid-session; it's kept only when there's a question for him (climax? wrap-up?) or
                // the pill is already gone.
                val noteShown = com.pulsepointlabs.sarahmonitor.session.PlayByPlay.shown(e.note)
                val inPill = !askClimax && !wrapUpOffer && com.pulsepointlabs.sarahmonitor.session.ListenState.filed("$filed|$noteShown")
                if (inPill) Unit
                else if (com.pulsepointlabs.sarahmonitor.overlay.OverlaySettings.appInFront.value) {
                    val sid = recorder.active.value?.id
                    val foot = listOfNotNull(
                        if (askClimax) "Climax? Tap Yes on the Phase card." else null,
                        how.trim().removeSurrounding("(", ")").ifBlank { null }?.replaceFirstChar { it.uppercase() }
                    ).joinToString(" ").ifBlank { null }
                    _notice.value = com.pulsepointlabs.sarahmonitor.ui.Notice(
                        "Sarah logged", "", noteShown, foot,
                        actionLabel = if (wrapUpOffer && sid != null) "Wrap-up" else "Undo",
                        action = if (wrapUpOffer && sid != null) ({ wrapUp.value = sid }) else ({ undoLastMark() }),
                        chips = com.pulsepointlabs.sarahmonitor.ui.noticeChips(typeLabel, bucketChip, numbers),
                        reply = e.answer, event = true, voice = true
                    )
                } else android.os.Handler(android.os.Looper.getMainLooper()).post {
                    // The pill was gone and the app isn't in front: a toast says what was filed.
                    android.widget.Toast.makeText(appContext, "✓ Sarah logged: $filed\n“$noteShown”$how", android.widget.Toast.LENGTH_LONG).show()
                }
            },
            cue = { listening -> audio.listenCue(listening) },
            speak = { text -> audio.say(text, urgent = true) },
            allowedTypes = { liveCategory().let { c -> com.pulsepointlabs.sarahmonitor.session.MarkerTypes.offered(com.pulsepointlabs.sarahmonitor.session.MarkerTypes.groupsFor(c, com.pulsepointlabs.sarahmonitor.session.Activity.of(c, _sessionDetails.value))) } },
            gear = { _sessionDetails.value.gear },
            hush = { why -> audio.hush(why) },
            answer = { q -> com.pulsepointlabs.sarahmonitor.response.SarahChat.reply(q, "question", null, null) ?: coach.answer(q) },
            chat = { said, filed, numbers -> com.pulsepointlabs.sarahmonitor.response.SarahChat.reply(said, "note", filed, numbers) },
            tally = { com.pulsepointlabs.sarahmonitor.session.ProcedureLog.state(sessionEvents(), System.currentTimeMillis()).toString() },
            undo = { undoLastMark() },
            // One follow-up at a time: never in Minimal mode, never during a build or the climax.
            followUpAllowed = {
                val r = _response.value
                ResponseSettings.mode.value != com.pulsepointlabs.sarahmonitor.response.CoachMode.Minimal && r.currentBuild == null && !r.expulsion &&
                    r.phase !in setOf(com.pulsepointlabs.sarahmonitor.response.ResponsePhase.Approaching, com.pulsepointlabs.sarahmonitor.response.ResponsePhase.Climax)
            },
            activities = { com.pulsepointlabs.sarahmonitor.session.Activity.of(currentCategory(), _sessionDetails.value).map { it.name }.toSet() },
            settingsChanged = { what ->
                // What she changed, with a way to put it back (on screen if the app's in front, else a toast).
                if (com.pulsepointlabs.sarahmonitor.overlay.OverlaySettings.appInFront.value)
                    _notice.value = com.pulsepointlabs.sarahmonitor.ui.Notice(
                        "Sarah changed a setting", "", what, actionLabel = if (what.startsWith("Put back")) null else "Undo",
                        action = if (what.startsWith("Put back")) null else ({ scope.launch { com.pulsepointlabs.sarahmonitor.core.SarahControls.undoRecent(appContext) } }),
                        voice = true
                    )
                else android.os.Handler(android.os.Looper.getMainLooper()).post {
                    android.widget.Toast.makeText(appContext, "Sarah: $what", android.widget.Toast.LENGTH_SHORT).show()
                }
            },
            endSession = {
                if (recorder.active.value != null) {
                    markEvent(System.currentTimeMillis(), setOf("event"), "Ended the session by voice.")
                    scope.launch { delay(400L); stopSession() }
                }
            }
        )
        scope.launch {
            // Also re-checked when a call or voice chat starts or ends: her mic steps aside for it.
            kotlinx.coroutines.flow.combine(com.pulsepointlabs.sarahmonitor.session.HandsFreeSettings.enabled, com.pulsepointlabs.sarahmonitor.session.HandsFreeSettings.anytime, recorder.active, com.pulsepointlabs.sarahmonitor.audio.OtherAudio.busy) { _, _, a, _ -> a != null }
                .collect { handsFree.sync(it) }
        }
        ObsSettings.load(app)
        obs = ObsLink(
            scope,
            onStart = ::obsStarted,
            onPause = { t -> updateVideo { v -> v?.copy(pauses = v.pauses + (t to null)) } },
            onResume = { t -> updateVideo { v -> v?.copy(pauses = v.pauses.mapIndexed { i, p -> if (i == v.pauses.lastIndex && p.second == null) p.first to t else p }) } },
            onStop = ::obsStopped
        )
        scope.launch { kotlinx.coroutines.flow.combine(ObsSettings.enabled, ObsSettings.url) { _, _ -> Unit }.collect { obs.sync() } }
        // A held enema: every few minutes Sarah asks where the urge is (once, answered without her name).
        scope.launch {
            while (isActive) {
                delay(30_000L)
                if (recorder.active.value == null) continue
                if (com.pulsepointlabs.sarahmonitor.session.Activity.Enema !in com.pulsepointlabs.sarahmonitor.session.Activity.of(currentCategory(), _sessionDetails.value)) continue
                val st = com.pulsepointlabs.sarahmonitor.session.ProcedureLog.state(sessionEvents(), System.currentTimeMillis())
                val holding = st.optDouble("holding_for_minutes", -1.0)
                val urgeAgo = st.optJSONObject("urge_last")?.optDouble("minutes_ago") ?: Double.MAX_VALUE
                if (holding >= 2.0 && urgeAgo >= 4.0) handsFree.askFollowUp("urge", "Where's the urge now, one to ten?")
            }
        }
        // Which optional sensors are in use, every couple of seconds.
        scope.launch {
            while (isActive) {
                val s = recorder.active.value
                val set = buildSet {
                    if (civet.state.value == ConnectionState.Connected || civet.state.value == ConnectionState.Stale || pelvicSeen) add("civet")
                    if (_emg.value.fresh || emgSeen) add("emg")
                    val since = s?.startTimeMs ?: (System.currentTimeMillis() - 60 * 60_000L)
                    if (omron.state.value == ConnectionState.Connected || bp.items.value.any { it.timestampMs >= since }) add("bp")
                    if (com.pulsepointlabs.sarahmonitor.howl.Howl.state.value.connected) add("howl")
                }
                if (set != _sensorsInUse.value) _sensorsInUse.value = set
                delay(2_000L)
            }
        }
        // 0.58: a recording nobody is in (app restarted mid-session, strap left off): ask, then end it at the last data.
        scope.launch {
            while (isActive) {
                delay(30_000L)
                val s = recorder.active.value
                if (s == null) { endAsk.value = null; continue }
                val beat = heart.value.updatedAtMs
                val saved = runCatching { recorder.lastDataAt(s.id) }.getOrNull()
                val last = listOfNotNull(beat, saved).maxOrNull()
                when (val st = com.pulsepointlabs.sarahmonitor.session.OrphanWatch.step(s.id, s.startTimeMs, last, System.currentTimeMillis(), endAsk.value, keptUntil)) {
                    com.pulsepointlabs.sarahmonitor.session.OrphanWatch.Step.Fine -> if (endAsk.value != null) endAsk.value = null
                    is com.pulsepointlabs.sarahmonitor.session.OrphanWatch.Step.AskNow -> endAsk.value = st.ask
                    is com.pulsepointlabs.sarahmonitor.session.OrphanWatch.Step.EndNow -> {
                        endAsk.value = null
                        DiagnosticsStore.breadcrumb(app, "session", "Ended a recording with no data since ${java.util.Date(st.at)}")
                        if (recorder.active.value?.id == s.id) stopSession(false, maxOf(st.at, s.startTimeMs)) {}
                    }
                }
            }
        }
        // Climax logic follows what the session involves (a procedure without a sexual activity has none).
        scope.launch {
            kotlinx.coroutines.flow.combine(_sessionDetails, recorder.active) { d, a -> com.pulsepointlabs.sarahmonitor.session.Activity.climaxLogic(com.pulsepointlabs.sarahmonitor.session.SessionCategory.of(a?.category), d) }
                .collect { on -> arousal.setClimaxLogic(on); _response.value = arousal.current() }
        }
        // A recording still running after a restart: bring its details back.
        scope.launch {
            recorder.active.collect { s -> if (s != null && _sessionDetails.value.empty) _sessionDetails.value = com.pulsepointlabs.sarahmonitor.session.SessionDetails.parse(s.details) }
        }
        // One time: marks saved as "Edge" become near climax (type and label); he doesn't edge.
        scope.launch(Dispatchers.IO) {
            val prefs = app.getSharedPreferences("sarahmonitor_migrations", Context.MODE_PRIVATE)
            if (!prefs.getBoolean("edge_to_near", false)) runCatching {
                recorder.dao.edgeMarkers().forEach { m ->
                    val types = MarkerTypes.split(m.types)
                    recorder.dao.upsertMarker(m.copy(types = MarkerTypes.join(types), label = MarkerTypes.label(types)))
                }
                prefs.edit().putBoolean("edge_to_near", true).apply()
            }
        }
        if (ResponseSettings.resetPoisonedProfileOnce()) scope.launch {
            delay(4_000L)
            _notice.value = com.pulsepointlabs.sarahmonitor.ui.Notice(
                "Climax profile reset", "relearning", "",
                "Saying \"near climax\" used to log an orgasm, so it had learned near-climax heart rates as climaxes. It relearns from climaxes you confirm."
            )
        }
        val baselineStore = LoadBaselineStore(app)
        restingBaseline = baselineStore.load()
        heartEngine = HeartEngine(restingBaseline) { b -> restingBaseline = b; baselineStore.save(b) }
        // A session prepared and waiting for OBS counts as recording: beeps and alerts shouldn't go quiet while you
        // settle in before pressing Record in OBS.
        audio = AudioEngine(app) { liveOrArmed() }
        BpPosition.load(app)
        com.pulsepointlabs.sarahmonitor.sleep.PositionCalibration.load(app)
        postureRestPrefs = app.getSharedPreferences("sarahmonitor_posture_rest", Context.MODE_PRIVATE).also { postureRest.load(it.getString("rest", null)) }
        sleepStore = com.pulsepointlabs.sarahmonitor.sleep.SleepStore(app)
        com.pulsepointlabs.sarahmonitor.emg.EmgSettings.load(app, emgProcessor)
        StressVoiceSettings.load(app)
        var emgN = 0; var emgPct1: Double? = null; var emgPct2: Double? = null; var emgLastPublish = 0L
        emgClient = com.pulsepointlabs.sarahmonitor.emg.EmgClient(app) { now, rows ->
            rows.forEachIndexed { i, v ->
                // Lines in one USB read arrived 10 ms apart (100 Hz sketch).
                val t = now - (rows.size - 1 - i) * 10L
                emgProcessor.add(t, v)
                if (recorder.active.value != null) emgSeen = true
                // Every sample at the full 100 Hz goes into the recording (0.38; it used to be 25 Hz averages). The
                // calibrated % is a smoothed envelope, so it's refreshed every 4th sample.
                if (emgN++ % 4 == 0) { val snap = emgProcessor.snapshot(t); emgPct1 = snap.channels.getOrNull(0)?.pct; emgPct2 = snap.channels.getOrNull(1)?.pct }
                recorder.onEmg(com.pulsepointlabs.sarahmonitor.session.EmgSampleEntity(
                    sessionId = "", timestampMs = t, ch1 = v[0].toDouble(), ch2 = if (v.size > 1) v[1].toDouble() else null, pct1 = emgPct1, pct2 = emgPct2
                ))
            }
            if (now - emgLastPublish >= 50L) {
                emgLastPublish = now
                val snap = emgProcessor.snapshot(now)
                _emg.value = snap
                if (snap.fresh && recentRecorder.add(Metric.Emg, now, snap.peakPct)) _recent.value = recentRecorder.snapshot()
                // Which channel is strongest, and where its electrodes sit.
                val strongest = snap.channels.withIndex().filter { it.value.pct != null }.maxByOrNull { it.value.pct!! }?.index
                arousal.onEmg(now, snap.peakPct, strongest?.let { com.pulsepointlabs.sarahmonitor.emg.EmgSettings.placements.value.getOrNull(it) })
            }
        }
        scope.launch {
            emgClient.connect()
            while (isActive) {
                delay(2_000L)
                emgClient.check()
                _emg.value = emgProcessor.snapshot()
            }
        }
        // Howl e-stim: every change in what it delivers goes into the recording.
        com.pulsepointlabs.sarahmonitor.howl.Howl.load(app)
        com.pulsepointlabs.sarahmonitor.howl.Howl.onChange = { s ->
            recorder.onSensorEvent(System.currentTimeMillis(), "howl", if (s.connected) "state" else "connection", if (s.connected) s.describe() else "disconnected" + (s.error?.let { ": $it" } ?: ""))
        }
        com.pulsepointlabs.sarahmonitor.howl.Howl.onTick = { s ->
            recorder.onSensorEvent(s.updatedAtMs, "howl", "tick", "pos ${s.position?.let { "%.1f".format(java.util.Locale.US, it) } ?: "?"} s · A ${s.powerA} · B ${s.powerB} · ${s.activity?.label ?: s.title ?: "?"}")
        }
        com.pulsepointlabs.sarahmonitor.howl.Howl.start(scope)
        ResponseSettings.load(app)
        StrapLog.init(app)
        arousal.setProfile(ResponseSettings.profile.value)
        scope.launch { ResponseSettings.profile.collect { arousal.setProfile(it) } }
        coach = SarahCoach({ _response.value }, { liveOrArmed() }, { audio.say(it) }, scope)
        coach.start()
        // 0.79.0: stress check-ins and relaxation cues go out the same way as every alert (tone, voice, vibrate, media rule).
        stressVoice = StressVoice({ line, test, said ->
            val kind = if (StressVoiceSettings.announce.value) com.pulsepointlabs.sarahmonitor.audio.AlertKind.StressCheckIn else com.pulsepointlabs.sarahmonitor.audio.AlertKind.Relaxation
            audio.announce(kind, line, said = said, test = test)
        }, scope)
        audio.h10Connected = { h10.state.value == ConnectionState.Connected || h10.state.value == ConnectionState.Stale }

        scope.launch {
            h10.readings.collect { reading ->
                val snapshot = heartEngine.add(reading)
                // 0.73: the safety watch sees every packet, recording or not.
                com.pulsepointlabs.sarahmonitor.safety.SafetyWatch.onHeart(reading, heartEngine.lastRr)
                trendRecorder.addHeart(reading.timestampMs, snapshot)
                _heart.value = snapshot
                audio.onHeart(snapshot, heartEngine.lastRr)
                sleepEngine.onHeart(reading.timestampMs, snapshot.heartRate, heartEngine.lastRr.filter { it.accepted }.mapNotNull { it.cleanIntervalMs })
                arousal.onRr(heartEngine.lastRr.filter { it.accepted }.mapNotNull { it.cleanIntervalMs })
                val mo = _motion.value?.takeIf { reading.timestampMs - it.atMs < 5_000L }
                // Sitting up raises heart rate by posture alone: measure arousal from rest in the posture he's in.
                arousal.setPostureLift(postureShift.offset(reading.timestampMs, mo) { g -> postureRest.restOf(g)?.hr })
                _response.value = arousal.onHeart(reading.timestampMs, snapshot.heartRate, snapshot.rmssdMs, snapshot.load.score)
                val resp = _response.value
                // Arousal and pelvic/EMG tension go together in sexual sessions; don't count them as stress there.
                val category = currentCategory()
                // Kegel sets squeeze on purpose: that's training, not tension.
                val sexual = category != null && ((category.sexual && category != com.pulsepointlabs.sarahmonitor.session.SessionCategory.Hybrid) || category == com.pulsepointlabs.sarahmonitor.session.SessionCategory.Kegel)
                postureRest.add(reading.timestampMs, snapshot.heartRate, snapshot.rmssdMs, mo, _sleeping.value != null)
                if (reading.timestampMs - postureRestSavedAt > 5 * 60_000L) {
                    postureRestSavedAt = reading.timestampMs
                    postureRestPrefs?.edit()?.putString("rest", postureRest.toJson())?.apply()
                }
                // Rest in this same posture when there's enough of it; otherwise the all-postures rest.
                val matched = postureRest.rest(mo?.posture)
                val st = stressTracker.update(reading.timestampMs, StressInputs(
                    hr = snapshot.heartRate, rmssd = snapshot.rmssdMs,
                    restingHr = matched?.hr ?: restingBaseline?.hr, restingRmssd = matched?.rmssd ?: restingBaseline?.rmssdMs,
                    breathsPerMin = resp.breathsPerMin, motionMg = resp.motionMg,
                    // 0.65: only while the sensor's actually connected and in (a stale or out sensor isn't tension).
                    pelvicKpa = _pelvic.value.average30s?.takeIf { SensorInUse.pelvicNow(civet.state.value, _pelvic.value.seat, false) },
                    emgPct = _emg.value.peakPct.takeIf { _emg.value.fresh },
                    tensionCounts = !sexual,
                    activity = mo?.activity, posture = mo?.posture, postureMatched = matched != null,
                    shallow = resp.breathShallow, breathFastConfirmed = resp.breathFastConfirmed
                ))
                _stress.value = st
                ArousalContext.refresh()
                stressVoice.onStress(reading.timestampMs, st, stressQuietReason(category, resp))
                sleepEngine.onBreath(resp.breathsPerMin)
                recorder.onHeart(snapshot, heartEngine.lastRr, st.score, resp.breathsPerMin,
                    SessionRecorder.BodyRead(resp.motionMg, resp.strokesPerMin, resp.stroking, resp.breathHold.takeIf { resp.breathSource != null }, resp.breathSource,
                        mo?.posture?.name, mo?.inclineDeg, _chest.value?.depthPct))
                // 0.54: every minute on his skin is kept, recording or not, so Sarah can look back at any evening.
                StrapLog.add(reading.timestampMs, snapshot.heartRate, snapshot.contact, snapshot.rmssdMs, st.score, resp.breathsPerMin, resp.motionMg)
                val t = reading.timestampMs
                recentRecorder.add(Metric.Hr, t, snapshot.heartRate?.toDouble())
                recentRecorder.add(Metric.Rmssd, t, snapshot.rmssdMs)
                recentRecorder.add(Metric.Sdnn, t, snapshot.sdnnMs)
                recentRecorder.add(Metric.Pnn50, t, snapshot.pnn50Percent)
                recentRecorder.add(Metric.Load, t, snapshot.load.score?.toDouble())
                recentRecorder.add(Metric.Stress, t, st.score?.toDouble())
                recentRecorder.add(Metric.Breath, t, resp.breathsPerMin)
                recentRecorder.add(Metric.Approach, t, _response.value.approach.toDouble())
                _recent.value = recentRecorder.snapshot()
            }
        }
        scope.launch {
            h10.accelerometerBatches.collect { batch ->
                heartEngine.addAccelerometer(batch)
                recorder.onAcc(batch)
                batch.forEach { strokes.add(it.timestampMs, it.xMilliG, it.yMilliG, it.zMilliG) }
                batch.lastOrNull()?.let { arousal.onStroke(it.timestampMs, strokes.latest) }
                bodyMotion.back = com.pulsepointlabs.sarahmonitor.sleep.PositionCalibration.back.value
                bodyMotion.right = com.pulsepointlabs.sarahmonitor.sleep.PositionCalibration.right.value
                batch.forEach {
                    bodyMotion.add(it.timestampMs, it.xMilliG, it.yMilliG, it.zMilliG)
                    sleepEngine.onAcc(it.timestampMs, it.xMilliG, it.yMilliG, it.zMilliG, bodyMotion.lastMoveMg)
                    bodyMotion.motion?.let { m -> arousal.onMotion(it.timestampMs, m.activityMg) }
                }
                batch.lastOrNull()?.let { arousal.onChest(it.timestampMs, bodyMotion.breath) }
                _motion.value = bodyMotion.motion
                com.pulsepointlabs.sarahmonitor.safety.SafetyWatch.onAcc(batch, bodyMotion.motion)
                com.pulsepointlabs.sarahmonitor.hrv.EctopyWatch.onActivity(bodyMotion.motion?.activity?.label)
                _chest.value = bodyMotion.breath
                heartEngine.setMovement(bodyMotion.motion?.activity?.label)
            }
        }
        scope.launch {
            h10.ecgBatches.collect { batch ->
                recorder.onEcg(batch)
                com.pulsepointlabs.sarahmonitor.safety.SafetyWatch.onEcg(batch)
                com.pulsepointlabs.sarahmonitor.hrv.EctopyWatch.onEcg(batch.map { it.timestampMs to it.microvolts })
                batch.forEach { edr.add(it.timestampMs, it.microvolts) }
                batch.lastOrNull()?.let { arousal.onBreath(it.timestampMs, edr.latest) }
            }
        }
        scope.launch {
            var lastPublish = 0L
            civet.samples.collect { sample ->
                val raw = pelvicProcessor.ingest(sample.timestampMs, sample.pressureKpa)
                // 0.59: trends show only pressure that may be analyzed (inflating read as 200 mmHg "squeezes").
                trendRecorder.addPelvic(sample.timestampMs, raw.usableAboveRestKpa)
                recorder.onPelvic(sample.timestampMs, sample.pressureKpa, raw.aboveRestKpa, raw.holding, raw.quality.name)
                if (recorder.active.value != null) pelvicSeen = true
                pelvicProcessor.drainEvents().forEach { recorder.onSensorEvent(it.timestampMs, "civet", it.kind, it.detail) }
                audio.onPelvic(sample.timestampMs, raw)
                // Only pressure that may be analyzed reaches the arousal read (not preview, calibration or a fault).
                // A rise past the longest contraction is sustained elevation, not "holding a contraction" (0.64).
                arousal.onPelvic(sample.timestampMs, raw.usableAboveRestKpa, raw.holding && !raw.sustained, raw.pulseCount, raw.lastPulse)
                // Tone and pulses (pulses ride on held tone); the expulsion pattern sends the gauge straight up.
                livePelvic.add(sample.timestampMs, raw.usableAboveRestKpa, raw.thresholdKpa / 5)
                synchronized(pelvicPeaks) {
                    val lastKnown = pelvicPeaks.lastOrNull()?.peakMs ?: Long.MIN_VALUE
                    livePelvic.recent(sample.timestampMs, 60_000L).filter { it.peakMs > lastKnown }.forEach { pelvicPeaks.addLast(it) }
                    while (pelvicPeaks.isNotEmpty() && sample.timestampMs - pelvicPeaks.first().peakMs > 20 * 60_000L) pelvicPeaks.removeFirst()
                }
                // One contraction count everywhere: the pulse reader that sees pulses riding on held tone.
                val snapshot = raw.copy(
                    toneKpa = livePelvic.tone?.takeIf { raw.quality.usable },
                    livePulses = livePelvic.recent(sample.timestampMs, 60_000L).size,
                    expelling = livePelvic.train != null || livePelvic.starting
                )
                val wasExpulsion = _response.value.expulsion
                arousal.onPelvicSignal(sample.timestampMs, livePelvic.tone, livePelvic.recent(sample.timestampMs, 60_000L), livePelvic.train, livePelvic.starting)
                if ((livePelvic.train != null || livePelvic.starting) && !wasExpulsion) _response.value = arousal.current()
                // Pressure can arrive faster than the screen refreshes; publish at most every 33 ms.
                if (sample.monotonicMs - lastPublish >= 33L || snapshot.capture != null) {
                    lastPublish = sample.monotonicMs
                    _pelvic.value = snapshot
                    if (recentRecorder.add(Metric.Pelvic, sample.timestampMs, snapshot.usableLevelKpa)) _recent.value = recentRecorder.snapshot()
                }
            }
        }
        scope.launch {
            omron.readings.collect { reading ->
                val added = bp.addAll(
                    listOf(
                        BpEntry(
                            timestampMs = reading.timestampMs,
                            systolic = reading.systolic,
                            diastolic = reading.diastolic,
                            pulse = reading.pulse,
                            irregular = reading.irregular,
                            source = reading.deviceName,
                            site = BpPosition.defaultSite.value,
                            // The strap knows whether he was lying, reclined or upright for this reading.
                            posture = BpPosition.fromStrap(_motion.value?.takeIf { m ->
                                kotlin.math.abs(reading.timestampMs - m.atMs) < 120_000L && m.postureSinceMs <= reading.timestampMs
                            }?.posture, BpPosition.defaultPosture.value)
                        )
                    )
                )
                if (added > 0) _lastLiveBpAt.value = System.currentTimeMillis()
                DiagLog.add("cuff", if (added > 0) "reading saved" else "reading already on file", "taken" to java.time.Instant.ofEpochMilli(reading.timestampMs).toString())
            }
        }
        // New BP and glucose readings (cuff, Health Connect, share-to-app, manual) go to the live alerts.
        scope.launch {
            var seen = bp.items.value.maxOfOrNull { it.timestampMs } ?: 0L
            bp.items.collect { list ->
                list.filter { it.timestampMs > seen && System.currentTimeMillis() - it.timestampMs < 15 * 60_000L }
                    .forEach { audio.onBp(it.timestampMs, it.systolic, it.diastolic, it.positionLabel?.lowercase()) }
                seen = maxOf(seen, list.maxOfOrNull { it.timestampMs } ?: 0L)
            }
        }
        scope.launch {
            var seen = glucose.items.value.maxOfOrNull { it.timestampMs } ?: 0L
            glucose.items.collect { list ->
                list.filter { it.timestampMs > seen && System.currentTimeMillis() - it.timestampMs < 15 * 60_000L }
                    .forEach { audio.onGlucose(it.timestampMs, it.mgDl) }
                seen = maxOf(seen, list.maxOfOrNull { it.timestampMs } ?: 0L)
            }
        }
        // A sensor that was connected and drops.
        listOf("Heart strap" to h10.state, "CIVET" to civet.state).forEach { (name, state) ->
            scope.launch {
                var wasConnected = false
                state.collect { st ->
                    if (wasConnected && st in setOf(ConnectionState.Disconnected, ConnectionState.Reconnecting, ConnectionState.Error)) audio.onDisconnected(name)
                    wasConnected = st == ConnectionState.Connected
                }
            }
        }
        // Every connection change goes into the recording, so the review knows when a sensor dropped and came back.
        // Retrying (scanning / connecting / reconnecting, round and round while a sensor is off) is one entry, not
        // one every few seconds: a CIVET left off used to put 350 lines in a 35-minute session.
        listOf("h10" to h10.state, "civet" to civet.state, "omron" to omron.state).forEach { (device, state) ->
            scope.launch {
                var last: String? = null
                state.collect { st ->
                    val kind = connectionLogKind(st)
                    if (kind != last) recorder.onSensorEvent(System.currentTimeMillis(), device, "connection", st.name)
                    last = kind
                }
            }
        }
        scope.launch {
            while (isActive) {
                _trends.value = trendRecorder.snapshot()
                delay(5_000L)
            }
        }
        val readyMs = android.os.SystemClock.elapsedRealtime() - startedInit
        DiagnosticsStore.breadcrumb(app, "startup", "Hub ready in $readyMs ms")
        DiagLog.add("app", "ready", "ms" to readyMs)
        // 0.76.6: why the last run ended (not responding, low memory, force stop, update...), from Android's own record.
        scope.launch(kotlinx.coroutines.Dispatchers.IO) { ExitReasons.record(app) }
    }

    /** Reconnects every remembered sensor. Safe to call repeatedly (launch, resume, service start). */
    fun connectRemembered() {
        if (!initialized) return
        h10.connectRemembered()
        civet.connectRemembered()
        omron.armRemembered()
    }

    fun startPelvicCapture(kind: CaptureKind): String? = pelvicProcessor.startCapture(kind, System.currentTimeMillis())

    fun clearPelvicCalibration() = pelvicProcessor.clearCalibration()

    /** Switches CIVET pressure logging on (calibrated and relaxed). Returns a reason when it can't yet. */
    fun startPelvicLogging(): String? = pelvicProcessor.startLogging(System.currentTimeMillis())

    fun stopPelvicLogging() = pelvicProcessor.stopLogging(System.currentTimeMillis())

    /** After a suspected displacement: the user checked the sensor and keeps the current rest. */
    fun resumePelvic(): String? = pelvicProcessor.resume(System.currentTimeMillis())

    /** A sensor note from outside the pressure stream (hardware zero), kept with the recording. */
    fun noteSensorEvent(device: String, kind: String, detail: String) = recorder.onSensorEvent(System.currentTimeMillis(), device, kind, detail)

    /**
     * The response context follows the session type, every time. Before 0.25 only the three sexual/exploration
     * types set it, so a general or hybrid session silently kept the previous session's context.
     */
    private fun applyContext(category: com.pulsepointlabs.sarahmonitor.session.SessionCategory?, details: com.pulsepointlabs.sarahmonitor.session.SessionDetails = _sessionDetails.value) {
        // What the session involves decides first: catheterized masturbation is a sexual session with a procedure in
        // it; an enema while catheterized is exploration. (A hybrid used to inherit whatever the last session was.)
        val acts = com.pulsepointlabs.sarahmonitor.session.Activity.of(category, details)
        if (acts.isNotEmpty()) {
            ResponseSettings.setContext(when {
                com.pulsepointlabs.sarahmonitor.session.Activity.PartnerSex in acts -> com.pulsepointlabs.sarahmonitor.response.SessionContext.Sexual
                com.pulsepointlabs.sarahmonitor.session.Activity.Masturbation in acts -> com.pulsepointlabs.sarahmonitor.response.SessionContext.Masturbation
                else -> com.pulsepointlabs.sarahmonitor.response.SessionContext.Exploration
            })
            return
        }
        ResponseSettings.setContext(
            when (category) {
                com.pulsepointlabs.sarahmonitor.session.SessionCategory.Sexual -> com.pulsepointlabs.sarahmonitor.response.SessionContext.Sexual
                com.pulsepointlabs.sarahmonitor.session.SessionCategory.Exploration -> com.pulsepointlabs.sarahmonitor.response.SessionContext.Exploration
                else -> com.pulsepointlabs.sarahmonitor.response.SessionContext.Masturbation
            }
        )
    }

    /** Records the calibration and sensor state at the start of a recording, so the review knows what it started from. */
    private fun noteStartState() {
        val now = System.currentTimeMillis()
        com.pulsepointlabs.sarahmonitor.howl.Howl.state.value.takeIf { it.connected }?.let { recorder.onSensorEvent(now, "howl", "state", it.describe()) }
        recorder.onSensorEvent(now, "civet", "session_start", "${civet.state.value.name}; ${pelvicProcessor.describeState()}")
        recorder.onSensorEvent(now, "h10", "session_start", h10.state.value.name)
    }

    /** Starts recording a session; live statistics and trends restart with it. */
    /** Starts recording a [category] session; live statistics and trends restart with it. */
    fun startSession(
        category: com.pulsepointlabs.sarahmonitor.session.SessionCategory = com.pulsepointlabs.sarahmonitor.session.SessionCategory.last(appContext),
        title: String? = null,
        details: com.pulsepointlabs.sarahmonitor.session.SessionDetails? = null
    ) {
        if (recorder.active.value == null) _sessionDetails.value = details ?: com.pulsepointlabs.sarahmonitor.session.SessionDetails()
        if (category.pickable) com.pulsepointlabs.sarahmonitor.session.SessionCategory.remember(appContext, category)
        if (recorder.active.value == null) BpPosition.forSession(category.sexual)
        // The Response board follows the session type.
        applyContext(category)
        scope.launch {
            val fresh = recorder.active.value == null
            if (fresh) resetSession()
            val s = recorder.start(category, title, details?.takeIf { !it.empty }?.toJson())
            if (fresh) {
                noteStartState()
                arousal.setRest(null, tableRest())
                _restCaptured.value = false; restCapturedBpm.value = null
                wrapUp.value = null
            }
            s
        }
    }

    /** Continues a stopped session (see [SessionRecorder.resume]). */
    fun resumeSession(id: String, onDone: (SessionEntity?) -> Unit = {}) {
        if (recorder.active.value != null) return onDone(null)
        scope.launch {
            resetSession()
            val s = recorder.resume(id)
            if (s != null) {
                // The rest this session already used, not one learned again from a body that's still aroused.
                val rest = com.pulsepointlabs.sarahmonitor.response.ResponseSettings.sessionRest(id)
                arousal.setRest(rest, tableRest())
                _restCaptured.value = rest != null
                wrapUp.value = null
                _sessionDetails.value = com.pulsepointlabs.sarahmonitor.session.SessionDetails.parse(s.details)
                applyContext(com.pulsepointlabs.sarahmonitor.session.SessionCategory.of(s.category))
                noteStartState()
            }
            launch(Dispatchers.Main) { onDone(s) }
        }
    }

    fun stopSession(onStopped: (SessionEntity?) -> Unit = {}) = stopSession(true, null, onStopped)

    private fun stopSession(askWrapUp: Boolean, endAt: Long?, onStopped: (SessionEntity?) -> Unit) {
        val rest = arousal.restNow()
        val captured = _restCaptured.value
        // What the mic heard of his body this session goes with its details.
        val sounds = com.pulsepointlabs.sarahmonitor.session.BodySounds.sessionJson()
        val details = _sessionDetails.value
        scope.launch {
            val s = recorder.stop(endAt)
            if (s != null && sounds != null) runCatching { recorder.updateDetails(s.id, details.copy(sounds = sounds).toJson()) }
            if (s != null && rest != null) {
                com.pulsepointlabs.sarahmonitor.response.ResponseSettings.setSessionRest(s.id, rest)
                // A long exam-table session's measured rest joins his history (a captured one already did). An
                // all-day General session's "rest" mixes standing and sleep, so it stays out (0.50).
                val table = com.pulsepointlabs.sarahmonitor.session.SessionCategory.of(s.category)?.sexual == true
                if (table && !captured && s.durationMs >= 10 * 60_000L && arousal.current().restSource == "session") com.pulsepointlabs.sarahmonitor.response.ResponseSettings.addRest(rest)
            }
            synchronized(marks) { marks.clear() }
            if (s != null) com.pulsepointlabs.sarahmonitor.home.HomeBase.kick("session ended")
            // Sexual / exploration sessions (not Kegel sets) get a wrap-up check-in.
            val cat = com.pulsepointlabs.sarahmonitor.session.SessionCategory.of(s?.category)
            if (askWrapUp && s != null && cat != null && cat.sexual) wrapUp.value = s.id
            _sessionDetails.value = com.pulsepointlabs.sarahmonitor.session.SessionDetails()
            // Callers change screens in this callback: that must happen on the main thread (doing it from here
            // could crash the app when a session ended).
            launch(Dispatchers.Main) { onStopped(s) }
        }
    }

    /** Marks an event at [timestampMs] (the moment the button was pressed). Returns false if not recording. */
    fun markEvent(
        timestampMs: Long, types: Set<String>, note: String,
        checkIn: com.pulsepointlabs.sarahmonitor.session.CheckIn = com.pulsepointlabs.sarahmonitor.session.CheckIn(),
        extra: Pair<String, org.json.JSONObject>? = null,
        /** False for a spoken climax word he didn't plainly say is happening: saved, but the phase waits for his Yes. */
        climaxConfirmed: Boolean = true,
        /** Show the "Marked" banner with Undo (spoken notes show Sarah's own banner). */
        banner: Boolean = true,
        onDone: (Boolean) -> Unit = {}
    ) {
        val undo = arousal.undoPoint()
        var learned = false
        val climax = recorder.active.value != null && types.any { it in CLIMAX_TYPES } && arousal.isNewClimax(timestampMs)
        // A climax is placed where the body shows it (the expulsion pattern, else the heart-rate peak): he says it
        // 15–23 s after. His own time is kept as reported_at.
        val anchor = if (climax && climaxConfirmed) arousal.climaxAnchor(timestampMs) else null
        val reportedAt = timestampMs
        @Suppress("NAME_SHADOWING") val timestampMs = anchor?.first ?: timestampMs
        val waitForYes = climax && !climaxConfirmed
        if (climax && climaxConfirmed) {
            // Marked climaxes teach the arousal engine this person's climax HR rise.
            // (Only a new one: describing the same climax again doesn't count twice.)
            arousal.climaxSample()?.let { ResponseSettings.addClimax(it); learned = true }
        }
        arousal.onMarker(timestampMs, if (waitForYes) types - CLIMAX_TYPES else types)
        _response.value = arousal.current()
        // "Sensor problem" (slipped, re-seated, re-inflated): pressure analysis stops until recalibrated or resumed.
        if ("sensor_issue" in types && recorder.active.value != null) pelvicProcessor.reportProblem(timestampMs, note)
        // Freeze the moment now (not when the save finishes).
        val gear = checkIn.gearId?.let { id -> _sessionDetails.value.gear.firstOrNull { it.id == id } }
        val snapshot = runCatching {
            EventSnapshot.capture(timestampMs).apply {
                extra?.let { put(it.first, it.second) }
                gear?.let { g -> put("gear", org.json.JSONObject().put("id", g.id).put("type", g.type.name).put("label", g.label).put("values", org.json.JSONObject(g.values))) }
                checkIn.stressFeedback?.let { put("stress_feedback", it) }
                if (climax) put("climax_status", if (waitForYes) "unconfirmed" else "confirmed")
                anchor?.let { put("reported_at", reportedAt).put("anchored_to", it.second) }
            }.toString()
        }.getOrNull()
        scope.launch {
            val marker = recorder.addMarker(timestampMs, types, note, checkIn, snapshot)
            if (marker != null) {
                pushMark(LastMark(marker.id, marker.sessionId, undo, learned, MarkerTypes.label(types)))
                // 0.71.1: what he was watching at the climax (Dec 11 ask): OBS on the PC (screenshot, chapter,
                // recording time) and media playing on the phone (title, app, where in it). Added to the mark when in.
                if (climax) launch {
                    val onPc = runCatching { obs.climaxCapture(timestampMs, reportedAt) }.getOrNull()
                    val onPhone = runCatching { NowPlaying.snapshot(appContext, timestampMs) }.getOrNull()
                    if (onPc != null || onPhone != null) recorder.updateMarkerSnapshot(marker.sessionId, marker.id) { o ->
                        onPc?.let { o.put("watching_obs", it) }; onPhone?.let { o.put("watching_phone", it) }
                    }
                    DiagLog.add("climax", "what he was watching", "obs" to (onPc?.toString() ?: "not recording"), "phone" to (onPhone?.toString() ?: "nothing or no access"))
                }
                if (waitForYes) {
                    arousal.offerClimax(timestampMs, "You said: “${note.take(60)}”", marker.id)
                    _response.value = arousal.current()
                }
                if (banner && extra?.first != "voice" && com.pulsepointlabs.sarahmonitor.overlay.OverlaySettings.appInFront.value && !note.startsWith("Ended the session"))
                    _notice.value = com.pulsepointlabs.sarahmonitor.ui.Notice(
                        "Marked", "", note, actionLabel = "Undo", action = { undoLastMark() },
                        chips = com.pulsepointlabs.sarahmonitor.ui.noticeChips(MarkerTypes.label(types)), event = true
                    )
                MarkerPreferences.remember(appContext, types, note)
                // Typed / tapped notes are part of what he told Sarah too (spoken ones are added with her reply).
                // (Photos are added by the chat itself, with the pictures.)
                if (extra?.first != "voice" && extra?.first != "photo" && note.isNotBlank()) com.pulsepointlabs.sarahmonitor.response.SarahMemory.add("ben", note, com.pulsepointlabs.sarahmonitor.session.MarkerTypes.label(types), timestampMs)
                synchronized(recentEvents) {
                    recentEvents.addLast(RecentEvent(timestampMs, types, note, checkIn.label))
                    while (recentEvents.size > 5) recentEvents.removeFirst()
                    // The whole session, with the numbers in each note, for the procedure tally and her answers.
                    val m = extra?.second?.optJSONObject("measures")?.let { com.pulsepointlabs.sarahmonitor.session.Measures.fromJson(it) }?.takeIf { !it.empty }
                        ?: com.pulsepointlabs.sarahmonitor.session.ProcedureLog.parseLocal(note)
                    loggedEvents.addLast(com.pulsepointlabs.sarahmonitor.session.LoggedEvent(timestampMs, types, note, m))
                    while (loggedEvents.size > 300) loggedEvents.removeFirst()
                }
            }
            launch(Dispatchers.Main) { onDone(marker != null) }
        }
    }

    lateinit var appContext: Context; private set

    /**
     * Stress voice stays in its lane: never in masturbation / sexual activity / body exploration sessions, and in a
     * hybrid session it pauses while things look sexual (a sexual event in the last 20 min, or near climax).
     */
    private fun stressQuietReason(category: com.pulsepointlabs.sarahmonitor.session.SessionCategory?, resp: com.pulsepointlabs.sarahmonitor.response.ResponseState): String? {
        // 0.79.0: the same master switches as every other alert.
        if (!com.pulsepointlabs.sarahmonitor.audio.AudioSettings.alertsEnabled.value) return "Alerts are off"
        if (!liveOrArmed() && com.pulsepointlabs.sarahmonitor.audio.AudioSettings.alertsOnlyRecording.value) return "Waiting for a recording"
        // 0.53.1: strap off the chest: no reading of his to talk about.
        if (_heart.value.contact == false) return "The strap isn't on skin"
        // 0.58: he said he's aroused (watching porn, turned on...): a tight HRV is arousal, not stress.
        if (ArousalContext.active.value != null) return "Quiet: you said you're aroused"
        // Masturbation or sex is part of this session (whatever its type): arousal reads as stress, so she stays out of it.
        if (category != null && com.pulsepointlabs.sarahmonitor.session.Activity.climaxLogic(category, _sessionDetails.value)) return "Quiet in sexual sessions"
        return when (category) {
            null, com.pulsepointlabs.sarahmonitor.session.SessionCategory.General ->
                if (recentSexualNote()) "Paused during sexual activity" else null
            com.pulsepointlabs.sarahmonitor.session.SessionCategory.Hybrid -> {
                val sexualEvent = recentSexualNote(procedureToo = true)
                // Phase alone isn't enough (stress raises HR too), so only the climax-specific phases count.
                val nearClimax = resp.phase in setOf(com.pulsepointlabs.sarahmonitor.response.ResponsePhase.Approaching, com.pulsepointlabs.sarahmonitor.response.ResponsePhase.Climax, com.pulsepointlabs.sarahmonitor.response.ResponsePhase.EasingOff)
                if (sexualEvent || nearClimax) "Paused during sexual activity" else null
            }
            else -> "Quiet in ${category.label.lowercase()} sessions"
        }
    }

    /** A sexual note (arousal, near climax, orgasm…; with [procedureToo], procedure steps too) in the last 20 minutes. */
    private fun recentSexualNote(procedureToo: Boolean = false): Boolean {
        val groups = if (procedureToo) setOf(com.pulsepointlabs.sarahmonitor.session.MarkerTypes.Group.Sexual, com.pulsepointlabs.sarahmonitor.session.MarkerTypes.Group.Procedure)
            else setOf(com.pulsepointlabs.sarahmonitor.session.MarkerTypes.Group.Sexual)
        return recentEvents().any { e ->
            System.currentTimeMillis() - e.timestampMs < 20 * 60_000L &&
                com.pulsepointlabs.sarahmonitor.session.MarkerTypes.all.any { it.id in e.types && it.group in groups }
        }
    }

    /** Last few events this session, so Sarah can refer to what you just logged. */
    data class RecentEvent(val timestampMs: Long, val types: Set<String>, val note: String, val checkIn: String?)
    private val recentEvents = ArrayDeque<RecentEvent>()
    fun recentEvents(): List<RecentEvent> = synchronized(recentEvents) { recentEvents.toList() }
    private val loggedEvents = ArrayDeque<com.pulsepointlabs.sarahmonitor.session.LoggedEvent>()
    /** Every event this session (guarded by the recentEvents lock). */
    fun sessionEvents(): List<com.pulsepointlabs.sarahmonitor.session.LoggedEvent> = synchronized(recentEvents) { loggedEvents.toList() }

    /** Sleep mode: overnight epochs from the H10 (no full recording needed). */
    fun startSleep() {
        if (_sleeping.value != null) return
        val now = System.currentTimeMillis()
        sleepEngine.start(now)
        _sleeping.value = now
        _sleepLive.value = emptyList()
        scope.launch {
            while (_sleeping.value == now) {
                delay(30_000L)
                if (_sleeping.value == now) _sleepLive.value = com.pulsepointlabs.sarahmonitor.sleep.SleepMath.stage(sleepEngine.epochs())
            }
        }
    }

    /** Ends sleep mode, stages the night and saves it. Returns the summary (null if too short to score). */
    fun stopSleep(): com.pulsepointlabs.sarahmonitor.sleep.NightSummary? {
        if (_sleeping.value == null) return null
        val epochs = com.pulsepointlabs.sarahmonitor.sleep.SleepMath.stage(sleepEngine.stop())
        _sleeping.value = null
        _sleepLive.value = emptyList()
        if (epochs.size < 20) return null
        val summary = com.pulsepointlabs.sarahmonitor.sleep.SleepMath.summarize(epochs, System.currentTimeMillis(), spo2.items.value)
        sleepStore.save(summary, epochs)
        return summary
    }

    /** Latest strap orientation, for the position calibration taps. */
    fun currentGravity(): DoubleArray? = sleepEngine.lastGravity

    /**
     * He confirms a climax: a detected one is marked at the moment it was detected; a spoken one (already saved) now
     * counts: phase, climax count and the learned profile.
     */
    fun confirmClimax(onDone: (Boolean) -> Unit = {}) {
        val c = _response.value.candidate ?: return
        if (c.confidence == "voice" && c.markerId != null) {
            val undo = arousal.undoPoint()
            var learned = false
            arousal.climaxSample()?.let { ResponseSettings.addClimax(it); learned = true }
            val anchor = arousal.climaxAnchor(c.timestampMs)
            arousal.onMarker(anchor?.first ?: c.timestampMs, setOf("orgasm"))
            _response.value = arousal.current()
            val sid = recorder.active.value?.id
            if (sid != null) {
                pushMark(LastMark(c.markerId, sid, undo, learned, "Climax confirmed", deletes = false))
                scope.launch {
                    recorder.updateMarkerSnapshot(sid, c.markerId, anchor?.first) { o ->
                        o.put("climax_status", "confirmed")
                        anchor?.let { o.put("reported_at", c.timestampMs).put("anchored_to", it.second) }
                    }
                }
            }
            onDone(true)
            return
        }
        markEvent(c.timestampMs, setOf("orgasm"), "Climax signature confirmed: ${c.reason}", onDone = onDone)
    }

    fun dismissClimax() {
        val c = _response.value.candidate
        arousal.dismissCandidate()
        _response.value = arousal.current().copy(candidate = null)
        val sid = recorder.active.value?.id
        if (c?.confidence == "voice" && c.markerId != null && sid != null) scope.launch { recorder.updateMarkerSnapshot(sid, c.markerId) { it.put("climax_status", "rejected") } }
    }

    private val CLIMAX_TYPES = setOf("orgasm", "ejaculation")

    /** The last mark (or climax confirm), so it can be undone. */
    private data class LastMark(
        val markerId: String, val sessionId: String, val engine: com.pulsepointlabs.sarahmonitor.response.MarkUndo,
        val learned: Boolean, val label: String, val deletes: Boolean = true
    )
    /** The last few marks, newest last: "scratch that" twice takes back two. */
    private val marks = ArrayDeque<LastMark>()
    private fun pushMark(m: LastMark) = synchronized(marks) { marks.addLast(m); while (marks.size > 5) marks.removeFirst() }

    /**
     * Undo the last mark ("Undo" on the banner, or "Sarah, scratch that"): removes it from the recording and puts
     * the climax count, phase and learned profile back. Returns what was undone, or null if there was nothing.
     */
    fun undoLastMark(): String? {
        val m = synchronized(marks) { marks.removeLastOrNull() } ?: return null
        if (recorder.active.value?.id != m.sessionId) { synchronized(marks) { marks.clear() }; return null }
        arousal.restore(m.engine)
        if (m.learned) ResponseSettings.removeLastClimax()
        _response.value = arousal.current()
        scope.launch {
            if (m.deletes) recorder.deleteMarker(m.markerId)
            else recorder.updateMarkerSnapshot(m.sessionId, m.markerId) { it.put("climax_status", "unconfirmed") }
        }
        if (m.deletes) synchronized(recentEvents) { recentEvents.removeLastOrNull(); loggedEvents.removeLastOrNull() }
        return m.label
    }

    // ---- Resting heart rate: a quiet minute before he starts (skippable). ----
    private val _restCapture = MutableStateFlow<Int?>(null)
    /** Seconds left while capturing his resting HR. */
    val restCapture: StateFlow<Int?> = _restCapture
    private val _restCaptured = MutableStateFlow(false)
    /** This session has a captured (or carried-over) resting HR. */
    val restCaptured: StateFlow<Boolean> = _restCaptured

    /** Captures 45 s of resting HR (lying still before starting); arousal is then measured from it. */
    /** The resting HR he captured this session (shown on the Phase card), and a short note when it couldn't. */
    val restCapturedBpm = MutableStateFlow<Int?>(null)
    val restCaptureNote = MutableStateFlow<String?>(null)

    fun captureRest() {
        if (_restCapture.value != null) return
        if (recorder.active.value == null) { restCaptureNote.value = "Start recording first"; return }
        restCaptureNote.value = null
        scope.launch {
            val got = ArrayList<Int>()
            val until = System.currentTimeMillis() + REST_CAPTURE_MS
            while (System.currentTimeMillis() < until && recorder.active.value != null) {
                _restCapture.value = ((until - System.currentTimeMillis()) / 1000).toInt().coerceAtLeast(0)
                _heart.value.heartRate?.let { got += it }
                delay(1_000L)
            }
            _restCapture.value = null
            if (got.size >= 20) {
                val rest = got.sorted()[got.size / 2].toDouble()
                arousal.setRest(rest, tableRest())
                ResponseSettings.addRest(rest)
                recorder.active.value?.id?.let { ResponseSettings.setSessionRest(it, rest) }
                _restCaptured.value = true
                restCapturedBpm.value = Math.round(rest).toInt()
                _response.value = arousal.current()
            } else {
                restCaptureNote.value = "Not enough heart data (is the strap on?). Try again."
                delay(10_000L)
                restCaptureNote.value = null
            }
        }
    }

    // ---- Continue, not split: Record within 15 min of stopping picks the same session back up. ----
    /** Ask the screen to show "Start recording" (the banner's "Start new"). */
    val askStart = MutableStateFlow(false)

    /**
     * Record pressed: if the last session stopped under 15 minutes ago it continues (a restart after a glitch used to
     * split the climax off from its builds); otherwise [choose] opens the start dialog.
     */
    fun recordPressed(choose: () -> Unit) {
        scope.launch {
            val r = kotlinx.coroutines.withContext(Dispatchers.IO) { recorder.dao.latestFinished() }
            val endedAt = r?.endTimeMs
            val cat = com.pulsepointlabs.sarahmonitor.session.SessionCategory.of(r?.category)
            if (r == null || endedAt == null || System.currentTimeMillis() - endedAt > CONTINUE_WITHIN_MS || cat?.pickable == false) {
                launch(Dispatchers.Main) { choose() }
                return@launch
            }
            val mins = ((System.currentTimeMillis() - endedAt) / 60_000L).toInt()
            resumeSession(r.id) { s ->
                if (s != null) _notice.value = com.pulsepointlabs.sarahmonitor.ui.Notice(
                    "Continuing", s.title, "", "Stopped ${if (mins < 1) "just now" else "$mins min ago"}: same session, so builds and climax stay together.",
                    actionLabel = "Start new", action = {
                        // Put it back the way it was, then let him pick a new one.
                        stopSession(false, endedAt) { askStart.value = true }
                    }
                )
            }
        }
    }

    private const val REST_CAPTURE_MS = 45_000L
    private const val CONTINUE_WITHIN_MS = 15 * 60_000L

    /** Starts a fresh monitoring period: clears HR/HRV/Load stats, pelvic counts and the trend graphs. */
    fun resetSession() {
        heartEngine.reset()
        audio.resetSession()
        arousal.reset()
        postureShift.reset()
        stressTracker.reset()
        synchronized(recentEvents) { recentEvents.clear(); loggedEvents.clear() }
        if (::stressVoice.isInitialized) stressVoice.reset()
        _stress.value = StressReading()
        _response.value = ResponseState()
        pelvicProcessor.resetStats()
        livePelvic.reset(); edr.reset(); strokes.reset()
        pelvicSeen = false; emgSeen = false
        trendRecorder.clear()
        recentRecorder.clear()
        _recent.value = RecentHistory()
        _heart.value = HeartSnapshot()
        _trends.value = emptyList()
    }
}

/** For the session's sensor log: retrying states count as one ("trying"), so a sensor left off logs once. Pure. */
internal fun connectionLogKind(st: com.pulsepointlabs.sarahmonitor.ble.ConnectionState): String = when (st) {
    com.pulsepointlabs.sarahmonitor.ble.ConnectionState.Scanning,
    com.pulsepointlabs.sarahmonitor.ble.ConnectionState.Connecting,
    com.pulsepointlabs.sarahmonitor.ble.ConnectionState.Reconnecting -> "trying"
    else -> st.name
}
