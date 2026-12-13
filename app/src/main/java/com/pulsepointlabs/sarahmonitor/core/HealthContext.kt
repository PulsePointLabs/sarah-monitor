package com.pulsepointlabs.sarahmonitor.core

import com.pulsepointlabs.sarahmonitor.session.SessionCategory
import com.pulsepointlabs.sarahmonitor.session.SessionEntity
import com.pulsepointlabs.sarahmonitor.sleep.NightSummary
import com.pulsepointlabs.sarahmonitor.vitals.BodyEntry
import com.pulsepointlabs.sarahmonitor.vitals.SpO2Entry
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * What Sarah knows about his health beyond the session in front of her: the latest weigh-in and body composition
 * (with its trend), last night's sleep and the week's, glucose, blood pressure, SpO2, and his recent sessions of every
 * type. In his units (pounds, 12-hour times). Built from the stores; [build] is pure and unit-tested.
 */
object HealthContext {
    private val whenFmt = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a", Locale.US)
    private val dayFmt = DateTimeFormatter.ofPattern("EEE MMM d", Locale.US)
    private fun at(ms: Long, f: DateTimeFormatter) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(f)
    private fun r1(v: Double) = (v * 10).roundToInt() / 10.0
    private fun hm(min: Int) = "${min / 60}h ${"%02d".format(min % 60)}m"

