package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.response.AnatomyLog
import com.pulsepointlabs.sarahmonitor.response.CalloutLayout
import com.pulsepointlabs.sarahmonitor.response.PhotoInfo
import com.pulsepointlabs.sarahmonitor.response.PhotoPlacement
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** 0.63: Head to toe's circles, photo dates, repeats, wording and callouts. */
class HeadToToeTest {
    @Test fun boxBecomesAnOvalAroundIt() {
        val p = AnatomyLog.boxPin("a.jpg", JSONArray(listOf(100, 200, 300, 260)), 1000 to 800)!!
        assertEquals(0.2f, p.x, 1e-4f)
        assertEquals(0.2875f, p.y, 1e-4f)
        // Wider than tall, a little outside the box.
        assertTrue(p.r > p.ry!!)
        assertEquals(100 * 1.12 / 800, p.r.toDouble(), 1e-4)
        val back = AnatomyLog.pinBox(p, 1000, 800)
        assertEquals(100.0, back[0], 0.5); assertEquals(300.0, back[2], 0.5)
        assertEquals(200.0, back[1], 0.5); assertEquals(260.0, back[3], 0.5)
        // Flipped corners are fine; a box with no size or no picture size isn't.
        assertNotNull(AnatomyLog.boxPin("a.jpg", JSONArray(listOf(300, 260, 100, 200)), 1000 to 800))
        assertNull(AnatomyLog.boxPin("a.jpg", JSONArray(listOf(5, 5, 6, 6)), 1000 to 800))
        assertNull(AnatomyLog.boxPin("a.jpg", JSONArray(listOf(1, 2, 3)), 1000 to 800))
        assertNull(AnatomyLog.boxPin("a.jpg", JSONArray(listOf(100, 200, 300, 260)), null))
    }

    @Test fun parseTakesBoxesAndTheWriteUp() {
        val raw = JSONArray().put(JSONObject().put("photo", 1).put("box", JSONArray(listOf(400, 500, 600, 700))).put("region", "arms_hands")
            .put("label", "Small mole").put("detail", "Flat mole on his left forearm per Ben.").put("exam", "Round, about 1/8 inch, even color.")
            .put("typical", "Common at this age.").put("versus", "First documented.").put("status", "baseline"))
        val f = AnatomyLog.parse(raw, listOf("p.jpg"), 5L, sizes = listOf(1200 to 1600)).single()
        assertEquals(0.4167f, f.pin!!.x, 1e-3f)
        assertEquals("Flat mole on your left forearm, as you noted.", f.detail)
        assertEquals("Round, about 1/8 inch, even color.", f.exam)
        assertEquals("Common at this age.", f.typical)
        // Saved and read back with everything.
        val again = AnatomyLog.fromJson(AnatomyLog.toJson(listOf(f))).single()
        assertEquals(f, again)
    }

    @Test fun findingsTalkToTheReader() {
        assertEquals("Freckle on your left shoulder, as you noted; flat.", AnatomyLog.youText("Freckle on his left shoulder per Ben; flat."))
        assertEquals("You have a small scar. It sits on your knee.", AnatomyLog.youText("He has a small scar. It sits on his knee."))
        assertEquals("Your skin is even.", AnatomyLog.youText("His skin is even."))
        // Words that only contain "he" or "his" are left alone.
        assertEquals("The thigh shows a theme of history.", AnatomyLog.youText("The thigh shows a theme of history."))
        assertEquals("", AnatomyLog.youText(""))
    }

    @Test fun exifDatesAreRead() {
        val ny = ZoneId.of("America/New_York")
        assertEquals(1_763_924_709_000L, PhotoInfo.exifMillis("2025:11:23 14:05:09", null, ny, now = 1_800_000_000_000L))
        // An offset written by the camera wins over the phone's zone.
        assertEquals(1_763_924_709_000L, PhotoInfo.exifMillis("2025:11:23 14:05:09", "-05:00", ZoneId.of("UTC"), now = 1_800_000_000_000L))
        assertNull(PhotoInfo.exifMillis("0000:00:00 00:00:00", null, ny))
        assertNull(PhotoInfo.exifMillis("1990:01:01 00:00:00", null, ny))
        assertNull(PhotoInfo.exifMillis("2099:01:01 00:00:00", null, ny, now = 1_800_000_000_000L))
        assertNull(PhotoInfo.exifMillis(null, null, ny))
    }

