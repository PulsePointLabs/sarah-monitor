package com.pulsepointlabs.sarahmonitor.session

import android.content.Context
import com.pulsepointlabs.sarahmonitor.ble.EcgSample
import com.pulsepointlabs.sarahmonitor.core.HeartSnapshot
import com.pulsepointlabs.sarahmonitor.hrv.RrSampleEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Writes the live streams to the session database while a session is running. Rows are buffered and
 * flushed every 2 s; an unfinished session (app killed, phone restarted) carries on when the app comes back.
 */
class SessionRecorder(context: Context, private val scope: CoroutineScope) {
    val dao: SessionDao = SessionDatabase.get(context).dao()

    private val _active = MutableStateFlow<SessionEntity?>(null)
    val active: StateFlow<SessionEntity?> = _active

    private val lock = Any()
    private val mutex = Mutex()
    private var hr = mutableListOf<HrSampleEntity>()
    private var rr = mutableListOf<RrEntity>()
    private var pelvic = mutableListOf<PelvicSampleEntity>()
    private var emg = mutableListOf<EmgSampleEntity>()
    private var sensorEvents = mutableListOf<SensorEventEntity>()
    private val ecgTs = ArrayList<Long>()
    private val ecgUv = ArrayList<Int>()
    private var lastEcgTs = Long.MIN_VALUE
    private var ecgChunks = mutableListOf<EcgChunkEntity>()
    private val accT = ArrayList<Long>(); private val accX = ArrayList<Int>(); private val accY = ArrayList<Int>(); private val accZ = ArrayList<Int>()
    private var accChunks = mutableListOf<AccChunkEntity>()
    private var lastAccTs = Long.MIN_VALUE

    init {
        scope.launch(Dispatchers.IO) {
            _active.value = dao.getActiveSession()
            while (isActive) {
                delay(2_000L)
                flush()
                if (System.currentTimeMillis() - lastSummaryAt >= 30_000L) refreshLiveSummary()
            }
        }
    }

    suspend fun start(category: SessionCategory = SessionCategory.General, title: String? = null, details: String? = null): SessionEntity = mutex.withLock {
        _active.value?.let { return it }
        val now = System.currentTimeMillis()
        val session = SessionEntity(id = UUID.randomUUID().toString(), title = title ?: defaultTitle(now), startTimeMs = now, category = category.name, details = details)
        withContext(Dispatchers.IO) { dao.upsertSession(session) }
        synchronized(lock) { hr.clear(); rr.clear(); pelvic.clear(); emg.clear(); sensorEvents.clear(); ecgTs.clear(); ecgUv.clear(); ecgChunks.clear(); lastEcgTs = Long.MIN_VALUE; accT.clear(); accX.clear(); accY.clear(); accZ.clear(); accChunks.clear(); lastAccTs = Long.MIN_VALUE }
        _active.value = session
        session
    }

    private var lastSummaryAt = 0L

    /**
     * Keeps the recording's summary (averages, HRV, events, sparkline) current while it runs, so the session list
     * and review show it like any saved session. Holds the lock so it can't overwrite a session that just stopped.
     */
    suspend fun refreshLiveSummary() {
        mutex.withLock {
            val current = _active.value ?: return
            lastSummaryAt = System.currentTimeMillis()
            withContext(Dispatchers.IO) {
                runCatching {
                    val base = (dao.getSession(current.id) ?: current).copy(endTimeMs = null)
                    dao.upsertSession(dao.getMarkers(base.id).let { m -> SessionAnalysis.summarize(base, dao.getHr(base.id), dao.getRr(base.id), dao.getPelvic(base.id), m.size, m) })
                }
            }
        }
    }

