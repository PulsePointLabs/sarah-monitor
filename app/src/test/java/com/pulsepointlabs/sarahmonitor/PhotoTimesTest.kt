package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.response.PhotoInfo
import com.pulsepointlabs.sarahmonitor.response.PhotoTimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

/** 0.68: Sarah hears when every photo was taken (clock time and how long before he sent it), not just old ones' dates. */
class PhotoTimesTest {
    private val z = ZoneOffset.UTC
    private fun at(h: Int, m: Int) = LocalDateTime.of(2026, 12, 11, h, m).toInstant(z).toEpochMilli()
    private val sent = at(18, 35)

    @Test fun aPhotoFromBeforeTheShowerSaysSo() {
        val i = PhotoInfo.Info("a.jpg", taken = at(16, 49), src = "photo")
        assertEquals("Picture 1 was taken Fri, Dec 11, 2026 at 4:49 PM (the photo's own capture time), 1 hour 46 minutes before he sent it.",
            PhotoTimes.line(1, i, sent, z))
    }

    /** Witness: the old rule only dated photos more than 36 hours old, so a photo 2 hours old told her nothing. */
    @Test fun witnessTheOldRuleSaidNothingForASameDayPhoto() {
        val taken = sent - 2 * 3_600_000L
        val oldRule = taken.takeIf { it < sent - 36 * 3_600_000L }
        assertNull("the 0.67 rule: no date for a same-day photo", oldRule)
        assertTrue(PhotoTimes.lines(listOf("a.jpg"), { PhotoInfo.Info(it, taken, "photo") }, sent, z).single().contains("2 hours before he sent it"))
    }

    @Test fun everyPictureGetsALineUnknownAndHandSetIncluded() {
        val info = mapOf(
            "a.jpg" to PhotoInfo.Info("a.jpg", taken = at(18, 34), src = "photo"),
            "b.jpg" to PhotoInfo.Info("b.jpg"),
            "c.jpg" to PhotoInfo.Info("c.jpg", taken = at(0, 0), src = "you"),
        )
        val l = PhotoTimes.lines(listOf("a.jpg", "b.jpg", "c.jpg", "d.jpg"), { info[it] }, sent, z)
        assertEquals(4, l.size)
        assertTrue(l[0], l[0].endsWith("just before he sent it."))
        assertTrue(l[1], l[1].startsWith("Picture 2: the file has no capture time") && l[1].contains("Don't assume it shows him as he is right now"))
        assertEquals("Picture 3 was taken on Fri, Dec 11, 2026 (the date he set; no clock time).", l[2])
        assertTrue(l[3].startsWith("Picture 4: the file has no capture time"))
    }

    @Test fun spans() {
        assertEquals("12 minutes", PhotoTimes.span(12 * 60_000L))
        assertEquals("1 minute", PhotoTimes.span(60_000L))
        assertEquals("3 hours", PhotoTimes.span(3 * 3_600_000L))
        assertEquals("47 hours 59 minutes", PhotoTimes.span(48 * 3_600_000L - 60_000L))
        assertEquals("16 days", PhotoTimes.span(16 * 86_400_000L))
    }

    @Test fun theConversationLineCarriesTheTimesSoLaterTextsKnow() {
        val info = (0 until 6).associate { k -> "p$k.jpg" to PhotoInfo.Info("p$k.jpg", taken = at(16, 49 + k), src = "photo") }
        val s = PhotoTimes.summary(info.keys.toList(), { info[it] }, sent, z)!!
        assertEquals("taken 4:49 PM–4:54 PM Dec 11, 1 hour 41 minutes before sending", s)
        assertTrue("never breaks the [Sent you …] bracket", ']' !in s)
        assertNull(PhotoTimes.summary(listOf("x.jpg"), { null }, sent, z))
        assertEquals("taken 6:34 PM Dec 11, just before sending; 1 with no capture time",
            PhotoTimes.summary(listOf("a.jpg", "b.jpg"), { if (it == "a.jpg") PhotoInfo.Info(it, at(18, 34), "photo") else null }, sent, z))
    }

    /** What the home base keeps is read back after a reinstall without the time note in his words. */
    @Test fun restoreStripsTheNewPrefixToo() {
        val re = Regex("^\\[Sent you (a photo|\\d+ photos), (anatomical|general)(; [^\\]]*)?\\] ?")
        assertEquals("For the pelvic exam.", "[Sent you 6 photos, anatomical; taken 4:49 PM–4:54 PM Dec 11, 1 hour 41 minutes before sending] For the pelvic exam.".replace(re, ""))
        assertEquals("Hi", "[Sent you a photo, general] Hi".replace(re, ""))
    }
}
