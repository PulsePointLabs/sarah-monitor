package com.pulsepointlabs.sarahhome

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.Executors

/**
 * The home base's one process. It listens on 127.0.0.1 only; Tailscale serve puts it on the tailnet with a real
 * HTTPS certificate, so nothing is open to the internet or even the home Wi-Fi.
 *
 *  /v1/...   the phone (a paired device's token on every call except ping and pair)
 *  /api/...  the web pages (JSON)
 *  /         the web pages
 */
class Server(val archive: Archive, val devices: Devices, val brain: Brain, val version: String, private val log: (String) -> Unit, val alerts: Alerts? = null) {
    @Volatile var lastSync: JSONObject? = null; private set

    fun start(port: Int): HttpServer {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", port), 32)
        http.executor = Executors.newFixedThreadPool(8)
        http.createContext("/") { ex -> runCatching { route(ex) }.onFailure { e ->
            log("error ${ex.requestMethod} ${ex.requestURI.path}: ${e.javaClass.simpleName} ${e.message?.take(160)}")
            runCatching { send(ex, if (e is IllegalArgumentException) 400 else 500, JSONObject().put("error", e.message ?: e.javaClass.simpleName)) }
        }; ex.close() }
        http.start()
        return http
    }

    private fun route(ex: HttpExchange) {
        val path = ex.requestURI.rawPath
        val method = ex.requestMethod
        val parts = path.trim('/').split('/').map { URLDecoder.decode(it, Charsets.UTF_8) }
        when {
            path.startsWith("/v1/") -> phone(ex, method, parts.drop(1))
            path.startsWith("/api/") -> { if (!webAllowed(ex)) return send(ex, 403, JSONObject().put("error", "Only your own devices can open this.")); web(ex, method, parts.drop(1)) }
            else -> { if (!webAllowed(ex)) return sendText(ex, 403, "Only your own devices can open this.", "text/plain"); static(ex, path) }
        }
    }

    /** The PC itself (straight to 127.0.0.1) or one of his own devices through Tailscale serve (it names the user). */
    private fun webAllowed(ex: HttpExchange): Boolean {
        val host = ex.requestHeaders.getFirst("Host").orEmpty().lowercase()
        if (host.startsWith("127.0.0.1") || host.startsWith("localhost")) return true
        return !ex.requestHeaders.getFirst("Tailscale-User-Login").isNullOrBlank()
    }

    // ---- The phone --------------------------------------------------------------------------------------------

