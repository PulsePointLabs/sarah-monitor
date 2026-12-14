package com.pulsepointlabs.sarahhome

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

/**
 * The store of record: plain folders anything can open (Python, Excel, Claude Code), never overwritten.
 *
 *   sessions/2026/12/2026-12-03_1743_3f2a9c1e/   manifest.json, session.json, markers.json, hr.csv.gz, ecg.bin.gz ...
 *                                                 report.json + series.json (worked out here), rev-0001/ (older files)
 *   memory/conversation.jsonl                     everything he and Sarah said, kept for good
 *   records/                                      blood pressure, glucose, weigh-ins, SpO2 (as the phone keeps them)
 *   logs/<device>/                                crash logs
 *   trash/                                        sessions deleted on the phone (nothing is erased here)
 *   config/                                       paired devices, Sarah's key
 *
 * The index (session id -> folder) is rebuilt from the folders at start, so the folders are the only truth.
 */
class Archive(val root: File) {
    val sessionsDir = File(root, "sessions")
    private val stagingDir = File(root, "staging")
    val trashDir = File(root, "trash")
    val recordsDir = File(root, "records")
    val logsDir = File(root, "logs")
    val configDir = File(root, "config")
    private val index = ConcurrentHashMap<String, File>()
    val memory = Memory(File(root, "memory/conversation.jsonl"))

    init {
        listOf(sessionsDir, stagingDir, trashDir, recordsDir, logsDir, configDir).forEach { it.mkdirs() }
        scan()
    }

    /** Rebuilds the id -> folder index from the manifests on disk. */
    fun scan() {
        index.clear()
        sessionsDir.walkTopDown().filter { it.name == "manifest.json" }.forEach { f ->
            runCatching { index[JSONObject(f.readText()).getString("sessionId")] = f.parentFile }
        }
    }

    fun ids(): Set<String> = index.keys.toSet()
    fun folder(id: String): File? = index[id]

    class Missing(val names: List<String>) : Exception("missing files: $names")

    /** Of the files the phone means to send, those this side doesn't already have (current or staged) with that hash. */
    fun need(id: String, manifest: JSONObject): List<String> {
        requireId(id)
        val current = index[id]
        return files(manifest).filter { (name, sha) ->
            val have = current?.let { File(it, name) }?.takeIf { it.exists() }?.let { sha256(it) }
            val staged = File(File(stagingDir, id), name).takeIf { it.exists() }?.let { sha256(it) }
            have != sha && staged != sha
        }.map { it.first }
    }

