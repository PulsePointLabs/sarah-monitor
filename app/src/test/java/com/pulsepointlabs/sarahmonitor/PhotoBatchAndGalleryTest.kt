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

    @Test fun theGalleryHasEveryHeadToToePhotoForThatPartByDayNewestFirst() {
        val pelvic = AnatomyLog.REGIONS.first { it.scope == AnatomyLog.Scope.Pelvic }.key
        val body = AnatomyLog.REGIONS.first { it.scope == AnatomyLog.Scope.Body }.key
        val live = listOf(finding("1", pelvic, "p1.jpg"), finding("2", pelvic, "p1.jpg"), finding("3", body, "b1.jpg"))
        val lines = listOf(
            SarahMemory.Line(day2, "ben", "For the pelvic & genital exam: foreskin.", "Anatomical photo", listOf("p1.jpg", "p2.jpg", "p2copy.jpg")),
            SarahMemory.Line(day1, "ben", "For head to toe: knee.", "Anatomical photo", listOf("b2.jpg")),
            SarahMemory.Line(day1, "ben", "Old series", "Anatomical photo", listOf("u1.jpg")), // sent from Head to toe, note doesn't say: both parts
        )
        val info = mapOf(
            "p2.jpg" to PhotoInfo.Info("p2.jpg", sha = "s", atlas = true), "p2copy.jpg" to PhotoInfo.Info("p2copy.jpg", sha = "s", atlas = true),
            "b2.jpg" to PhotoInfo.Info("b2.jpg", atlas = true), "u1.jpg" to PhotoInfo.Info("u1.jpg", atlas = true),
        )
        val dates = mapOf("p1.jpg" to day2 + 1000, "p2.jpg" to day2 + 2000, "p2copy.jpg" to day2 + 3000, "b1.jpg" to day2, "b2.jpg" to day1, "u1.jpg" to day1 + 5)
        val days = AtlasGallery.days(AnatomyLog.Scope.Pelvic, live, lines, info, { dates.getValue(it) }, ZoneOffset.UTC)
        assertEquals(listOf(LocalDate.of(2026, 12, 11), LocalDate.of(2026, 12, 10)), days.map { it.date })
        assertEquals(listOf("p1.jpg", "p2.jpg"), days[0].photos.map { it.name })
        assertEquals(2, days[0].photos[0].findings.size)
        assertEquals(2, days[0].photos[1].copies) // sent twice, shown once
        assertEquals(listOf("u1.jpg"), days[1].photos.map { it.name })
        val bodyDays = AtlasGallery.days(AnatomyLog.Scope.Body, live, lines, info, { dates.getValue(it) }, ZoneOffset.UTC)
        assertEquals(setOf("b1.jpg", "b2.jpg", "u1.jpg"), bodyDays.flatMap { d -> d.photos.map { it.name } }.toSet())
    }

    /**
     * Witness (0.69): a photo of the dogs sent in the chat, tagged anatomical, showed up on Head to toe in 0.67. Photos
     * sent in the chat never do now; only ones sent from Head to toe, or older ones Sarah filed findings on.
     */
    @Test fun witnessChatPhotosStayOutOfHeadToToe() {
        val dogs = SarahMemory.Line(day2, "ben", "The pups this morning", "Anatomical photo", listOf("dogs.jpg"))
        val info = mapOf("dogs.jpg" to PhotoInfo.Info("dogs.jpg"))
        val dates = { _: String -> day2 }
        // 0.67's rule: any anatomical-tagged chat photo with no finding was shown.
        val old = dogs.tag?.contains("Anatomical") == true && AtlasGallery.scopeOfNote(dogs.text) == null
        assertTrue("0.67 would have shown it", old)
        AnatomyLog.Scope.entries.forEach { sc -> assertTrue(AtlasGallery.photos(sc, emptyList(), listOf(dogs), info, dates).isEmpty()) }
        // Sent from Head to toe: shown even before Sarah files anything.
        val fromAtlas = mapOf("dogs.jpg" to PhotoInfo.Info("dogs.jpg", atlas = true))
        assertEquals(1, AtlasGallery.photos(AnatomyLog.Scope.Body, emptyList(), listOf(dogs), fromAtlas, dates).size)
    }

    @Test fun headToToeIsSelfContained() {
        val face = AnatomyLog.REGIONS.first { it.scope == AnatomyLog.Scope.Body }.key
        val robe = finding("r", face, "robe.jpg")
        val unmarked = mapOf("robe.jpg" to PhotoInfo.Info("robe.jpg"))
        // From before 0.69 with Sarah's findings on it: stays until he takes it out.
        assertTrue(AtlasGallery.belongs("robe.jpg", unmarked, hasFindings = true))
        assertFalse(AtlasGallery.belongs("robe.jpg", unmarked, hasFindings = false))
        val out = mapOf("robe.jpg" to PhotoInfo.Info("robe.jpg", atlas = false))
        assertFalse(AtlasGallery.belongs("robe.jpg", out, hasFindings = true))
        assertTrue("its findings leave Head to toe too", AtlasGallery.shown(listOf(robe), out).isEmpty())
        assertTrue(AtlasGallery.photos(AnatomyLog.Scope.Body, listOf(robe), emptyList(), out, { day2 }).isEmpty())
        // Sarah files findings only for photos sent from Head to toe.
        assertTrue(AtlasGallery.filesFindings(listOf("a.jpg"), mapOf("a.jpg" to PhotoInfo.Info("a.jpg", atlas = true))))
        assertFalse(AtlasGallery.filesFindings(listOf("a.jpg"), mapOf("a.jpg" to PhotoInfo.Info("a.jpg"))))
        assertFalse(AtlasGallery.filesFindings(emptyList(), emptyMap()))
        // The mark round-trips through the saved file and the home base copy.
        val back = PhotoInfo.fromJson(PhotoInfo.toJson(listOf(PhotoInfo.Info("x.jpg", atlas = true), PhotoInfo.Info("y.jpg", atlas = false), PhotoInfo.Info("z.jpg"))))
        assertEquals(listOf(true, false, null), listOf("x.jpg", "y.jpg", "z.jpg").map { back.getValue(it).atlas })
    }

    @Test fun reviewedAreasFilterAndNoteworthy() {
        val pel = AnatomyLog.REGIONS.filter { it.scope == AnatomyLog.Scope.Pelvic }
        val a = pel[0].key; val b = pel[1].key
        val fs = listOf(
            finding("1", a, "p1.jpg"), finding("2", a, "p2.jpg"), finding("3", b, "p2.jpg").copy(concern = true, status = AnatomyLog.Status.New),
            finding("4", b, "p3.jpg").copy(status = AnatomyLog.Status.Changed, t = day2 + 5)
        )
        val info = listOf("p1.jpg", "p2.jpg", "p3.jpg", "p4.jpg").associateWith { PhotoInfo.Info(it, atlas = true) }
        val lines = listOf(SarahMemory.Line(day2, "ben", "For the pelvic & genital exam.", "Anatomical photo", info.keys.toList()))
        val photos = AtlasGallery.photos(AnatomyLog.Scope.Pelvic, fs, lines, info, { day2 })
        val areas = AtlasGallery.areas(photos)
        assertEquals("an area worth watching leads", listOf(b, a, AtlasGallery.UNREVIEWED), areas.map { it.key })
        assertEquals(listOf(2, 2, 1), areas.map { it.photos })
        assertTrue(areas[0].concern)
        assertEquals(listOf("p4.jpg"), AtlasGallery.filter(photos, AtlasGallery.UNREVIEWED).map { it.name })
        assertEquals(listOf("p2.jpg", "p3.jpg"), AtlasGallery.filter(photos, b).map { it.name })
        assertEquals("3", photos.first { it.name == "p2.jpg" }.top?.id) // the concern leads the tile
        val (worth, baseline) = AtlasGallery.noteworthy(AnatomyLog.Scope.Pelvic, fs)
        assertEquals(listOf("3", "4"), worth.map { it.id }) // concern first, then newest
        assertEquals(listOf(a), baseline.map { it.region })
    }
}
