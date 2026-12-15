package com.pulsepointlabs.sarahmonitor.health

import com.pulsepointlabs.sarahmonitor.core.ReadingTrend
import com.pulsepointlabs.sarahmonitor.session.HrSampleEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId

class HealthPlanTest {
    private val zone = ZoneId.of("America/New_York")
    private val t0 = 1_797_200_000_000L - Math.floorMod(1_797_200_000_000L, 60_000L)

    private fun row(t: Long, bpm: Int, rmssd: Double? = 30.0, br: Double? = 14.0, contact: Boolean? = true) =
        HrSampleEntity(sessionId = "s", timestampMs = t, bpm = bpm, rmssdMs = rmssd, sdnnMs = null, pnn50Percent = null, load = null, contact = contact, breathsPerMin = br)

    @Test fun recordingGoesInBeatLevelAndEveryRecordIsValidForHealthConnect() {
        val rows = (0 until 25 * 60).map { row(t0 + it * 1000L, 60 + it % 40) } + row(t0 + 99_500L, 70, contact = false)
        val plan = HealthPlan.session("s", rows, zone)
        val hearts = plan.filterIsInstance<HealthPlan.Planned.Heart>()
        assertEquals(3, hearts.size) // 25 minutes in 10-minute records
        assertEquals(25 * 60, hearts.sumOf { it.samples.size }) // every on-skin sample, the off-skin one dropped
        assertEquals(25, plan.count { it is HealthPlan.Planned.Hrv })
        assertEquals(25, plan.count { it is HealthPlan.Planned.Breathing })
        plan.forEach { HealthShare.toRecord(it) } // Health Connect's own checks (samples inside the record, ranges)
        assertEquals(plan.size, plan.map { it.id }.toSet().size)
    }

    @Test fun strapMinutesInsideARecordingAreNotDoubledAndOutOfRangeValuesStayOut() {
        val minutes = (0 until 120).map { ReadingTrend.Minute(t0 + it * 60_000L, 70.0, 65, 75, if (it == 5) 0.4 else 25.0, null, if (it == 6) 80.0 else 15.0) }
        val rec = listOf(t0 + 30 * 60_000L to t0 + 60 * 60_000L)
        val plan = HealthPlan.strap(minutes, rec, zone)
        val hrSamples = plan.filterIsInstance<HealthPlan.Planned.Heart>().flatMap { it.samples }
        assertTrue(hrSamples.none { it.first in (t0 + 30 * 60_000L)..(t0 + 60 * 60_000L) })
        assertEquals(119, plan.count { it is HealthPlan.Planned.Hrv })
        assertEquals(119, plan.count { it is HealthPlan.Planned.Breathing })
        plan.forEach { HealthShare.toRecord(it) }
    }

    /** Local only: REAL_STRAP=<a strap-log csv from the home base>. Builds every record from a real day. */
    @Test fun realStrapDay() {
        val path = System.getenv("REAL_STRAP") ?: return
        val minutes = File(path).readLines().mapNotNull(ReadingTrend::parseMinute)
        val plan = HealthPlan.strap(minutes, emptyList(), ZoneId.systemDefault())
        plan.forEach { HealthShare.toRecord(it) }
        println("REAL_STRAP minutes=${minutes.size} heartRecords=${plan.count { it is HealthPlan.Planned.Heart }} hrv=${plan.count { it is HealthPlan.Planned.Hrv }} breathing=${plan.count { it is HealthPlan.Planned.Breathing }}")
        assertTrue(plan.isNotEmpty())
    }
}
