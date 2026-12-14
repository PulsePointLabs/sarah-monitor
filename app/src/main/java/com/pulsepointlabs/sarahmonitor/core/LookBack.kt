package com.pulsepointlabs.sarahmonitor.core

import com.pulsepointlabs.sarahmonitor.response.SarahMemory
import com.pulsepointlabs.sarahmonitor.session.MarkerEntity
import com.pulsepointlabs.sarahmonitor.session.MarkerTypes
import com.pulsepointlabs.sarahmonitor.session.SessionCategory
import com.pulsepointlabs.sarahmonitor.session.SessionEntity
import com.pulsepointlabs.sarahmonitor.session.SessionFlag
import com.pulsepointlabs.sarahmonitor.sleep.NightSummary
import com.pulsepointlabs.sarahmonitor.vitals.BodyEntry
import com.pulsepointlabs.sarahmonitor.vitals.SpO2Entry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Sarah looking back over any stretch of time: what he recorded (sessions of every type with his notes, what was
 * flagged and a plain summary), how he slept, glucose, blood pressure, weigh-ins, SpO2, and what the two of them
 * said. Short stretches (a day and a half or less, or when she asks for full detail) list every note, flag and
 * reading in order; longer ones are day by day so a month still fits. [build] is pure and unit-tested; [gather]
 * reads the database and stores.
 */
object LookBack {
    /** Everything the digest is built from (already loaded). Flags and summaries only for sessions loaded in full. */
    data class Inputs(
        val sessions: List<SessionEntity>,
        val markers: Map<String, List<MarkerEntity>> = emptyMap(),
        val flags: Map<String, List<SessionFlag>> = emptyMap(),
        val summaries: Map<String, List<String>> = emptyMap(),
        val nights: List<NightSummary> = emptyList(),
        val glucose: List<GlucoseEntry> = emptyList(),
        val bp: List<BpEntry> = emptyList(),
        val body: List<BodyEntry> = emptyList(),
        val spo2: List<SpO2Entry> = emptyList(),
        val talk: List<SarahMemory.Line> = emptyList(),
        val pounds: Boolean = true,
        /** 0.51: each session's readings (heart rate, HRV, stress, breathing), for the sessions loaded in full. */
        val readings: Map<String, List<ReadingTrend.Sample>> = emptyMap(),
        /** 0.54: the strap log, a minute at a time, whenever the strap was on his skin (recording or not). */
        val strap: List<ReadingTrend.Minute> = emptyList()
    )

    /** A stored reading, for [ReadingTrend]. */
    fun sample(h: com.pulsepointlabs.sarahmonitor.session.HrSampleEntity) =
        ReadingTrend.Sample(h.timestampMs, h.bpm, h.rmssdMs, h.stress, h.breathsPerMin, h.motionMg, h.contact)

    const val DETAIL_MAX_MS = 36 * 3_600_000L
    const val FULL_MAX_MS = 7 * 86_400_000L
    const val MAX_SPAN_MS = 92 * 86_400_000L
    private const val NOTES_PER_SESSION = 30
    private const val TALK_LINES = 40

    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val stamp = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a", Locale.US)
    private val clock = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val dayFmt = DateTimeFormatter.ofPattern("EEE MMM d", Locale.US)
    private fun at(ms: Long, f: DateTimeFormatter) = Instant.ofEpochMilli(ms).atZone(zone).format(f)
    private fun r1(v: Double) = (v * 10).roundToInt() / 10.0

    /** "3 h 20 min", "45 min", "2 days 4 h". Pure. */
    fun span(ms: Long): String {
        val min = (ms / 60_000L).coerceAtLeast(0)
        val d = min / 1_440; val h = (min % 1_440) / 60; val m = min % 60
        return when {
            d > 0 -> "$d day${if (d == 1L) "" else "s"}" + if (h > 0) " $h h" else ""
            h > 0 -> "$h h" + if (m > 0) " $m min" else ""
            else -> "$m min"
        }
    }

    /** Local "2026-11-30T21:00", "2026-11-30 21:00" or a bare date "2026-11-30" (midnight). Null if unreadable. */
    fun parseLocal(s: String?): Long? {
        val t = s?.trim()?.replace(' ', 'T')?.removeSuffix("Z") ?: return null
        if (t.isEmpty()) return null
        return runCatching { LocalDateTime.parse(t).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDate.parse(t.take(10)).atStartOfDay(zone).toInstant().toEpochMilli() }.getOrNull()
    }

