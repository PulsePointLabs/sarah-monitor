package com.pulsepointlabs.sarahhome

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class LiveTest {
    @Test fun onlyKnownNumbersAndWordsGetThrough() {
        val o = Live.clean(JSONObject().put("at", 5L).put("hr", 72).put("rmssd", 41.5).put("stress", 999).put("posture", "Upright")
            .put("activity", "<script>").put("note", "private words").put("stressWord", "Calm").put("hrvQuality", "Good")
            .put("trend", JSONObject().put("hr", 0.4).put("pelvic", 0.9))
            .put("drivers", JSONArray().put(JSONObject().put("key", "hrv").put("score", 20).put("shown", "13")).put(JSONObject().put("key", "breath").put("score", 70).put("shown", "22"))))
        assertEquals(72, o.getInt("hr"))
        assertEquals(41.5, o.getDouble("rmssd"), 0.0)
        assertFalse(o.has("stress"))
        assertFalse(o.has("activity"))
        assertFalse(o.has("note"))
        assertEquals("Upright", o.getString("posture"))
        assertEquals("Calm", o.getString("stressWord"))
        assertEquals(0.4, o.getJSONObject("trend").getDouble("hr"), 0.0)
        assertFalse(o.getJSONObject("trend").has("pelvic"))
        assertEquals("22", o.getJSONArray("drivers").getJSONObject(1).getString("shown"))
    }

    /** Nothing sexual ever reaches the public page, whatever the phone sends. */
    @Test fun nothingSexualGetsThrough() {
        val o = Live.clean(JSONObject().put("at", 5L).put("hr", 80).put("pelvic", "4.1 mmHg").put("pelvicKpa", 0.5).put("emg", 40)
            .put("stressWord", "Aroused").put("phase", "Plateau").put("sessionKind", "Solo").put("approach", 80)
            .put("drivers", JSONArray().put(JSONObject().put("key", "tension").put("score", 90).put("shown", "80"))))
        val text = o.toString().lowercase()
        listOf("pelvic", "emg", "aroused", "plateau", "solo", "approach", "tension", "phase").forEach { assertFalse(it, text.contains(it)) }
        assertEquals(0, o.getJSONArray("drivers").length())
        assertEquals(80, o.getInt("hr"))
    }

    @Test fun keepsALinkTokenAndHandsBackEcgAfterSince() {
        val dir = Files.createTempDirectory("live").toFile()
        val l = Live(dir)
        assertTrue(Alerts.TOKEN.matches(l.token))
        assertEquals(l.token, Live(dir).token)
        val t0 = System.currentTimeMillis()
        l.put(JSONObject().put("at", t0).put("hr", 70).put("ecgT0", t0 - 990).put("ecgT1", t0).put("ecg", JSONArray((0 until 100).toList())))
        val all = l.data(0, history = true)
        assertTrue(all.getBoolean("fresh"))
        assertEquals(100, all.getJSONArray("ecg").length())
        assertEquals(1, all.getJSONArray("trend").length())
        val later = l.data(t0 - 100, history = false)
        assertTrue(later.getJSONArray("ecg").length() in 9..11)
        assertFalse(later.has("trend"))
    }

    @Test fun publicListenerServesOnlyTheRightLink() {
        val dir = Files.createTempDirectory("live2").toFile()
        val live = Live(dir)
        val alerts = Alerts(java.io.File(dir, "alerts"), live) {}
        val http = alerts.startPublic(18464)
        try {
            live.put(JSONObject().put("at", System.currentTimeMillis()).put("hr", 64))
            fun get(path: String): Pair<Int, String> = (java.net.URI("http://127.0.0.1:18464$path").toURL().openConnection() as java.net.HttpURLConnection).let { c ->
                c.responseCode to (runCatching { c.inputStream.readBytes().toString(Charsets.UTF_8) }.getOrDefault(""))
            }
            assertEquals(200, get("/live/${live.token}").first)
            val d = get("/live/${live.token}/data?since=0&h=1")
            assertEquals(64, JSONObject(d.second).getJSONObject("now").getInt("hr"))
            assertEquals(404, get("/live/AAAAAAAAAAAAAAAAAAAAAA").first)
            assertEquals(404, get("/live").first)
            // The stream: the current numbers at once, then each new packet the moment it lands.
            val c = java.net.URI("http://127.0.0.1:18464/live/${live.token}/stream").toURL().openConnection() as java.net.HttpURLConnection
            val r = c.inputStream.bufferedReader()
            assertTrue(r.readLine().startsWith("retry"))
            assertEquals(64, JSONObject(r.readLine().removePrefix("data: ")).getJSONObject("now").getInt("hr"))
            r.readLine()
            Thread.sleep(200)
            val t = System.nanoTime()
            live.put(JSONObject().put("at", System.currentTimeMillis()).put("hr", 99))
            assertEquals(99, JSONObject(r.readLine().removePrefix("data: ")).getJSONObject("now").getInt("hr"))
            assertTrue((System.nanoTime() - t) / 1_000_000 < 500)
            c.disconnect()
        } finally { http.stop(0) }
    }
}
