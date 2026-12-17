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
 * 0.77.0: the live dashboard link. While it's on and the strap is live, the phone sends the home base one small
 * packet a second (the focus-mode numbers plus the last second of ECG). The home base serves it on its public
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
                delay(if (fails > 3) 10_000L else 1_000L)
            }
        }
    }

    private fun keepUrl(c: Context, u: String) {
        url.value = u
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("url", u).apply()
    }

    private fun packet(now: Long, ecg: List<com.pulsepointlabs.sarahmonitor.ble.EcgSample>): JSONObject {
        val h = MonitorHub.heart.value
        val s = MonitorHub.stress.value
        val m = MonitorHub.motion.value
        val inUse = MonitorHub.sensorsInUse.value
        val o = JSONObject().put("at", now).put("contact", h.contact ?: JSONObject.NULL)
        fun put(k: String, v: Number?) { if (v != null && (v !is Double || v.isFinite())) o.put(k, v) }
        put("hr", h.heartRate)
        put("rmssd", h.rmssdMs?.let { Math.round(it * 10) / 10.0 })
        put("sdnn", h.sdnnMs?.let { Math.round(it * 10) / 10.0 })
        put("pnn50", h.pnn50Percent?.let { Math.round(it * 10) / 10.0 })
        put("load", h.load.score)
        put("stress", s.score)
        s.level?.let { o.put("stressLevel", it.name) }
        put("breaths", (MonitorHub.chest.value?.perMin ?: s.breathsPerMin)?.let { Math.round(it * 10) / 10.0 })
        m?.let { o.put("posture", it.posture.label).put("activity", it.activity.label) }
        if ("civet" in inUse) MonitorHub.pelvic.value.aboveRestKpa?.let {
            o.put("pelvic", com.pulsepointlabs.sarahmonitor.core.Pressure.withUnit(it)).put("pelvicKpa", Math.round(it * 100) / 100.0)
        }
        if ("emg" in inUse) MonitorHub.emg.value.takeIf { it.fresh }?.peakPct?.let { put("emg", Math.round(it).toInt()) }
        if ("bp" in inUse) MonitorHub.bp.items.value.lastOrNull()?.takeIf { now - it.timestampMs < 3 * 3_600_000L }?.let {
            o.put("bp", JSONObject().put("sys", it.systolic).put("dia", it.diastolic).put("at", it.timestampMs))
        }
        MonitorHub.session.value?.let { o.put("sessionStart", it.startTimeMs) }
        if (ecg.isNotEmpty()) {
            o.put("ecgT0", ecg.first().timestampMs).put("ecgT1", ecg.last().timestampMs)
            o.put("ecg", JSONArray().apply { ecg.forEach { put(it.microvolts) } })
        }
        return o
    }
}