    fun build(fromMs: Long, toMs: Long, nowMs: Long, full: Boolean, input: Inputs): JSONObject {
        val from = minOf(fromMs, toMs); val to = maxOf(fromMs, toMs)
        val detailed = to - from <= DETAIL_MAX_MS || (full && to - from <= FULL_MAX_MS)
        fun mass(kg: Double) = r1(if (input.pounds) kg * 2.2046226218 else kg)
        val unit = if (input.pounds) "lb" else "kg"
        val sessions = input.sessions.filter { !com.pulsepointlabs.sarahmonitor.session.SessionKind.synthetic(it) && it.startTimeMs <= to && (it.endTimeMs ?: nowMs) >= from }.sortedBy { it.startTimeMs }
        val nights = input.nights.filter { it.startMs <= to && it.endMs >= from }.sortedBy { it.startMs }
        val glucose = input.glucose.filter { it.timestampMs in from..to }.sortedBy { it.timestampMs }
        val bp = input.bp.filter { it.timestampMs in from..to }.sortedBy { it.timestampMs }
        val body = input.body.filter { it.timestampMs in from..to }.sortedBy { it.timestampMs }
        val spo2 = input.spo2.filter { it.timestampMs in from..to }
        val talk = input.talk.filter { it.t in from..to }.sortedBy { it.t }
        val strap = input.strap.filter { it.t in from..to }.sortedBy { it.t }

        fun sessionJson(s: SessionEntity, withNotes: Boolean) = JSONObject().apply {
            val end = s.endTimeMs ?: nowMs
            put("started", at(s.startTimeMs, stamp)); put("ended", if (s.endTimeMs == null) "still recording" else at(end, clock))
            put("type", SessionCategory.of(s.category)?.label ?: "General"); put("minutes", (end - s.startTimeMs) / 60_000L)
            com.pulsepointlabs.sarahmonitor.session.SessionKind.describe(this, SessionCategory.of(s.category), com.pulsepointlabs.sarahmonitor.session.SessionDetails.parse(s.details))
            if (s.title.isNotBlank() && !s.title.startsWith("Session ·")) put("title", s.title)
            s.averageHr?.let { put("avg_hr", it.roundToInt()) }; s.minHr?.let { put("min_hr", it) }; s.maxHr?.let { put("max_hr", it) }
            s.rmssdMs?.let { put("rmssd_ms", r1(it)) }
            s.pelvicMaxKpa?.let { put("pelvic_peak", Pressure.withUnit(it)) }
            if (s.notes.isNotBlank()) put("his_written_notes", s.notes.take(400))
            input.summaries[s.id]?.takeIf { it.isNotEmpty() }?.let { put("summary", JSONArray(it)) }
            input.flags[s.id]?.takeIf { it.isNotEmpty() }?.let { fl ->
                put("flagged", JSONArray(fl.sortedBy { it.startMs }.take(15).map { f ->
                    "${at(f.startMs, clock)} ${f.kind.title}" + (f.detail.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "")
                }))
            }
            // 0.51: how his readings went through the stretch, a few minutes at a time (not just the session's average).
            if (withNotes) input.readings[s.id]?.let { r ->
                val a = maxOf(from, s.startTimeMs); val b = minOf(to, end)
                val rows = ReadingTrend.rows(ReadingTrend.buckets(r, a, b), { at(it, clock) })
                if (rows.isNotEmpty()) { put("readings_every_${ReadingTrend.bucketMinutes(b - a)}_min", JSONArray(rows)); put("readings_key", ReadingTrend.KEY) }
            }
            val ms = input.markers[s.id].orEmpty().filter { it.timestampMs in from..to }.sortedBy { it.timestampMs }
            put("notes_count", if (input.markers.containsKey(s.id)) ms.size else s.markerCount)
            if (withNotes && ms.isNotEmpty()) {
                // Long sessions: the start and the most recent stretch, with how many were skipped between.
                val kept = if (ms.size <= NOTES_PER_SESSION) ms else ms.take(10) + ms.takeLast(NOTES_PER_SESSION - 10)
                put("notes", JSONArray(kept.map { m ->
                    JSONObject().put("at", at(m.timestampMs, clock)).put("filed_as", MarkerTypes.label(MarkerTypes.split(m.types)))
                        .apply {
                            val words = m.note.ifBlank { m.label }
                            put("said", words.take(220))
                            m.wellbeing?.let { put("feeling_1_5", it) }; m.selfStress?.let { put("stress_0_10", it) }
                            ClimaxWatch.lines(m.snapshot).takeIf { it.isNotEmpty() }?.let { put("what_he_was_watching", JSONArray(it)) }
                        }
                }))
                if (ms.size > kept.size) put("notes_skipped_in_middle", ms.size - kept.size)
            }
        }

        val o = JSONObject()
        o.put("from", at(from, stamp)); o.put("to", at(to, stamp)); o.put("length", span(to - from))
        o.put("level", if (detailed) "full detail" else "day by day")
        if (detailed) {
            o.put("sessions", JSONArray(sessions.map { sessionJson(it, withNotes = true) }))
            strapJson(strap, from, to)?.let { o.put("strap_readings", it) }
            if (nights.isNotEmpty()) o.put("sleep", JSONArray(nights.map { n ->
                JSONObject().put("night_of", at(n.startMs, dayFmt)).put("in_bed", "${at(n.startMs, clock)} to ${at(n.endMs, clock)}")
                    .put("asleep", span(n.asleepMin * 60_000L)).put("score_0_100", n.score).put("efficiency_pct", n.efficiency)
                    .put("fell_asleep_min", n.latencyMin).put("awake_in_night_min", n.wasoMin).put("wake_bouts", n.wakeBouts)
                    .apply { n.avgHr?.let { put("avg_hr", it.roundToInt()) }; n.avgRmssd?.let { put("rmssd_ms", it.roundToInt()) }; n.spo2Min?.let { put("spo2_low", it) } }
            }))
            if (glucose.isNotEmpty()) o.put("glucose_mg_dl", JSONArray(glucose.takeLast(24).map { "${at(it.timestampMs, clock)} ${it.mgDl.roundToInt()}" }))
            if (bp.isNotEmpty()) o.put("blood_pressure", JSONArray(bp.takeLast(16).map { b ->
                "${at(b.timestampMs, clock)} ${b.systolic}/${b.diastolic}" + (b.pulse?.let { " pulse $it" } ?: "") + (b.positionLabel?.let { " ($it)" } ?: "")
            }))
            if (body.isNotEmpty()) o.put("weigh_ins", JSONArray(body.map { b ->
                "${at(b.timestampMs, stamp)} ${mass(b.weightKg)} $unit" + (b.bodyFatPct?.let { ", body fat ${r1(it)}%" } ?: "")
            }))
            if (spo2.isNotEmpty()) o.put("spo2", JSONObject().put("readings", spo2.size).put("avg", spo2.map { it.spo2 }.average().roundToInt()).put("low", spo2.minOf { it.spo2 }))
            if (talk.isNotEmpty()) o.put("you_and_him", JSONArray(talk.takeLast(TALK_LINES).map { l ->
                JSONObject().put("at", at(l.t, clock)).put(if (l.who == "sarah") "you" else "him", l.forSarah().take(240)).apply { l.tag?.let { put("filed_as", it) } }
            }).also { if (talk.size > TALK_LINES) o.put("earlier_lines_not_shown", talk.size - TALK_LINES) })
        } else {
            // Day by day: what each day held, with a few of his own words so it still sounds like his day.
            val days = JSONArray()
            var day = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
            val last = Instant.ofEpochMilli(to).atZone(zone).toLocalDate()
            while (!day.isAfter(last)) {
                val a = maxOf(from, day.atStartOfDay(zone).toInstant().toEpochMilli())
                val b = minOf(to, day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1)
                val d = JSONObject().put("day", day.format(dayFmt))
                sessions.filter { it.startTimeMs in a..b }.takeIf { it.isNotEmpty() }?.let { ss ->
                    d.put("sessions", JSONArray(ss.map { s ->
                        sessionJson(s, withNotes = false).apply {
                            // A taste of what he said that session (first and last notes).
                            input.markers[s.id].orEmpty().filter { it.timestampMs in from..to }.sortedBy { it.timestampMs }.let { ms ->
                                listOfNotNull(ms.firstOrNull(), ms.lastOrNull().takeIf { ms.size > 1 }).takeIf { it.isNotEmpty() }?.let { two ->
                                    put("some_of_his_notes", JSONArray(two.map { "${at(it.timestampMs, clock)} ${it.note.ifBlank { it.label }.take(140)}" }))
                                }
                            }
                        }
                    }))
                }
                nights.firstOrNull { Instant.ofEpochMilli(it.endMs).atZone(zone).toLocalDate() == day }?.let { n ->
                    d.put("slept", "${span(n.asleepMin * 60_000L)}, score ${n.score}, in bed ${at(n.startMs, clock)} to ${at(n.endMs, clock)}")
                }
                glucose.filter { it.timestampMs in a..b }.takeIf { it.isNotEmpty() }?.let { g ->
                    val v = g.map { it.mgDl }
                    d.put("glucose", if (g.size == 1) "${v[0].roundToInt()} mg/dL" else "${g.size} readings, avg ${v.average().roundToInt()}, low ${v.min().roundToInt()}, high ${v.max().roundToInt()} mg/dL")
                }
                bp.filter { it.timestampMs in a..b }.takeIf { it.isNotEmpty() }?.let { l -> d.put("blood_pressure", JSONArray(l.takeLast(4).map { "${it.systolic}/${it.diastolic}" })) }
                body.filter { it.timestampMs in a..b }.lastOrNull()?.let { w -> d.put("weight_$unit", mass(w.weightKg)) }
                ReadingTrend.wornSummary(strap.filter { it.t in a..b })?.let { d.put("strap", it) }
                talk.filter { it.t in a..b }.let { t -> if (t.isNotEmpty()) d.put("talked_with_you", "${t.size} lines, ${at(t.first().t, clock)} to ${at(t.last().t, clock)}") }
                if (d.length() == 1) d.put("nothing_recorded", true)
                days.put(d)
                day = day.plusDays(1)
            }
            o.put("days", days)
            o.put("for_more", "Look at a single day or a few hours with look_back for every note, flag, reading and what you two said.")
        }
        if (sessions.isEmpty() && nights.isEmpty() && glucose.isEmpty() && bp.isEmpty() && body.isEmpty() && spo2.isEmpty() && talk.isEmpty() && strap.isEmpty())
            o.put("nothing_recorded", "No recordings, readings or conversation in this stretch, and the strap wasn't on.")
        else if (strap.isEmpty()) o.put("strap", "The strap wasn't on his skin in this stretch (or this was before the strap log began in 0.54), so there are no heart readings outside any recordings above.")
        return o
    }

