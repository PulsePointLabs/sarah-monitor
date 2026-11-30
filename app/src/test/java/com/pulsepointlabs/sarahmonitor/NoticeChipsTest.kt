package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.ui.noticeChips
import org.junit.Assert.assertEquals
import org.junit.Test

/** 0.40.3: the logged-event pop-up shows how it was filed as labels, not one long line. */
class NoticeChipsTest {
    @Test fun labelsSplitIntoChips() {
        assertEquals(listOf("Activity", "How I feel", "Mood"), noticeChips("Activity + How I feel", "mood", null))
        assertEquals(listOf("Enema", "1 qt in", "Urge 7/10"), noticeChips("Enema", null, "1 qt in · urge 7/10"))
        // No repeats (the bucket is often the same as a type).
        assertEquals(listOf("Substance"), noticeChips("Substance", "substance", null))
        assertEquals(emptyList<String>(), noticeChips("", null))
    }
}
