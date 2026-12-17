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

    private var latest: JSONObject? = null
    private var receivedAt = 0L
    private val trend = ArrayDeque<JSONArray>()      // [t, hr, rmssd, stress, breaths]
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
            trend.addLast(JSONArray().put(t).put(o.opt("hr") ?: JSONObject.NULL).put(o.opt("rmssd") ?: JSONObject.NULL)
                .put(o.opt("stress") ?: JSONObject.NULL).put(o.opt("breaths") ?: JSONObject.NULL))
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
        const val TREND_MS = 30 * 60_000L
        const val ECG_MS = 12_000L
        const val STALE_MS = 8_000L
        const val MAX_VIEWERS = 60
        private val POSTURES = setOf("Upright", "Reclined", "On back", "Right side", "Left side", "Face down")
        private val ACTIVITY = setOf("Still", "Light", "Active", "Walking", "Vigorous")
        private val LEVELS = Regex("^[A-Za-z]{1,20}$")

        fun clean(o: JSONObject): JSONObject {
            val out = JSONObject().put("at", o.optLong("at"))
            fun num(k: String, lo: Double, hi: Double) {
                val v = o.opt(k)
                if (v is Number && v.toDouble().isFinite() && v.toDouble() in lo..hi) out.put(k, v)
            }
            num("hr", 0.0, 300.0); num("rmssd", 0.0, 1000.0); num("sdnn", 0.0, 1000.0); num("pnn50", 0.0, 100.0)
            num("load", 0.0, 100.0); num("stress", 0.0, 100.0); num("breaths", 0.0, 80.0); num("pelvicKpa", -50.0, 50.0)
            num("emg", 0.0, 1000.0); num("sessionStart", 0.0, 9e15)
            if (o.has("contact") && !o.isNull("contact")) out.put("contact", o.optBoolean("contact"))
            o.optString("posture").takeIf { it in POSTURES }?.let { out.put("posture", it) }
            o.optString("activity").takeIf { it in ACTIVITY }?.let { out.put("activity", it) }
            o.optString("stressLevel").takeIf { LEVELS.matches(it) }?.let { out.put("stressLevel", it) }
            o.optString("pelvic").takeIf { Regex("^-?[0-9.]{1,8} [A-Za-z₂0-9]{1,6}$").matches(it) }?.let { out.put("pelvic", it) }
            o.optJSONObject("bp")?.let { b ->
                val s = b.optInt("sys"); val d = b.optInt("dia")
                if (s in 50..300 && d in 20..200) out.put("bp", JSONObject().put("sys", s).put("dia", d).put("at", b.optLong("at")))
            }
            return out
        }
    }
}