    /** Stops recording. [endAt] puts the end back where it was (undoing a "continue" that wasn't wanted). */
    suspend fun stop(endAt: Long? = null): SessionEntity? {
        val session = mutex.withLock {
            val current = _active.value ?: return null
            _active.value = null
            current
        }
        flushEcg(force = true, sessionId = session.id)
        synchronized(lock) { packAcc(session.id) }
        flush(session.id)
        val endedAt = endAt ?: System.currentTimeMillis()
        return withContext(Dispatchers.IO) {
            // Read-modify-write under the lock, so a details edit at the same moment isn't lost.
            mutex.withLock {
                val ended = (dao.getSession(session.id) ?: session).copy(endTimeMs = endedAt)
                val summarized = dao.getMarkers(ended.id).let { m -> SessionAnalysis.summarize(ended, dao.getHr(ended.id), dao.getRr(ended.id), dao.getPelvic(ended.id), m.size, m) }
                dao.upsertSession(summarized)
                summarized
            }
        }
    }

    /**
     * Picks a stopped session back up: recording continues into it (the time in between shows as a gap), with
     * its type, devices and events intact and whatever the app has gained since.
     */
    suspend fun resume(id: String): SessionEntity? = mutex.withLock {
        if (_active.value != null) return null
        val s = withContext(Dispatchers.IO) { dao.getSession(id) } ?: return null
        val live = s.copy(endTimeMs = null)
        withContext(Dispatchers.IO) { dao.upsertSession(live) }
        synchronized(lock) { hr.clear(); rr.clear(); pelvic.clear(); emg.clear(); sensorEvents.clear(); ecgTs.clear(); ecgUv.clear(); ecgChunks.clear(); lastEcgTs = Long.MIN_VALUE; accT.clear(); accX.clear(); accY.clear(); accZ.clear(); accChunks.clear(); lastAccTs = Long.MIN_VALUE }
        _active.value = live
        live
    }

    /** When the session last got any data (saved or still buffered), or null for none. */
    suspend fun lastDataAt(id: String): Long? = withContext(Dispatchers.IO) { dao.lastDataAt(id) }

    /** Saves a session's details (live or past) without racing the summary refresh. */
    suspend fun updateDetails(id: String, json: String?) = withContext(Dispatchers.IO) { mutex.withLock { dao.setDetails(id, json) } }

    /** Raw H10 accelerometer at full rate, kept in chunks like the ECG (0.38+). */
    fun onAcc(batch: List<com.pulsepointlabs.sarahmonitor.ble.AccelerometerSample>) {
        val session = _active.value ?: return
        synchronized(lock) {
            batch.forEach {
                if (it.timestampMs <= lastAccTs) return@forEach
                lastAccTs = it.timestampMs
                accT += it.timestampMs; accX += it.xMilliG; accY += it.yMilliG; accZ += it.zMilliG
            }
            if (accT.size >= ACC_CHUNK_SAMPLES) packAcc(session.id)
        }
    }

    private fun packAcc(sessionId: String) {
        if (accT.isEmpty()) return
        val t = accT.toLongArray()
        accChunks += AccChunkEntity(sessionId = sessionId, startMs = t.first(), endMs = t.last(), sampleCount = t.size,
            data = AccCodec.encode(t.first(), t, accX.toIntArray(), accY.toIntArray(), accZ.toIntArray()))
        accT.clear(); accX.clear(); accY.clear(); accZ.clear()
    }

    /** What the strap's motion and breathing read at this heartbeat packet (0.38+). */
    data class BodyRead(
        val motionMg: Double? = null, val strokesPerMin: Double? = null, val stroking: Boolean? = null, val breathHold: Boolean? = null, val breathSource: String? = null,
        /** 0.49: posture (Posture name), trunk angle from upright (degrees), breathing depth as % of his usual in that posture. */
        val posture: String? = null, val inclineDeg: Double? = null, val breathDepthPct: Int? = null
    )