    private fun phone(ex: HttpExchange, method: String, p: List<String>) {
        if (p == listOf("ping")) return send(ex, 200, JSONObject().put("ok", true).put("name", "Sarah home base").put("version", version))
        if (p == listOf("pair") && method == "POST") {
            val body = json(ex)
            val (d, token) = devices.pair(body.optString("code"), body.optString("name", "Phone"))
                ?: return send(ex, 403, JSONObject().put("error", "That code didn't match or has expired. Get a new one on the home base page."))
            body.optString("anthropicKey").takeIf { it.startsWith("sk-") }?.let { brain.setKey(it) }
            log("paired ${d.name}")
            return send(ex, 200, JSONObject().put("token", token).put("deviceId", d.id).put("name", "Sarah home base").put("version", version))
        }
        val bearer = ex.requestHeaders.getFirst("Authorization")?.removePrefix("Bearer ")?.trim()
        val device = devices.check(bearer) ?: return send(ex, 401, JSONObject().put("error", "not paired"))
        when {
            p == listOf("sessions") && method == "GET" ->
                send(ex, 200, JSONObject().put("sessions", JSONArray(archive.ids().map { id -> JSONObject().put("id", id).put("revision", archive.readJson(id, "manifest.json")?.optInt("revision") ?: 0) })))
            p.size == 3 && p[0] == "sessions" && p[2] == "need" && method == "POST" ->
                send(ex, 200, JSONObject().put("need", JSONArray(archive.need(p[1], json(ex)))))
            p.size == 4 && p[0] == "sessions" && p[2] == "files" && method == "PUT" -> {
                val sha = ex.requestHeaders.getFirst("X-Sha256") ?: return send(ex, 400, JSONObject().put("error", "X-Sha256 missing"))
                val ok = ex.requestBody.use { archive.stage(p[1], p[3], sha, it) }
                send(ex, if (ok) 200 else 422, JSONObject().put("ok", ok))
            }
            p.size == 3 && p[0] == "sessions" && p[2] == "commit" && method == "POST" -> {
                val manifest = json(ex)
                val c = try { archive.commit(p[1], manifest) } catch (m: Archive.Missing) {
                    return send(ex, 409, JSONObject().put("missing", JSONArray(m.names)))
                }
                // Worked out before answering, so the page shows it the moment the phone says it's home.
                val analysis = runCatching { if (c.changed.isNotEmpty() || File(c.folder, "report.json").let { !it.exists() }) Analysis.run(c.folder, version) }
                analysis.exceptionOrNull()?.let { log("analysis failed for ${p[1]}: ${it.javaClass.simpleName} ${it.message?.take(120)}") }
                val title = archive.readJson(p[1], "session.json")?.optString("title")
                lastSync = JSONObject().put("at", System.currentTimeMillis()).put("sessionId", p[1]).put("title", title).put("device", device.name)
                log("session ${p[1]} revision ${c.revision} (${c.changed.size} files) from ${device.name}")
                send(ex, 200, JSONObject().put("ack", true).put("revision", c.revision))
            }
            p.size == 2 && p[0] == "sessions" && method == "DELETE" -> {
                val moved = archive.trash(p[1]); if (moved) log("session ${p[1]} moved to trash")
                send(ex, 200, JSONObject().put("ok", true).put("trashed", moved))
            }
            p == listOf("memory") && method == "POST" -> {
                val a = json(ex).optJSONArray("lines") ?: JSONArray()
                var added = 0
                for (i in 0 until a.length()) { val o = a.getJSONObject(i)
                    if (archive.memory.add(Memory.lineOf(o))) added++ }
                send(ex, 200, JSONObject().put("added", added).put("total", archive.memory.size()).put("lastT", archive.memory.last()?.t ?: 0))
            }
            // 0.62: what a freshly installed phone gets back.
            p == listOf("memory") && method == "GET" -> {
                val from = query(ex)["from"]?.toLongOrNull() ?: 0L
                send(ex, 200, JSONObject().put("lines", JSONArray(archive.memory.between(from, Long.MAX_VALUE).takeLast(3_000).map(Memory::json))))
            }
            p.size == 2 && p[0] == "records" && method == "GET" -> {
                if (p[1] !in Archive.RECORDS) return send(ex, 404, JSONObject().put("error", "no such record"))
                send(ex, 200, JSONObject().put("items", archive.record(p[1])))
            }
            p == listOf("photos") && method == "GET" -> send(ex, 200, JSONObject().put("names", JSONArray(archive.photoNames())))
            p.size == 2 && p[0] == "photos" && method == "PUT" -> { archive.putPhoto(p[1], ex.requestBody.readBytes()); send(ex, 200, JSONObject().put("ok", true)) }
            p.size == 2 && p[0] == "photos" && method == "GET" -> {
                val f = archive.photo(p[1]) ?: return send(ex, 404, JSONObject().put("error", "no such photo"))
                ex.responseHeaders.add("Content-Type", "image/jpeg"); ex.sendResponseHeaders(200, f.length()); ex.responseBody.use { o -> f.inputStream().use { it.copyTo(o) } }
            }
            p.size == 2 && p[0] == "records" && method == "PUT" -> { archive.putRecord(p[1], ex.requestBody.readBytes(), replace = query(ex)["replace"] == "1"); send(ex, 200, JSONObject().put("ok", true)) }
            p.size == 2 && p[0] == "strap" && method == "PUT" -> { archive.putStrap(p[1], ex.requestBody.readBytes()); send(ex, 200, JSONObject().put("ok", true)) }
            p.size == 2 && p[0] == "logs" && method == "PUT" -> { archive.putLog(device.name, p[1], ex.requestBody.readBytes()); send(ex, 200, JSONObject().put("ok", true)) }
            p == listOf("key") && method == "POST" -> {
                val k = json(ex).optString("key")
                if (!k.startsWith("sk-")) return send(ex, 400, JSONObject().put("error", "not an Anthropic key"))
                brain.setKey(k); send(ex, 200, JSONObject().put("ok", true))
            }
            // 0.73: a safety alert's live page (see Alerts): created and updated by the phone, served on its own port.
            p.size == 2 && p[0] == "alerts" && method == "PUT" -> {
                val a = alerts ?: return send(ex, 503, JSONObject().put("error", "alerts off"))
                send(ex, 200, JSONObject().put("url", a.put(p[1], json(ex), ex.requestHeaders.getFirst("Host"))))
            }
            // 0.77: the public live dashboard (see Live): one packet a second from the phone; GET just hands back the link.
            p == listOf("live") && (method == "PUT" || method == "GET") -> {
                val l = alerts?.live ?: return send(ex, 503, JSONObject().put("error", "live off"))
                if (method == "PUT") l.put(json(ex))
                val fb = l.firebase()
                if (fb != null) send(ex, 200, JSONObject().put("url", fb.getString("page")).put("db", fb.getString("db")).put("key", fb.getString("secret")))
                else send(ex, 200, JSONObject().put("url", alerts.publicBase(ex.requestHeaders.getFirst("Host")) + "/live/" + l.token))
            }
            p.size == 2 && p[0] == "alerts" && method == "DELETE" -> send(ex, 200, JSONObject().put("deleted", alerts?.delete(p[1]) ?: false))
            p == listOf("sarah", "chat") && method == "POST" -> {
                val b = json(ex)
                val model = b.optString("model", "claude-opus-5-5")
                val r = brain.chat(b.getString("system"), b.getString("user"), model, b.optLong("maxTokens", 900L))
                log(r.timing.line(model) + (r.problem?.let { " · problem: ${it.take(100)}" } ?: ""))
                send(ex, 200, JSONObject().put("text", r.text ?: JSONObject.NULL).put("lookedBack", r.lookedBack).put("problem", r.problem ?: JSONObject.NULL)
                    .put("ms", r.timing.totalMs).put("calls", r.timing.callsMs.size).put("timing", r.timing.line(model)))
            }
            // 0.76.7: one plain Claude call, no tools and none of his data (the safety alert's note: only the screened
            // sentences the phone sends). The phone has no Anthropic key, so this is where the note gets written.
            p == listOf("text") && method == "POST" -> {
                val b = json(ex)
                val r = brain.plain(b.getString("system"), b.getString("user"), b.optLong("maxTokens", 400L))
                log("text · ${if (r.text != null) "written" else "no text: ${r.problem?.take(100)}"}")
                send(ex, 200, JSONObject().put("text", r.text ?: JSONObject.NULL).put("problem", r.problem ?: JSONObject.NULL))
            }
            else -> send(ex, 404, JSONObject().put("error", "no such call"))
        }
    }

