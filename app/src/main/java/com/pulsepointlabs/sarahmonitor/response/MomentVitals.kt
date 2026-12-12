package com.pulsepointlabs.sarahmonitor.response

import com.pulsepointlabs.sarahmonitor.core.Metric
import com.pulsepointlabs.sarahmonitor.core.ReadingTrend
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * 0.70: where his readings were when a message was said, for the strip under each chat bubble. Taken live when the line
 * is added (the numbers on screen, with their trend), or, for older lines, from the strap's minute record on the phone.
 * Only what was actually reading: no strap, no strip; no CIVET in, no pelvic chip. Trends run -1 (falling) to +1
 * (rising), the overlays' scale.
 */
data class MomentVitals(
    val hr: Int? = null, val hrTrend: Double = 0.0,
    val stress: Int? = null, val stressTrend: Double = 0.0, val aroused: Boolean = false,
    val rmssd: Double? = null, val rmssdTrend: Double = 0.0,
    val breath: Double? = null,
    /** CIVET, mmHg above his rest, only when it was in and reading. */
    val pelvic: Double? = null,
    val moving: Boolean = false,
    /** "live" (taken as it was said) or "minute" (the strap's minute record). */
    val source: String = "live"
) {
    val empty: Boolean get() = hr == null && stress == null && rmssd == null && pelvic == null

    fun toJson(): JSONObject = JSONObject().apply {
        hr?.let { put("hr", it); put("hrT", r2(hrTrend)) }
        stress?.let { put("st", it); put("stT", r2(stressTrend)) }
        if (aroused) put("ar", true)
        rmssd?.let { put("rm", r1(it)); put("rmT", r2(rmssdTrend)) }
        breath?.let { put("br", r1(it)) }
        pelvic?.let { put("pv", r1(it)) }
        if (moving) put("mv", true)
        if (source != "live") put("src", source)
    }

    companion object {
        private fun r1(v: Double) = (v * 10).roundToInt() / 10.0
        private fun r2(v: Double) = (v * 100).roundToInt() / 100.0
        private fun JSONObject.d(k: String): Double? = if (has(k)) optDouble(k).takeIf { !it.isNaN() } else null

        fun fromJson(o: JSONObject?): MomentVitals? = o?.let {
            MomentVitals(
                hr = if (it.has("hr")) it.optInt("hr") else null, hrTrend = it.d("hrT") ?: 0.0,
                stress = if (it.has("st")) it.optInt("st") else null, stressTrend = it.d("stT") ?: 0.0, aroused = it.optBoolean("ar"),
                rmssd = it.d("rm"), rmssdTrend = it.d("rmT") ?: 0.0, breath = it.d("br"), pelvic = it.d("pv"),
                moving = it.optBoolean("mv"), source = it.optString("src").ifBlank { "live" }
            ).takeIf { v -> !v.empty }
        }

        /** The readings on screen right now, or null when the strap isn't sending. */
        fun now(): MomentVitals? = runCatching {
            val hub = com.pulsepointlabs.sarahmonitor.core.MonitorHub
            val now = System.currentTimeMillis()
            val heart = hub.heart.value
            if (heart.updatedAtMs?.let { now - it < 5_000L } != true || heart.contact == false) return@runCatching null
            val recent = hub.recent.value
            val stress = hub.stress.value
            val pelvicIn = com.pulsepointlabs.sarahmonitor.core.SensorInUse.pelvicNow(hub.civet.state.value, hub.pelvic.value.seat, false)
            MomentVitals(
                hr = heart.heartRate, hrTrend = recent.trend(Metric.Hr),
                stress = stress.score, stressTrend = recent.trend(Metric.Stress),
                aroused = com.pulsepointlabs.sarahmonitor.core.ArousalContext.active.value != null,
                rmssd = heart.rmssdMs, rmssdTrend = recent.trend(Metric.Rmssd),
                breath = stress.breathsPerMin,
                pelvic = hub.pelvic.value.aboveRestKpa?.takeIf { pelvicIn }?.let { it * 7.50062 },
                moving = stress.moving
            ).takeIf { !it.empty }
        }.getOrNull()

        /**
         * From the strap's minute record: the minute [t] fell in (or the nearest within two minutes), with its trend
         * against the minutes before it. Pure; unit-tested.
         */
        fun fromMinutes(t: Long, minutes: List<ReadingTrend.Minute>): MomentVitals? {
            val m = minutes.filter { kotlin.math.abs(it.t + 30_000L - t) <= 120_000L }.minByOrNull { kotlin.math.abs(it.t + 30_000L - t) } ?: return null
            val before = minutes.filter { it.t in (m.t - 3 * 60_000L) until m.t }
            fun trend(cur: Double?, prev: Double?, scale: Double) = if (cur == null || prev == null) 0.0 else ((cur - prev) / scale).coerceIn(-1.0, 1.0)
            fun avg(f: (ReadingTrend.Minute) -> Double?) = before.mapNotNull(f).takeIf { it.isNotEmpty() }?.average()
            return MomentVitals(
                hr = m.bpm.roundToInt(), hrTrend = trend(m.bpm, avg { it.bpm }, Metric.Hr.fullScale),
                stress = m.stress?.roundToInt(), stressTrend = trend(m.stress, avg { it.stress }, Metric.Stress.fullScale),
                rmssd = m.rmssd, rmssdTrend = trend(m.rmssd, avg { it.rmssd }, Metric.Rmssd.fullScale),
                breath = m.breaths, moving = (m.motionMg ?: 0.0) >= 60.0, source = "minute"
            ).takeIf { !it.empty }
        }

        // Minute records by day, so a chat full of bubbles reads each day's file once (today's is re-read each minute).
        private val days = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<ReadingTrend.Minute>>>()

        /** The strap's minutes around [t] (the phone's own record). */
        fun minutesAround(t: Long, beforeMs: Long = 4 * 60_000L, afterMs: Long = 2 * 60_000L): List<ReadingTrend.Minute> {
            val from = t - beforeMs; val to = t + afterMs
            val zone = java.time.ZoneId.systemDefault()
            fun day(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
            val now = System.currentTimeMillis()
            val out = mutableListOf<ReadingTrend.Minute>()
            var d = day(from)
            while (!d.isAfter(day(to))) {
                val key = d.toString()
                val cached = days[key]
                val today = d == day(now)
                val list = if (cached != null && (!today || now - cached.first < 60_000L)) cached.second else {
                    val start = d.atStartOfDay(zone).toInstant().toEpochMilli()
                    val read = runCatching { com.pulsepointlabs.sarahmonitor.core.StrapLog.read(start, start + 86_400_000L - 1) }.getOrDefault(emptyList())
                    days[key] = now to read
                    read
                }
                out += list.filter { it.t in from..to }
                d = d.plusDays(1)
            }
            return out.sortedBy { it.t }
        }

        /** What the strip shows for a line: what was kept with it, else the strap's minute record. */
        fun forLine(l: SarahMemory.Line): MomentVitals? = l.vitals ?: fromMinutes(l.t, minutesAround(l.t))
    }
}
