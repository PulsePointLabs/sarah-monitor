package com.pulsepointlabs.sarahmonitor.safety

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.telephony.SmsManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.pulsepointlabs.sarahmonitor.MainActivity
import com.pulsepointlabs.sarahmonitor.R
import com.pulsepointlabs.sarahmonitor.ble.AccelerometerSample
import com.pulsepointlabs.sarahmonitor.ble.EcgSample
import com.pulsepointlabs.sarahmonitor.ble.HrReading
import com.pulsepointlabs.sarahmonitor.core.DiagLog
import com.pulsepointlabs.sarahmonitor.core.MotionRead
import com.pulsepointlabs.sarahmonitor.hrv.RrSampleEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

/**
 * The live side of the safety watch: feeds the detector from the strap, keeps the last half hour of heart rate for
 * the alert page, and reports whether it's actually watching (strap on, clean signal).
 */
object SafetyWatch {
    private val lock = Any()
    private val detector = SafetyDetector()
    private var nearSeen = 0
    private val nearLog = NearMissLog()

    data class Point(val t: Long, val bpm: Int?, val contact: Boolean?)
    private val history = ArrayDeque<Point>()

    @Volatile var lastHr: Int? = null; private set
    @Volatile var lastContact: Boolean? = null; private set
    @Volatile var lastHeartAt = 0L; private set
    @Volatile var lastPosture: String? = null; private set
    @Volatile var lastActivity: String? = null; private set

    fun onHeart(r: HrReading, rr: List<RrSampleEntity>) {
        val events = synchronized(lock) {
            history.addLast(Point(r.timestampMs, r.heartRateBpm.takeIf { it in 20..250 && r.contactDetected != false }, r.contactDetected))
            while (history.isNotEmpty() && r.timestampMs - history.first().t > 30 * 60_000L) history.removeFirst()
            detector.back = com.pulsepointlabs.sarahmonitor.sleep.PositionCalibration.back.value
            detector.right = com.pulsepointlabs.sarahmonitor.sleep.PositionCalibration.right.value
            val out = detector.onHeart(r.timestampMs, r.heartRateBpm, r.contactDetected, rr.map { it.rawIntervalMs }, rr.map { it.accepted })
            // What came close and why it stood down goes in the problem report, for tuning on his real logs.
            val near = detector.nearMisses
            if (near.size < nearSeen) nearSeen = 0
            near.drop(nearSeen).forEach { m -> nearLog.offer(r.timestampMs, m)?.let { (what, more) -> DiagLog.add("safety", "stood down", "what" to what, "folded" to more) } }
            nearSeen = near.size
            out
        }
        lastHr = r.heartRateBpm; lastContact = r.contactDetected; lastHeartAt = r.timestampMs
        events.forEach { SafetyAlarm.detected(it) }
    }

    fun onEcg(batch: List<EcgSample>) = synchronized(lock) { batch.forEach { detector.onEcg(it.timestampMs, it.microvolts) } }

    fun onAcc(batch: List<AccelerometerSample>, motion: MotionRead?) {
        synchronized(lock) { batch.forEach { detector.onAcc(it.timestampMs, it.xMilliG, it.yMilliG, it.zMilliG) } }
        motion?.let { lastPosture = it.posture.label; lastActivity = it.activity.label }
    }

    /** Heart rate every 5 s from [from] on (null where the strap was off or silent), for the alert page. */
    fun heartSeries(from: Long): List<Point> = synchronized(lock) {
        history.filter { it.t >= from }.groupBy { it.t / 5_000L }.map { (k, pts) ->
            val on = pts.mapNotNull { it.bpm }
            Point(k * 5_000L, if (on.isEmpty()) null else on.average().toInt(), pts.last().contact)
        }
    }

    /** Watching right now: strap packets in the last 10 s, on skin. */
    fun watchingNow(now: Long = System.currentTimeMillis()): Boolean = now - lastHeartAt < 10_000L && lastContact == true
}

/**
 * When the watch fires: Sarah asks out loud, an alarm sounds and the phone shows a full-screen check. He answers
 * ("I'm okay", or taps) and nobody is texted. No answer by the end of the countdown, or "help", and each contact
 * gets a text with what happened, where he is (the phone's GPS) and a link to a live page on his home base.
 */
