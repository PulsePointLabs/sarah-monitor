package com.pulsepointlabs.sarahmonitor.home

import android.content.Context
import com.pulsepointlabs.sarahmonitor.core.MonitorHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * 0.77.0: the live dashboard link. While it's on and the strap is live, the phone sends the home base four small
 * packets a second (0.77.1; the focus-mode numbers plus the newest ECG). The home base serves it on its public
 * Funnel port at a fixed, unguessable link anyone can open: no sign-in, numbers only, nothing else of his.
 */
object LiveShare {
    private const val PREFS = "sarahmonitor_live_share"
    /** The public link, once the home base has handed it back. */
    val url = MutableStateFlow<String?>(null)
    val on = MutableStateFlow(true)
    /** "Live", "Waiting for the strap", "Home base not paired", "Can't reach the home base", "Off". */
    val status = MutableStateFlow("Off")

    fun load(c: Context) {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        on.value = p.getBoolean("on", true)
        url.value = p.getString("url", null)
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
            var lastUrlAsk = 0L
            while (isActive) {
                val now = System.currentTimeMillis()
                val h = MonitorHub.heart.value
                val live = h.updatedAtMs?.let { now - it < 10_000L } == true
                when {
                    !on.value -> status.value = "Off"
                    !HomeBase.paired -> status.value = "Home base not paired"
                    !live -> {
                        status.value = "Waiting for the strap"
                        // Still learn the link so he can share it before a session.
                        if (url.value == null && now - lastUrlAsk > 60_000L) {
                            lastUrlAsk = now
                            runCatching { HomeBase.liveLink() }.getOrNull()?.let { keepUrl(app, it) }
                        }
                    }
                    else -> {
                        val ecg = MonitorHub.h10.ecgSamples.value.filter { it.timestampMs > lastEcg }.takeLast(400)
                        val packet = packet(now, ecg)
                        val r = runCatching { HomeBase.putLive(packet) }
                        if (r.isSuccess) {
                            fails = 0
                            if (ecg.isNotEmpty()) lastEcg = ecg.last().timestampMs
                            status.value = "Live"
                            r.getOrNull()?.let { if (it != url.value) keepUrl(app, it) }
                        } else {
                            fails++
                            status.value = "Can't reach the home base"
                        }
                    }
                }
                // Back off while the PC can't be reached, so a dead link doesn't cost battery.
                delay(if (fails > 3) 10_000L else 250L)
            }
        }
    }

    private fun keepUrl(c: Context, u: String) {
        url.value = u
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("url", u).apply()
    }

    /**
     * 0.77.2: what the focus-mode cards show (HR, ECG, HRV, Load, Stress, trends), in the same words and colors'
     * inputs. NEVER anything sexual: no pelvic pressure, no EMG, no pelvic-floor driver, no "Aroused", no session
     * kind, no response phase. The home base drops those again on the way in ([Live.clean] on the PC).
     */
    private fun packet(now: Long, ecg: List<com.pulsepointlabs.sarahmonitor.ble.EcgSample>): JSONObject {
        val h = MonitorHub.heart.value
        val s = MonitorHub.stress.value
        val m = MonitorHub.motion.value
        val recent = MonitorHub.recent.value
        val o = JSONObject().put("at", now).put("contact", h.contact ?: JSONObject.NULL)
        fun r1(v: Double?) = v?.takeIf { it.isFinite() }?.let { Math.round(it * 10) / 10.0 }
        fun put(k: String, v: Number?) { if (v != null && (v !is Double || v.isFinite())) o.put(k, v) }
        put("hr", h.heartRate); put("rr", h.latestRrMs)
        put("avgHr", r1(h.averageHr)); put("minHr", h.minHr); put("maxHr", h.maxHr)
        put("rmssd", r1(h.rmssdMs)); put("sdnn", r1(h.sdnnMs)); put("pnn50", r1(h.pnn50Percent))
        o.put("hrvQuality", h.hrvQuality.take(20)); put("rrCoverage", r1(h.rrCoveragePercent))
        val load = h.load
        put("load", load.score); o.put("loadStatus", com.pulsepointlabs.sarahmonitor.ui.loadStatus(load).take(40))
        put("hrLoad", load.hrLoadPercent); put("hrvSupp", load.hrvSuppressionPercent); put("loadConf", load.confidencePercent)
        put("stress", s.score)
        o.put("stressWord", if (s.moving) "Moving" else s.level?.label ?: "Learning")
        o.put("drivers", JSONArray().apply {
            com.pulsepointlabs.sarahmonitor.core.StressComponent.slots(s.components, withTension = false).filter { it.key in setOf("hrv", "hr", "breath") }.forEach { c ->
                put(JSONObject().put("key", c.key).put("score", c.score ?: JSONObject.NULL).put("shown", c.shown?.take(8) ?: JSONObject.NULL))
            }
        })
        put("breaths", r1(MonitorHub.chest.value?.perMin ?: s.breathsPerMin))
        (s.activity ?: m?.activity)?.let { o.put("activity", it.label) }
        m?.let { o.put("posture", it.posture.label) }
        o.put("trend", JSONObject().apply {
            listOf("hr" to com.pulsepointlabs.sarahmonitor.core.Metric.Hr, "rmssd" to com.pulsepointlabs.sarahmonitor.core.Metric.Rmssd,
                "sdnn" to com.pulsepointlabs.sarahmonitor.core.Metric.Sdnn, "pnn50" to com.pulsepointlabs.sarahmonitor.core.Metric.Pnn50,
                "load" to com.pulsepointlabs.sarahmonitor.core.Metric.Load, "stress" to com.pulsepointlabs.sarahmonitor.core.Metric.Stress
            ).forEach { (k, metric) -> put(k, Math.round(recent.trend(metric, now) * 100) / 100.0) }
        })
        MonitorHub.session.value?.let { o.put("sessionStart", it.startTimeMs) }
        if (ecg.isNotEmpty()) {
            o.put("ecgT0", ecg.first().timestampMs).put("ecgT1", ecg.last().timestampMs)
            o.put("ecg", JSONArray().apply { ecg.forEach { put(it.microvolts) } })
        }
        return o
    }
}
