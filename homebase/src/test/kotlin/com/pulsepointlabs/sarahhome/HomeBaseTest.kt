package com.pulsepointlabs.sarahhome

import com.pulsepointlabs.sarahmonitor.core.BodyFixtures
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import kotlin.math.abs

/**
 * The home base end to end on synthetic data only (the repo is public; no real session ever goes in a test): pair,
 * send a session, commit, read it back through the web pages' data, change it, delete it, and who may look.
 */
class HomeBaseTest {
    private val dir: File = Files.createTempDirectory("sarahhome").toFile()
    private val archive = Archive(dir)
    private val devices = Devices(File(dir, "config/devices.json"))
    private val server = Server(archive, devices, Brain(archive, File(dir, "config/anthropic.key")), "test", log = {})
    private val http = server.start(0)
    private val port = http.address.port
    private val client = HttpClient.newHttpClient()

    @After fun stop() { http.stop(0); dir.deleteRecursively() }

    private fun req(path: String, method: String = "GET", body: ByteArray? = null, token: String? = null, headers: Map<String, String> = emptyMap(), host: String? = null): HttpResponse<String> {
        val b = HttpRequest.newBuilder(URI("http://127.0.0.1:$port$path"))
            .method(method, if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofByteArray(body))
        token?.let { b.header("Authorization", "Bearer $it") }
        headers.forEach { (k, v) -> b.header(k, v) }
        // Through Tailscale serve the Host is the tailnet name; straight on the PC it's 127.0.0.1.
        host?.let { b.header("Host", it) }
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun json(r: HttpResponse<String>) = JSONObject(r.body())

    private fun pair(): String {
        val code = json(req("/api/pair-code", "POST")).getString("code")
        val r = req("/v1/pair", "POST", JSONObject().put("code", code).put("name", "Test phone").toString().toByteArray())
        assertEquals(200, r.statusCode())
        return json(r).getString("token")
    }

    private fun gz(write: (java.io.OutputStream) -> Unit): ByteArray = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use(write) }.toByteArray()