    /**
     * 0.54: the strap log over the stretch, a few minutes a row, recording or not: how long it was on, the evening's
     * average, and where it ran high and low. Null when the strap wasn't on. Pure.
     */
    fun strapJson(strap: List<ReadingTrend.Minute>, from: Long, to: Long): JSONObject? {
        if (strap.isEmpty()) return null
        val first = strap.first().t; val last = strap.last().t + 60_000L
        val buckets = ReadingTrend.minuteBuckets(strap, from, to)
        if (buckets.isEmpty()) return null
        return JSONObject()
            .put("worn", "${at(first, clock)} to ${at(last, clock)}, on his skin ${span(strap.size * 60_000L)} of it")
            .put("whole_stretch", ReadingTrend.wornSummary(strap))
            .put("every_${buckets.first().minutes}_min", JSONArray(ReadingTrend.rows(buckets, { at(it, clock) }, maxRows = 72)))
            .put("key", ReadingTrend.KEY + " Rows are left out where the strap was off.")
    }

    /** Loads what the stretch needs and builds the digest. Full detail loads each session's data for flags (up to 4). */
    suspend fun gather(fromMs: Long, toMs: Long, full: Boolean = false): JSONObject = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val to = minOf(maxOf(fromMs, toMs), now)
        val from = maxOf(minOf(fromMs, toMs), to - MAX_SPAN_MS)
        val detailed = to - from <= DETAIL_MAX_MS || (full && to - from <= FULL_MAX_MS)
        val dao = MonitorHub.recorder.dao
        val sessions = runCatching { dao.observeSessions().first() }.getOrDefault(emptyList())
            .filter { it.startTimeMs <= to && (it.endTimeMs ?: now) >= from }
        val markers = sessions.associate { it.id to runCatching { dao.getMarkers(it.id) }.getOrDefault(emptyList()) }
        val flags = mutableMapOf<String, List<SessionFlag>>()
        val summaries = mutableMapOf<String, List<String>>()
        val readings = mutableMapOf<String, List<ReadingTrend.Sample>>()
        if (detailed) sessions.sortedByDescending { it.startTimeMs }.take(4).forEach { s ->
            runCatching { dao.getHr(s.id) }.getOrNull()?.let { rows -> readings[s.id] = rows.map(::sample) }
        }
        if (detailed) sessions.sortedByDescending { it.startTimeMs }.take(4).forEach { s ->
            runCatching { com.pulsepointlabs.sarahmonitor.session.SessionRepository.load(dao, s.id) }.getOrNull()?.let { data ->
                runCatching { flags[s.id] = com.pulsepointlabs.sarahmonitor.session.SessionFlags.detect(data) }
                runCatching { summaries[s.id] = com.pulsepointlabs.sarahmonitor.session.SessionAnalysis.plainSummary(data).drop(1) }
            }
        }
        build(from, to, now, full, Inputs(
            sessions, markers, flags, summaries,
            MonitorHub.sleepStore.nights.value, MonitorHub.glucose.items.value, MonitorHub.bp.items.value,
            MonitorHub.body.items.value, MonitorHub.spo2.items.value, SarahMemory.between(from, to),
            com.pulsepointlabs.sarahmonitor.vitals.BodyProfile.pounds.value, readings,
            runCatching { StrapLog.read(from, to) }.getOrDefault(emptyList())
        ))
    }
}
