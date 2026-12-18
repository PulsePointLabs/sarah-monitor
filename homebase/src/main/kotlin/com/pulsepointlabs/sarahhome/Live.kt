package com.pulsepointlabs.sarahhome

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.Base64

/**
 * 0.77.0: the public live dashboard. The phone sends one packet a second while the strap is live; this keeps the
 * newest one, 30 minutes of trend points and ~12 s of ECG in memory (nothing is written to disk but the link token).
 * The page lives on the public Funnel listener at /live/<token>: a fixed link that can't be guessed (128 random
 * bits, config/live.json), no sign-in. Only numbers and a few known words get through [clean].
 */
class Live(private val configDir: File) {
    val token: String by lazy {
        val f = File(configDir, "live.json")
        runCatching { JSONObject(f.readText()).optString("token") }.getOrNull()?.takeIf { Alerts.TOKEN.matches(it) } ?: run {
            val b = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val t = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
            configDir.mkdirs(); f.writeText(JSONObject().put("token", t).toString()); t
        }
    }

    /**
     * 0.78: the hosted live page. config/firebase.json on the PC (never in the repo) holds the Realtime Database
     * address, its write key and the public page link. The phone fetches it once over the tailnet and then streams
     * straight to Firebase, so the page works with this PC off. Null when the file isn't there.
     */
    fun firebase(): JSONObject? = runCatching { JSONObject(File(configDir, "firebase.json").readText()) }.getOrNull()
        ?.takeIf { it.optString("db").startsWith("https://") && it.optString("secret").isNotBlank() && it.optString("page").startsWith("https://") }

    private var latest: JSONObject? = null
    private var receivedAt = 0L
    private val trend = ArrayDeque<JSONArray>()      // [t, hr, rmssd, sdnn, pnn50, load, stress]
    private val ecg = ArrayDeque<LongArray>()         // [t, µV]

    /** 0.77.1: open viewer streams (server-sent events): each packet goes out the moment it lands. */
    private val streams = java.util.concurrent.CopyOnWriteArrayList<java.io.OutputStream>()
    fun viewers() = streams.size
    fun addStream(out: java.io.OutputStream): Boolean { if (streams.size >= MAX_VIEWERS) return false; streams.add(out); return true }
    fun removeStream(out: java.io.OutputStream) { streams.remove(out) }
    private fun broadcast(ev: String) {
        val b = ("data: " + ev + "\n\n").toByteArray(Charsets.UTF_8)
        for (o in streams) runCatching { synchronized(o) { o.write(b); o.flush() } }.onFailure { streams.remove(o); runCatching { o.close() } }
    }

    fun put(raw: JSONObject) {
        val before = synchronized(this) { ecg.lastOrNull()?.get(0) ?: 0L }
        putInner(raw)
        if (streams.isNotEmpty()) broadcast(data(before, false).toString())
    }

    @Synchronized
    private fun putInner(raw: JSONObject) {
        val o = clean(raw)
        val now = System.currentTimeMillis()
        latest = o; receivedAt = now
        val t = o.optLong("at", now)
        if (trend.isEmpty() || t - trend.last().optLong(0) >= 1_000L)
            trend.addLast(JSONArray().put(t).apply { listOf("hr", "rmssd", "sdnn", "pnn50", "load", "stress").forEach { put(o.opt(it) ?: JSONObject.NULL) } })
        while (trend.isNotEmpty() && t - trend.first().optLong(0) > TREND_MS) trend.removeFirst()
        val a = raw.optJSONArray("ecg"); val t0 = raw.optLong("ecgT0"); val t1 = raw.optLong("ecgT1")
        if (a != null && a.length() in 1..600 && t1 >= t0 && t1 - t0 < 10_000L) {
            val step = if (a.length() > 1) (t1 - t0).toDouble() / (a.length() - 1) else 0.0
            val last = ecg.lastOrNull()?.get(0) ?: Long.MIN_VALUE
            for (i in 0 until a.length()) {
                val ts = t0 + Math.round(i * step)
                if (ts <= last) continue
                ecg.addLast(longArrayOf(ts, a.optLong(i).coerceIn(-20_000L, 20_000L)))
            }
            while (ecg.isNotEmpty() && ecg.last()[0] - ecg.first()[0] > ECG_MS) ecg.removeFirst()
        }
    }