    // ---- The web pages' data ------------------------------------------------------------------------------------

    private fun web(ex: HttpExchange, method: String, p: List<String>) {
        when {
            p == listOf("status") -> send(ex, 200, Views.status(this))
            p == listOf("pair-code") && method == "POST" -> {
                val (code, until) = devices.newCode()
                val host = ex.requestHeaders.getFirst("Host").orEmpty()
                send(ex, 200, JSONObject().put("code", code).put("expiresAt", until)
                    .put("link", "sarahmonitor://pair?host=${java.net.URLEncoder.encode(host, Charsets.UTF_8)}&code=$code"))
            }
            p == listOf("sessions") -> send(ex, 200, JSONObject().put("sessions", JSONArray(Views.sessionRows(archive).sortedByDescending { it.optLong("start") })))
            p.size == 2 && p[0] == "sessions" -> Views.session(archive, p[1])?.let { send(ex, 200, it) } ?: send(ex, 404, JSONObject().put("error", "No such session."))
            p == listOf("trends") -> send(ex, 200, Views.trends(archive))
            p == listOf("memory") -> {
                val q = query(ex)
                val to = q["to"]?.toLongOrNull() ?: System.currentTimeMillis()
                val from = q["from"]?.toLongOrNull() ?: (to - 7 * 86_400_000L)
                send(ex, 200, JSONObject().put("lines", JSONArray(archive.memory.between(from, to).map { Views.line(it) })))
            }
            else -> send(ex, 404, JSONObject().put("error", "no such page data"))
        }
    }

