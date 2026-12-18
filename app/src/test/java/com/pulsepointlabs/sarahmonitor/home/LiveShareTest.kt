package com.pulsepointlabs.sarahmonitor.home

import com.pulsepointlabs.sarahmonitor.core.HeartSnapshot
import com.pulsepointlabs.sarahmonitor.core.RecentHistory
import com.pulsepointlabs.sarahmonitor.core.StressComponent
import com.pulsepointlabs.sarahmonitor.core.StressLevel
import com.pulsepointlabs.sarahmonitor.core.StressReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The public live page gets exactly what the focus-mode cards show, and nothing private. */
class LiveShareTest {
    private val heart = HeartSnapshot(heartRate = 88, averageHr = 80.4, minHr = 70, maxHr = 101, rmssdMs = 31.26, sdnnMs = 44.04, pnn50Percent = 12.5, hrvQuality = "Good")
    private val stress = StressReading(score = 29, level = StressLevel.Mild, components = listOf(
        StressComponent("hrv", "HRV", 40, "", "31"), StressComponent("breath", "Breathing", 20, "", "14"),
        StressComponent("tension", "Pelvic floor", 80, "", "62%")
    ))

    private fun packet() = LiveShare.packet(1_000_000L, emptyList(), heart, stress, RecentHistory(), chestPerMin = null, posture = "Sitting", sessionStart = null)

    @Test fun readingsAreTheAppsOwnNumbersNotTheirTrendArrows() {
        // 0.77.2 wrote each metric's trend (about -1..1, here 0) over the reading itself: HR, HRV and stress read 0.
        val p = packet()
        assertEquals(88, p.getInt("hr"))
        assertEquals(31.3, p.getDouble("rmssd"), 1e-9)
        assertEquals(44.0, p.getDouble("sdnn"), 1e-9)
        assertEquals(12.5, p.getDouble("pnn50"), 1e-9)
        assertEquals(29, p.getInt("stress"))
        assertEquals("Mild", p.getString("stressWord"))
        assertEquals(0.0, p.getJSONObject("trend").getDouble("hr"), 1e-9)
    }

    @Test fun nothingSexualLeavesThePhone() {
        val text = packet().toString().lowercase()
        listOf("pelvic", "tension", "emg", "arous", "climax", "plateau", "phase", "62%").forEach { assertFalse(it, text.contains(it)) }
        val keys = (0 until packet().getJSONArray("drivers").length()).map { packet().getJSONArray("drivers").getJSONObject(it).getString("key") }
        assertEquals(listOf("hrv", "hr", "breath"), keys)
    }

    @Test fun firebaseStampsTheServerTime() {
        assertTrue(packet().getJSONObject("srv").getString(".sv") == "timestamp")
    }
}