    fun build(
        now: Long,
        body: List<BodyEntry>,
        nights: List<NightSummary>,
        glucose: List<GlucoseEntry>,
        bp: List<BpEntry>,
        spo2: List<SpO2Entry>,
        sessions: List<SessionEntity>,
        pounds: Boolean = true
    ): JSONObject {
        val o = JSONObject()
        fun mass(kg: Double) = r1(if (pounds) kg * 2.2046226218 else kg)
        val unit = if (pounds) "lb" else "kg"
        body.lastOrNull()?.let { b ->
            o.put("body", JSONObject().apply {
                put("weight_$unit", mass(b.weightKg)); put("measured", at(b.timestampMs, whenFmt)); put("days_ago", (now - b.timestampMs) / 86_400_000L)
                body.lastOrNull { now - it.timestampMs >= 30 * 86_400_000L }?.let { put("change_30d_$unit", r1(mass(b.weightKg) - mass(it.weightKg))) }
                b.bodyFatPct?.let { put("body_fat_pct", r1(it)) }; b.muscleMassKg?.let { put("muscle_$unit", mass(it)) }
                b.skeletalMusclePct?.let { put("skeletal_muscle_pct", r1(it)) }; b.bodyWaterPct?.let { put("water_pct", r1(it)) }
                b.visceralFat?.let { put("visceral_fat", it) }; b.bmi?.let { put("bmi", r1(it)) }; b.proteinPct?.let { put("protein_pct", r1(it)) }
                b.bmrKcal?.let { put("bmr_kcal", it) }; b.metabolicAge?.let { put("metabolic_age", it) }
                put("readings", body.size)
            })
        }
        nights.lastOrNull()?.let { n ->
            val week = nights.filter { now - it.startMs < 7 * 86_400_000L }
            o.put("sleep", JSONObject().apply {
                put("last_night", at(n.startMs, dayFmt)); put("asleep", hm(n.asleepMin)); put("score_0_100", n.score); put("efficiency_pct", n.efficiency)
                put("fell_asleep_min", n.latencyMin); put("awake_after_onset_min", n.wasoMin)
                n.avgHr?.let { put("avg_hr", it.roundToInt()) }; n.avgRmssd?.let { put("rmssd_ms", it.roundToInt()) }
                n.avgBreaths?.let { put("breaths_per_min", r1(it)) }; n.spo2Min?.let { put("spo2_low_pct", it) }
                if (week.size >= 2) { put("nights_this_week", week.size); put("avg_score_week", week.map { it.score }.average().roundToInt()); put("avg_asleep_week", hm(week.map { it.asleepMin }.average().roundToInt())) }
            })
        }
        glucose.lastOrNull()?.let { g ->
            val day = glucose.filter { now - it.timestampMs < 86_400_000L }
            o.put("glucose", JSONObject().apply {
                put("last_mg_dl", g.mgDl.roundToInt()); put("minutes_ago", (now - g.timestampMs) / 60_000L)
                if (day.size >= 2) { put("day_low", day.minOf { it.mgDl }.roundToInt()); put("day_high", day.maxOf { it.mgDl }.roundToInt()); put("day_avg", day.map { it.mgDl }.average().roundToInt()); put("day_readings", day.size) }
            })
        }
        bp.lastOrNull()?.let { b ->
            val week = bp.filter { now - it.timestampMs < 7 * 86_400_000L }
            o.put("blood_pressure", JSONObject().apply {
                put("last", "${b.systolic}/${b.diastolic}"); b.pulse?.let { put("pulse", it) }; put("minutes_ago", (now - b.timestampMs) / 60_000L)
                if (week.size >= 2) put("week_avg", "${week.map { it.systolic }.average().roundToInt()}/${week.map { it.diastolic }.average().roundToInt()}")
            })
        }
        spo2.lastOrNull()?.let { s ->
            val day = spo2.filter { now - it.timestampMs < 86_400_000L }
            o.put("spo2", JSONObject().apply {
                put("last_pct", s.spo2); put("minutes_ago", (now - s.timestampMs) / 60_000L)
                if (day.isNotEmpty()) put("day_low_pct", day.minOf { it.spo2 })
            })
        }
        val past = sessions.filter { it.endTimeMs != null && !com.pulsepointlabs.sarahmonitor.session.SessionKind.synthetic(it.title) }.sortedByDescending { it.startTimeMs }.take(8)
        if (past.isNotEmpty()) o.put("recent_sessions", JSONArray().apply {
            past.forEach { s ->
                put(JSONObject().apply {
                    put("when", at(s.startTimeMs, whenFmt)); put("days_ago", (now - s.startTimeMs) / 86_400_000L)
                    put("type", SessionCategory.of(s.category)?.label ?: "General"); put("minutes", s.durationMs / 60_000L)
                    com.pulsepointlabs.sarahmonitor.session.SessionKind.describe(this, SessionCategory.of(s.category), com.pulsepointlabs.sarahmonitor.session.SessionDetails.parse(s.details))
                    s.averageHr?.let { put("avg_hr", it.roundToInt()) }; s.maxHr?.let { put("max_hr", it) }; s.rmssdMs?.let { put("rmssd_ms", r1(it)) }
                    put("events", s.markerCount)
                    if (s.title.isNotBlank() && !s.title.startsWith("Session ·")) put("title", s.title)
                })
            }
        })
        return o
    }

    /** From the live stores (no session history: that needs the database). */
    fun now(): JSONObject = runCatching {
        build(
            System.currentTimeMillis(), MonitorHub.body.items.value, MonitorHub.sleepStore.nights.value, MonitorHub.glucose.items.value,
            MonitorHub.bp.items.value, MonitorHub.spo2.items.value, emptyList(), com.pulsepointlabs.sarahmonitor.vitals.BodyProfile.pounds.value
        )
    }.getOrDefault(JSONObject())

    /** Everything, including his recent sessions (reads the database). */
    suspend fun withSessions(): JSONObject = runCatching {
        val sessions = MonitorHub.recorder.dao.observeSessions().first()
        build(
            System.currentTimeMillis(), MonitorHub.body.items.value, MonitorHub.sleepStore.nights.value, MonitorHub.glucose.items.value,
            MonitorHub.bp.items.value, MonitorHub.spo2.items.value, sessions, com.pulsepointlabs.sarahmonitor.vitals.BodyProfile.pounds.value
        )
    }.getOrElse { now() }
}
