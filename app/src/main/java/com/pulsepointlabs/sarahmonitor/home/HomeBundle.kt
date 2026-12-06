package com.pulsepointlabs.sarahmonitor.home

import com.pulsepointlabs.sarahmonitor.session.MarkerEntity
import com.pulsepointlabs.sarahmonitor.session.SensorEventEntity
import com.pulsepointlabs.sarahmonitor.session.SessionDao
import com.pulsepointlabs.sarahmonitor.session.SessionEntity
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataOutputStream
import java.io.File
import java.io.Writer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

/**
 * A finished session as plain files for the home base: JSON for the session row, events and sensor events; gzip'd CSV
 * (column names = the database's) for the samples; the raw ECG and accelerometer chunks as stored, framed
 * [startMs i64][endMs i64][sampleCount i32][bytes i32][data] little-endian. Gzip here writes no timestamp, so the same
 * data gives the same bytes and the PC can skip files it already has.
 */
object HomeBundle {
    const val SCHEMA = 8

    suspend fun build(dao: SessionDao, s: SessionEntity, dir: File, categoryLabel: String?, appVersion: String): JSONObject {
        val files = JSONArray()
        fun add(f: File) { if (f.exists()) files.put(JSONObject().put("name", f.name).put("size", f.length()).put("sha256", sha256(f))) }

        File(dir, "session.json").writeText(sessionJson(s, categoryLabel).toString()); add(File(dir, "session.json"))
        val markers = dao.getMarkers(s.id)
        File(dir, "markers.json").writeText(JSONArray(markers.map(::markerJson)).toString()); add(File(dir, "markers.json"))
        val events = dao.getSensorEvents(s.id)
        File(dir, "sensor_events.json").writeText(JSONArray(events.map(::eventJson)).toString()); add(File(dir, "sensor_events.json"))

        dao.getHr(s.id).takeIf { it.isNotEmpty() }?.let { rows ->
            csv(File(dir, "hr.csv.gz"), "timestampMs,bpm,rmssdMs,sdnnMs,pnn50Percent,load,contact,stress,breathsPerMin,motionMg,strokesPerMin,stroking,breathHold,breathSource,posture,inclineDeg,breathDepthPct") { w ->
                rows.forEach { r -> w.row(r.timestampMs, r.bpm, r.rmssdMs, r.sdnnMs, r.pnn50Percent, r.load, r.contact, r.stress, r.breathsPerMin, r.motionMg, r.strokesPerMin, r.stroking, r.breathHold, r.breathSource, r.posture, r.inclineDeg, r.breathDepthPct) }
            }
            add(File(dir, "hr.csv.gz"))
        }
        dao.getRr(s.id).takeIf { it.isNotEmpty() }?.let { rows ->
            csv(File(dir, "rr.csv.gz"), "timestampMs,rawMs,cleanMs,accepted,artifact,rejectionReason") { w ->
                rows.forEach { r -> w.row(r.timestampMs, r.rawMs, r.cleanMs, r.accepted, r.artifact, r.rejectionReason) }
            }
            add(File(dir, "rr.csv.gz"))
        }
        dao.getPelvic(s.id).takeIf { it.isNotEmpty() }?.let { rows ->
            csv(File(dir, "pelvic.csv.gz"), "timestampMs,pressureKpa,aboveRestKpa,holding,quality") { w ->
                rows.forEach { r -> w.row(r.timestampMs, r.pressureKpa, r.aboveRestKpa, r.holding, r.quality) }
            }
            add(File(dir, "pelvic.csv.gz"))
        }
        dao.getEmg(s.id).takeIf { it.isNotEmpty() }?.let { rows ->
            csv(File(dir, "emg.csv.gz"), "timestampMs,ch1,ch2,pct1,pct2") { w -> rows.forEach { r -> w.row(r.timestampMs, r.ch1, r.ch2, r.pct1, r.pct2) } }
            add(File(dir, "emg.csv.gz"))
        }
        dao.getEcg(s.id, Long.MIN_VALUE, Long.MAX_VALUE).takeIf { it.isNotEmpty() }?.let { chunks ->
            chunked(File(dir, "ecg.bin.gz")) { out -> chunks.forEach { frame(out, it.startMs, it.endMs, it.sampleCount, it.data) } }
            add(File(dir, "ecg.bin.gz"))
        }
        dao.getAcc(s.id, Long.MIN_VALUE, Long.MAX_VALUE).takeIf { it.isNotEmpty() }?.let { chunks ->
            chunked(File(dir, "acc.bin.gz")) { out -> chunks.forEach { frame(out, it.startMs, it.endMs, it.sampleCount, it.data) } }
            add(File(dir, "acc.bin.gz"))
        }
        val manifest = JSONObject().put("sessionId", s.id).put("startMs", s.startTimeMs).put("appVersion", appVersion).put("schema", SCHEMA).put("files", files)
        File(dir, "manifest.json").writeText(manifest.toString())
        return manifest
    }

