package com.pulsepointlabs.sarahmonitor.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StateWordsTest {
    @Test fun heartRateWords() {
        assertNull(StateWords.heartRate(null))
        assertEquals(StateWord("Slow", StateWord.LOW), StateWords.heartRate(50))
        assertEquals(StateWord("Normal", 0), StateWords.heartRate(96))
        assertEquals(StateWord("Up", 1), StateWords.heartRate(110))
        assertEquals(StateWord("High", 2), StateWords.heartRate(130))
        assertEquals(StateWord("Very high", 3), StateWords.heartRate(150))
    }

    @Test fun hrvWords() {
        assertNull(StateWords.rmssd(null))
        assertEquals("Very low", StateWords.rmssd(5.0)!!.text)
        assertEquals("Low", StateWords.rmssd(20.0)!!.text)
        assertEquals("Fair", StateWords.rmssd(30.0)!!.text)
        assertEquals("Good", StateWords.rmssd(55.0)!!.text)
    }

    @Test fun stressWordAndColorShareBands() {
        // Before 0.56 the word switched at 25/50/70 and the color at 35/55/75: 30 read "Mild" in green.
        assertEquals(StateWord("Calm", 0), StateWords.stress(24))
        assertEquals(StateWord("Mild", 1), StateWords.stress(30))
        assertEquals(StateWord("Elevated", 2), StateWords.stress(55))
        assertEquals(StateWord("High", 3), StateWords.stress(70))
    }

    @Test fun bloodPressureCategories() {
        assertEquals("Normal", StateWords.bloodPressure(118, 76)!!.text)
        assertEquals("Elevated", StateWords.bloodPressure(124, 78)!!.text)
        assertEquals("Stage 1", StateWords.bloodPressure(127, 81)!!.text)
        assertEquals("Stage 2", StateWords.bloodPressure(148, 90)!!.text)
        assertEquals("Crisis", StateWords.bloodPressure(182, 100)!!.text)
        assertNull(StateWords.bloodPressure(null, 80))
    }

    @Test fun pelvicSaysWhyWhenItCantBeTrusted() {
        assertEquals(StateWord("Relaxed", 0), StateWords.pelvic(2.0, "Valid", true))
        assertEquals(StateWord("Firm", 2), StateWords.pelvic(20.0, "Valid", true))
        assertEquals(StateWord("Preview", StateWord.NEUTRAL), StateWords.pelvic(20.0, "Preview", false))
        assertEquals(StateWord("Check sensor", 2), StateWords.pelvic(null, "SuspectedDisplacement", false))
        assertEquals(StateWord("Placing", StateWord.NEUTRAL), StateWords.pelvic(null, "Placement", false))
    }

    @Test fun newWords() {
        assertEquals("Far", StateWords.nearClimax(20)!!.text)
        assertEquals("Close", StateWords.nearClimax(61)!!.text)
        assertEquals("Very close", StateWords.nearClimax(80)!!.text)
        assertEquals("Normal", StateWords.breathing(16.0)!!.text)
        assertEquals("Very fast", StateWords.breathing(30.0)!!.text)
        assertEquals("Relaxed", StateWords.emg(5.0)!!.text)
        assertEquals("Active", StateWords.emg(45.0)!!.text)
        assertEquals("Settled", StateWords.load(10)!!.text)
    }

    @Test fun agoAndDirection() {
        assertEquals("just now", StateWords.ago(0))
        assertEquals("45m ago", StateWords.ago(45))
        assertEquals("3h ago", StateWords.ago(190))
        assertEquals(-0.5, StateWords.bpDirection(140, 130)!!, 1e-9)
        assertEquals(1.0, StateWords.bpDirection(100, 160)!!, 1e-9)
        assertNull(StateWords.bpDirection(null, 120))
    }

    @Test fun everyWordFitsItsTemplate() {
        // The name bar and pill size the word slot from each overlay's longest word.
        val longest = mapOf(
            OverlayKind.HeartRate to listOf("Slow", "Normal", "Up", "High", "Very high"),
            OverlayKind.Hrv to listOf("Very low", "Low", "Fair", "Good"),
            OverlayKind.Load to listOf("Settled", "Mild", "Elevated", "High"),
            OverlayKind.Stress to listOf("Calm", "Mild", "Elevated", "High"),
            OverlayKind.BloodPressure to listOf("Normal", "Elevated", "Stage 1", "Stage 2", "Crisis"),
            OverlayKind.Pelvic to listOf("Relaxed", "Light", "Firm", "Strong", "Preview", "Calibrating", "Settling", "Placing", "Check sensor", "Rest moved"),
            OverlayKind.NearClimax to listOf("Far", "Nearing", "Close", "Very close"),
            OverlayKind.Respiration to listOf("Slow", "Normal", "Fast", "Very fast"),
            OverlayKind.Emg to listOf("Relaxed", "Light", "Active", "Strong")
        )
        longest.forEach { (kind, words) ->
            val t = TileShapes.of(kind)!!.wordTemplate!!
            words.forEach { assert(it.length <= t.length) { "$kind: $it longer than $t" } }
        }
    }
}
