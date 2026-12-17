package com.pulsepointlabs.sarahhome

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/**
 * Safety alerts (0.73): the live page his contacts open from the text.
 *
 * The phone sends a small packet it built for this page alone (what was detected, location, heart rate and strap
 * status, posture and movement words, symptom labels). It's kept here by its random link token and checked again
 * on the way in: only the expected fields, of the expected types, survive; anything else is dropped.
 *
 * The page is served by its own listener on its own port ([PUBLIC_PORT], put on the internet by Tailscale Funnel).
 * That listener answers exactly two things, /a/<token> and /a/<token>/data, and nothing else of the home base:
 * no sessions, no chats, no photos, no settings. A link can't be guessed (128 random bits), isn't listed anywhere,
 * and stops working 72 hours after the alert. When he answers before anyone is texted, the phone deletes it.
 */
class Alerts(private val dir: File, val live: Live? = null, private val log: (String) -> Unit) {
    init { dir.mkdirs() }

    private fun file(token: String): File? = if (TOKEN.matches(token)) File(dir, "$token.json") else null

    /** From a paired phone. Returns the public link. */
    fun put(token: String, raw: JSONObject, host: String?): String {
        val f = file(token) ?: throw IllegalArgumentException("bad alert token")
        val first = !f.exists()
        f.writeText(clean(raw).toString())
        if (first) log("safety alert page opened (${raw.optString("kind").take(40)})")
        return publicBase(host) + "/a/" + token
    }

    fun delete(token: String): Boolean = file(token)?.let { f -> f.exists() && f.delete().also { if (it) log("safety alert page taken down (he answered)") } } ?: false

    fun read(token: String): JSONObject? {
        val f = file(token)?.takeIf { it.exists() } ?: return null
        val o = runCatching { JSONObject(f.readText()) }.getOrNull() ?: return null
        if (System.currentTimeMillis() - o.optLong("detectedAt") > KEEP_MS) return null
        return o
    }

    /** Old pages are deleted, not just hidden. */
    fun sweep() = dir.listFiles { f -> f.name.endsWith(".json") }?.forEach { f ->
        val at = runCatching { JSONObject(f.readText()).optLong("detectedAt") }.getOrDefault(0L)
        if (System.currentTimeMillis() - at > KEEP_MS) f.delete()
    }

    /** config/alerts.json {"publicBase": "https://…"} wins; otherwise this PC's tailnet name on the Funnel port. */
    fun publicBase(host: String?): String {
        runCatching { JSONObject(File(dir.parentFile, "config/alerts.json").readText()).optString("publicBase") }.getOrNull()
            ?.trimEnd('/')?.takeIf { it.startsWith("https://") }?.let { return it }
        val h = host.orEmpty().substringBefore(':').ifBlank { "localhost" }
        return "https://$h:$PUBLIC_PORT"
    }

    // ---- the public listener --------------------------------------------------------------------------------

    fun startPublic(port: Int): HttpServer {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", port), 16)
        http.executor = Executors.newCachedThreadPool()  // 0.77.1: live viewers hold a stream open each
        http.createContext("/") { ex ->
            if (live != null && ex.requestURI.rawPath.trim('/') == "live/${live.token}/stream") { val l = live; runCatching { stream(ex, l) }; ex.close(); return@createContext }
            runCatching { route(ex) }.onFailure { runCatching { text(ex, 500, "Something went wrong.", "text/plain") } }
            ex.close()
        }
        http.start()
        return http
    }

    private fun route(ex: HttpExchange) {
        if (ex.requestMethod != "GET" && ex.requestMethod != "HEAD") return text(ex, 405, "Not allowed.", "text/plain")
        val parts = ex.requestURI.rawPath.trim('/').split('/')
        // 0.77: the live dashboard, /live/<token> and /live/<token>/data.
        if (parts.firstOrNull() == "live") return liveRoute(ex, parts)
        if (parts.size !in 2..3 || parts[0] != "a" || !TOKEN.matches(parts[1]) || (parts.size == 3 && parts[2] != "data")) return text(ex, 404, "Not found.", "text/plain")
        val a = read(parts[1])
        if (parts.size == 3) return if (a == null) text(ex, 410, "{\"ended\":true}", "application/json") else text(ex, 200, a.toString(), "application/json; charset=utf-8")
        if (a == null) return text(ex, 410, ENDED, "text/html; charset=utf-8")
        val page = javaClass.getResourceAsStream("/alert/alert.html")!!.use { String(it.readBytes(), Charsets.UTF_8) }
        // The first look is in the page itself (no wait for the first refresh); JSON is escaped for a <script> block.
        text(ex, 200, page.replace("/*ALERT_DATA*/null", a.toString().replace("</", "<\\/")), "text/html; charset=utf-8")
    }

