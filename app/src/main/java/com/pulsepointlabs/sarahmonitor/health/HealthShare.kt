package com.pulsepointlabs.sarahmonitor.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import com.pulsepointlabs.sarahmonitor.core.ReadingTrend
import com.pulsepointlabs.sarahmonitor.core.StrapLog
import com.pulsepointlabs.sarahmonitor.session.HrSampleEntity
import com.pulsepointlabs.sarahmonitor.session.SessionDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 0.73: Sarah Monitor writes his heart rate, HRV (RMSSD) and breathing rate into Health Connect, so any app he lets
 * read Health Connect (ChatGPT, Claude) sees the same numbers Sarah does. Recordings go in beat-level (about one
 * heart-rate sample a second); strap time outside recordings goes in as the strap log's minute averages. HRV and
 * breathing go in one value a minute. Every record carries a fixed client id, so writing the same minute twice
 * updates it instead of making a duplicate, and a re-run after a crash or reinstall is harmless.
 *
 * Load, ectopy, flags, pressure and the raw ECG have no Health Connect type; they stay on the phone and the home base.
 */
object HealthShare {
    val writePermissions: Set<String> = setOf(
        HealthPermission.getWritePermission(HeartRateRecord::class),
        HealthPermission.getWritePermission(HeartRateVariabilityRmssdRecord::class),
        HealthPermission.getWritePermission(RespiratoryRateRecord::class)
    )

    private const val PASS_MS = 5 * 60_000L
    /** Past days written per pass, so a first-time backfill doesn't trip Health Connect's write limits. */
    private const val DAYS_PER_PASS = 4
    private const val BATCH = 500

    private val _status = MutableStateFlow("Health Connect: not checked yet")
    /** One line for the Devices page: what's being shared and how far it's got. */
    val status: StateFlow<String> = _status

    private var started = false
    /** 0.75.2: bumped when access is granted, so sharing starts right away instead of at the next 5-minute pass. */
    private val wake = MutableStateFlow(0)
    fun kick() { wake.value++ }

    fun start(context: Context, scope: CoroutineScope, dao: SessionDao) {
        if (started) return
        started = true
        val app = context.applicationContext
        scope.launch {
            delay(20_000L)
            while (isActive) {
                runCatching { pass(app, dao) }.onFailure { _status.value = "Health Connect: couldn't write (${it.javaClass.simpleName}); trying again in 5 min" }
                val seen = wake.value
                kotlinx.coroutines.withTimeoutOrNull(PASS_MS) { wake.first { it != seen } }
            }
        }
    }

    private suspend fun pass(context: Context, dao: SessionDao) {
        if (HealthConnectClient.getSdkStatus(context) != HealthConnectClient.SDK_AVAILABLE) {
            _status.value = "Health Connect isn't available on this phone"; return
        }
        val client = HealthConnectClient.getOrCreate(context)
        if (!client.permissionController.getGrantedPermissions().containsAll(writePermissions)) {
            _status.value = "Not shared to Health Connect yet: tap Health Connect and allow heart rate, HRV and breathing"; return
        }
        val prefs = context.getSharedPreferences("sarahmonitor_health_share", Context.MODE_PRIVATE)
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val sessions = dao.allSessions()
        val windows = sessions.map { it.startTimeMs to (it.endTimeMs ?: now) }
        var written = 0

        // Finished recordings, beat level, once each.
        val done = prefs.getStringSet("sessions", emptySet())!!.toMutableSet()
        for (s in sessions) {
            if (s.endTimeMs == null || s.id in done) continue
            val records = HealthPlan.session(s.id, dao.getHr(s.id), zone).map(::toRecord)
            records.chunked(BATCH).forEach { client.insertRecords(it) }
            written += records.size
            done += s.id
            prefs.edit().putStringSet("sessions", done.toSet()).apply()
        }

        // The strap log, day by day from the oldest file, today on every pass.
        val today = LocalDate.now(zone)
        val first = StrapLog.folder()?.listFiles()?.mapNotNull { runCatching { LocalDate.parse(it.name.removeSuffix(".csv")) }.getOrNull() }?.minOrNull()
        val doneThrough = prefs.getString("strap_through", null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        var day = doneThrough?.plusDays(1) ?: first ?: today
        var pastDays = 0
        while (!day.isAfter(today) && pastDays < DAYS_PER_PASS) {
            val from = day.atStartOfDay(zone).toInstant().toEpochMilli()
            val to = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
            val records = HealthPlan.strap(StrapLog.read(from, minOf(to, now - 60_000L)), windows, zone).map(::toRecord)
            records.chunked(BATCH).forEach { client.insertRecords(it) }
            written += records.size
            if (day.isBefore(today)) { prefs.edit().putString("strap_through", day.toString()).apply(); pastDays++ }
            day = day.plusDays(1)
        }
        val through = prefs.getString("strap_through", null)
        val behind = through != null && LocalDate.parse(through).isBefore(today.minusDays(1))
        val clock = java.time.format.DateTimeFormatter.ofPattern("h:mm a")
        _status.value = "Shared to Health Connect: heart rate, HRV and breathing · last check " +
            Instant.ofEpochMilli(now).atZone(zone).format(clock) +
            (if (behind) " · still catching up (through $through)" else "") +
            (if (written > 0) " · $written new" else "")
    }

    private val strap = Device(Device.TYPE_CHEST_STRAP, "Polar", "H10")

    internal fun toRecord(p: HealthPlan.Planned): Record {
        val meta = Metadata.autoRecorded(strap, p.id, p.version)
        val start = Instant.ofEpochMilli(p.startMs)
        val offset = p.zone.rules.getOffset(start)
        return when (p) {
            is HealthPlan.Planned.Heart -> {
                val end = Instant.ofEpochMilli(p.endMs)
                HeartRateRecord(start, offset, end, p.zone.rules.getOffset(end), p.samples.map { HeartRateRecord.Sample(Instant.ofEpochMilli(it.first), it.second) }, meta)
            }
            is HealthPlan.Planned.Hrv -> HeartRateVariabilityRmssdRecord(start, offset, p.rmssdMs, meta)
            is HealthPlan.Planned.Breathing -> RespiratoryRateRecord(start, offset, p.perMin, meta)
        }
    }
}

/** What goes into Health Connect, worked out without touching it (so it can be tested on real recordings). */
object HealthPlan {
    sealed class Planned(val id: String, val version: Long, val startMs: Long, val zone: ZoneId) {
        class Heart(id: String, version: Long, startMs: Long, val endMs: Long, val samples: List<Pair<Long, Long>>, zone: ZoneId) : Planned(id, version, startMs, zone)
        class Hrv(id: String, t: Long, val rmssdMs: Double, zone: ZoneId) : Planned(id, 1, t, zone)
        class Breathing(id: String, t: Long, val perMin: Double, zone: ZoneId) : Planned(id, 1, t, zone)
    }