    fun onHeart(snapshot: HeartSnapshot, rrRows: List<RrSampleEntity>, stress: Int? = null, breathsPerMin: Double? = null, body: BodyRead = BodyRead()) {
        val session = _active.value ?: return
        val t = snapshot.updatedAtMs ?: return
        val bpm = snapshot.heartRate ?: return
        synchronized(lock) {
            hr += HrSampleEntity(
                sessionId = session.id, timestampMs = t, bpm = bpm, rmssdMs = snapshot.rmssdMs, sdnnMs = snapshot.sdnnMs,
                pnn50Percent = snapshot.pnn50Percent, load = snapshot.load.score, contact = snapshot.contact,
                stress = stress, breathsPerMin = breathsPerMin,
                motionMg = body.motionMg, strokesPerMin = body.strokesPerMin, stroking = body.stroking, breathHold = body.breathHold, breathSource = body.breathSource,
                posture = body.posture, inclineDeg = body.inclineDeg?.let { Math.round(it * 10) / 10.0 }, breathDepthPct = body.breathDepthPct
            )
            rrRows.forEach {
                rr += RrEntity(
                    sessionId = session.id, timestampMs = t, rawMs = it.rawIntervalMs, cleanMs = it.cleanIntervalMs,
                    accepted = it.accepted, artifact = it.artifact, rejectionReason = it.rejectionReason
                )
            }
        }
    }

    fun onPelvic(timestampMs: Long, pressureKpa: Double, aboveRestKpa: Double?, holding: Boolean, quality: String?) {
        val session = _active.value ?: return
        synchronized(lock) { pelvic += PelvicSampleEntity(sessionId = session.id, timestampMs = timestampMs, pressureKpa = pressureKpa, aboveRestKpa = aboveRestKpa, holding = holding, quality = quality) }
    }

    /** A sensor connection, calibration or quality change, kept with the recording. Ignored when not recording. */
    fun onSensorEvent(timestampMs: Long, device: String, kind: String, detail: String) {
        val session = _active.value ?: return
        synchronized(lock) { sensorEvents += SensorEventEntity(sessionId = session.id, timestampMs = timestampMs, device = device, kind = kind, detail = detail) }
    }

    fun onEmg(row: EmgSampleEntity) {
        val session = _active.value ?: return
        synchronized(lock) { emg += row.copy(sessionId = session.id) }
    }

    fun onEcg(batch: List<EcgSample>) {
        val session = _active.value ?: return
        synchronized(lock) {
            batch.forEach {
                if (it.timestampMs <= lastEcgTs) return@forEach
                lastEcgTs = it.timestampMs
                ecgTs += it.timestampMs
                ecgUv += it.microvolts
            }
        }
        flushEcg(force = false, sessionId = session.id)
    }

    private fun flushEcg(force: Boolean, sessionId: String) {
        synchronized(lock) {
            if (ecgTs.isEmpty() || (!force && ecgTs.size < ECG_CHUNK_SAMPLES)) return
            val ts = ecgTs.toLongArray()
            val uv = ecgUv.toIntArray()
            ecgChunks += EcgChunkEntity(sessionId = sessionId, startMs = ts.first(), endMs = ts.last(), sampleCount = ts.size, data = EcgCodec.encode(ts.first(), ts, uv))
            ecgTs.clear(); ecgUv.clear()
        }
    }

    private suspend fun flush(sessionId: String? = null) {
        val (h, r, p, e) = synchronized(lock) {
            val out = listOf(hr, rr, pelvic, ecgChunks)
            hr = mutableListOf(); rr = mutableListOf(); pelvic = mutableListOf(); ecgChunks = mutableListOf()
            out
        }
        val m = synchronized(lock) { emg.also { emg = mutableListOf() } }
        val acc = synchronized(lock) { accChunks.also { accChunks = mutableListOf() } }
        val ev = synchronized(lock) { sensorEvents.also { sensorEvents = mutableListOf() } }
        if (h.isEmpty() && r.isEmpty() && p.isEmpty() && e.isEmpty() && m.isEmpty() && ev.isEmpty() && acc.isEmpty()) return
        withContext(Dispatchers.IO) {
            runCatching {
                @Suppress("UNCHECKED_CAST")
                dao.insertHr(h as List<HrSampleEntity>); dao.insertRr(r as List<RrEntity>)
                @Suppress("UNCHECKED_CAST")
                dao.insertPelvic(p as List<PelvicSampleEntity>); dao.insertEcg(e as List<EcgChunkEntity>)
                if (m.isNotEmpty()) dao.insertEmg(m)
                if (ev.isNotEmpty()) dao.insertSensorEvents(ev)
                if (acc.isNotEmpty()) dao.insertAcc(acc)
            }
        }
    }