    /** 0.77.1: server-sent events for one viewer: the latest numbers now, then every packet as it arrives. */
    private fun stream(ex: HttpExchange, l: Live) {
        ex.responseHeaders.apply {
            add("Content-Type", "text/event-stream; charset=utf-8"); add("Cache-Control", "no-store"); add("X-Accel-Buffering", "no")
            add("X-Robots-Tag", "noindex, nofollow"); add("X-Content-Type-Options", "nosniff")
        }
        ex.sendResponseHeaders(200, 0)
        val out = ex.responseBody
        synchronized(out) { out.write(("retry: 1500\ndata: " + l.data(0, true) + "\n\n").toByteArray(Charsets.UTF_8)); out.flush() }
        if (!l.addStream(out)) return
        try { while (true) { Thread.sleep(15_000L); synchronized(out) { out.write(": k\n\n".toByteArray()); out.flush() } } }
        catch (_: Exception) { } finally { l.removeStream(out) }
    }

    private fun liveRoute(ex: HttpExchange, parts: List<String>) {
        val l = live ?: return text(ex, 404, "Not found.", "text/plain")
        if (parts.size !in 2..3 || parts[1] != l.token || (parts.size == 3 && parts[2] != "data")) return text(ex, 404, "Not found.", "text/plain")
        if (parts.size == 3) {
            val q = ex.requestURI.rawQuery.orEmpty().split('&').mapNotNull { it.split('=', limit = 2).takeIf { p -> p.size == 2 }?.let { p -> p[0] to p[1] } }.toMap()
            return text(ex, 200, l.data(q["since"]?.toLongOrNull() ?: 0L, q["h"] == "1").toString(), "application/json; charset=utf-8")
        }
        text(ex, 200, javaClass.getResourceAsStream("/live/live.html")!!.use { String(it.readBytes(), Charsets.UTF_8) }, "text/html; charset=utf-8")
    }

    private fun text(ex: HttpExchange, code: Int, body: String, type: String) {
        val b = body.toByteArray(Charsets.UTF_8)
        ex.responseHeaders.apply {
            add("Content-Type", type)
            add("Cache-Control", "no-store")
            add("X-Robots-Tag", "noindex, nofollow")
            add("Referrer-Policy", "no-referrer")
            add("X-Content-Type-Options", "nosniff")
            add("Content-Security-Policy", "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; img-src 'self' data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'")
        }
        ex.sendResponseHeaders(code, if (ex.requestMethod == "HEAD") -1 else b.size.toLong())
        if (ex.requestMethod != "HEAD") ex.responseBody.use { it.write(b) }
    }