    /** Takes one file into staging; false if what arrived doesn't match [sha] (the phone sends it again). */
    fun stage(id: String, name: String, sha: String, body: InputStream): Boolean {
        requireId(id); requireName(name)
        val dir = File(stagingDir, id).apply { mkdirs() }
        val part = File(dir, "$name.part")
        val md = MessageDigest.getInstance("SHA-256")
        part.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = body.read(buf); if (n < 0) break; md.update(buf, 0, n); out.write(buf, 0, n) }
        }
        val got = md.digest().joinToString("") { "%02x".format(it) }
        if (!got.equals(sha, ignoreCase = true)) { part.delete(); return false }
        val dest = File(dir, name)
        dest.delete()
        if (!part.renameTo(dest)) { part.copyTo(dest, overwrite = true); part.delete() }
        return true
    }

    data class Committed(val revision: Int, val folder: File, val changed: List<String>)

    /**
     * Puts a session's staged files in place. Every file in the manifest must be here (staged or already current with
     * the same hash), or [Missing]. A file that changes keeps its old copy in rev-NNNN/, so nothing is ever lost.
     */
    @Synchronized
    fun commit(id: String, manifest: JSONObject): Committed {
        requireId(id)
        val wanted = files(manifest)
        // 0.71.1 (audit finding 9): a staged file only counts if its bytes match this manifest's hash. A stale file
        // from an earlier revision or a delayed retry used to be accepted just for existing. A mismatch is thrown away
        // and asked for again; nothing moves until every incoming file checks out.
        val stagedDir = File(stagingDir, id)
        val wantedSha = wanted.toMap()
        val stale = stagedDir.listFiles()?.filter { f -> wantedSha[f.name]?.let { !sha256(f).equals(it, ignoreCase = true) } ?: false }.orEmpty()
        stale.forEach { it.delete() }
        val missing = need(id, manifest).filter { name -> !File(stagedDir, name).exists() }
        if (missing.isNotEmpty()) throw Missing(missing)
        val startMs = manifest.optLong("startMs", 0L).takeIf { it > 0 } ?: System.currentTimeMillis()
        val folder = index[id] ?: File(sessionsDir, folderName(id, startMs))
        folder.mkdirs()
        val oldManifest = File(folder, "manifest.json").takeIf { it.exists() }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
        val oldRev = oldManifest?.optInt("revision", 0) ?: 0
        val staged = File(stagingDir, id)
        val changed = mutableListOf<String>()
        for ((name, sha) in wanted) {
            val incoming = File(staged, name)
            if (!incoming.exists()) continue // already current with this hash
            val target = File(folder, name)
            if (target.exists()) {
                if (sha256(target).equals(sha, ignoreCase = true)) { incoming.delete(); continue }
                val keep = File(folder, "rev-%04d".format(oldRev)).apply { mkdirs() }
                target.renameTo(File(keep, name))
            }
            if (!incoming.renameTo(target)) { incoming.copyTo(target, overwrite = true); incoming.delete() }
            changed += name
        }
        staged.deleteRecursively()
        val revision = if (oldManifest == null) 1 else if (changed.isEmpty()) oldRev else oldRev + 1
        val out = JSONObject(manifest.toString())
            .put("sessionId", id).put("revision", revision).put("committedAt", System.currentTimeMillis())
        // Written whole, then swapped in, so a crash mid-write never leaves a half manifest.
        val tmp = File(folder, "manifest.json.tmp"); tmp.writeText(out.toString(2))
        java.nio.file.Files.move(tmp.toPath(), File(folder, "manifest.json").toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        index[id] = folder
        return Committed(revision, folder, changed)
    }

    /** Deleted on the phone: the folder moves to trash/ with the date. Nothing is erased here. */
    @Synchronized
    fun trash(id: String): Boolean {
        requireId(id)
        val folder = index.remove(id) ?: return false
        val day = DateTimeFormatter.ofPattern("yyyy-MM-dd").format(Instant.now().atZone(ZoneId.systemDefault()))
        val dest = File(trashDir, "${day}_${folder.name}")
        if (!folder.renameTo(dest)) { folder.copyRecursively(dest, overwrite = true); folder.deleteRecursively() }
        return true
    }

    /** A health record file from the phone (latest copy, the one before kept in records/old/). */
    fun putRecord(name: String, incoming: ByteArray, replace: Boolean = false) {
        require(name in RECORDS) { "not a record file: $name" }
        val list = runCatching { JSONArray(String(incoming)) }.getOrElse { throw IllegalArgumentException("not a JSON list") }
        val f = File(recordsDir, name)
        // 0.62: Sarah's notebook and the head-to-toe findings are kept by id, and a removal stays in the list marked,
        // so what the PC has is never dropped: a freshly installed phone sending its nearly empty copy used to
        // replace everything (Dec 10). Anything the phone has wins for its own ids.
        // 0.71.1 (audit finding 4): readings (BP, glucose, weight, SpO2) are merged by time too, unless the phone says
        // it has restored and its copy is the whole story (replace=1, so a reading he deleted stays deleted). A phone
        // that hadn't restored used to send its few readings and the PC's full history was replaced.
        val body = when {
            !f.exists() -> incoming
            name in BY_ID -> mergeById(record(name), list).toString().toByteArray()
            !replace -> mergeByTime(record(name), list).toString().toByteArray()
            else -> incoming
        }
        if (f.exists()) {
            if (f.readBytes().contentEquals(body)) return
            val old = File(recordsDir, "old").apply { mkdirs() }
            f.copyTo(File(old, name.removeSuffix(".json") + "." + System.currentTimeMillis() + ".json"), overwrite = true)
            // Keep the last 10 copies of each.
            old.listFiles { x -> x.name.startsWith(name.removeSuffix(".json") + ".") }?.sortedByDescending { it.name }?.drop(10)?.forEach { it.delete() }
        }
        val tmp = File(recordsDir, "$name.tmp"); tmp.writeBytes(body)
        f.delete(); tmp.renameTo(f)
    }

    /** 0.54: the phone's strap log for one day (records/strap/2026-12-07.csv), replaced whole each time it changes. */
    fun putStrap(day: String, body: ByteArray) {
        require(DAY.matches(day)) { "bad day: $day" }
        val text = String(body)
        require(text.startsWith(com.pulsepointlabs.sarahmonitor.core.ReadingTrend.MINUTE_HEADER)) { "not a strap log" }
        val dir = File(recordsDir, "strap").apply { mkdirs() }
        val tmp = File(dir, "$day.csv.tmp"); tmp.writeBytes(body)
        val f = File(dir, "$day.csv"); f.delete(); tmp.renameTo(f)
    }

    /** Strap-log minutes from [from] to [to]. */
    fun strap(from: Long, to: Long): List<com.pulsepointlabs.sarahmonitor.core.ReadingTrend.Minute> {
        val z = ZoneId.systemDefault()
        val dir = File(recordsDir, "strap")
        val out = mutableListOf<com.pulsepointlabs.sarahmonitor.core.ReadingTrend.Minute>()
        var day = Instant.ofEpochMilli(from).atZone(z).toLocalDate()
        val last = Instant.ofEpochMilli(to).atZone(z).toLocalDate()
        while (!day.isAfter(last)) {
            File(dir, "$day.csv").takeIf { it.exists() }?.useLines { ls ->
                ls.mapNotNull(com.pulsepointlabs.sarahmonitor.core.ReadingTrend::parseMinute).filter { it.t in from..to }.forEach { out += it }
            }
            day = day.plusDays(1)
        }
        return out.sortedBy { it.t }
    }

    fun strapDays(): Int = File(recordsDir, "strap").listFiles { f -> f.name.endsWith(".csv") }?.size ?: 0

    fun record(name: String): JSONArray = File(recordsDir, name).takeIf { it.exists() }?.let { runCatching { JSONArray(it.readText()) }.getOrNull() } ?: JSONArray()

    // ---- 0.62: Sarah's photos, copied from the phone so a reinstall or a new phone gets them back -------------------

    val photosDir = File(root, "photos")

    fun putPhoto(name: String, body: ByteArray) {
        require(PHOTO.matches(name)) { "bad photo name" }
        require(body.size in 100..20_000_000 && body[0] == 0xFF.toByte() && body[1] == 0xD8.toByte()) { "not a JPEG" }
        photosDir.mkdirs()
        val f = File(photosDir, name)
        if (f.exists() && f.length() == body.size.toLong()) return
        val tmp = File(photosDir, "$name.tmp"); tmp.writeBytes(body); f.delete(); tmp.renameTo(f)
    }

    fun photoNames(): List<String> = photosDir.listFiles { x -> PHOTO.matches(x.name) }?.map { it.name }?.sorted() ?: emptyList()

    fun photo(name: String): File? = name.takeIf { PHOTO.matches(it) }?.let { File(photosDir, it) }?.takeIf { it.exists() }

    fun putLog(device: String, name: String, body: ByteArray) {
        val safeDevice = device.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40).ifBlank { "phone" }
        val safeName = name.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(80)
        File(logsDir, safeDevice).apply { mkdirs() }.let { File(it, safeName).writeBytes(body) }
    }

    fun readJson(id: String, name: String): JSONObject? = index[id]?.let { File(it, name) }?.takeIf { it.exists() }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
    fun readArray(id: String, name: String): JSONArray = index[id]?.let { File(it, name) }?.takeIf { it.exists() }?.let { runCatching { JSONArray(it.readText()) }.getOrNull() } ?: JSONArray()

    companion object {
        /** Health records, and (0.51) Sarah's notebook and his head-to-toe findings (words only, no photos). */
        /** Records whose entries have an id and keep removals marked: merged rather than replaced. */
        val BY_ID = setOf("sarah_notebook.json", "anatomy_findings.json", "photo_info.json")

        /** [kept] with [incoming] laid over it by id (incoming wins), in time order. Pure; unit-tested. */
        fun mergeById(kept: JSONArray, incoming: JSONArray): JSONArray {
            val byId = LinkedHashMap<String, JSONObject>()
            for (a in listOf(kept, incoming)) for (i in 0 until a.length()) a.optJSONObject(i)?.let { o -> o.optString("id").takeIf { it.isNotBlank() }?.let { byId[it] = o } }
            return JSONArray(byId.values.sortedBy { it.optLong("t") })
        }

        /** [kept] with [incoming] laid over it by reading time (incoming wins at the same time), in time order. Pure; unit-tested. */
        fun mergeByTime(kept: JSONArray, incoming: JSONArray): JSONArray {
            val byT = java.util.TreeMap<Long, JSONObject>()
            for (a in listOf(kept, incoming)) for (i in 0 until a.length()) a.optJSONObject(i)?.let { o -> if (o.has("t")) byT[o.getLong("t")] = o }
            return JSONArray(byT.values.toList())
        }

        val RECORDS = setOf("bp_readings.json", "glucose_readings.json", "body_readings.json", "spo2_readings.json", "sarah_notebook.json", "anatomy_findings.json", "photo_info.json")
        private val PHOTO = Regex("^[0-9]{10,16}-[A-Za-z0-9]{1,12}\\.jpg$")
        private val DAY = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$")
        private val ID = Regex("^[A-Za-z0-9_-]{4,80}$")
        private val NAME = Regex("^[a-z0-9_]{1,40}\\.(json|csv\\.gz|bin\\.gz)$")
        fun requireId(id: String) = require(ID.matches(id)) { "bad session id" }
        fun requireName(name: String) = require(NAME.matches(name) && name != "manifest.json") { "bad file name: $name" }

        fun files(manifest: JSONObject): List<Pair<String, String>> {
            val a = manifest.optJSONArray("files") ?: JSONArray()
            return (0 until a.length()).map { a.getJSONObject(it) }.map { it.getString("name").also(::requireName) to it.getString("sha256").lowercase() }
        }

        fun folderName(id: String, startMs: Long): String {
            val z = Instant.ofEpochMilli(startMs).atZone(ZoneId.systemDefault())
            return DateTimeFormatter.ofPattern("yyyy/MM/yyyy-MM-dd_HHmm").format(z) + "_" + id.filter { it.isLetterOrDigit() }.take(8)
        }

        fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { inp -> val buf = ByteArray(64 * 1024); while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    }
}