    const val CHUNK_MS = 10 * 60_000L
    private fun minuteOf(t: Long) = t - Math.floorMod(t, 60_000L)
    private fun hrvOk(v: Double?) = v != null && v.isFinite() && v in 1.0..200.0
    private fun breathOk(v: Double?) = v != null && v.isFinite() && v in 3.0..60.0
    private fun rounded(v: Double) = Math.round(v * 10) / 10.0

    /** One finished recording: every on-skin heart-rate sample in 10-minute records, plus HRV and breathing per minute. */
    fun session(sessionId: String, rows: List<HrSampleEntity>, zone: ZoneId): List<Planned> {
        val good = rows.filter { it.contact != false && it.bpm in 25..250 }.sortedBy { it.timestampMs }
        if (good.isEmpty()) return emptyList()
        val out = mutableListOf<Planned>()
        good.groupBy { it.timestampMs - Math.floorMod(it.timestampMs - good.first().timestampMs, CHUNK_MS) }.forEach { (start, chunk) ->
            val samples = chunk.distinctBy { it.timestampMs }.map { it.timestampMs to it.bpm.toLong() }
            out += Planned.Heart("sm-hr-$sessionId-$start", 1, samples.first().first, samples.last().first + 1_000L, samples, zone)
        }
        good.groupBy { minuteOf(it.timestampMs) }.forEach { (m, minute) ->
            minute.mapNotNull { it.rmssdMs }.filter(::hrvOk).takeIf { it.isNotEmpty() }?.let { out += Planned.Hrv("sm-hrv-$m", m, rounded(it.average()), zone) }
            minute.mapNotNull { it.breathsPerMin }.filter(::breathOk).takeIf { it.isNotEmpty() }?.let { out += Planned.Breathing("sm-br-$m", m, rounded(it.average()), zone) }
        }
        return out
    }

    /**
     * Strap-log minutes: heart rate as one record an hour (a sample a minute, the minute's average) for minutes outside
     * any recording (recordings go in beat-level instead), HRV and breathing per minute everywhere. The hour record's
     * version is its sample count, so as the hour fills in, Health Connect takes the fuller copy.
     */
    fun strap(minutes: List<ReadingTrend.Minute>, recordings: List<Pair<Long, Long>>, zone: ZoneId): List<Planned> {
        val out = mutableListOf<Planned>()
        fun recorded(t: Long) = recordings.any { (a, b) -> t + 60_000L > a && t <= b }
        minutes.filter { !recorded(it.t) && it.bpm in 25.0..250.0 }.groupBy { it.t - Math.floorMod(it.t, 3_600_000L) }.forEach { (hour, ms) ->
            val samples = ms.sortedBy { it.t }.map { it.t to Math.round(it.bpm) }
            out += Planned.Heart("sm-strap-hr-$hour", samples.size.toLong(), samples.first().first, samples.last().first + 60_000L, samples, zone)
        }
        minutes.forEach { m ->
            m.rmssd?.takeIf(::hrvOk)?.let { out += Planned.Hrv("sm-hrv-${m.t}", m.t, rounded(it), zone) }
            m.breaths?.takeIf(::breathOk)?.let { out += Planned.Breathing("sm-br-${m.t}", m.t, rounded(it), zone) }
        }
        return out
    }
}
