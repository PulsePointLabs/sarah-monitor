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

    /** 0.64: every chip is sized for what it really shows (Moving said "Vigorous" in a box made for "100"). */
    @Test fun chipTemplatesFitTheirValues() {
        val stress = TileShapes.of(OverlayKind.Stress)!!.chips.associate { it.label to it.template }
        Activity.entries.forEach { assert(it.label.length <= stress.getValue("Moving").length) { "Moving: ${it.label}" } }
        assertEquals(TileShapes.of(OverlayKind.Respiration)!!.chips.first { it.label == "Moving" }.template, stress["Moving"])
        assert("100%".length <= stress.getValue("Pelvic").length)
        listOf("HRV", "Heart", "Breath").forEach { assert("100".length <= stress.getValue(it).length) }
    }

    /** 0.64: the background takes more of the trend color the harder the reading moves off its baseline. */
    @Test fun backgroundWashFollowsTheTrend() {
        assert(TrendWash.alpha(null) == TrendWash.alpha(0.0))
        assert(TrendWash.alpha(0.8) > TrendWash.alpha(0.2))
        assertEquals(TrendWash.alpha(0.6), TrendWash.alpha(-0.6), 1e-6f)
        assert(TrendWash.alpha(5.0) <= 0.25f)
    }
}