    suspend fun addMarker(timestampMs: Long, types: Set<String>, note: String, checkIn: CheckIn = CheckIn(), snapshot: String? = null): MarkerEntity? {
        val session = _active.value ?: return null
        val marker = MarkerEntity(
            UUID.randomUUID().toString(), session.id, timestampMs, MarkerTypes.join(types), MarkerTypes.label(types), note.trim(),
            wellbeing = checkIn.wellbeing, selfStress = checkIn.selfStress, snapshot = snapshot
        )
        withContext(Dispatchers.IO) { dao.upsertMarker(marker) }
        scope.launch(Dispatchers.IO) { flush(); refreshLiveSummary() }
        return marker
    }

    /**
     * Joins [earlierId] into [laterId] (a session split by a restart): every sample, event and mark moves over, the
     * session starts when the earlier one did and keeps its name, and the details are combined (the earlier setup,
     * the later wrap-up). The earlier session then no longer exists on its own.
     */
    suspend fun merge(earlierId: String, laterId: String): SessionEntity? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val a = dao.getSession(earlierId) ?: return@withLock null
            val b = dao.getSession(laterId) ?: return@withLock null
            if (a.active || b.active) return@withLock null
            dao.moveHr(a.id, b.id); dao.moveRr(a.id, b.id); dao.movePelvic(a.id, b.id); dao.moveSensorEvents(a.id, b.id)
            dao.moveEmg(a.id, b.id); dao.moveEcg(a.id, b.id); dao.moveAcc(a.id, b.id); dao.moveMarkers(a.id, b.id)
            val details = mergeDetails(a.details, b.details)
            val notes = listOf(a.notes, b.notes).filter { it.isNotBlank() }.joinToString("\n\n")
            val joined = b.copy(title = a.title, startTimeMs = minOf(a.startTimeMs, b.startTimeMs), endTimeMs = maxOf(a.endTimeMs ?: 0L, b.endTimeMs ?: 0L), details = details, notes = notes)
            val summarized = dao.getMarkers(joined.id).let { m -> SessionAnalysis.summarize(joined, dao.getHr(joined.id), dao.getRr(joined.id), dao.getPelvic(joined.id), m.size, m) }
            dao.upsertSession(summarized)
            dao.deleteSession(a.id)
            summarized
        }
    }

    /** Undo: removes a mark from the recording. */
    suspend fun deleteMarker(id: String) {
        withContext(Dispatchers.IO) { dao.deleteMarker(id) }
        scope.launch(Dispatchers.IO) { refreshLiveSummary() }
    }

    /**
     * Rewrites a mark's saved snapshot (e.g. a spoken climax he then confirmed or turned down), and optionally moves
     * it to [newTimestampMs] (a climax placed where the body shows it).
     */
    suspend fun updateMarkerSnapshot(sessionId: String, id: String, newTimestampMs: Long? = null, change: (org.json.JSONObject) -> Unit) = withContext(Dispatchers.IO) {
        val m = dao.getMarkers(sessionId).firstOrNull { it.id == id } ?: return@withContext
        val o = runCatching { org.json.JSONObject(m.snapshot ?: "{}") }.getOrDefault(org.json.JSONObject())
        change(o)
        dao.upsertMarker(m.copy(snapshot = o.toString(), timestampMs = newTimestampMs ?: m.timestampMs))
    }

    companion object {
        /** Details of two joined sessions: the earlier one's, with anything only the later one has added. Pure. */
        fun mergeDetails(earlier: String?, later: String?): String? {
            val a = runCatching { org.json.JSONObject(earlier ?: "{}") }.getOrDefault(org.json.JSONObject())
            val b = runCatching { org.json.JSONObject(later ?: "{}") }.getOrDefault(org.json.JSONObject())
            b.keys().forEach { k ->
                val v = a.opt(k)
                val empty = v == null || v == org.json.JSONObject.NULL || (v is String && v.isBlank()) ||
                    (v is org.json.JSONArray && v.length() == 0) || (v is org.json.JSONObject && v.length() == 0)
                if (empty) a.put(k, b.get(k))
            }
            return if (a.length() == 0) null else a.toString()
        }

        /**
         * Whether a saved mark counts as a climax for the response read: a spoken one he didn't confirm (or turned
         * down) doesn't. Pure.
         */
        fun climaxCounts(snapshot: String?): Boolean =
            runCatching { org.json.JSONObject(snapshot ?: "{}").optString("climax_status") }.getOrDefault("") !in setOf("unconfirmed", "rejected")

        private const val ECG_CHUNK_SAMPLES = 1_300 // about 10 s at 130 Hz
        private const val ACC_CHUNK_SAMPLES = 500   // 20 s at 25 Hz (or 5 s at 100 Hz)
        private val titleFormat = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a")
        fun defaultTitle(ms: Long): String = "Session · " + Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(titleFormat)
    }
}

