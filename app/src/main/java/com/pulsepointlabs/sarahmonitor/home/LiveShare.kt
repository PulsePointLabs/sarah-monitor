package com.pulsepointlabs.sarahmonitor.home

import android.content.Context
import com.pulsepointlabs.sarahmonitor.core.Metric
import com.pulsepointlabs.sarahmonitor.core.MonitorHub
import com.pulsepointlabs.sarahmonitor.core.StressComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * The public live dashboard link. 0.78: hosted off the PC. While it's on and the strap is live, the phone writes the
 * focus-mode numbers plus the newest ECG to Firebase Realtime Database four times a second; the page (GitHub Pages)
 * holds a streaming connection to it, so each packet shows the moment it lands, with the PC asleep or off. The PC
 * only hands the phone the Firebase address and write key once, over the tailnet; viewers can read, nobody can write.
 */
object LiveShare {
    private const val PREFS = "sarahmonitor_live_share"
    private val JSON_TYPE = "application/json".toMediaType()
    private const val HIST_EVERY_MS = 5_000L
    private const val HIST_KEEP_MS = 3_600_000L

    /** The public link, once the home base has handed it back. */
    val url = MutableStateFlow<String?>(null)
    val on = MutableStateFlow(true)
    /** "Live", "Waiting for the strap", "Setting up: pair the home base once", "Can't reach the live service", "Off". */
    val status = MutableStateFlow("Off")

    private var db: String? = null
    private var key: String? = null

    fun load(c: Context) {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        on.value = p.getBoolean("on", true)
        url.value = p.getString("url", null)
        db = p.getString("db", null)
        key = p.getString("key", null)
    }

    fun setOn(c: Context, value: Boolean) {
        on.value = value
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("on", value).apply()
        if (!value) status.value = "Off"
    }

    fun start(c: Context, scope: CoroutineScope) {
        val app = c.applicationContext
        load(app)
        scope.launch(Dispatchers.IO) {
            var lastEcg = 0L
            var fails = 0
            var lastAsk = 0L
            var lastHist = 0L
            var lastPrune = 0L
            val histKeys = ArrayDeque<Long>()
            var histKnown = false
            while (isActive) {
                val now = System.currentTimeMillis()
                val live = MonitorHub.heart.value.updatedAtMs?.let { now - it < 10_000L } == true
                // The address/key/link come from the PC once; ask again every 30 s until we have them, and every
                // 10 min after so a changed key or link is picked up.
                if (on.value && HomeBase.paired && now - lastAsk > (if (db == null || url.value == null) 30_000L else 600_000L)) {
                    lastAsk = now
                    runCatching { HomeBase.liveConfig() }.getOrNull()?.let { keep(app, it) }
                }
                val d = db; val k = key
                when {
                    !on.value -> status.value = "Off"
                    d == null || k == null -> status.value = if (HomeBase.paired) "Can't reach the home base to set up" else "Setting up: pair the home base once"
                    !live -> status.value = "Waiting for the strap"
                    else -> {
                        val ecg = MonitorHub.h10.ecgSamples.value.filter { it.timestampMs > lastEcg }.takeLast(400)
                        val p = packet(now, ecg)
                        val code = runCatching { put(d, k, "live/now", p.toString()) }.getOrDefault(-1)
                        if (code in 200..299) {
                            fails = 0
                            if (ecg.isNotEmpty()) lastEcg = ecg.last().timestampMs
                            status.value = "Live"
                            // One trend point every 5 s, kept an hour, so a viewer who opens the page late still
                            // sees the trend cards filled.
                            if (now - lastHist >= HIST_EVERY_MS) {
                                lastHist = now
                                val point = JSONArray().put(now)
                                listOf("hr", "rmssd", "sdnn", "pnn50", "load", "stress").forEach { point.put(p.opt(it) ?: JSONObject.NULL) }
                                if (runCatching { put(d, k, "live/hist/$now", point.toString()) }.getOrDefault(-1) in 200..299) histKeys.addLast(now)
                            }
                            if (now - lastPrune > 60_000L) {
                                lastPrune = now
                                if (!histKnown) histKnown = runCatching { oldKeys(d, k).forEach { histKeys.addFirst(it) }; true }.getOrDefault(false)
                                val gone = JSONObject()
                                while (histKeys.isNotEmpty() && histKeys.first() < now - HIST_KEEP_MS) gone.put(histKeys.removeFirst().toString(), JSONObject.NULL)
                                if (gone.length() > 0) runCatching { patch(d, k, "live/hist", gone.toString()) }
                            }
                        } else {
                            fails++
                            status.value = "Can't reach the live service"
                            // A rejected key: forget it and ask the PC for the current one.
                            if (code == 401 || code == 403) { key = null; lastAsk = 0L }
                        }
                    }
                }
                delay(if (fails > 3) 5_000L else 250L)
            }
        }
    }

    private fun keep(c: Context, cfg: JSONObject) {
        val u = cfg.optString("url").ifBlank { null }
        val d = cfg.optString("db").takeIf { it.startsWith("https://") }?.trimEnd('/')
        val k = cfg.optString("key").ifBlank { null }
        if (u != null) url.value = u
        if (d != null && k != null) { db = d; key = k }
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("url", url.value).putString("db", db).putString("key", key).apply()
    }

