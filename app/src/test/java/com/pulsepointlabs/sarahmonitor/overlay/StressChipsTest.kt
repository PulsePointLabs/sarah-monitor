package com.pulsepointlabs.sarahmonitor.overlay

import com.pulsepointlabs.sarahmonitor.core.Activity
import com.pulsepointlabs.sarahmonitor.core.StressComponent
import org.junit.Assert.assertEquals
import org.junit.Test

class StressChipsTest {
    @Test fun movingReadsTheActivityEvenThoughItIsNeverScored() {
        val c = StressComponent("activity", "Activity", null, "Light · Upright")
        assertEquals("Light", StressChips.text("activity", c, Activity.Light))
        assertEquals("Still", StressChips.text("activity", null, Activity.Still))
        assertEquals("--", StressChips.text("activity", c, null))
    }

    @Test fun scoredDriversShowTheirReadingOrDashes() {
        assertEquals("62 ms", StressChips.text("hrv", StressComponent("hrv", "HRV", 40, "", "62 ms"), Activity.Still))
        assertEquals("--", StressChips.text("hrv", StressComponent("hrv", "HRV", null, "", "62 ms"), Activity.Still))
        assertEquals("--", StressChips.text("breath", null, Activity.Still))
    }
}