/** Optional self-report attached to an event: how you feel (1–5) and how stressed (0–10). */
data class CheckIn(
    val wellbeing: Int? = null,
    val selfStress: Int? = null,
    /** Device this event is about (session details gear id). */
    val gearId: String? = null,
    /** Your verdict on the stress estimate at that moment: "right", "high" (reads too high) or "low". */
    val stressFeedback: String? = null
) {
    val empty: Boolean get() = wellbeing == null && selfStress == null
    val label: String?
        get() = listOfNotNull(wellbeing?.let { "feeling ${FEELINGS.getOrNull(it - 1) ?: it}" }, selfStress?.let { "stress $it/10" }).joinToString(" · ").ifBlank { null }

    companion object {
        val FEELINGS = listOf("awful", "low", "OK", "good", "great")
        fun of(m: MarkerEntity) = CheckIn(m.wellbeing, m.selfStress)
    }
}

/** What a recording is: everyday physiology, a kind of sexual session, or a mix (e.g. a 24 h recording). */
enum class SessionCategory(val label: String, val groups: List<MarkerTypes.Group>) {
    General("General", listOf(MarkerTypes.Group.General)),
    Masturbation("Masturbation", listOf(MarkerTypes.Group.Sexual)),
    Sexual("Sexual activity", listOf(MarkerTypes.Group.Sexual)),
    Exploration("Body exploration", listOf(MarkerTypes.Group.Procedure, MarkerTypes.Group.Sexual)),
    Hybrid("Hybrid (general + sexual)", listOf(MarkerTypes.Group.General, MarkerTypes.Group.Sexual, MarkerTypes.Group.Procedure)),
    /** Started automatically by a Kegel set (not offered in the record chooser). */
    Kegel("Kegel set", listOf(MarkerTypes.Group.General));

    val pickable: Boolean get() = this != Kegel

    val sexual: Boolean get() = MarkerTypes.Group.Sexual in groups

    companion object {
        fun of(id: String?): SessionCategory? = entries.firstOrNull { it.name == id }

        private const val PREFS = "sarahmonitor_session_category"
        /** The category picked last time (default for the next recording). */
        fun last(c: android.content.Context): SessionCategory =
            of(c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).getString("last", null)) ?: General
        fun remember(c: android.content.Context, cat: SessionCategory) =
            c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit().putString("last", cat.name).apply()
    }
}

/** Event types: SarahVS's general set plus sexual-response types, shown in two groups. */
object MarkerTypes {
    /** [Sensor] types are offered in every session type (on every tab), whatever the category's groups. */
    enum class Group(val title: String) { General("General"), Sexual("Sexual"), Procedure("Procedure steps"), Sensor("Sensor"), Voice("Asked Sarah") }

