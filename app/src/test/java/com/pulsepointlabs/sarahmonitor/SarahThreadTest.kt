package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.response.SarahMemory.Line
import com.pulsepointlabs.sarahmonitor.response.SarahThread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class SarahThreadTest {
    private val min = 60_000L
    private val t0 = 1_764_900_000_000L

    @Test fun followUpsSeeRecentPhotos() {
        val photo = Line(t0, "ben", "how does this look", "Photo", listOf("a.jpg", "b.jpg"), "chat")
        val reply = Line(t0 + min, "sarah", "Looks good. Can I see the other side?")
        val follow = Line(t0 + 2 * min, "ben", "it's the same on the other side", "Chat", via = "chat")
        assertEquals(photo, SarahThread.photosToRevisit(listOf(photo, reply, follow), follow.t))
        // Too long ago.
        assertNull(SarahThread.photosToRevisit(listOf(photo, reply, follow.copy(t = t0 + 40 * min)), t0 + 40 * min))
        // Too many lines since.
        val chatter = (1..9).map { Line(t0 + it * 1_000L, if (it % 2 == 0) "ben" else "sarah", "line $it") }
        assertNull(SarahThread.photosToRevisit(listOf(photo) + chatter + follow, follow.t))
        // The message being answered is never its own "earlier" photos.
        assertNull(SarahThread.photosToRevisit(listOf(photo), photo.t))
    }

    @Test fun photoLinesReadForSarah() {
        assertEquals("[Sent you 2 photos, anatomical] left side", Line(t0, "ben", "left side", "Anatomical photo", listOf("a.jpg", "b.jpg")).forSarah())
        assertEquals("[Sent you a photo, general]", Line(t0, "ben", "", "Photo", listOf("a.jpg")).forSarah())
        assertEquals("plain", Line(t0, "ben", "plain", "Chat").forSarah())
    }

    @Test fun daysAndGroups() {
        val z = ZoneOffset.UTC
        val today = LocalDate.of(2026, 12, 5)
        fun at(d: LocalDate, h: Int) = d.atTime(h, 0).toInstant(z).toEpochMilli()
        assertEquals("Today", SarahThread.dayLabel(at(today, 2), today, z))
        assertEquals("Yesterday", SarahThread.dayLabel(at(today.minusDays(1), 23), today, z))
        assertEquals("Wednesday", SarahThread.dayLabel(at(today.minusDays(3), 9), today, z))
        assertEquals("Sun, Nov 22", SarahThread.dayLabel(at(today.minusDays(13), 9), today, z))
        assertEquals("Dec 5, 2025", SarahThread.dayLabel(at(today.minusYears(1), 9), today, z))
        assertTrue(SarahThread.newDay(null, at(today, 1), z))
        assertTrue(SarahThread.newDay(at(today.minusDays(1), 23), at(today, 0), z))
        assertFalse(SarahThread.newDay(at(today, 1), at(today, 2), z))
        val a = Line(t0, "ben", "one"); val b = Line(t0 + 30_000L, "ben", "two")
        assertTrue(SarahThread.sameGroup(a, b))
        assertFalse(SarahThread.sameGroup(a, b.copy(who = "sarah")))
        assertFalse(SarahThread.sameGroup(a, b.copy(t = t0 + 5 * min)))
        assertFalse(SarahThread.sameGroup(null, b))
        ZoneId.systemDefault()
    }
}