    private fun static(ex: HttpExchange, path: String) {
        val name = when (path) { "/", "" -> "index.html"; else -> path.trimStart('/') }
        if (name.contains("..") || !Regex("^[A-Za-z0-9_./-]+$").matches(name)) return sendText(ex, 404, "Not found", "text/plain")
        val bytes = javaClass.getResourceAsStream("/web/$name")?.use { it.readBytes() }
            ?: return sendText(ex, 404, "Not found", "text/plain")
        val type = when (name.substringAfterLast('.')) {
            "html" -> "text/html; charset=utf-8"; "js" -> "text/javascript; charset=utf-8"; "css" -> "text/css; charset=utf-8"
            "svg" -> "image/svg+xml"; "png" -> "image/png"; "ico" -> "image/x-icon"; else -> "application/octet-stream"
        }
        ex.responseHeaders.add("Content-Type", type)
        ex.responseHeaders.add("Cache-Control", "no-cache")
        ex.sendResponseHeaders(200, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    // ---- Helpers ----------------------------------------------------------------------------------------------

    private fun json(ex: HttpExchange): JSONObject = ex.requestBody.use { String(it.readBytes(), Charsets.UTF_8) }.let { if (it.isBlank()) JSONObject() else JSONObject(it) }

    private fun query(ex: HttpExchange): Map<String, String> = ex.requestURI.rawQuery.orEmpty().split('&').filter { '=' in it }
        .associate { URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8) }

    private fun send(ex: HttpExchange, code: Int, body: JSONObject) = sendText(ex, code, body.toString(), "application/json; charset=utf-8")

    private fun sendText(ex: HttpExchange, code: Int, text: String, type: String) {
        val b = text.toByteArray(Charsets.UTF_8)
        ex.responseHeaders.add("Content-Type", type)
        ex.responseHeaders.add("Cache-Control", "no-store")
        ex.sendResponseHeaders(code, b.size.toLong())
        ex.responseBody.use { it.write(b) }
    }
}

/** What the web pages read, built from the folders. */
object Views {
    fun line(l: Memory.Line) = JSONObject().put("t", l.t).put("who", l.who).put("text", l.text).put("tag", l.tag ?: JSONObject.NULL)

    private fun JSONObject.num(k: String): Any = if (has(k) && !isNull(k)) get(k) else JSONObject.NULL

    fun category(s: JSONObject): String = s.optString("categoryLabel").takeIf { it.isNotBlank() } ?: LookBackPc.label(s.optString("category"))

    fun sessionRows(a: Archive): List<JSONObject> = a.ids().mapNotNull { id -> row(a, id) }

    fun row(a: Archive, id: String): JSONObject? {
        val s = a.readJson(id, "session.json") ?: return null
        val m = a.readJson(id, "manifest.json")
        val r = a.readJson(id, "report.json")
        val start = s.optLong("startTimeMs"); val end = s.optLong("endTimeMs", 0L).takeIf { it > 0 }
        val names = m?.optJSONArray("files")?.let { f -> (0 until f.length()).map { f.getJSONObject(it).optString("name") } }.orEmpty()
        val br = r?.optJSONObject("breathing")
        return JSONObject().put("id", id).put("title", s.optString("title")).put("category", category(s))
            .put("sample", SessionKindPc.synthetic(s))
            .put("start", start).put("end", end ?: JSONObject.NULL)
            .put("durationMin", end?.let { ((it - start) / 6_000.0).let { x -> Math.round(x) / 10.0 } } ?: JSONObject.NULL)
            .put("avgHr", s.num("averageHr")).put("minHr", s.num("minHr")).put("maxHr", s.num("maxHr"))
            .put("rmssd", r?.optJSONObject("hrv")?.num("rmssd") ?: s.num("rmssdMs")).put("sdnn", r?.optJSONObject("hrv")?.num("sdnn") ?: s.num("sdnnMs"))
            .put("markers", a.readArray(id, "markers.json").length())
            .put("revision", m?.optInt("revision") ?: 0).put("syncedAt", m?.optLong("committedAt") ?: JSONObject.NULL)
            .put("hasEcg", "ecg.bin.gz" in names).put("hasPelvic", "pelvic.csv.gz" in names).put("hasEmg", "emg.csv.gz" in names)
            .put("breathsAvg", br?.let { b -> if (!b.isNull("reReadAvg")) b.get("reReadAvg") else b.num("recordedAvg") } ?: JSONObject.NULL)
            .put("stressAvg", r?.optJSONObject("stress")?.num("avg") ?: JSONObject.NULL)
    }

