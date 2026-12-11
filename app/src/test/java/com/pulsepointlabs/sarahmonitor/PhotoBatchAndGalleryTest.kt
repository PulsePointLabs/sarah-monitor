package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.response.AnatomyLog
import com.pulsepointlabs.sarahmonitor.response.AtlasGallery
import com.pulsepointlabs.sarahmonitor.response.PhotoInfo
import com.pulsepointlabs.sarahmonitor.response.SarahMemory
import com.pulsepointlabs.sarahmonitor.response.SarahThread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/** 0.66.1: no cap of six photos (she works in batches), exact repeats left out, and every photo in one place by day. */
class PhotoBatchAndGalleryTest {
    private val h = 0x0F0F_33CC_55AA_6699L

    @Test fun anExactCopyIsTheSameFileOrTheSameMomentAndPicture() {
        val a = PhotoInfo.Info("1-a.jpg", taken = 1_000_000L, src = "photo", hash = h, sha = "abc")
        assertTrue("same original file", PhotoInfo.exactCopy(PhotoInfo.Info("2-b.jpg", sha = "abc"), a))
        assertTrue("same camera moment, same picture", PhotoInfo.exactCopy(PhotoInfo.Info("2-b.jpg", taken = 1_000_000L, src = "photo", hash = h xor 0b11), a))
        assertFalse("the next shot of a series, a second later", PhotoInfo.exactCopy(PhotoInfo.Info("2-b.jpg", taken = 1_001_000L, src = "photo", hash = h), a))
        assertFalse("a date he set by hand isn't the camera's", PhotoInfo.exactCopy(PhotoInfo.Info("2-b.jpg", taken = 1_000_000L, src = "you", hash = h), a))
        assertFalse("same moment, different picture", PhotoInfo.exactCopy(PhotoInfo.Info("2-b.jpg", taken = 1_000_000L, src = "photo", hash = h.inv()), a))
    }

    @Test fun copiesGroupWithTheEarliestFirst() {
        val info = mapOf(
            "100-a.jpg" to PhotoInfo.Info("100-a.jpg", sha = "x"),
            "300-c.jpg" to PhotoInfo.Info("300-c.jpg", sha = "x"),
            "200-b.jpg" to PhotoInfo.Info("200-b.jpg", sha = "y"),
        )
        assertEquals(listOf(listOf("100-a.jpg", "300-c.jpg"), listOf("200-b.jpg")), PhotoInfo.copies(info.keys.toList(), info))
    }

    @Test fun thirteenPhotosGoInThreeBatchesOfAtMostSix() {
        val b = SarahThread.batches("For the pelvic & genital exam: foreskin.", 13)
        assertEquals(listOf(0..5, 6..11, 12..12), b.map { it.first })
        assertEquals("For the pelvic & genital exam: foreskin. (Photos 1–6 of 13; more coming in batches.)", b[0].second)
        assertEquals("Photos 7–12 of 13, same set: For the pelvic & genital exam: foreskin.", b[1].second)
        assertEquals("Photos 13–13 of 13, same set: For the pelvic & genital exam: foreskin.", b[2].second)
        // Every photo goes, once.
        assertEquals((0 until 13).toList(), b.flatMap { it.first.toList() })
        // Six or fewer: one message, his words untouched (as before).
        assertEquals(listOf(0..5 to "Hi"), SarahThread.batches("Hi", 6))
        assertTrue(SarahThread.batches("", 7)[0].second.startsWith("Photos 1–6 of 7"))
    }

    @Test fun theTraySaysHowSheWillGoThroughThem() {
        assertNull(SarahThread.batchHint(6))
        assertEquals("Sarah will go through these 6 at a time (3 batches) after you send. Keep using the app; she'll keep going.", SarahThread.batchHint(13))
        assertEquals("1 photo", SarahThread.trayCount(1))
        assertEquals("13 photos", SarahThread.trayCount(13))
        assertTrue(SarahThread.MAX_DRAFT >= 13)
    }

    private val day1 = LocalDate.of(2026, 12, 10).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
    private val day2 = day1 + 86_400_000L

    private fun finding(id: String, region: String, photo: String) =
        AnatomyLog.Finding(id, day2, region, "x", "", AnatomyLog.Status.Baseline, pin = AnatomyLog.Pin(photo, 0.5f, 0.5f, 0.1f))

    @Test fun theGalleryHasEveryPhotoForThatPartByDayNewestFirst() {
        val pelvic = AnatomyLog.REGIONS.first { it.scope == AnatomyLog.Scope.Pelvic }.key
        val body = AnatomyLog.REGIONS.first { it.scope == AnatomyLog.Scope.Body }.key
        val live = listOf(finding("1", pelvic, "p1.jpg"), finding("2", pelvic, "p1.jpg"), finding("3", body, "b1.jpg"))
        val lines = listOf(
            SarahMemory.Line(day2, "ben", "For the pelvic & genital exam: foreskin.", "Anatomical photo", listOf("p1.jpg", "p2.jpg", "p2copy.jpg")),
            SarahMemory.Line(day1, "ben", "For head to toe: knee.", "Anatomical photo", listOf("b2.jpg")),
            SarahMemory.Line(day1, "ben", "Old series", "Anatomical photo", listOf("u1.jpg")), // doesn't say: both parts
            SarahMemory.Line(day1, "ben", "My lunch", "Photo", listOf("lunch.jpg")),            // not anatomical: neither
        )
        val info = mapOf("p2.jpg" to PhotoInfo.Info("p2.jpg", sha = "s"), "p2copy.jpg" to PhotoInfo.Info("p2copy.jpg", sha = "s"))
        val dates = mapOf("p1.jpg" to day2 + 1000, "p2.jpg" to day2 + 2000, "p2copy.jpg" to day2 + 3000, "b1.jpg" to day2, "b2.jpg" to day1, "u1.jpg" to day1 + 5)
        val days = AtlasGallery.days(AnatomyLog.Scope.Pelvic, live, lines, info, { dates.getValue(it) }, ZoneOffset.UTC)
        assertEquals(listOf(LocalDate.of(2026, 12, 11), LocalDate.of(2026, 12, 10)), days.map { it.date })
        assertEquals(listOf("p1.jpg", "p2.jpg"), days[0].photos.map { it.name })
        assertEquals(2, days[0].photos[0].findings)
        assertEquals(2, days[0].photos[1].copies) // sent twice, shown once
        assertEquals(listOf("u1.jpg"), days[1].photos.map { it.name })
        val bodyDays = AtlasGallery.days(AnatomyLog.Scope.Body, live, lines, info, { dates.getValue(it) }, ZoneOffset.UTC)
        assertEquals(setOf("b1.jpg", "b2.jpg", "u1.jpg"), bodyDays.flatMap { d -> d.photos.map { it.name } }.toSet())
    }
}