object SafetyAlarm {
    enum class Phase { Asking, Sending, Sent, Cancelled, PracticeDone }
    data class Send(val name: String, val ok: Boolean?, val detail: String)
    data class Loc(val lat: Double, val lon: Double, val accuracyM: Float?, val at: Long, val address: String? = null) {
        fun mapsLink() = "https://maps.google.com/?q=%.6f,%.6f".format(Locale.US, lat, lon)
    }
    data class Incident(
        val id: String, val event: SafetyEvent, val practice: Boolean, val startedAt: Long, val endsAt: Long,
        val phase: Phase, val sends: List<Send> = emptyList(), val pageUrl: String? = null, val location: Loc? = null,
        val outcome: String? = null, val textedAt: Long? = null, val okAt: Long? = null, val messagePreview: String? = null,
        /** 0.75: Sarah's note on symptoms and health around the alert (screened; null when there's nothing to say). */
        val sarahNote: String? = null
    )
    data class LogEntry(val t: Long, val kind: String, val outcome: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var app: Context
    private val _state = MutableStateFlow<Incident?>(null)
    val state: StateFlow<Incident?> = _state
    private val _log = MutableStateFlow<List<LogEntry>>(emptyList())
    val log: StateFlow<List<LogEntry>> = _log
    private var job: Job? = null
    private var liveJob: Job? = null
    private var ringtone: Ringtone? = null
    private var savedAlarmVolume: Int? = null
    @Volatile private var sarahDoneAt = 0L

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        SafetySettings.load(app)
        _log.value = runCatching {
            val a = JSONArray(prefs().getString("log", "[]"))
            (0 until a.length()).map { a.getJSONObject(it).let { o -> LogEntry(o.getLong("t"), o.getString("kind"), o.getString("outcome")) } }
        }.getOrDefault(emptyList())
        ContextCompat.registerReceiver(app, smsResult, IntentFilter(ACTION_SMS_SENT), ContextCompat.RECEIVER_NOT_EXPORTED)
        if (Build.VERSION.SDK_INT >= 26) app.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, "Safety check", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "A possible fall or dangerous heart rhythm: asks if you're okay before texting your people"
                setSound(null, null); enableVibration(false); lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            })
        SafetyNeeds.logIfChanged(app, "app start")
    }

    /** 0.76.7: the last live page published (a practice run's too), so he can open it and see what his people get. */
    private val _lastPage = MutableStateFlow<String?>(null)
    val lastPage: StateFlow<String?> = _lastPage

    private fun prefs() = app.getSharedPreferences("sarahmonitor_safety_log", Context.MODE_PRIVATE)
    val active: Boolean get() = _state.value?.phase.let { it == Phase.Asking || it == Phase.Sending }

    // ---- start ---------------------------------------------------------------------------------------------

    /** From the watch. Only acts when it's on, he has someone to text, and that kind is switched on. */
    fun detected(e: SafetyEvent) {
        if (!::app.isInitialized) return
        val on = SafetySettings.enabled.value && SafetySettings.contacts.value.isNotEmpty()
        DiagLog.add("safety", "detected", "kind" to e.kind.name, "evidence" to e.evidence, "acting" to on, "busy" to active)
        if (!on) { addLog(e.kind.title, "Detected, but the safety watch is off: nobody was asked or texted"); return }
        if (active) return
        start(e, practice = false)
    }

    /** A full run with nothing sent: shows and says exactly what would happen. */
    fun practice() {
        if (!::app.isInitialized || active) return
        val now = System.currentTimeMillis()
        start(SafetyEvent(SafetyKind.Fall, now, now, SafetyWatch.lastHr, "practice run"), practice = true)
    }

    private fun start(e: SafetyEvent, practice: Boolean) {
        val now = System.currentTimeMillis()
        val secs = SafetySettings.countdownSec.value
        val inc = Incident(token(), e, practice, now, now + secs * 1000L, Phase.Asking)
        _state.value = inc
        DiagLog.add("safety", "asking", "kind" to e.kind.name, "practice" to practice, "seconds" to secs)
        job?.cancel()
        job = scope.launch {
            notifyAsking(inc)
            bringUp()
            launch { fetchLocation()?.let { l -> update { it.copy(location = l) } } }
            // 0.75.1: a practice run publishes a real page too (marked practice), so the link shows in what would be sent.
            launch { publishPage(inc.id)?.let { url -> _lastPage.value = url; update { it.copy(pageUrl = url) } } }
            // 0.75: Sarah's note for whoever helps him; the page picks it up as soon as it's written.
            launch {
                writeNote(e)?.let { n ->
                    if (_state.value?.id == inc.id) update { it.copy(sarahNote = n) }
                    pushPage(inc.id)
                }
            }
            vibrate(true)
            val names = SafetySettings.contacts.value.joinToString(" and ") { it.name }.ifBlank { "your people" }
            val intro = (if (practice) "This is a practice run. " else "") +
                "${SafetySettings.name.value}, are you okay? I picked up ${e.kind.spoken}. Say I'm okay, or tap I'm okay on the screen. " +
                "If I don't hear from you in $secs seconds, I'll text $names with where you are."
            speak(intro)
            listen(inc.endsAt - System.currentTimeMillis())
            var reminded = false
            while (isActive && _state.value?.phase == Phase.Asking) {
                val left = inc.endsAt - System.currentTimeMillis()
                if (left <= 0) break
                if (!reminded && left in 1..16_000L) {
                    reminded = true
                    speak("Texting $names in ${(left / 1000).coerceAtLeast(1)} seconds. Say I'm okay to stop it.")
                    listen(inc.endsAt - System.currentTimeMillis())
                    continue
                }
                // Alarm in bursts with quiet between, so the microphone can hear him answer.
                alarm(true); delay(minOf(3_000L, left)); alarm(false)
                delay(minOf(3_000L, (inc.endsAt - System.currentTimeMillis()).coerceAtLeast(0)))
            }
            if (_state.value?.phase == Phase.Asking) send("no answer")
        }
    }

    // ---- answers -------------------------------------------------------------------------------------------

    /** What he said, while she's asking. True when it was an answer to the safety check. */
    fun heard(text: String, saidAtMs: Long): Boolean {
        if (_state.value?.phase != Phase.Asking) return false
        // Her own prompt leaking into the microphone must never answer for him.
        if (saidAtMs < sarahDoneAt + 400L) { DiagLog.add("safety", "ignored speech during her prompt", "text" to text.take(40)); return false }
        return when (answer(text)) {
            "help" -> { sendNow("he asked for help (voice)"); true }
            "ok" -> { imOk("voice"); true }
            else -> false
        }
    }

    /** "I'm okay": before the texts, nothing is sent and the page is taken down; after, everyone gets an all-clear. */
    fun imOk(how: String) {
        val inc = _state.value ?: return
        when (inc.phase) {
            Phase.Asking -> {
                job?.cancel(); stopSounds(); cancelNotification()
                val outcome = "You said you were okay ($how). Nobody was texted."
                _state.value = inc.copy(phase = if (inc.practice) Phase.PracticeDone else Phase.Cancelled, outcome = outcome, okAt = System.currentTimeMillis())
                DiagLog.add("safety", "cancelled", "kind" to inc.event.kind.name, "how" to how, "practice" to inc.practice)
                addLog(inc.event.kind.title + if (inc.practice) " (practice)" else "", outcome)
                // A practice page stays up (it expires on its own) so he can open it and see what they'd get.
                scope.launch { if (!inc.practice) { deletePage(inc.id); if (_lastPage.value == inc.pageUrl) _lastPage.value = null }; speak("Okay. Glad you're alright. I didn't text anyone.") }
            }
            Phase.Sent -> allClear(how)
            else -> Unit
        }
    }

    fun sendNow(why: String) {
        if (_state.value?.phase != Phase.Asking) return
        job?.cancel()
        job = scope.launch { send(why) }
    }

    /** Close the check on screen (the live page keeps updating after a real alert). */
    fun dismiss() {
        val p = _state.value?.phase ?: return
        if (p == Phase.Cancelled || p == Phase.Sent || p == Phase.PracticeDone) { _state.value = null; cancelNotification() }
    }

    // ---- sending -------------------------------------------------------------------------------------------

    private suspend fun send(why: String) {
        val inc = _state.value ?: return
        stopSounds(); vibrate(false)
        update { it.copy(phase = Phase.Sending) }
        DiagLog.add("safety", "sending", "why" to why, "practice" to inc.practice)
        // A few more seconds for the location and the page link, if they aren't in yet.
        val wantLoc = locationAllowed()
        val wantPage = com.pulsepointlabs.sarahmonitor.home.HomeBase.paired
        withTimeoutOrNull(6_000L) { while ((wantLoc && _state.value?.location == null) || (wantPage && _state.value?.pageUrl == null)) delay(250) }
        val cur = _state.value ?: return
        val text = alertText(cur, why)
        val contacts = SafetySettings.contacts.value
        if (cur.practice) {
            _state.value = cur.copy(phase = Phase.PracticeDone, messagePreview = text,
                outcome = if (contacts.isEmpty()) "Practice: nobody is on your list yet, so this would have gone to no one. Nothing was sent."
                    else "Practice: this would have gone to ${contacts.joinToString(", ") { it.name }}. Nothing was sent.")
            addLog("Practice run", (if (why == "no answer") "Countdown ran out" else "Send help now") + "; nothing was sent")
            cancelNotification()
            speak(if (contacts.isEmpty()) "That was the practice. Nobody's on your list yet, so nothing would have gone out." else "That was the practice. I'd have texted ${contacts.size} ${if (contacts.size == 1) "person" else "people"} just now. Nothing was sent.")
            return
        }
        val sends = contacts.map { c -> Send(c.name, null, "sending") }
        _state.value = cur.copy(phase = Phase.Sent, sends = sends, textedAt = System.currentTimeMillis(), messagePreview = text)
        contacts.forEachIndexed { i, c -> sms(cur.id, i, c, text) }
        addLog(cur.event.kind.title, "Texted ${contacts.joinToString(", ") { it.name }} ($why)")
        notifySent()
        val names = contacts.joinToString(" and ") { it.name }
        speak("I've texted $names with where you are. If you're okay, say I'm okay and I'll tell them.")
        listen(60_000L)
        startLiveUpdates(cur.id)
    }

    private fun allClear(how: String) {
        val inc = _state.value ?: return
        if (inc.okAt != null) return
        val at = System.currentTimeMillis()
        val text = "Update from ${SafetySettings.name.value}'s heart monitor: ${SafetySettings.name.value} checked in at ${clock(at)} and is okay."
        SafetySettings.contacts.value.forEachIndexed { i, c -> sms(inc.id, 100 + i, c, text) }
        _state.value = inc.copy(okAt = at, outcome = "You said you're okay ($how). Everyone got an all-clear text.")
        DiagLog.add("safety", "all clear", "how" to how)
        addLog(inc.event.kind.title, "All-clear sent ($how)")
        scope.launch { pushPage(inc.id); speak("Okay. I've told them you're alright.") }
    }

    /**
     * The text: what happened, that he didn't answer, the street address, the live page, then the map link last
     * (so it's the last thing on screen and one tap away).
     */
    private fun alertText(inc: Incident, why: String): String {
        val n = SafetySettings.name.value
        val e = inc.event
        val l = inc.location
        val within = l?.accuracyM?.let { a -> " (within ${feet(a)} ft)" } ?: ""
        val where = when {
            l?.address != null -> "$n is at ${l.address}$within."
            l != null -> "$n's phone is at the map link below$within."
            else -> "The phone couldn't get a location."
        }
        val answered = if (why.startsWith("he asked") || why.startsWith("he tapped")) "$n asked for help." else "$n didn't answer a spoken check for ${SafetySettings.countdownSec.value} seconds."
        val call = if (l != null) "If you can't reach $n, call 911 and give them this address." else "If you can't reach $n, call 911."
        val live = inc.pageUrl?.let { " Live heart rate and what $n told Sarah: $it" } ?: ""
        val map = l?.let { " Map: ${it.mapsLink()}" } ?: ""
        return "ALERT from $n's heart monitor: ${e.kind.textLine} at ${clock(e.atMs)}. $answered $where This did NOT call 911. $call$live$map"
    }

    /** The intro text, sent by hand from the settings so his people know what a real one looks like. */
    fun sendTest(): String {
        val n = SafetySettings.name.value
        val contacts = SafetySettings.contacts.value
        val head = "Test from $n's Sarah Monitor: you're set up as a safety contact. If $n falls or has a dangerous heart rhythm and doesn't answer, you'll get a text with the street address, a map link and a live page. No action needed."
        // 0.75.1: the test carries a real sample page (marked as a test), so they see the live page they'd get.
        scope.launch {
            val id = token()
            val url = runCatching { com.pulsepointlabs.sarahmonitor.home.HomeBase.putAlert(id, packet(test = true)) }.getOrNull()
            val text = head + (url?.let { " Sample of the live page: $it" } ?: "")
            contacts.forEachIndexed { i, c -> sms("test", 200 + i, c, text) }
            DiagLog.add("safety", "test page", "link" to (url != null))
        }
        val text = head
        addLog("Test text", "Sent to ${contacts.joinToString(", ") { it.name }}")
        DiagLog.add("safety", "test text", "to" to contacts.size)
        return text
    }

    fun smsAllowed(c: Context = app) = ContextCompat.checkSelfPermission(c, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun sms(id: String, idx: Int, c: SafetySettings.Contact, text: String) {
        if (!smsAllowed()) { markSend(id, c.name, false, "not sent: SMS permission is off"); return }
        runCatching {
            val mgr: SmsManager = if (Build.VERSION.SDK_INT >= 31) app.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
            val parts = mgr.divideMessage(text)
            val sent = ArrayList(parts.mapIndexed { p, _ ->
                PendingIntent.getBroadcast(app, (id.hashCode() and 0xFFFF) * 1000 + idx * 10 + p,
                    Intent(ACTION_SMS_SENT).setPackage(app.packageName).putExtra("id", id).putExtra("name", c.name).putExtra("last", p == parts.size - 1),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            })
            mgr.sendMultipartTextMessage(SafetySettings.cleanPhone(c.phone), null, parts, sent, null)
            DiagLog.add("safety", "sms queued", "to" to c.name, "parts" to parts.size)
        }.onFailure { markSend(id, c.name, false, "not sent: ${it.message ?: it.javaClass.simpleName}") }
    }

    private val smsResult = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!intent.getBooleanExtra("last", true)) return
            val ok = resultCode == Activity.RESULT_OK
            val why = when (resultCode) {
                Activity.RESULT_OK -> "sent"
                SmsManager.RESULT_ERROR_NO_SERVICE -> "not sent: no cell service"
                SmsManager.RESULT_ERROR_RADIO_OFF -> "not sent: airplane mode or radio off"
                SmsManager.RESULT_ERROR_NULL_PDU, SmsManager.RESULT_ERROR_GENERIC_FAILURE -> "not sent: the carrier refused it"
                else -> "not sent (code $resultCode)"
            }
            val id = intent.getStringExtra("id").orEmpty(); val name = intent.getStringExtra("name").orEmpty()
            DiagLog.add("safety", "sms result", "to" to name, "result" to why)
            markSend(id, name, ok, why)
            // One retry, 30 s later, for a real alert that didn't go (a dead spot, a radio blip).
            if (!ok && _state.value?.id == id && _state.value?.okAt == null) scope.launch {
                delay(30_000L)
                val inc = _state.value ?: return@launch
                if (inc.id != id || inc.sends.firstOrNull { it.name == name }?.ok == true) return@launch
                SafetySettings.contacts.value.firstOrNull { it.name == name }?.let { c -> inc.messagePreview?.let { sms(id, 50 + name.hashCode() % 40, c, it) } }
            }
        }
    }

    private fun markSend(id: String, name: String, ok: Boolean, detail: String) {
        val inc = _state.value ?: return
        if (inc.id != id) return
        _state.value = inc.copy(sends = inc.sends.map { if (it.name == name) it.copy(ok = ok, detail = detail) else it })
    }

    // ---- the live page on the home base ---------------------------------------------------------------------

    private suspend fun publishPage(id: String): String? = runCatching {
        com.pulsepointlabs.sarahmonitor.home.HomeBase.putAlert(id, packet())
    }.onFailure { DiagLog.add("safety", "page not published", "why" to it.message?.take(100)) }.getOrNull()

    private suspend fun pushPage(id: String) { runCatching { com.pulsepointlabs.sarahmonitor.home.HomeBase.putAlert(id, packet()) } }
    private suspend fun deletePage(id: String) { runCatching { com.pulsepointlabs.sarahmonitor.home.HomeBase.deleteAlert(id) } }

    private fun startLiveUpdates(id: String) {
        liveJob?.cancel()
        liveJob = scope.launch {
            val until = System.currentTimeMillis() + 2 * 3_600_000L
            var n = 0
            while (isActive && System.currentTimeMillis() < until && _state.value.let { it == null || it.id == id }) {
                delay(20_000L)
                if (n++ % 3 == 0) fetchLocation()?.let { l -> if (_state.value?.id == id) update { it.copy(location = l) } else lastLoc = l }
                pushPage(id)
            }
        }
    }

    @Volatile private var lastLoc: Loc? = null

    /**
     * What the page may show, built here so nothing else can leak: what was detected, the location, the heart rate
     * and strap status (15 minutes before through now), posture and movement words, and symptom labels from what he
     * said to Sarah in the 3 hours before. Never a session, a note, a marker, pelvic or other sensor data, or his words.
     */
    private fun packet(test: Boolean = false): JSONObject {
        val inc = if (test) null else _state.value
        val e = inc?.event
        val now = System.currentTimeMillis()
        val from = (e?.atMs ?: now) - 15 * 60_000L
        val loc = inc?.location ?: lastLoc
        val status = when {
            test || inc?.practice == true -> "practice"
            inc == null -> "ended"
            inc.okAt != null -> "ok"
            inc.phase == Phase.Asking -> "asking"
            else -> "texted"
        }
        val symptoms = runCatching {
            SymptomWords.forAlert(com.pulsepointlabs.sarahmonitor.response.SarahMemory.between((e?.atMs ?: now) - 3 * 3_600_000L, now).filter { it.who == "ben" }.map { it.t to it.text })
        }.getOrDefault(emptyList())
        return JSONObject()
            .put("name", SafetySettings.name.value)
            .put("kind", e?.kind?.title ?: if (test) "Test of the safety alert" else "Safety alert")
            .put("evidence", e?.evidence ?: "")
            .put("detectedAt", e?.atMs ?: now)
            .put("status", status)
            .put("countdownEndsAt", inc?.endsAt ?: JSONObject.NULL)
            .put("textedAt", inc?.textedAt ?: JSONObject.NULL)
            .put("okAt", inc?.okAt ?: JSONObject.NULL)
            .put("location", loc?.let { JSONObject().put("lat", it.lat).put("lon", it.lon).put("accuracyFt", it.accuracyM?.let { a -> feet(a) } ?: JSONObject.NULL).put("at", it.at).put("maps", it.mapsLink()).put("address", it.address ?: JSONObject.NULL) } ?: JSONObject.NULL)
            .put("now", JSONObject().put("hr", SafetyWatch.lastHr?.takeIf { SafetyWatch.lastContact == true } ?: JSONObject.NULL)
                .put("strapOn", SafetyWatch.lastContact == true).put("at", SafetyWatch.lastHeartAt.takeIf { it > 0 } ?: JSONObject.NULL)
                .put("posture", SafetyWatch.lastPosture ?: JSONObject.NULL).put("movement", SafetyWatch.lastActivity ?: JSONObject.NULL))
            .put("hr", JSONArray(SafetyWatch.heartSeries(from).map { JSONArray().put(it.t).put(it.bpm ?: JSONObject.NULL) }))
            .put("symptoms", JSONArray(symptoms.map { (t, labels) -> JSONObject().put("t", t).put("labels", JSONArray(labels)) }))
            .put("sarahNote", inc?.sarahNote?.let { SafetyNote.accept(it) } ?: JSONObject.NULL)
            .put("updatedAt", now)
    }

    // ---- location ------------------------------------------------------------------------------------------

    fun locationAllowed(c: Context = app) = ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    fun backgroundLocationAllowed(c: Context = app) = Build.VERSION.SDK_INT < 29 ||
        ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private suspend fun fetchLocation(): Loc? {
        if (!locationAllowed()) return null
        val lm = app.getSystemService(LocationManager::class.java) ?: return null
        val fresh = withTimeoutOrNull(12_000L) {
            val providers = listOf("fused", LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
            for (p in providers) {
                val l = if (Build.VERSION.SDK_INT >= 30) suspendCancellableCoroutine<Location?> { cont ->
                    val cancel = android.os.CancellationSignal()
                    cont.invokeOnCancellation { cancel.cancel() }
                    runCatching { lm.getCurrentLocation(p, cancel, ContextCompat.getMainExecutor(app)) { cont.resume(it) } }.onFailure { cont.resume(null) }
                } else null
                if (l != null) return@withTimeoutOrNull l
            }
            null
        }
        val best = fresh ?: listOf("fused", LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
            ?.takeIf { System.currentTimeMillis() - it.time < 30 * 60_000L }
        DiagLog.add("safety", "location", "got" to (best != null), "fresh" to (fresh != null), "accuracyM" to best?.accuracy)
        val loc = best?.let { Loc(it.latitude, it.longitude, if (it.hasAccuracy()) it.accuracy else null, it.time) } ?: return null
        // 0.75: the street address, so the text says where he is in words (the map link still goes last).
        val withAddress = loc.copy(address = streetAddress(loc.lat, loc.lon) ?: lastLoc?.takeIf { near(it, loc) }?.address)
        lastLoc = withAddress
        return withAddress
    }

    private fun near(a: Loc, b: Loc) = kotlin.math.abs(a.lat - b.lat) < 0.0003 && kotlin.math.abs(a.lon - b.lon) < 0.0003

    /** "123 Main St, Kilmarnock, VA 22482" from the phone's geocoder, or null (no network, nothing found, 5 s). */
    private suspend fun streetAddress(lat: Double, lon: Double): String? = withTimeoutOrNull(5_000L) {
        runCatching {
            if (!android.location.Geocoder.isPresent()) return@runCatching null
            val g = android.location.Geocoder(app, Locale.US)
            val a: android.location.Address? = if (Build.VERSION.SDK_INT >= 33) suspendCancellableCoroutine { cont ->
                g.getFromLocation(lat, lon, 1, object : android.location.Geocoder.GeocodeListener {
                    override fun onGeocode(list: MutableList<android.location.Address>) { if (cont.isActive) cont.resume(list.firstOrNull()) }
                    override fun onError(msg: String?) { if (cont.isActive) cont.resume(null) }
                })
            } else kotlinx.coroutines.withContext(Dispatchers.IO) { @Suppress("DEPRECATION") g.getFromLocation(lat, lon, 1)?.firstOrNull() }
            a?.getAddressLine(0)?.removeSuffix(", USA")?.removeSuffix(", United States")?.trim()?.ifBlank { null }
        }.getOrNull()
    }.also { DiagLog.add("safety", "address", "got" to (it != null)) }

    /**
     * Sarah's note: what he told her about symptoms and his health from 3 hours before the alert until now, screened
     * by [SafetyNote] before and after Claude writes it. Null when there's nothing health-related or no key.
     */
    private suspend fun writeNote(e: SafetyEvent): String? = runCatching {
        val now = System.currentTimeMillis()
        val said = com.pulsepointlabs.sarahmonitor.response.SarahMemory.between(e.atMs - 3 * 3_600_000L, now).filter { it.who == "ben" }.map { it.t to it.text }
        val picked = SafetyNote.candidates(said)
        if (picked.isEmpty()) return@runCatching null
        val prompt = SafetyNote.prompt(SafetySettings.name.value, e.kind.title, ::clock, picked)
        // 0.76.7: the home base writes it (the Anthropic key lives on the PC; the phone has none, so every note
        // before this came back empty: Dec 17 12:29 AM practice, "written=false"). The phone tries only if the PC can't.
        val pc = runCatching { com.pulsepointlabs.sarahmonitor.home.HomeBase.plainText(SafetyNote.SYSTEM, prompt, 400) }
        val out = pc.getOrNull() ?: com.pulsepointlabs.sarahmonitor.core.ClaudeText.ask(SafetyNote.SYSTEM, prompt, maxTokens = 400)
        val why = when {
            out == null -> "no reply (home base: ${pc.exceptionOrNull()?.message?.take(60) ?: "none"}; phone: ${com.pulsepointlabs.sarahmonitor.core.ClaudeText.lastProblem})"
            SafetyNote.accept(out) == null -> "written but screened out"
            else -> null
        }
        SafetyNote.accept(out).also { DiagLog.add("safety", "note", "lines" to picked.size, "written" to (it != null), "by" to if (pc.getOrNull() != null) "home base" else "phone", "problem" to why) }
    }.getOrNull()

    // ---- sound, voice, notification ----------------------------------------------------------------------

    private suspend fun speak(text: String) {
        runCatching { com.pulsepointlabs.sarahmonitor.core.MonitorHub.audio.say(text, urgent = true, maxWaitMs = 4_000L) }
        sarahDoneAt = System.currentTimeMillis()
    }

    private fun listen(ms: Long) { if (ms > 0) runCatching { com.pulsepointlabs.sarahmonitor.core.MonitorHub.handsFree.listenForSafety(ms) } }

    private fun alarm(on: Boolean) {
        runCatching {
            if (on) {
                val am = app.getSystemService(AudioManager::class.java)
                if (savedAlarmVolume == null && am != null) {
                    savedAlarmVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
                    am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
                }
                val r = ringtone ?: RingtoneManager.getRingtone(app, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
                    ?.also { it.audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build() }
                ringtone = r
                r?.play()
            } else ringtone?.stop()
        }
    }

    private fun stopSounds() {
        alarm(false); ringtone = null
        runCatching { savedAlarmVolume?.let { app.getSystemService(AudioManager::class.java)?.setStreamVolume(AudioManager.STREAM_ALARM, it, 0) } }
        savedAlarmVolume = null
        vibrate(false)
    }

    private fun vibrate(on: Boolean) {
        runCatching {
            val v = app.getSystemService(Vibrator::class.java) ?: return
            if (!on) { v.cancel(); return }
            val pattern = longArrayOf(0, 600, 400, 600, 400, 1200, 800)
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createWaveform(pattern, 0)) else @Suppress("DEPRECATION") v.vibrate(pattern, 0)
        }
    }

    /**
     * 0.76.7: the check comes up on screen by itself. The full-screen notification alone depends on a permission
     * Android can take back (he kept having to turn it on again), and the check was hidden while the app sat in
     * picture-in-picture. With "Appear on top" allowed, Android lets the app open its screen from the background.
     */
    private fun bringUp() {
        runCatching {
            app.startActivity(Intent(app, MainActivity::class.java).setAction(ACTION_SHOW)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }.onFailure { DiagLog.add("safety", "check not brought up", "why" to (it.message?.take(80) ?: it.javaClass.simpleName)) }
    }

    private fun openIntent(): PendingIntent = PendingIntent.getActivity(app, 7100,
        Intent(app, MainActivity::class.java).setAction(ACTION_SHOW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun action(a: String, code: Int): PendingIntent = PendingIntent.getBroadcast(app, code,
        Intent(app, SafetyActionReceiver::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun notifyAsking(inc: Incident) = runCatching {
        val n = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_monitor)
            .setContentTitle(if (inc.practice) "Practice: are you okay?" else "Are you okay?")
            .setContentText("${inc.event.kind.title}. Texting your people when the countdown ends.")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setWhen(inc.endsAt).setUsesChronometer(true).setChronometerCountDown(true)
            .setContentIntent(openIntent())
            .setFullScreenIntent(openIntent(), true)
            .addAction(0, "I'm okay", action(ACTION_OK, 7101))
            .addAction(0, "Send help now", action(ACTION_SEND, 7102))
            .build()
        app.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, n)
    }

    private fun notifySent() = runCatching {
        val n = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_monitor)
            .setContentTitle("Your safety contacts were texted")
            .setContentText("Tap \"I'm okay\" to send them an all-clear.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(openIntent())
            .addAction(0, "I'm okay", action(ACTION_OK, 7101))
            .build()
        app.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, n)
    }

    private fun cancelNotification() { runCatching { app.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) } }

    // ---- helpers -------------------------------------------------------------------------------------------

    private inline fun update(f: (Incident) -> Incident) { _state.value?.let { _state.value = f(it) } }

    private fun addLog(kind: String, outcome: String) {
        val list = (listOf(LogEntry(System.currentTimeMillis(), kind, outcome)) + _log.value).take(30)
        _log.value = list
        runCatching { prefs().edit().putString("log", JSONArray(list.map { JSONObject().put("t", it.t).put("kind", it.kind).put("outcome", it.outcome) }).toString()).apply() }
    }

    /** 128 random bits, URL-safe: the page link can't be guessed. */
    private fun token(): String {
        val b = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return android.util.Base64.encodeToString(b, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)
    }

    private fun clock(ms: Long) = SimpleDateFormat("h:mm a", Locale.US).format(Date(ms))
    private fun feet(m: Float) = Math.round(m * 3.28084f / 10f) * 10

    private val DONT = Regex(" (?:don't|dont|do not) (?:text|send|call|tell) ")
    private val HELP = Regex(" (?:help|send it|send them|send now|text them|call (?:them|someone|911)|not okay|not ok|not fine|not alright|i'm hurt|i am hurt|can't get up|cannot get up) ")
    /**
     * 0.76.7: only him saying he's okay counts. A bare "okay", "ok" or "fine" used to cancel the check, so a line in
     * the movie he's watching, or anyone in the room, could call off a real alert.
     */
    private val OK = Regex(" (?:i'm okay|i am okay|i'm ok|i am ok|im ok|im okay|i'm fine|i am fine|im fine|i'm good|im good|i'm alright|i'm all right|im alright|i am alright|false alarm|cancel the alert|cancel it|don't text|don't send|do not text|do not send|i'm here) ")

    /** Answer words, for tests. Pure. */
    fun answer(text: String): String? {
        // Digits stay: "call 911" lost its 911 here before 0.76.7 and never asked for help.
        val t = " " + text.lowercase().replace('’', '\'').replace(Regex("[^a-z0-9' ]"), " ").replace(Regex("\\s+"), " ").trim() + " "
        // "Don't text them" holds "text them": the don't comes first, or it would send the very texts he's stopping.
        return when { DONT.containsMatchIn(t) -> "ok"; HELP.containsMatchIn(t) -> "help"; OK.containsMatchIn(t) -> "ok"; else -> null }
    }

    const val CHANNEL = "safety_check"
    const val NOTIFICATION_ID = 7100
    const val ACTION_SHOW = "com.pulsepointlabs.sarahmonitor.SAFETY_SHOW"
    const val ACTION_OK = "com.pulsepointlabs.sarahmonitor.SAFETY_OK"
    const val ACTION_SEND = "com.pulsepointlabs.sarahmonitor.SAFETY_SEND"
    private const val ACTION_SMS_SENT = "com.pulsepointlabs.sarahmonitor.SAFETY_SMS_SENT"
}

/** The notification's buttons. */
class SafetyActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        SafetyAlarm.init(context)
        when (intent.action) {
            SafetyAlarm.ACTION_OK -> SafetyAlarm.imOk("notification button")
            SafetyAlarm.ACTION_SEND -> SafetyAlarm.sendNow("he tapped Send help now")
        }
    }
}


/**
 * 0.76.6: a run of the same near-miss (Dec 16, 16:06: "chaotic: strap still counted 20 good beats" every second for
 * minutes) goes in the problem log once, then again at most every 30 s with how many were folded in. A different
 * kind or reason is logged at once. Pure; unit-tested.
 */
class NearMissLog(private val everyMs: Long = 30_000L) {
    private var lastKey: String? = null
    private var lastAt = 0L
    private var folded = 0

    /** What to log for this near-miss, or null to fold it into the last line. Second: how many were folded since. */
    fun offer(t: Long, what: String): Pair<String, Int?>? {
        val key = what.substringAfter(' ').substringBefore(':')
        if (key == lastKey && t - lastAt < everyMs) { folded++; return null }
        val more = folded.takeIf { it > 0 && key == lastKey }
        lastKey = key; lastAt = t; folded = 0
        return what to more
    }
}