    /** What the page polls: the newest numbers, ECG after [since], and the trend when [history] is asked for. */
    @Synchronized
    fun data(since: Long, history: Boolean): JSONObject {
        val now = System.currentTimeMillis()
        val out = JSONObject().put("serverNow", now).put("receivedAt", receivedAt)
            .put("fresh", latest != null && now - receivedAt < STALE_MS).put("now", latest ?: JSONObject.NULL)
        out.put("ecg", JSONArray().apply { ecg.filter { it[0] > since }.forEach { put(JSONArray().put(it[0]).put(it[1])) } })
        if (history) out.put("trend", JSONArray(trend.toList()))
        return out
    }

    companion object {
        const val TREND_MS = 60 * 60_000L
        const val ECG_MS = 12_000L
        const val STALE_MS = 8_000L
        const val MAX_VIEWERS = 60
        private val POSTURES = setOf("Upright", "Reclined", "On back", "Right side", "Left side", "Face down")
        private val ACTIVITY = setOf("Still", "Light", "Active", "Walking", "Vigorous")
        private val STRESS_WORDS = setOf("Calm", "Mild", "Elevated", "High", "Moving", "Learning")
        private val QUALITY = setOf("Good", "Fair", "Poor", "Unavailable", "Collecting", "Limited", "Excellent", "Usable")
        private val LOAD_STATUS = Regex("^(Settled|Mild|Elevated|High|Learning baseline [0-9]{1,3}/[0-9]{1,3} min|Moving · paused|Signal too noisy|Waiting for motion data|Collecting \\(1 min\\))$")
        private val TREND_KEYS = listOf("hr", "rmssd", "sdnn", "pnn50", "load", "stress")
        /** Heart, HRV and breathing only: the pelvic-floor driver never leaves the phone. */
        private val DRIVERS = setOf("hrv", "hr", "breath")

        /**
         * Only what the focus-mode cards show, by name, type and range. Never anything sexual: pelvic pressure,
         * EMG, the pelvic-floor stress driver, arousal words and session kinds are not on this list, so they can't
         * get through even if a phone sent them.
         */
        fun clean(o: JSONObject): JSONObject {
            val out = JSONObject().put("at", o.optLong("at"))
            fun num(k: String, lo: Double, hi: Double, src: JSONObject = o, dst: JSONObject = out) {
                val v = src.opt(k)
                if (v is Number && v.toDouble().isFinite() && v.toDouble() in lo..hi) dst.put(k, v)
            }
            num("hr", 0.0, 300.0); num("rr", 200.0, 3000.0); num("avgHr", 0.0, 300.0); num("minHr", 0.0, 300.0); num("maxHr", 0.0, 300.0)
            num("rmssd", 0.0, 1000.0); num("sdnn", 0.0, 1000.0); num("pnn50", 0.0, 100.0); num("rrCoverage", 0.0, 100.0)
            num("load", 0.0, 100.0); num("hrLoad", 0.0, 100.0); num("hrvSupp", 0.0, 100.0); num("loadConf", 0.0, 100.0)
            num("stress", 0.0, 100.0); num("breaths", 0.0, 80.0); num("sessionStart", 0.0, 9e15)
            if (o.has("contact") && !o.isNull("contact")) out.put("contact", o.optBoolean("contact"))
            o.optString("posture").takeIf { it in POSTURES }?.let { out.put("posture", it) }
            o.optString("activity").takeIf { it in ACTIVITY }?.let { out.put("activity", it) }
            o.optString("stressWord").takeIf { it in STRESS_WORDS }?.let { out.put("stressWord", it) }
            o.optString("hrvQuality").takeIf { it in QUALITY }?.let { out.put("hrvQuality", it) }
            o.optString("loadStatus").takeIf { LOAD_STATUS.matches(it) }?.let { out.put("loadStatus", it) }
            o.optJSONObject("trend")?.let { t -> out.put("trend", JSONObject().also { d -> TREND_KEYS.forEach { k -> num(k, -1.0, 1.0, t, d) } }) }
            o.optJSONArray("drivers")?.let { a ->
                out.put("drivers", JSONArray().apply {
                    for (i in 0 until minOf(a.length(), 5)) {
                        val d = a.optJSONObject(i) ?: continue
                        val key = d.optString("key").takeIf { it in DRIVERS } ?: continue
                        val c = JSONObject().put("key", key)
                        num("score", 0.0, 100.0, d, c)
                        d.optString("shown").takeIf { Regex("^[0-9.]{1,6}$").matches(it) }?.let { c.put("shown", it) }
                        put(c)
                    }
                })
            }
            return out
        }
    }
}