    companion object {
        const val PUBLIC_PORT = 10000
        const val LOCAL_PORT = 8463
        const val KEEP_MS = 72 * 3_600_000L
        val TOKEN = Regex("^[A-Za-z0-9_-]{20,44}$")

        private const val ENDED = "<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'><title>Alert ended</title>" +
            "<body style='font-family:system-ui;background:#0b0f14;color:#e6eef5;padding:32px'><h2>This alert has ended.</h2>" +
            "<p>Alert pages stop working after 72 hours, or as soon as he answers before anyone was texted.</p></body>"

        private val STATUSES = setOf("asking", "texted", "ok", "ended", "practice")

        /** Only the fields the page shows, of the right types and sizes. Everything else the phone sent is dropped. */
        fun clean(o: JSONObject): JSONObject {
            fun str(k: String, max: Int) = o.optString(k, "").take(max)
            fun num(src: JSONObject, k: String): Any = if (src.has(k) && !src.isNull(k) && src.opt(k) is Number) src.get(k) else JSONObject.NULL
            val out = JSONObject()
                .put("name", str("name", 40)).put("kind", str("kind", 60)).put("evidence", str("evidence", 400))
                .put("detectedAt", o.optLong("detectedAt")).put("status", str("status", 10).takeIf { it in STATUSES } ?: "texted")
                .put("countdownEndsAt", num(o, "countdownEndsAt")).put("textedAt", num(o, "textedAt")).put("okAt", num(o, "okAt"))
                .put("updatedAt", o.optLong("updatedAt"))
            out.put("location", o.optJSONObject("location")?.let { l ->
                val lat = l.optDouble("lat", Double.NaN); val lon = l.optDouble("lon", Double.NaN)
                if (lat.isNaN() || lon.isNaN() || lat !in -90.0..90.0 || lon !in -180.0..180.0) JSONObject.NULL
                else JSONObject().put("lat", lat).put("lon", lon).put("accuracyFt", num(l, "accuracyFt")).put("at", num(l, "at"))
                    .put("maps", "https://maps.google.com/?q=%.6f,%.6f".format(java.util.Locale.US, lat, lon))
                    .put("address", l.optString("address", "").take(160).replace(Regex("[\\p{Cntrl}]"), " ").trim().ifBlank { null } ?: JSONObject.NULL)
            } ?: JSONObject.NULL)
            out.put("now", o.optJSONObject("now")?.let { n ->
                JSONObject().put("hr", num(n, "hr")).put("strapOn", n.optBoolean("strapOn")).put("at", num(n, "at"))
                    .put("posture", n.optString("posture", "").take(20).takeIf { it in POSTURES } ?: JSONObject.NULL)
                    .put("movement", n.optString("movement", "").take(20).takeIf { it in MOVEMENT } ?: JSONObject.NULL)
            } ?: JSONObject.NULL)
            out.put("hr", JSONArray().apply {
                val a = o.optJSONArray("hr") ?: JSONArray()
                for (i in 0 until minOf(a.length(), 2_000)) {
                    val p = a.optJSONArray(i) ?: continue
                    put(JSONArray().put(p.optLong(0)).put(if (p.isNull(1)) JSONObject.NULL else p.optInt(1).coerceIn(0, 300)))
                }
            })
            out.put("symptoms", JSONArray().apply {
                val a = o.optJSONArray("symptoms") ?: JSONArray()
                for (i in 0 until minOf(a.length(), 50)) {
                    val s = a.optJSONObject(i) ?: continue
                    val labels = s.optJSONArray("labels") ?: continue
                    val keep = (0 until labels.length()).map { labels.optString(it) }.filter { it in SYMPTOM_LABELS }
                    if (keep.isNotEmpty()) put(JSONObject().put("t", s.optLong("t")).put("labels", JSONArray(keep)))
                }
            })
            // 0.75: Sarah's note, screened again here with the phone's own rules; anything blocked and it's dropped.
            out.put("sarahNote", com.pulsepointlabs.sarahmonitor.safety.SafetyNote.accept(o.optString("sarahNote", "").take(900).ifBlank { null }) ?: JSONObject.NULL)
            return out
        }

        private val POSTURES = setOf("Upright", "Reclined", "On back", "Right side", "Left side", "Face down")
        private val MOVEMENT = setOf("Still", "Light", "Active", "Walking", "Vigorous")
        /** The phone's SymptomWords labels: the page shows these and no other words from his conversations. */
        val SYMPTOM_LABELS = setOf(
            "chest pain", "pain in the arm, jaw or back", "shortness of breath", "palpitations", "dizziness or lightheadedness",
            "fainting or nearly fainting", "nausea or vomiting", "cold sweat", "headache", "weakness", "numbness or tingling",
            "one-sided weakness or face droop", "confusion", "trouble speaking", "vision changes", "seizure", "fall or head injury",
            "abdominal pain", "fever or chills", "low blood sugar", "extreme tiredness", "bleeding", "swelling", "cough"
        )
    }
}