    /** [hint] says what the type means, for Claude sorting spoken notes (and anyone reading the code). */
    data class Type(val id: String, val label: String, val group: Group, val hint: String = "")

    val all = listOf(
        Type("event", "Event", Group.General, "anything that fits no other type"),
        Type("symptom", "Symptom", Group.General, "a physical symptom: headache, nausea, palpitations, dizziness, pain, cramping, tingling, shortness of breath"),
        Type("activity", "Activity", Group.General, "what he is doing or about to do: chores, walking, working, eating, showering, gaming, watching something, going to bed"),
        Type("position", "Position change", Group.General, "lying down, sitting up, standing, changing posture"),
        Type("void", "Voiding", Group.General, "urinating, peeing, voiding: hesitancy, the stream starting or stopping, dribbling, the clearing squeeze at the end, how much came out"),
        Type("intake", "Intake", Group.General, "food, water or other non-psychoactive drink"),
        Type("substance", "Substance", Group.General, "a psychoactive substance taken or felt: cannabis (indica, sativa, hybrid; smoked, vaped, edible), alcohol (beer, wine, liquor), caffeine (coffee, energy drink, soda), nicotine (vape, pouch, cigarette), a medication or supplement; also how strongly he feels it (buzzed, high, intoxicated, wired, overstimulated, coming down)"),
        Type("state", "How I feel", Group.General, "his mood or mental/energy state: relaxed, calm, anxious, stressed, irritable, tired, wired, overstimulated, focused, foggy, content, low, good"),
        Type("recovery", "Recovery", Group.General, "ONLY physiological recovery after exertion or a stress response: heart rate and breathing settling after effort. Not for feeling relaxed in general (use How I feel)"),
        Type("stimulation", "Stimulation", Group.Sexual, "sexual stimulation started, changed or stopped"),
        Type("arousal", "Arousal", Group.Sexual, "sexual arousal rising or falling"),
        Type("plateau", "Plateau", Group.Sexual, "high, steady sexual arousal"),
        // (No "edge" type: he doesn't edge. Old "edge" marks read as near climax; see [split].)
        Type("near", "Near climax", Group.Sexual, "close to orgasm: a near-climax build peaking or easing off on its own (never call it edging)"),
        Type("orgasm", "Orgasm", Group.Sexual, "orgasm"),
        Type("ejaculation", "Ejaculation", Group.Sexual, "ejaculation"),
        Type("resolution", "Resolution", Group.Sexual, "coming down after orgasm"),
        // 0.71: a catheter or an enema is a procedure step, never a sexual event (they sat in the Sexual group, so a
        // catheter note counted as sexual activity and a straight cath for post-void residual read as a sexual session).
        Type("catheter", "Catheter", Group.Procedure, "anything about a urethral catheter (straight cath or Foley): insertion, draining, the balloon, removal. A clinical procedure step, never a sexual event, even in a sexual session"),
        Type("enema", "Enema", Group.Procedure, "anything about an enema: a procedure step, never a sexual event"),
        // Procedure steps (body exploration): the device timeline, step by step.
        Type("prep", "Prep / lube", Group.Procedure, "preparing, cleaning, lubricating"),
        Type("insert", "Insertion start", Group.Procedure, "starting to insert a device"),
        Type("resistance", "Resistance", Group.Procedure, "resistance or tightness while inserting"),
        Type("seated", "Fully inserted", Group.Procedure, "device fully in place"),
        Type("balloon", "Balloon inflated", Group.Procedure, "inflating or deflating a balloon"),
        Type("urine", "Urine return", Group.Procedure, "urine flow or drainage"),
        Type("instill", "Instillation start", Group.Procedure, "fluid starting or continuing to go in"),
        Type("instill_end", "Instillation end", Group.Procedure, "fluid stopped going in"),
        Type("hold", "Retention / hold", Group.Procedure, "holding fluid in"),
        Type("urge", "Urge / cramp", Group.Procedure, "urge to defecate or void, cramping"),
        Type("release", "Release / expel", Group.Procedure, "letting fluid out, expelling"),
        Type("adjust", "Adjust / reposition", Group.Procedure, "adjusting or repositioning a device"),
        Type("remove", "Removal", Group.Procedure, "taking a device out"),
        Type("discomfort", "Discomfort", Group.Procedure, "pinch, pop, burning, pain during a procedure"),
        Type("landmark", "Landmark", Group.Procedure, "an anatomical landmark reached or passed: meatus, fossa navicularis, penile urethra, bulbar urethra (the bulb), external sphincter, prostatic urethra, bladder neck, bladder"),
        Type("size_up", "Size up", Group.Procedure, "moving to the next sound or dilator size (\"up to a fourteen\")"),
        Type("cramp", "Cramp", Group.Procedure, "a cramp, with where it is"),
        Type("pause", "Pause", Group.Procedure, "a pause in the procedure or the stimulation"),
        Type("estim_change", "E-stim change", Group.Procedure, "e-stim level, pads or mode changed"),
        // Said or noted in passing during any sexual / exploration session.
        Type("sensation", "Sensation", Group.Sexual, "a sensation he describes: warmth, pressure, fullness, tingling"),
        Type("finding", "Body finding", Group.Sexual, "something observed on his body: softening, swelling, flushing"),
        Type("erection", "Erection", Group.Sexual, "his erection now, ideally on the Erection Hardness Score 1–4 (flaccid = 1, getting hard = 3, rock hard = 4)"),
        // Putting the CIVET in or taking it out as planned: routine, never a problem (see SensorPlacement).
        Type("sensor_placement", "Sensor in / out", Group.Sensor, "the CIVET pressure sensor being put in, seated, inflated, deflated or taken out as planned: routine placement, NOT a problem"),
        // The measuring sensor itself (CIVET slipped, re-seated, re-inflated): stops pressure analysis until recalibrated.
        Type("sensor_issue", "Sensor problem", Group.Sensor, "ONLY when something went wrong with the CIVET sensor: it slipped, moved, fell or came out by itself, lost air, or had to be re-seated or re-inflated. Never for putting it in or taking it out as planned"),
        // A question he asked Sarah out loud (her answer is kept with it). Added by hands-free, never offered as a chip.
        Type("question", "Asked Sarah", Group.Voice, "a question for Sarah")
    )

