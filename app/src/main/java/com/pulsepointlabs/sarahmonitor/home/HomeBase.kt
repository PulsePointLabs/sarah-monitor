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
        brainOn.value = p.getBoolean("brain", true)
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
                pushMemory()
                pushRecords()
                pushStrap()
                pushCrash()
                lastSyncAt.value = System.currentTimeMillis(); p.edit().putLong("last_sync", lastSyncAt.value!!).apply()
                status.value = when {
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

    private fun pushMemory() {
        val p = prefs ?: return
        var since = p.getLong("memory_t", 0L)
        while (true) {
            val lines = SarahMemory.between(since + 1, Long.MAX_VALUE).take(400)
            if (lines.isEmpty()) return
            val a = JSONArray(lines.map { JSONObject().put("t", it.t).put("who", it.who).put("text", it.forSarah()).put("tag", it.tag ?: "") })
            post("/v1/memory", JSONObject().put("lines", a))
            since = lines.last().t
            p.edit().putLong("memory_t", since).apply()
        }
    }

    private fun pushRecords() {
        val p = prefs ?: return
        for (name in listOf("bp_readings.json", "glucose_readings.json", "body_readings.json", "spo2_readings.json",
            com.pulsepointlabs.sarahmonitor.response.SarahNotebook.FILE, com.pulsepointlabs.sarahmonitor.response.AnatomyLog.FILE)) {
            val f = File(app.filesDir, name).takeIf { it.exists() } ?: continue
            val sha = HomeBundle.sha256(f)
            if (p.getString("rec_$name", null) == sha) continue
            runCatching { call(Request.Builder().url(base() + "/v1/records/$name").put(f.asRequestBody(JSON))) }
                .onSuccess { p.edit().putString("rec_$name", sha).apply() }
        }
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
    suspend fun sarahChat(system: String, user: String, model: String, maxTokens: Long): Pair<String?, Boolean>? = withContext(Dispatchers.IO) {
        if (!paired || !brainOn.value) return@withContext null
        // The newest lines first, so her look back on the PC includes what was just said.
        runCatching { pushMemory() }
        // Today's and yesterday's strap log, so her look back on the PC has this evening even if nothing was recorded.
        runCatching { pushStrap(recentOnly = true) }
        val r = runCatching {
            JSONObject(post("/v1/sarah/chat", JSONObject().put("system", system).put("user", user).put("model", model).put("maxTokens", maxTokens)))
        }.getOrElse { lastBrain.value = "Phone (home base not reachable)"; return@withContext null }
        if (r.isNull("text")) {
            // The PC answered but couldn't (no key there, Claude said no): the phone tries too.
            lastBrain.value = "Phone (home base: ${r.optString("problem").take(60)})"
            return@withContext null
        }
        lastBrain.value = "Home base"
        r.getString("text") to r.optBoolean("lookedBack")
    }

    // ---- HTTP ------------------------------------------------------------------------------------------------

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