    /** A synthetic 4-minute session: heart rate each second, RR, raw ECG breathing at 12 a minute, two notes. */
    private fun bundle(start: Long, title: String = "Session · test"): Map<String, ByteArray> {
        val (et, ev) = BodyFixtures.ecg(240, bpm = 70.0, breathsPerMin = 12.0, depth = 0.15)
        val ecg = gz { out ->
            var i = 0
            while (i < et.size) {
                val n = minOf(130, et.size - i)
                val c0 = start + et[i]
                val data = ByteBuffer.allocate(n * 8).order(ByteOrder.LITTLE_ENDIAN)
                for (k in i until i + n) { data.putInt((start + et[k] - c0).toInt()); data.putInt(ev[k]) }
                out.write(ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).putLong(c0).putLong(start + et[i + n - 1]).putInt(n).putInt(n * 8).array())
                out.write(data.array())
                i += n
            }
        }
        val hr = gz { out -> val w = out.bufferedWriter(); w.write("timestampMs,bpm,rmssdMs,sdnnMs,pnn50Percent,load,contact,stress,breathsPerMin,motionMg,strokesPerMin,stroking,breathHold,breathSource\n")
            for (s in 0 until 240) w.write("${start + s * 1000L},${70 + s % 3},${30.0 + s % 5},45.0,,10,true,${if (s > 120) 60 else 20},${if (s < 60) "" else "12.0"},5.0,,,false,ecg\n"); w.flush() }
        val rr = gz { out -> val w = out.bufferedWriter(); w.write("timestampMs,rawMs,cleanMs,accepted,artifact,rejectionReason\n")
            var t = start; repeat(270) { k -> val ms = 857 + (k % 7) * 10 - 30; t += ms; w.write("$t,$ms,$ms,true,false,\n") }; w.flush() }
        val session = JSONObject().put("id", "s-test-0001").put("title", title).put("startTimeMs", start).put("endTimeMs", start + 240_000L)
            .put("averageHr", 71.0).put("rmssdMs", 31.2).put("category", "General").put("categoryLabel", "General").put("notes", "")
        val markers = JSONArray().put(JSONObject().put("id", "m1").put("timestampMs", start + 30_000L).put("types", "activity").put("label", "Activity").put("note", "Sitting on the porch, resting"))
            .put(JSONObject().put("id", "m2").put("timestampMs", start + 200_000L).put("types", "activity,feel").put("label", "Activity + How I feel").put("note", "Getting ready to start, a little keyed up"))
        return mapOf("session.json" to session.toString().toByteArray(), "markers.json" to markers.toString().toByteArray(),
            "sensor_events.json" to "[]".toByteArray(), "hr.csv.gz" to hr, "rr.csv.gz" to rr, "ecg.bin.gz" to ecg)
    }

    private fun manifest(start: Long, files: Map<String, ByteArray>) = JSONObject().put("sessionId", "s-test-0001").put("startMs", start).put("schema", 8)
        .put("files", JSONArray(files.map { (n, b) -> JSONObject().put("name", n).put("size", b.size).put("sha256", Archive.sha256(b)) }))

    private fun send(token: String, start: Long, files: Map<String, ByteArray>): JSONObject {
        val m = manifest(start, files)
        val need = json(req("/v1/sessions/s-test-0001/need", "POST", m.toString().toByteArray(), token)).getJSONArray("need")
        for (i in 0 until need.length()) { val n = need.getString(i)
            assertEquals(200, req("/v1/sessions/s-test-0001/files/$n", "PUT", files[n], token, mapOf("X-Sha256" to Archive.sha256(files[n]!!))).statusCode()) }
        val r = req("/v1/sessions/s-test-0001/commit", "POST", m.toString().toByteArray(), token)
        assertEquals(r.body(), 200, r.statusCode())
        return json(r)
    }

    @Test fun pairSendReadBackChangeAndTrash() {
        val token = pair()
        val start = 1_764_800_000_000L
        val files = bundle(start)
        val ack = send(token, start, files)
        assertTrue(ack.getBoolean("ack")); assertEquals(1, ack.getInt("revision"))

        // The folder is plain files, named by date.
        val folder = archive.folder("s-test-0001")!!
        assertTrue(folder.path.replace('\\', '/').contains("/sessions/"))
        listOf("manifest.json", "session.json", "hr.csv.gz", "ecg.bin.gz", "report.json", "series.json").forEach { assertTrue(it, File(folder, it).exists()) }

        // Breathing re-read on the PC from the raw ECG with the shared estimator.
        val report = JSONObject(File(folder, "report.json").readText())
        val reRead = report.getJSONObject("breathing").getDouble("reReadAvg")
        assertTrue("re-read $reRead", abs(reRead - 12.0) <= 2.0)
        assertTrue(report.getJSONObject("hrv").getDouble("rmssd") > 0)
        assertEquals(2.0, report.getJSONObject("stress").getDouble("minutesElevated"), 0.1)

        // The web pages' data.
        val list = json(req("/api/sessions")).getJSONArray("sessions")
        assertEquals(1, list.length()); assertEquals("General", list.getJSONObject(0).getString("category"))
        val detail = json(req("/api/sessions/s-test-0001"))
        assertEquals(2, detail.getJSONArray("markers").length())
        val series = detail.getJSONObject("series")
        assertEquals(series.getJSONArray("t").length(), series.getJSONArray("hr").length())
        assertTrue(series.getJSONArray("t").length() <= Analysis.POINTS)

        // Sending the same thing again uploads nothing and keeps the revision.
        val need = json(req("/v1/sessions/s-test-0001/need", "POST", manifest(start, files).toString().toByteArray(), token)).getJSONArray("need")
        assertEquals(0, need.length())
        assertEquals(1, send(token, start, files).getInt("revision"))

        // A changed title: only session.json goes, the old copy is kept in rev-0001.
        val changed = bundle(start, "Porch night")
        val m2 = manifest(start, changed)
        assertEquals(listOf("session.json"), json(req("/v1/sessions/s-test-0001/need", "POST", m2.toString().toByteArray(), token)).getJSONArray("need").toList())
        assertEquals(2, send(token, start, changed).getInt("revision"))
        assertTrue(File(folder, "rev-0001/session.json").exists())

        // Deleted on the phone: moved to trash, not erased.
        assertEquals(200, req("/v1/sessions/s-test-0001", "DELETE", token = token).statusCode())
        assertNull(archive.folder("s-test-0001"))
        assertTrue(archive.trashDir.listFiles()!!.isNotEmpty())
    }

    @Test fun aMissingFileStopsTheCommit() {
        val token = pair()
        val start = 1_764_800_000_000L
        val files = bundle(start)
        val m = manifest(start, files)
        req("/v1/sessions/s-test-0001/files/session.json", "PUT", files["session.json"], token, mapOf("X-Sha256" to Archive.sha256(files["session.json"]!!)))
        val r = req("/v1/sessions/s-test-0001/commit", "POST", m.toString().toByteArray(), token)
        assertEquals(409, r.statusCode())
        assertTrue(json(r).getJSONArray("missing").toList().contains("ecg.bin.gz"))
        // A file whose bytes don't match its hash is refused.
        assertEquals(422, req("/v1/sessions/s-test-0001/files/hr.csv.gz", "PUT", files["hr.csv.gz"], token, mapOf("X-Sha256" to "00")).statusCode())
    }

    @Test fun onlyPairedPhonesAndHisOwnDevices() {
        // The phone's calls need a token.
        assertEquals(401, req("/v1/sessions").statusCode())
        assertEquals(401, req("/v1/sessions", token = "nope").statusCode())
        assertEquals(200, req("/v1/ping").statusCode())
        // A wrong or reused code doesn't pair.
        assertEquals(403, req("/v1/pair", "POST", JSONObject().put("code", "AAAA-BBBB").toString().toByteArray()).statusCode())
        val code = json(req("/api/pair-code", "POST")).getString("code")
        assertEquals(200, req("/v1/pair", "POST", JSONObject().put("code", code).toString().toByteArray()).statusCode())
        assertEquals(403, req("/v1/pair", "POST", JSONObject().put("code", code).toString().toByteArray()).statusCode())
        // The pages: the PC itself, or a device that Tailscale says is his; not an anonymous tailnet node.
        assertEquals(200, req("/api/status").statusCode())
        assertEquals(403, req("/api/status", host = "pc.example.ts.net:8459").statusCode())
        assertEquals(200, req("/api/status", host = "pc.example.ts.net:8459", headers = mapOf("Tailscale-User-Login" to "someone@example.com")).statusCode())
        // No path tricks for files.
        assertEquals(404, req("/..%2Fconfig%2Fdevices.json").statusCode())
    }

    @Test fun memoryAndRecordsAndLookBack() {
        val token = pair()
        val t0 = 1_764_800_000_000L
        val lines = JSONArray().put(JSONObject().put("t", t0).put("who", "ben").put("text", "Back on the porch").put("tag", "Activity"))
            .put(JSONObject().put("t", t0 + 5_000).put("who", "sarah").put("text", "Porch it is."))
        assertEquals(2, json(req("/v1/memory", "POST", JSONObject().put("lines", lines).toString().toByteArray(), token)).getInt("added"))
        assertEquals(0, json(req("/v1/memory", "POST", JSONObject().put("lines", lines).toString().toByteArray(), token)).getInt("added"))
        // Kept across a restart.
        assertEquals(2, Archive(dir).memory.size())

        val bp = JSONArray().put(JSONObject().put("t", t0).put("sys", 128).put("dia", 82).put("pulse", 88))
        assertEquals(200, req("/v1/records/bp_readings.json", "PUT", bp.toString().toByteArray(), token).statusCode())
        assertEquals(400, req("/v1/records/secrets.json", "PUT", "[]".toByteArray(), token).statusCode())
        assertEquals(128, json(req("/api/trends")).getJSONArray("bp").getJSONObject(0).getInt("sys"))

        send(token, t0, bundle(t0))
        val lb = LookBackPc(archive).gather(t0 - 3_600_000L, t0 + 3_600_000L, false)
        assertEquals("full detail", lb.getString("level"))
        assertEquals(1, lb.getJSONArray("sessions").length())
        assertTrue(lb.toString().contains("Sitting on the porch"))
        assertTrue(lb.getJSONArray("you_and_him").length() == 2)
        // A month comes back day by day.
        assertEquals("day by day", LookBackPc(archive).gather(t0 - 30 * 86_400_000L, t0, false).getString("level"))

        // 0.54: the strap log, a day at a time: an evening he never recorded still has his readings.
        val m0 = t0 + 2 * 3_600_000L - Math.floorMod(t0, 60_000L)
        val nl = 10.toChar().toString()
        val log = com.pulsepointlabs.sarahmonitor.core.ReadingTrend.MINUTE_HEADER + nl + (0 until 120).joinToString(nl) { i ->
            com.pulsepointlabs.sarahmonitor.core.ReadingTrend.minuteLine(com.pulsepointlabs.sarahmonitor.core.ReadingTrend.Minute(m0 + i * 60_000L, 88.0, 80, 97, 30.0, 25.0, 14.0, 10.0, 59))
        } + nl
        val day = java.time.Instant.ofEpochMilli(m0).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
        assertEquals(200, req("/v1/strap/$day", "PUT", log.toByteArray(), token).statusCode())
        assertEquals(400, req("/v1/strap/not-a-day", "PUT", log.toByteArray(), token).statusCode())
        assertEquals(400, req("/v1/strap/$day", "PUT", "hello".toByteArray(), token).statusCode())
        val evening = LookBackPc(archive).gather(m0, m0 + 120 * 60_000L, false)
        assertFalse(evening.has("nothing_recorded"))
        assertEquals(40, evening.getJSONObject("strap_readings").getJSONArray("every_3_min").length())
    }

    @Test fun noKeyMeansNoReplyNotAGuess() {
        val token = pair()
        val r = json(req("/v1/sarah/chat", "POST", JSONObject().put("system", "s").put("user", "u").toString().toByteArray(), token))
        assertTrue(r.isNull("text"))
        assertFalse(r.isNull("problem"))
    }

    @Test fun bucketsAverageAndLeaveGapsEmpty() {
        val edges = listOf(0L, 10L, 20L)
        val out = Analysis.bucket(longArrayOf(1, 2, 25), listOf(4.0, 6.0, 9.0), edges)
        assertEquals(listOf(5.0, null, 9.0), out)
        assertNotNull(Analysis.bucketEdges(0, 3_600_000, 2_000).size)
        assertEquals(listOf("a", "b, c", "d\"e"), Csv.split("a,\"b, c\",\"d\"\"e\""))
    }

    private fun JSONArray.toList() = (0 until length()).map { getString(it) }
}