/** Everything he and Sarah said, appended and kept for good (the phone keeps 90 days). */
class Memory(private val file: File) {
    /** [extra]: everything else the phone sent with the line (his own words under a photo label, voice or typed, what it replied to, the readings), kept so a restore gets it all back (audit finding 5). */
    data class Line(val t: Long, val who: String, val text: String, val tag: String?, val photos: List<String> = emptyList(), val extra: JSONObject? = null)
    private val lines = mutableListOf<Line>()
    private val seen = HashSet<String>()

    init {
        file.parentFile.mkdirs()
        if (file.exists()) file.forEachLine { l ->
            runCatching { add(lineOf(JSONObject(l)), write = false) }
        }
    }

    private fun key(l: Line) = "${l.t}|${l.who}|${l.text.hashCode()}"

    @Synchronized
    fun add(l: Line, write: Boolean = true): Boolean {
        if (l.text.isBlank() || !seen.add(key(l))) return false
        val i = lines.indexOfLast { it.t <= l.t }
        lines.add(i + 1, l)
        if (write) file.appendText(json(l).toString() + "\n")
        return true
    }

    @Synchronized fun between(from: Long, to: Long): List<Line> = lines.filter { it.t in from..to }

    companion object {
        private val BASE = setOf("t", "who", "text", "tag", "photos")
        fun lineOf(o: JSONObject) = Line(o.getLong("t"), o.getString("who"), o.getString("text"), o.optString("tag").ifBlank { null },
            o.optJSONArray("photos")?.let { p -> (0 until p.length()).map { p.getString(it) } } ?: emptyList(),
            JSONObject().also { x -> o.keys().forEach { k -> if (k !in BASE) x.put(k, o.get(k)) } }.takeIf { it.length() > 0 })
        fun json(l: Line) = JSONObject().put("t", l.t).put("who", l.who).put("text", l.text).put("tag", l.tag ?: "")
            .apply { if (l.photos.isNotEmpty()) put("photos", JSONArray(l.photos)); l.extra?.let { x -> x.keys().forEach { k -> put(k, x.get(k)) } } }
    }
    @Synchronized fun size() = lines.size
    @Synchronized fun last(): Line? = lines.lastOrNull()
}