    /** What, when it changes, means the session needs sending again (samples don't change once it has ended). */
    fun fingerprint(s: SessionEntity, markers: List<MarkerEntity>, events: List<SensorEventEntity>): String =
        sha256((sessionJson(s, null).toString() + JSONArray(markers.map(::markerJson)) + events.size).toByteArray()).take(24)

    fun sessionJson(s: SessionEntity, categoryLabel: String?) = JSONObject()
        .put("id", s.id).put("title", s.title).put("startTimeMs", s.startTimeMs).put("endTimeMs", s.endTimeMs ?: JSONObject.NULL)
        .put("notes", s.notes).put("averageHr", s.averageHr ?: JSONObject.NULL).put("minHr", s.minHr ?: JSONObject.NULL).put("maxHr", s.maxHr ?: JSONObject.NULL)
        .put("rmssdMs", s.rmssdMs ?: JSONObject.NULL).put("sdnnMs", s.sdnnMs ?: JSONObject.NULL).put("pnn50Percent", s.pnn50Percent ?: JSONObject.NULL)
        .put("hrvQuality", s.hrvQuality ?: JSONObject.NULL).put("pelvicMaxKpa", s.pelvicMaxKpa ?: JSONObject.NULL)
        .put("pelvicAverageKpa", s.pelvicAverageKpa ?: JSONObject.NULL).put("pelvicPulseCount", s.pelvicPulseCount ?: JSONObject.NULL)
        .put("pelvicLongestHoldS", s.pelvicLongestHoldS ?: JSONObject.NULL).put("markerCount", s.markerCount)
        .put("category", s.category ?: JSONObject.NULL).put("details", s.details ?: JSONObject.NULL)
        .apply { categoryLabel?.let { put("categoryLabel", it) } }

    fun markerJson(m: MarkerEntity) = JSONObject()
        .put("id", m.id).put("timestampMs", m.timestampMs).put("types", m.types).put("label", m.label).put("note", m.note)
        .put("wellbeing", m.wellbeing ?: JSONObject.NULL).put("selfStress", m.selfStress ?: JSONObject.NULL)
        .put("snapshot", m.snapshot ?: JSONObject.NULL).put("source", m.source ?: JSONObject.NULL)
        .put("endTimeMs", m.endTimeMs ?: JSONObject.NULL).put("uncertaintyS", m.uncertaintyS ?: JSONObject.NULL)

    private fun eventJson(e: SensorEventEntity) = JSONObject()
        .put("timestampMs", e.timestampMs).put("device", e.device).put("kind", e.kind).put("detail", e.detail)

    class Row(private val w: Writer) {
        fun row(vararg v: Any?) {
            w.write(v.joinToString(",") { x ->
                when (x) {
                    null -> ""
                    is Double -> if (x.isNaN()) "" else x.toString()
                    is String -> if (x.any { it == ',' || it == '"' || it == '\n' }) "\"" + x.replace("\"", "\"\"").replace('\n', ' ') + "\"" else x
                    else -> x.toString()
                }
            })
            w.write("\n")
        }
    }

    private inline fun csv(f: File, header: String, body: (Row) -> Unit) {
        GZIPOutputStream(f.outputStream().buffered(1 shl 16)).bufferedWriter().use { w -> w.write(header); w.write("\n"); body(Row(w)) }
    }

    private inline fun chunked(f: File, body: (DataOutputStream) -> Unit) {
        DataOutputStream(GZIPOutputStream(f.outputStream().buffered(1 shl 16))).use { body(it) }
    }

    private fun frame(out: DataOutputStream, start: Long, end: Long, count: Int, data: ByteArray) {
        val h = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).putLong(start).putLong(end).putInt(count).putInt(data.size)
        out.write(h.array()); out.write(data)
    }

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { inp -> val buf = ByteArray(1 shl 16); while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
}
