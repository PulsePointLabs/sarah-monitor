package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.response.AtlasGallery
import com.pulsepointlabs.sarahmonitor.response.AtlasReview
import com.pulsepointlabs.sarahmonitor.response.PhotoInfo
import com.pulsepointlabs.sarahmonitor.response.SarahMemory
import com.pulsepointlabs.sarahmonitor.response.SarahThread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.79.1: Head to toe photos she never filed get reviewed; photo batches are never dropped. */
class AtlasReviewTest {
    @Test fun reviewBatchesKeepEachSendsNoteAndFitOnePass() {
        val lines = listOf(
            SarahMemory.Line(1_000L, "ben", "Close-up of the left knee. (Photos 1–6 of 8; more coming in batches.)", "Anatomical photo", (1..6).map { "a$it.jpg" }),
            SarahMemory.Line(1_001L, "ben", "Photos 7–8 of 8, same set: Close-up of the left knee.", "Anatomical photo", listOf("a7.jpg", "a8.jpg")),
            SarahMemory.Line(5_000L, "ben", "Right elbow", "Anatomical photo", listOf("b1.jpg")),
        )
        val names = (1..8).map { "a$it.jpg" } + "b1.jpg" + "orphan.jpg"
        val batches = AtlasReview.groups(names, lines)
        assertTrue("never more than one pass's worth", batches.all { it.names.size <= SarahThread.MAX_PHOTOS })
        assertEquals("every photo once", names.sorted(), batches.flatMap { it.names }.sorted())
        assertEquals(1_000L, batches.first { "a1.jpg" in it.names }.sentAt)
        assertEquals(5_000L, batches.first { "b1.jpg" in it.names }.sentAt)
        assertEquals(null, batches.first { "orphan.jpg" in it.names }.sentAt)
    }

    @Test fun reviewNoteCarriesHisWordsWithoutTheBatchBookkeeping() {
        val first = AtlasReview.note("Close-up of the left knee. Please be detailed. (Photos 1–6 of 19; more coming in batches.)")
        assertTrue(first, first.contains("\"Close-up of the left knee. Please be detailed\""))
        assertFalse(first, first.contains("Photos 1"))
        val later = AtlasReview.note("Photos 7–12 of 19, same set: Close-up of the left knee.")
        assertTrue(later, later.contains("\"Close-up of the left knee\""))
        assertFalse(later, later.contains("same set"))
        assertFalse(AtlasReview.note("Photos 13–18 of 19, same set.").contains("wrote"))
    }

    @Test fun aPhotoSheWentOverWithNothingToFileIsNotWaiting() {
        val info = mapOf(
            "seen.jpg" to PhotoInfo.Info("seen.jpg", atlas = true, reviewed = 9_000L),
            "new.jpg" to PhotoInfo.Info("new.jpg", atlas = true),
        )
        val lines = listOf(SarahMemory.Line(1_000L, "ben", "For the pelvic & genital exam", "Anatomical photo", listOf("seen.jpg", "new.jpg")))
        val photos = AtlasGallery.photos(com.pulsepointlabs.sarahmonitor.response.AnatomyLog.Scope.Pelvic, emptyList(), lines, info, { 1_000L })
        assertFalse(photos.first { it.name == "seen.jpg" }.waiting)
        assertTrue(photos.first { it.name == "new.jpg" }.waiting)
        assertEquals(listOf("new.jpg"), AtlasGallery.filter(photos, AtlasGallery.UNREVIEWED).map { it.name })
        assertEquals(1, AtlasGallery.areas(photos).first { it.key == AtlasGallery.UNREVIEWED }.photos)
    }

    @Test fun reviewedMarkSurvivesTheHomeBaseRoundTrip() {
        val back = PhotoInfo.fromJson(PhotoInfo.toJson(listOf(PhotoInfo.Info("1-a.jpg", atlas = true, reviewed = 42L), PhotoInfo.Info("2-b.jpg"))))
        assertEquals(42L, back["1-a.jpg"]?.reviewed)
        assertEquals(null, back["2-b.jpg"]?.reviewed)
    }
}