    /**
     * Offered in every session type: what he took and how he feels matter whatever the session. 0.58: so does how he's
     * positioned (exam table, semi-Fowler, lithotomy): "positioning myself on the table" was filed as a plain event.
     * 0.59: so does voiding ("stream started… finished" was filed as a plain event).
     */
    private val EVERYWHERE = setOf("event", "substance", "state", "symptom", "position", "void")
    fun inGroup(group: Group): List<Type> = all.filter { it.group == group }

    /** Types offered for a session with these groups: its own groups, the sensor types, and substance / feeling / symptom. */
    /**
     * 0.71: the groups a session offers: its category's, plus procedure steps whenever a procedure is part of it (a
     * masturbation session with a catheter in still offers Catheter and Removal). Pure; unit-tested.
     */
    fun groupsFor(category: SessionCategory, activities: List<Activity>): List<Group> =
        if (activities.any { it.lane == Lane.Exploration } && Group.Procedure !in category.groups) category.groups + Group.Procedure else category.groups

    fun offered(groups: List<Group>): List<Type> = all.filter { it.group in groups || it.group == Group.Sensor || it.id in EVERYWHERE }

    fun join(types: Set<String>): String = all.map { it.id }.filter { it in types }.ifEmpty { listOf("event") }.joinToString(",")
    /** Saved types → a set. Old "edge" marks read as "near" (near-climax build). */
    fun split(types: String): Set<String> = types.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { if (it == "edge") "near" else it }.toSet()
    fun label(types: Set<String>): String = all.filter { it.id in types }.joinToString(" + ") { it.label }.ifEmpty { "Event" }
}
