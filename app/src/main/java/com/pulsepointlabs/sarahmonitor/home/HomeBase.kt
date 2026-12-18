package com.pulsepointlabs.sarahmonitor.home

import android.content.Context
import android.content.SharedPreferences
import com.pulsepointlabs.sarahmonitor.response.ResponseSettings
import com.pulsepointlabs.sarahmonitor.response.SarahMemory
import com.pulsepointlabs.sarahmonitor.session.SessionCategory
import com.pulsepointlabs.sarahmonitor.session.SessionDatabase
import com.pulsepointlabs.sarahmonitor.session.SessionEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The home base (Ben's PC, reached over Tailscale) keeps every session for good, Sarah's whole memory and her brain.
 * The phone records exactly as before: capture never waits on the network. After a session ends, on app start and
 * every half hour, finished sessions go over (only what changed), along with the conversation, health records and any
 * crash log. Sarah's chat replies go to the PC first and fall straight back to the phone's own call if it can't be
 * reached.
 */
object HomeBase {
    private lateinit var app: Context
    private var prefs: SharedPreferences? = null
    private lateinit var scope: CoroutineScope
    private val mutex = Mutex()

    /** "your-pc.your-tailnet.ts.net:8459" style; null until paired. */
    val host = MutableStateFlow<String?>(null)
    /** Plain-words status for Settings. */
    val status = MutableStateFlow("Not paired yet")
    val syncing = MutableStateFlow(false)
    /** Sarah's chat replies are worked out on the PC (falls back to the phone when it can't be reached). */
    val brainOn = MutableStateFlow(true)
    /** Session id -> revision the PC has acknowledged (drives the "home" mark in Sessions). */
    val acked = MutableStateFlow<Map<String, Int>>(emptyMap())
    val lastSyncAt = MutableStateFlow<Long?>(null)
    /** Whether the last chat reply came from the PC (shown in Settings). */
    val lastBrain = MutableStateFlow<String?>(null)

    private var token: String? = null
    /** https normally (Tailscale serve); http only when the address was given that way (the emulator reaching the PC as 10.0.2.2). */
    private var scheme = "https"
    val paired: Boolean get() = token != null && host.value != null

    private val http = OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).writeTimeout(180, TimeUnit.SECONDS).build()
    private val quick = http.newBuilder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
    private val JSON = "application/json; charset=utf-8".toMediaType()
    private val BYTES = "application/octet-stream".toMediaType()
    private val JPEG = "image/jpeg".toMediaType()
    /** Photos and the restore: big transfers over a slow link get longer. */
    private val slow = http.newBuilder().readTimeout(180, TimeUnit.SECONDS).build()
    private const val RESTORED = "restored_062"
    /** 0.71.1: the readings came back from the PC, so this phone's copy is whole and may replace the PC's. */
    private const val RESTORED_RECORDS = "restored_records"

    @Synchronized
    fun load(c: Context, appScope: CoroutineScope) {
        if (prefs != null) return
        app = c.applicationContext
        scope = appScope
        val p = app.getSharedPreferences("sarahmonitor_home", Context.MODE_PRIVATE)
        prefs = p
        host.value = p.getString("host", null)
        token = p.getString("token", null)
        scheme = p.getString("scheme", "https") ?: "https"
        // 0.75: always on (no switch); she falls back to the phone by herself when the PC can't be reached.
        brainOn.value = true
        lastSyncAt.value = p.getLong("last_sync", 0L).takeIf { it > 0 }
        acked.value = p.all.filterKeys { it.startsWith("rev_") }.mapNotNull { (k, v) -> (v as? Int)?.let { k.removePrefix("rev_") to it } }.toMap()
        if (paired) status.value = "Checked in"
        scope.launch {
            delay(20_000L) // let the app settle first
            while (true) { runCatching { syncNow("regular") }; delay(30 * 60_000L) }
        }
    }

    fun setBrainOn(v: Boolean) { brainOn.value = v; prefs?.edit()?.putBoolean("brain", v)?.apply() }

    private fun base() = "$scheme://" + host.value

    /** From the link on the home base page: sarahmonitor://pair?host=...&code=... Returns an error, or null when paired. */
    suspend fun pair(newHost: String, code: String): String? = withContext(Dispatchers.IO) {
        val sch = if (newHost.trim().startsWith("http://")) "http" else "https"
        val h = newHost.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')
        if (!Regex("^[A-Za-z0-9.-]+(:\\d{1,5})?$").matches(h)) return@withContext "That isn't a home base address."
        val body = JSONObject().put("code", code).put("name", android.os.Build.MODEL ?: "Phone")
        ResponseSettings.apiKey.value.takeIf { it.isNotBlank() }?.let { body.put("anthropicKey", it) }
        val r = runCatching {
            http.newCall(Request.Builder().url("$sch://$h/v1/pair").post(body.toString().toRequestBody(JSON)).build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return@use runCatching { JSONObject(text).optString("error") }.getOrNull()?.ifBlank { null } ?: "The home base said no (${resp.code})."
                val o = JSONObject(text)
                token = o.getString("token"); host.value = h; scheme = sch
                prefs?.edit()?.putString("host", h)?.putString("scheme", sch)?.putString("token", token)?.putString("key_hash", keyHash())?.apply()
                null
            }
        }.getOrElse { "Couldn't reach $h: is Tailscale on? (${it.message?.take(60)})" }
        if (r == null) { status.value = "Paired. Sending now…"; kick("paired") } else status.value = r
        r
    }

    fun unpair() {
        token = null; host.value = null
        prefs?.edit()?.remove("token")?.remove("host")?.apply()
        status.value = "Not paired yet"
    }

    /** Sync soon (after a session ends, on pairing, from the button). */
    fun kick(reason: String) { if (::scope.isInitialized) scope.launch { runCatching { syncNow(reason) } } }

    /** A session deleted on the phone: the PC moves its copy to trash (never erases it). */
    fun deleted(id: String) {
        val p = prefs ?: return
        p.edit().putStringSet("deletes", (p.getStringSet("deletes", emptySet()).orEmpty() + id)).remove("rev_$id").remove("fp_$id").apply()
        acked.value = acked.value - id
        kick("deleted")
    }

    /** Sends everything not already there (sessions oldest first, then conversation, records, crash log). */
    suspend fun syncNow(reason: String, everything: Boolean = false) = mutex.withLock {
        if (!paired) return@withLock
        withContext(Dispatchers.IO) {
            syncing.value = true
            try {
                val ping = runCatching { get("/v1/ping", quick) }.getOrNull()
                if (ping == null) { status.value = "Home base not reachable right now (is Tailscale on?). It'll catch up later."; return@withContext }
                val p = prefs!!
                // Deletions first.
                p.getStringSet("deletes", emptySet()).orEmpty().forEach { id ->
                    if (runCatching { call(Request.Builder().url(base() + "/v1/sessions/$id").delete()) }.isSuccess)
                        p.edit().putStringSet("deletes", p.getStringSet("deletes", emptySet()).orEmpty() - id).apply()
                }
                // Key changed on the phone: the PC gets the new one.
                if (keyHash() != p.getString("key_hash", null) && ResponseSettings.apiKey.value.isNotBlank()) {
                    runCatching { post("/v1/key", JSONObject().put("key", ResponseSettings.apiKey.value)) }.onSuccess { p.edit().putString("key_hash", keyHash()).apply() }
                }
                val dao = SessionDatabase.get(app).dao()
                val sessions = dao.allSessions().filter { it.endTimeMs != null }.sortedBy { it.startTimeMs }
                var sent = 0; var failed = 0
                for (s in sessions) {
                    val markers = dao.getMarkers(s.id); val events = dao.getSensorEvents(s.id)
                    val fp = HomeBundle.fingerprint(s, markers, events)
                    if (!everything && p.getString("fp_${s.id}", null) == fp && acked.value.containsKey(s.id)) continue
                    status.value = "Sending ${s.title.ifBlank { "a session" }}…"
                    val ok = runCatching { sendSession(s, fp) }.onFailure { failed++ }.getOrDefault(false)
                    if (ok) sent++
                }
                // A fresh install gets back what the PC kept before it sends anything of its own.
                // 0.71.1 (audit finding 4): each kind comes back on its own, and what didn't is said plainly instead of
                // "up to date". One photo that wouldn't download used to stop the chat history from ever coming back.
                val notBack = if (!p.getBoolean(RESTORED, false)) restore(p) else emptyList()
                if (!p.getBoolean(RESTORED, false) && notBack.isEmpty()) p.edit().putBoolean(RESTORED, true).apply()
                pushMemory()
                pushRecords()
                pushPhotos()
                pushStrap()
                pushCrash()
                pushExitTraces()
                pushVoiceLogNow()
                lastSyncAt.value = System.currentTimeMillis(); p.edit().putLong("last_sync", lastSyncAt.value!!).apply()
                status.value = when {
                    notBack.isNotEmpty() -> "Not back from the home base yet: ${notBack.joinToString(", ")}. Trying again next sync."
                    failed > 0 -> "$failed session${if (failed == 1) "" else "s"} didn't go; trying again later."
                    sent > 0 -> "Sent $sent session${if (sent == 1) "" else "s"} to the home base."
                    else -> "Up to date with the home base."
                }
            } finally { syncing.value = false }
        }
    }

    private suspend fun sendSession(s: SessionEntity, fp: String): Boolean {
        val dir = File(app.cacheDir, "homesync/${s.id}").apply { deleteRecursively(); mkdirs() }
        try {
            val dao = SessionDatabase.get(app).dao()
            val manifest = HomeBundle.build(dao, s, dir, SessionCategory.of(s.category)?.label, appVersion())
            val need = JSONObject(post("/v1/sessions/${s.id}/need", manifest)).optJSONArray("need") ?: JSONArray()
            for (i in 0 until need.length()) {
                val name = need.getString(i)
                val f = File(dir, name)
                val sha = HomeBundle.sha256(f)
                call(Request.Builder().url(base() + "/v1/sessions/${s.id}/files/$name").header("X-Sha256", sha).put(f.asRequestBody(BYTES)))
            }
            val ack = JSONObject(post("/v1/sessions/${s.id}/commit", manifest))
            if (!ack.optBoolean("ack")) return false
            val rev = ack.optInt("revision")
            prefs?.edit()?.putString("fp_${s.id}", fp)?.putInt("rev_${s.id}", rev)?.apply()
            acked.value = acked.value + (s.id to rev)
            return true
        } finally { dir.deleteRecursively() }
    }

    /** One conversation line as the PC keeps it (the wire format of /v1/memory). */
    internal fun memoryJson(l: SarahMemory.Line): JSONObject = JSONObject().put("t", l.t).put("who", l.who).put("text", l.forSarah()).put("tag", l.tag ?: "")
        .apply {
            // 0.71.1 (audit finding 5): what a restore needs to put the line back as it was. "text" stays the readable
            // form the PC's Sarah reads; "said" is his own words under a photo label.
            if (l.photos.isNotEmpty()) { put("photos", JSONArray(l.photos)); put("said", l.text) }
            l.via?.let { put("via", it) }
            l.replyTo?.let { put("replyTo", it) }
            l.vitals?.let { put("vitals", it.toJson()) }
        }

    /** A line the PC sent back on restore. */
    internal fun memoryLine(o: JSONObject): SarahMemory.Line {
        val photos = o.optJSONArray("photos")?.let { ph -> (0 until ph.length()).map { ph.getString(it) } } ?: emptyList()
        // Older lines on the PC carry the photo label in their text; take it off so it isn't doubled.
        val text = if (o.has("said")) o.getString("said") else if (photos.isNotEmpty()) o.getString("text").replace(PHOTO_LABEL, "") else o.getString("text")
        return SarahMemory.Line(o.getLong("t"), o.getString("who"), text, o.optString("tag").ifBlank { null }, photos,
            via = o.optString("via").ifBlank { null }, replyTo = o.optLong("replyTo", 0L).takeIf { it > 0 },
            vitals = com.pulsepointlabs.sarahmonitor.response.MomentVitals.fromJson(o.optJSONObject("vitals")))
    }
    private val PHOTO_LABEL = Regex("^\\[Sent you [^\\]]*\\] ?")

    private fun pushMemory() {
        val p = prefs ?: return
        var since = p.getLong("memory_t", 0L)
        while (true) {
            val lines = SarahMemory.between(since + 1, Long.MAX_VALUE).take(400)
            if (lines.isEmpty()) return
            val a = JSONArray(lines.map(::memoryJson))
            post("/v1/memory", JSONObject().put("lines", a))
            since = lines.last().t
            p.edit().putLong("memory_t", since).apply()
        }
    }

    private fun pushRecords() {
        val p = prefs ?: return
        // 0.76.2: the scale's full measurements (body water, bone, muscle, BMR…) reach the home base from VeSync's own
        // history; the phone takes them onto the weigh-ins it already has, before sending its copy back.
        if (System.currentTimeMillis() - p.getLong("body_fill_t", 0L) > 15 * 60_000L) runCatching {
            val body = com.pulsepointlabs.sarahmonitor.core.MonitorHub.body
            val kept = JSONObject(get("/v1/records/body_readings.json")).optJSONArray("items") ?: JSONArray()
            body.fillFromJson(kept)
            // Weigh-ins from before anything on the phone (VeSync's history from before Health Connect had them) are
            // added; newer ones aren't, so a reading he deleted on the phone stays deleted.
            val oldest = body.items.value.firstOrNull()?.timestampMs ?: Long.MAX_VALUE
            body.mergeJson(JSONArray((0 until kept.length()).map { kept.getJSONObject(it) }.filter { it.optLong("t") < oldest - 600_000L }))
            p.edit().putLong("body_fill_t", System.currentTimeMillis()).apply()
        }
        for (name in listOf("bp_readings.json", "glucose_readings.json", "body_readings.json", "spo2_readings.json",
            com.pulsepointlabs.sarahmonitor.response.SarahNotebook.FILE, com.pulsepointlabs.sarahmonitor.response.AnatomyLog.FILE,
            com.pulsepointlabs.sarahmonitor.response.PhotoInfo.FILE)) {
            val f = File(app.filesDir, name).takeIf { it.exists() } ?: continue
            val sha = HomeBundle.sha256(f)
            if (p.getString("rec_$name", null) == sha) continue
            // 0.71.1: the phone's copy may replace the PC's only once it got the PC's copy back (else the PC merges).
            val replace = if (p.getBoolean(RESTORED_RECORDS, false) || p.getBoolean(RESTORED, false)) "?replace=1" else ""
            runCatching { call(Request.Builder().url(base() + "/v1/records/$name$replace").put(f.asRequestBody(JSON))) }
                .onSuccess { p.edit().putString("rec_$name", sha).apply() }
        }
    }

    /** 0.62: Sarah's photos, each sent once, so a reinstall or a new phone gets them back. */
    private fun pushPhotos() {
        val p = prefs ?: return
        val sent = p.getStringSet("photos_sent", emptySet()).orEmpty().toMutableSet()
        val files = com.pulsepointlabs.sarahmonitor.response.SarahPhotos.dir(app).listFiles { f -> f.name.endsWith(".jpg") }?.sortedBy { it.name } ?: return
        for (f in files) {
            if (f.name in sent) continue
            if (runCatching { call(Request.Builder().url(base() + "/v1/photos/${f.name}").put(f.asRequestBody(JPEG)), slow) }.isFailure) break
            sent += f.name
            p.edit().putStringSet("photos_sent", HashSet(sent)).apply()
        }
    }

    /**
     * 0.62: once per install, before sending anything: what the PC kept comes back to the phone. Records are merged
     * (nothing on the phone is replaced), photos this phone doesn't have are downloaded, and the last 90 days of
     * conversation are put back. Throws if any part fails, so it's tried again on the next sync.
     */
    /** What didn't come back, in his words; empty when everything did. Each kind is tried on its own and remembered once back. */
    private fun restore(p: android.content.SharedPreferences): List<String> {
        status.value = "Getting your records and photos back from the home base…"
        fun items(name: String) = JSONObject(get("/v1/records/$name")).optJSONArray("items") ?: JSONArray()
        val notBack = mutableListOf<String>()
        fun part(key: String, label: String, block: () -> Unit) {
            if (p.getBoolean("restored_$key", false)) return
            runCatching(block).onSuccess { p.edit().putBoolean("restored_$key", true).apply() }
                .onFailure { notBack += label; com.pulsepointlabs.sarahmonitor.core.DiagLog.add("home base", "restore didn't finish", "what" to label, "why" to (it.message ?: it.javaClass.simpleName).take(120)) }
        }
        part("bp", "blood pressure") { com.pulsepointlabs.sarahmonitor.core.MonitorHub.bp.mergeJson(items("bp_readings.json")) }
        part("glucose", "glucose") { com.pulsepointlabs.sarahmonitor.core.MonitorHub.glucose.mergeJson(items("glucose_readings.json")) }
        part("body", "weight") { com.pulsepointlabs.sarahmonitor.core.MonitorHub.body.mergeJson(items("body_readings.json")) }
        part("spo2", "oxygen") { com.pulsepointlabs.sarahmonitor.core.MonitorHub.spo2.mergeJson(items("spo2_readings.json")) }
        part("notebook", "Sarah's notebook") { com.pulsepointlabs.sarahmonitor.response.SarahNotebook.mergeFromHome(items(com.pulsepointlabs.sarahmonitor.response.SarahNotebook.FILE)) }
        part("anatomy", "head-to-toe findings") { com.pulsepointlabs.sarahmonitor.response.AnatomyLog.mergeFromHome(items(com.pulsepointlabs.sarahmonitor.response.AnatomyLog.FILE)) }
        part("photo_info", "photo details") { com.pulsepointlabs.sarahmonitor.response.PhotoInfo.mergeFromHome(items(com.pulsepointlabs.sarahmonitor.response.PhotoInfo.FILE)) }
        if (listOf("bp", "glucose", "body", "spo2").all { p.getBoolean("restored_$it", false) }) p.edit().putBoolean(RESTORED_RECORDS, true).apply()
        part("chat", "chat history") {
            val from = System.currentTimeMillis() - 90 * 86_400_000L
            val a = JSONObject(get("/v1/memory?from=$from", slow)).optJSONArray("lines") ?: JSONArray()
            com.pulsepointlabs.sarahmonitor.response.SarahMemory.restore((0 until a.length()).map { memoryLine(a.getJSONObject(it)) })
        }
        part("photos", "photos") {
            val dir = com.pulsepointlabs.sarahmonitor.response.SarahPhotos.dir(app)
            val names = JSONObject(get("/v1/photos")).optJSONArray("names") ?: JSONArray()
            val sent = p.getStringSet("photos_sent", emptySet()).orEmpty().toMutableSet()
            var missed = 0
            for (i in 0 until names.length()) {
                val name = names.getString(i)
                if (!Regex("^[0-9]{10,16}-[A-Za-z0-9]{1,12}\\.jpg$").matches(name)) continue
                val f = File(dir, name)
                // One photo that won't come down doesn't stop the rest.
                if (!f.exists() && runCatching { download(name, f) }.isFailure) { missed++; continue }
                sent += name
            }
            p.edit().putStringSet("photos_sent", HashSet(sent)).apply()
            if (missed > 0) error("$missed photo${if (missed == 1) "" else "s"} didn't download")
        }
        return notBack
    }

    /** 0.54: the strap log, a file a day, each sent again whenever it has grown. */
    private fun pushStrap(recentOnly: Boolean = false) {
        val p = prefs ?: return
        val files = com.pulsepointlabs.sarahmonitor.core.StrapLog.folder()?.listFiles { f -> f.name.endsWith(".csv") }?.sortedBy { it.name } ?: return
        for (f in if (recentOnly) files.takeLast(2) else files) {
            val sha = HomeBundle.sha256(f)
            if (p.getString("strap_${f.name}", null) == sha) continue
            runCatching { call(Request.Builder().url(base() + "/v1/strap/${f.name.removeSuffix(".csv")}").put(f.asRequestBody(BYTES))) }
                .onSuccess { p.edit().putString("strap_${f.name}", sha).apply() }
        }
    }

    /** 0.63.4: Sarah's reply log (every spoken note answered or not, and why) copied to the PC's logs. */
    fun pushReplyLog() {
        if (!paired || !::scope.isInitialized) return
        scope.launch(Dispatchers.IO) {
            val text = com.pulsepointlabs.sarahmonitor.response.ReplyLog.text().ifBlank { return@launch }
            runCatching { call(Request.Builder().url(base() + "/v1/logs/sarah-replies.txt").put(text.toRequestBody(BYTES))) }
        }
    }

    /** 0.70.6: the AI-readable event log copied to the PC (logs/<phone>/sarah-diag.txt). */
    fun pushDiagLog() {
        if (!paired || !::scope.isInitialized) return
        scope.launch(Dispatchers.IO) {
            val text = com.pulsepointlabs.sarahmonitor.core.DiagLog.text().ifBlank { return@launch }
            runCatching { call(Request.Builder().url(base() + "/v1/logs/sarah-diag.txt").put(text.toRequestBody(BYTES))) }
        }
    }

    /** 0.67: her voice log (each time the phone's voice stood in, and why) copied to the PC's logs. */
    fun pushVoiceLog() {
        if (!paired || !::scope.isInitialized || !::app.isInitialized) return
        scope.launch(Dispatchers.IO) { pushVoiceLogNow() }
    }

    /** Sent again with every sync too: a fallback in a dead spot couldn't reach the PC when it happened. */
    private fun pushVoiceLogNow() {
        val p = prefs ?: return
        val text = com.pulsepointlabs.sarahmonitor.audio.VoiceLog.text(app).ifBlank { return }
        val sha = HomeBundle.sha256(text.toByteArray())
        if (p.getString("voice_log", null) == sha) return
        runCatching { call(Request.Builder().url(base() + "/v1/logs/sarah-voice.txt").put(text.toRequestBody(BYTES))) }
            .onSuccess { p.edit().putString("voice_log", sha).apply() }
    }

    /**
     * 0.76.6: a "not responding" or native-crash trace from Android's exit record. Kept on the phone (files/exit_traces)
     * until the home base has it, so one taken before pairing or off the tailnet still arrives on a later sync.
     */
    fun pushExitTrace(name: String, text: String) {
        if (!::app.isInitialized) return
        runCatching { java.io.File(app.filesDir, "exit_traces").apply { mkdirs() }.resolve(name).writeText(text.take(2_000_000)) }
        if (paired && ::scope.isInitialized) scope.launch(Dispatchers.IO) { pushExitTraces() }
    }

    @Synchronized
    private fun pushExitTraces() {
        if (!paired) return
        val dir = java.io.File(app.filesDir, "exit_traces").takeIf { it.isDirectory } ?: return
        dir.listFiles()?.sortedBy { it.name }?.forEach { f ->
            runCatching { call(Request.Builder().url(base() + "/v1/logs/" + f.name).put(f.readBytes().toRequestBody(BYTES))) }
                .onSuccess { f.delete() }
        }
    }

    private fun pushCrash() {
        val p = prefs ?: return
        val text = com.pulsepointlabs.sarahmonitor.core.CrashLog.pending(app) ?: return
        val sha = HomeBundle.sha256(text.toByteArray())
        if (p.getString("crash", null) == sha) return
        runCatching { call(Request.Builder().url(base() + "/v1/logs/crash-${System.currentTimeMillis()}.txt").put(text.toRequestBody(BYTES))) }
            .onSuccess { p.edit().putString("crash", sha).apply() }
    }

    /**
     * Sarah's chat reply worked out on the PC (her key, her whole memory, every session on record). Null when the PC
     * isn't paired, is switched off here, or can't be reached: the caller asks Claude from the phone as before.
     */
    /** 0.63.3: where the PC's last reply spent its time (its own Claude calls and look_backs), for the record. */
    @Volatile var lastTiming: String? = null

    suspend fun sarahChat(system: String, user: String, model: String, maxTokens: Long): Pair<String?, Boolean>? = withContext(Dispatchers.IO) {
        lastTiming = null
        if (!paired || !brainOn.value) return@withContext null
        // The newest lines and today's strap log go up alongside the question, not before it (0.63.3: two uploads
        // over the tailnet ahead of every reply). What was just said is in her context either way.
        scope.launch(Dispatchers.IO) { runCatching { pushMemory() }; runCatching { pushStrap(recentOnly = true) } }
        val r = runCatching {
            JSONObject(post("/v1/sarah/chat", JSONObject().put("system", system).put("user", user).put("model", model).put("maxTokens", maxTokens)))
        }.getOrElse { lastBrain.value = "Phone (home base not reachable)"; return@withContext null }
        if (r.isNull("text")) {
            // The PC answered but couldn't (no key there, Claude said no): the phone tries too.
            lastBrain.value = "Phone (home base: ${r.optString("problem").take(60)})"
            return@withContext null
        }
        lastBrain.value = "Home base"
        lastTiming = r.optString("timing").ifBlank { null }
        r.getString("text") to r.optBoolean("lookedBack")
    }

    // ---- HTTP ------------------------------------------------------------------------------------------------

    private fun download(name: String, f: File) {
        slow.newCall(auth(Request.Builder().url(base() + "/v1/photos/$name").get()).build()).execute().use { r ->
            if (!r.isSuccessful) error("photo $name: ${r.code}")
            val tmp = File(f.parentFile, "$name.part"); r.body!!.byteStream().use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
            if (!tmp.renameTo(f)) { tmp.delete(); error("photo $name not saved") }
        }
    }

    /** Photos asked for in the last few minutes that the PC didn't have (so a missing one isn't asked for every redraw). */
    private val missing = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * 0.63: a photo this phone doesn't have, fetched from the home base when it's shown (a reinstall, or a photo
     * restored after the first sync). True when it's on the phone now.
     */
    suspend fun fetchPhoto(name: String): Boolean = withContext(Dispatchers.IO) {
        val f = com.pulsepointlabs.sarahmonitor.response.SarahPhotos.file(app, name)
        if (f.exists()) return@withContext true
        if (!paired || !Regex("^[0-9]{10,16}-[A-Za-z0-9]{1,12}\\.jpg$").matches(name)) return@withContext false
        if ((missing[name] ?: 0L) > System.currentTimeMillis() - 300_000L) return@withContext false
        runCatching { download(name, f) }.onFailure { missing[name] = System.currentTimeMillis() }
        f.exists().also { if (it) prefs?.let { p -> p.edit().putStringSet("photos_sent", HashSet(p.getStringSet("photos_sent", emptySet()).orEmpty() + name)).apply() } }
    }

    /** 0.73: quick calls for a safety alert: it must never hold up the texts. */
    private val alertHttp = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).writeTimeout(8, TimeUnit.SECONDS).build()

    /**
     * 0.76.7: one plain Claude call on the PC (no tools, no data of his beyond what's sent). Null when it couldn't
     * write anything; throws when the home base isn't paired or can't be reached.
     */
    suspend fun plainText(system: String, user: String, maxTokens: Long): String? = withContext(Dispatchers.IO) {
        if (!paired) error("not paired")
        val body = JSONObject().put("system", system).put("user", user).put("maxTokens", maxTokens)
        val r = JSONObject(call(Request.Builder().url(base() + "/v1/text").post(body.toString().toRequestBody(JSON)), alertHttpLong))
        if (r.isNull("text")) error(r.optString("problem").ifBlank { "no text" }.take(80)) else r.getString("text")
    }
    private val alertHttpLong = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).writeTimeout(8, TimeUnit.SECONDS).build()

    /** 0.73: create or update a safety alert's live page on the home base; returns the link his contacts open. */
    suspend fun putAlert(id: String, packet: JSONObject): String? = withContext(Dispatchers.IO) {
        if (!paired) return@withContext null
        JSONObject(call(Request.Builder().url(base() + "/v1/alerts/$id").put(packet.toString().toRequestBody(JSON)), alertHttp)).optString("url").ifBlank { null }
    }

    /** 0.77: one second of live numbers for the public dashboard; returns its link. */
    private val liveHttp = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS).writeTimeout(4, TimeUnit.SECONDS).build()
    fun putLive(packet: JSONObject): String? {
        if (!paired) error("not paired")
        return JSONObject(call(Request.Builder().url(base() + "/v1/live").put(packet.toString().toRequestBody(JSON)), liveHttp)).optString("url").ifBlank { null }
    }
    fun liveLink(): String? = liveConfig()?.optString("url")?.ifBlank { null }
    /** 0.78: {url, db, key}: the public page link, plus the Firebase address and write key when the PC has them. */
    fun liveConfig(): JSONObject? {
        if (!paired) return null
        return JSONObject(call(Request.Builder().url(base() + "/v1/live").get(), liveHttp))
    }
    /** 0.78: Firebase Realtime Database REST, kept warm (one TLS connection reused) so each packet is one quick write. */
    val firebaseHttp: OkHttpClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).writeTimeout(5, TimeUnit.SECONDS).build()

    /** 0.73: he answered before anyone was texted: the page comes down. */
    suspend fun deleteAlert(id: String) = withContext(Dispatchers.IO) {
        if (paired) call(Request.Builder().url(base() + "/v1/alerts/$id").delete(), alertHttp)
    }

    private fun auth(b: Request.Builder) = b.header("Authorization", "Bearer ${token.orEmpty()}")

    private fun call(b: Request.Builder, client: OkHttpClient = http): String = client.newCall(auth(b).build()).execute().use { r ->
        val text = r.body?.string().orEmpty()
        if (r.code == 401) { status.value = "The home base doesn't know this phone any more: pair again."; error("not paired") }
        if (!r.isSuccessful) error("home base ${r.code}: ${text.take(120)}")
        text
    }

    private fun get(path: String, client: OkHttpClient = http) = call(Request.Builder().url(base() + path).get(), client)
    private fun post(path: String, body: JSONObject) = call(Request.Builder().url(base() + path).post(body.toString().toRequestBody(JSON)))

    private fun keyHash() = HomeBundle.sha256(ResponseSettings.apiKey.value.toByteArray()).take(16)
    private fun appVersion() = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "?"
}