    private fun put(d: String, k: String, path: String, body: String): Int =
        HomeBase.firebaseHttp.newCall(Request.Builder().url("$d/$path.json?auth=$k&print=silent").put(body.toRequestBody(JSON_TYPE)).build())
            .execute().use { it.code }

    private fun patch(d: String, k: String, path: String, body: String): Int =
        HomeBase.firebaseHttp.newCall(Request.Builder().url("$d/$path.json?auth=$k&print=silent").patch(body.toRequestBody(JSON_TYPE)).build())
            .execute().use { it.code }

    /** Trend points left from before the app restarted, oldest first, so they get pruned too. */
    private fun oldKeys(d: String, k: String): List<Long> =
        HomeBase.firebaseHttp.newCall(Request.Builder().url("$d/live/hist.json?auth=$k&shallow=true").get().build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful || text == "null") emptyList()
            else JSONObject(text).keys().asSequence().mapNotNull { it.toLongOrNull() }.sorted().toList()
        }

    /**
     * What the focus-mode cards show (HR, ECG, HRV, Load, Stress, trends), as the app has them right now.
     * NEVER anything sexual: no pelvic pressure, no EMG, no pelvic-floor driver, no "Aroused", no session kind, no
     * response phase. Only the fields below ever leave the phone for the public page. Internal so tests can check it.
     */
    internal fun packet(
        now: Long, ecg: List<com.pulsepointlabs.sarahmonitor.ble.EcgSample>,
        h: com.pulsepointlabs.sarahmonitor.core.HeartSnapshot = MonitorHub.heart.value,
        s: com.pulsepointlabs.sarahmonitor.core.StressReading = MonitorHub.stress.value,
        recent: com.pulsepointlabs.sarahmonitor.core.RecentHistory = MonitorHub.recent.value,
        chestPerMin: Double? = MonitorHub.chest.value?.perMin,
        posture: String? = MonitorHub.motion.value?.posture?.label,
        sessionStart: Long? = MonitorHub.session.value?.startTimeMs,
    ): JSONObject {
        val o = JSONObject().put("at", now).put("srv", JSONObject().put(".sv", "timestamp")).put("contact", h.contact ?: JSONObject.NULL)
        fun r1(v: Double?) = v?.takeIf { it.isFinite() }?.let { Math.round(it * 10) / 10.0 }
        // Named num, not put: inside JSONObject().apply { } a local put() would win over the object's own put()
        // (0.77.2 wrote the trend arrows over HR, HRV and stress that way).
        fun num(target: JSONObject, k: String, v: Number?) { if (v != null && (v !is Double || v.isFinite())) target.put(k, v) }
        num(o, "hr", h.heartRate); num(o, "rr", h.latestRrMs)
        num(o, "avgHr", r1(h.averageHr)); num(o, "minHr", h.minHr); num(o, "maxHr", h.maxHr)
        num(o, "rmssd", r1(h.rmssdMs)); num(o, "sdnn", r1(h.sdnnMs)); num(o, "pnn50", r1(h.pnn50Percent))
        o.put("hrvQuality", h.hrvQuality.take(20)); num(o, "rrCoverage", r1(h.rrCoveragePercent))
        val load = h.load
        num(o, "load", load.score); o.put("loadStatus", com.pulsepointlabs.sarahmonitor.ui.loadStatus(load).take(40))
        num(o, "hrLoad", load.hrLoadPercent); num(o, "hrvSupp", load.hrvSuppressionPercent); num(o, "loadConf", load.confidencePercent)
        num(o, "stress", s.score)
        o.put("stressWord", if (s.moving) "Moving" else s.level?.label?.takeIf { it in SAFE_WORDS } ?: "Learning")
        val drivers = JSONArray()
        StressComponent.slots(s.components, withTension = false).filter { it.key in setOf("hrv", "hr", "breath") }.forEach { c ->
            drivers.put(JSONObject().put("key", c.key).put("score", c.score ?: JSONObject.NULL).put("shown", c.shown?.take(8)?.ifBlank { null } ?: JSONObject.NULL))
        }
        o.put("drivers", drivers)
        num(o, "breaths", r1(chestPerMin ?: s.breathsPerMin))
        s.activity?.let { o.put("activity", it.label) }
        posture?.let { o.put("posture", it) }
        val trend = JSONObject()
        listOf("hr" to Metric.Hr, "rmssd" to Metric.Rmssd, "sdnn" to Metric.Sdnn, "pnn50" to Metric.Pnn50, "load" to Metric.Load, "stress" to Metric.Stress)
            .forEach { (k, metric) -> num(trend, k, Math.round(recent.trend(metric, now) * 100) / 100.0) }
        o.put("trend", trend)
        sessionStart?.let { o.put("sessionStart", it) }
        if (ecg.isNotEmpty()) {
            o.put("ecgT0", ecg.first().timestampMs).put("ecgT1", ecg.last().timestampMs)
            o.put("ecg", JSONArray().apply { ecg.forEach { put(it.microvolts) } })
        }
        return o
    }

    /** The stress words the public page may show; "Aroused" and anything else is never sent. */
    private val SAFE_WORDS = setOf("Calm", "Mild", "Elevated", "High")
}
