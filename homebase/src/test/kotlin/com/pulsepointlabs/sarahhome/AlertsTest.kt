package com.pulsepointlabs.sarahhome

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files

/** The safety alert page: only its own fields, only its own two addresses, gone after 72 hours. */
class AlertsTest {
    private val dir: File = Files.createTempDirectory("alerts").toFile()
    private val alerts = Alerts(File(dir, "alerts")) {}
    private val port = 18463
    private val http = alerts.startPublic(port)
    private val token = "AbCdEfGhIjKlMnOpQrStUv"

    @After fun stop() { http.stop(0); dir.deleteRecursively() }

    private fun packet(at: Long = System.currentTimeMillis()) = JSONObject()
        .put("name", "Ben").put("kind", "Possible hard fall").put("evidence", "test").put("detectedAt", at).put("status", "texted")
        .put("location", JSONObject().put("lat", 37.9).put("lon", -76.4).put("accuracyFt", 30).put("at", at))
        .put("now", JSONObject().put("hr", 80).put("strapOn", true).put("posture", "On back").put("movement", "Still").put("at", at))
        .put("hr", JSONArray().put(JSONArray().put(at).put(80)))
        .put("symptoms", JSONArray().put(JSONObject().put("t", at).put("labels", JSONArray().put("chest pain").put("something private"))))
        .put("notes", "must never show").put("session", JSONObject().put("category", "private"))

    private fun get(path: String): Pair<Int, String> {
        val c = URI("http://127.0.0.1:$port$path").toURL().openConnection() as HttpURLConnection
        val code = c.responseCode
        val body = (if (code < 400) c.inputStream else c.errorStream)?.use { String(it.readBytes()) }.orEmpty()
        return code to body
    }

    @Test fun keepsOnlyThePageFields() {
        val o = Alerts.clean(packet())
        assertFalse(o.has("notes")); assertFalse(o.has("session"))
        assertEquals(listOf("chest pain"), (0 until o.getJSONArray("symptoms").getJSONObject(0).getJSONArray("labels").length()).map { o.getJSONArray("symptoms").getJSONObject(0).getJSONArray("labels").getString(it) })
    }

    @Test fun sarahNoteIsScreenedAgainHere() {
        val ok = "At 1:10 AM he said his chest felt tight."
        assertEquals(ok, Alerts.clean(packet().put("sarahNote", ok)).getString("sarahNote"))
        assertTrue(Alerts.clean(packet().put("sarahNote", "He felt faint during a session.")).isNull("sarahNote"))
        assertTrue(Alerts.clean(packet()).isNull("sarahNote"))
    }

    @Test fun practicePagesAreMarkedPractice() {
        assertEquals("practice", Alerts.clean(packet().put("status", "practice")).getString("status"))
    }

    @Test fun addressIsKeptPlain() {
        val p = packet(); p.getJSONObject("location").put("address", "100 Main St, Kilmarnock, VA 22482")
        assertEquals("100 Main St, Kilmarnock, VA 22482", Alerts.clean(p).getJSONObject("location").getString("address"))
    }

    @Test fun servesThePageAndItsData() {
        val url = alerts.put(token, packet(), "benm.example.ts.net:8459")
        assertEquals("https://benm.example.ts.net:10000/a/$token", url)
        val (code, html) = get("/a/$token")
        assertEquals(200, code)
        assertTrue(html.contains("Possible hard fall"))
        assertFalse(html.contains("must never show"))
        assertEquals(200, get("/a/$token/data").first)
    }

    @Test fun answersNothingElse() {
        alerts.put(token, packet(), null)
        listOf("/", "/api/status", "/v1/ping", "/a", "/a/short", "/a/$token/other", "/sessions", "/a/../config/devices.json").forEach { p ->
            assertEquals(p, 404, get(p).first)
        }
    }

    @Test fun endsAfter72HoursAndWhenTakenDown() {
        alerts.put(token, packet(System.currentTimeMillis() - 73 * 3_600_000L), null)
        assertEquals(410, get("/a/$token").first)
        alerts.put(token, packet(), null)
        assertTrue(alerts.delete(token))
        assertEquals(410, get("/a/$token").first)
    }
}