    @Test fun aPickedDayKeepsTheTimeOfDay() {
        val ny = ZoneId.of("America/New_York")
        val old = java.time.ZonedDateTime.of(2026, 12, 10, 22, 6, 0, 0, ny).toInstant().toEpochMilli()
        val picked = java.time.LocalDate.of(2025, 3, 4).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(java.time.ZonedDateTime.of(2025, 3, 4, 22, 6, 0, 0, ny).toInstant().toEpochMilli(), PhotoInfo.onDay(old, picked, ny))
        assertEquals(java.time.ZonedDateTime.of(2025, 3, 4, 12, 0, 0, 0, ny).toInstant().toEpochMilli(), PhotoInfo.onDay(null, picked, ny))
    }

    @Test fun repeatsAreSpotted() {
        val g = IntArray(72) { (it * 37) % 251 }
        val h = PhotoInfo.dhashOf(g)
        val nudged = PhotoInfo.dhashOf(IntArray(72) { g[it] + if (it == 10) 3 else 0 })
        assertTrue(PhotoInfo.same(h, nudged))
        assertFalse(PhotoInfo.same(h, h.inv()))
        // Flat, featureless pictures have almost no bits set: never called the same picture.
        assertFalse(PhotoInfo.same(0x3020000000L, 0x200000000L))
        val back = PhotoInfo.fromJson(PhotoInfo.toJson(listOf(PhotoInfo.Info("1-a.jpg", 5L, "photo", h), PhotoInfo.Info("2-b.jpg"))))
        assertEquals(h, back["1-a.jpg"]!!.hash)
        assertEquals(5L, back["1-a.jpg"]!!.taken)
        assertNull(back["2-b.jpg"]!!.taken)
    }

    @Test fun gridAndCloseLook() {
        assertEquals(160, PhotoPlacement.step(1568, 1176))
        assertEquals(80, PhotoPlacement.step(768, 768))
        val crop = PhotoPlacement.cropFor(doubleArrayOf(500.0, 500.0, 600.0, 560.0), 1200, 1600)
        // About 2.4 times the box, at least 30% of the shorter side, inside the picture.
        assertEquals(360, crop[2] - crop[0])
        assertTrue(crop[0] >= 0 && crop[3] <= 1600)
        val edge = PhotoPlacement.cropFor(doubleArrayOf(0.0, 0.0, 50.0, 50.0), 1200, 1600)
        assertEquals(0, edge[0]); assertEquals(0, edge[1])
        // A box on a 768-wide close-up of a 360-wide crop maps back.
        val back = PhotoPlacement.fromCrop(JSONArray(listOf(0, 0, 384, 384)), intArrayOf(100, 200, 460, 560), 768, 768)!!
        assertEquals(100.0, back[0], 1e-6); assertEquals(280.0, back[2], 1e-6); assertEquals(380.0, back[3], 1e-6)
        assertNull(PhotoPlacement.fromCrop(JSONArray(listOf(900, 900, 1000, 1000)), intArrayOf(0, 0, 100, 100), 768, 768))
        assertNull(PhotoPlacement.fromCrop(null, intArrayOf(0, 0, 100, 100), 768, 768))
    }

    @Test fun calloutsKeepOffTheRings() {
        val rings = listOf(CalloutLayout.Ring(500f, 400f, 40f, 30f), CalloutLayout.Ring(560f, 470f, 35f, 35f), CalloutLayout.Ring(470f, 560f, 50f, 40f), CalloutLayout.Ring(300f, 700f, 30f, 30f))
        val sizes = rings.map { 460f to 110f }
        val image = CalloutLayout.Box(250f, 0f, 1350f, 900f)
        val spots = CalloutLayout.layout(1600f, 900f, rings, sizes, image, 20f)
        val boxes = spots.mapIndexed { i, (l, t) -> CalloutLayout.Box(l, t, l + sizes[i].first, t + sizes[i].second) }
        boxes.forEach { b ->
            assertTrue(b.l >= 0f && b.t >= 0f && b.r <= 1600f && b.b <= 900f)
            rings.forEach { r -> assertEquals(0f, b.overlap(CalloutLayout.Box(r.x - r.rx, r.y - r.ry, r.x + r.rx, r.y + r.ry)), 0.01f) }
        }
        for (i in boxes.indices) for (j in i + 1 until boxes.size) assertEquals(0f, boxes[i].overlap(boxes[j]), 0.01f)
        val (ex, ey) = CalloutLayout.edgePoint(rings[0], 1000f, 400f)
        assertEquals(540f, ex, 0.01f); assertEquals(400f, ey, 0.01f)
    }
}