    fun session(a: Archive, id: String): JSONObject? {
        val row = row(a, id) ?: return null
        val s = a.readJson(id, "session.json")!!
        row.put("notes", s.optString("notes"))
        row.put("details", s.optString("details").takeIf { it.startsWith("{") }?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject.NULL)
        val markers = a.readArray(id, "markers.json").let { m -> (0 until m.length()).map { m.getJSONObject(it) } }.sortedBy { it.optLong("timestampMs") }
        val start = row.getLong("start"); val end = row.opt("end").let { if (it is Number) it.toLong() else System.currentTimeMillis() }
        val events = a.readArray(id, "sensor_events.json").let { e -> (0 until e.length()).map { e.getJSONObject(it) } }
        val series = a.folder(id)?.let { File(it, "series.json") }?.takeIf { it.exists() }?.let { JSONObject(it.readText()) } ?: JSONObject()
        return JSONObject().put("session", row)
            .put("report", a.readJson(id, "report.json") ?: JSONObject.NULL)
            .put("series", series)
            .put("markers", JSONArray(markers.map { m ->
                JSONObject().put("t", m.optLong("timestampMs")).put("end", m.num("endTimeMs"))
                    .put("types", JSONArray(m.optString("types").split(',').map { it.trim() }.filter { it.isNotEmpty() }))
                    .put("label", m.optString("label")).put("note", m.optString("note"))
                    .put("wellbeing", m.num("wellbeing")).put("selfStress", m.num("selfStress"))
            }))
            .put("sensorEvents", JSONArray(events.map { e -> JSONObject().put("t", e.optLong("timestampMs")).put("device", e.optString("device")).put("kind", e.optString("kind")).put("detail", e.optString("detail")) }))
            .put("talk", JSONArray(a.memory.between(start - 60_000L, end + 5 * 60_000L).map { line(it) }))
    }

    fun trends(a: Archive): JSONObject {
        fun rec(name: String) = a.record(name).let { r -> (0 until r.length()).map { r.getJSONObject(it) } }.sortedBy { it.optLong("t") }
        // 0.71.1 (audit finding 6): made-up samples are never part of his Trends; how many were left out is said.
        val (samples, his) = sessionRows(a).partition { it.optBoolean("sample") }
        return JSONObject()
            .put("eligibleSessions", his.size).put("samplesExcluded", samples.size)
            .put("sessions", JSONArray(his.sortedBy { it.optLong("start") }.map { r ->
                JSONObject().put("id", r.get("id")).put("start", r.get("start")).put("category", r.get("category")).put("durationMin", r.get("durationMin"))
                    .put("avgHr", r.get("avgHr")).put("rmssd", r.get("rmssd")).put("sdnn", r.get("sdnn")).put("breathsAvg", r.get("breathsAvg")).put("stressAvg", r.get("stressAvg"))
            }))
            .put("bp", JSONArray(rec("bp_readings.json").map { JSONObject().put("t", it.optLong("t")).put("sys", it.optInt("sys")).put("dia", it.optInt("dia")).put("pulse", it.num("pulse")) }))
            .put("glucose", JSONArray(rec("glucose_readings.json").map { JSONObject().put("t", it.optLong("t")).put("mgDl", it.optDouble("mgdl")) }))
            .put("weight", JSONArray(rec("body_readings.json").filter { it.has("kg") }.map { JSONObject().put("t", it.optLong("t")).put("lb", Math.round(it.optDouble("kg") * 22.0462) / 10.0) }))
            .put("spo2", JSONArray(rec("spo2_readings.json").map { JSONObject().put("t", it.optLong("t")).put("pct", it.optInt("spo2")) }))
    }

    /** After a restart: the newest session commit on disk stands in for "last sync". */
    private fun lastOnDisk(s: Server): JSONObject? = s.archive.ids()
        .mapNotNull { id -> s.archive.readJson(id, "manifest.json")?.optLong("committedAt")?.takeIf { it > 0 }?.let { it to id } }
        .maxByOrNull { it.first }
        ?.let { (at, id) -> JSONObject().put("at", at).put("sessionId", id).put("title", s.archive.readJson(id, "session.json")?.optString("title")) }

    fun status(s: Server): JSONObject = JSONObject()
        .put("name", "Sarah home base").put("version", s.version).put("dataDir", s.archive.root.absolutePath)
        .put("sessions", s.archive.ids().size).put("diskFreeGb", s.archive.root.usableSpace / 1_073_741_824L)
        .put("devices", JSONArray(s.devices.all().map { JSONObject().put("name", it.name).put("pairedAt", it.pairedAt).put("lastSeen", it.lastSeen) }))
        .put("lastSync", s.lastSync ?: lastOnDisk(s) ?: JSONObject.NULL)
        .put("brain", JSONObject().put("hasKey", s.brain.hasKey).put("model", s.brain.lastModel ?: JSONObject.NULL).put("chats", s.brain.chats)
            .put("lastChatAt", s.brain.lastChatAt ?: JSONObject.NULL).put("lastProblem", s.brain.lastProblem ?: JSONObject.NULL))
        .put("memoryLines", s.archive.memory.size())
        .put("records", JSONObject().apply { Archive.RECORDS.forEach { put(it.substringBefore("_"), s.archive.record(it).length()) } })
        .put("strapDays", s.archive.strapDays())
}
