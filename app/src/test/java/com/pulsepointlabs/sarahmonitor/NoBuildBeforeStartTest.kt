package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.response.ArousalEngine
import com.pulsepointlabs.sarahmonitor.response.ResponsePhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Audit finding 7 (Dec 13, 2:03 PM): a minute into a masturbation session the app showed Building, build 1, while
 * he was up picking a video and hadn't touched himself. Heart rate alone is "HR rising" until he says he's started
 * or the body shows it (stroking, pelvic pulses). Numbers are made up; only the shape matches.
 */
class NoBuildBeforeStartTest {
    private fun feed(e: ArousalEngine, fromS: Int, toS: Int, hr: (Int) -> Int) {
        for (s in fromS until toS) e.onHeart(s * 1000L, hr(s), 20.0, null)
    }
    private val sexualPhases = setOf(ResponsePhase.Building, ResponsePhase.Plateau, ResponsePhase.Approaching, ResponsePhase.EasingOff)

    @Test fun aHeartRateClimbBeforeHeStartsIsOnlyHrRising() {
        val e = ArousalEngine()
        feed(e, 0, 120) { 72 }
        val seen = mutableSetOf<ResponsePhase>()
        var maxApproach = 0
        for (s in 120 until 600) {
            e.onHeart(s * 1000L, 72 + minOf(34, (s - 120) / 6), 20.0, null)
            val st = e.current(); seen += st.phase; maxApproach = maxOf(maxApproach, st.approach)
        }
        assertTrue("phases before he started: $seen", seen.none { it in sexualPhases })
        assertTrue(ResponsePhase.Warming in seen)
        assertEquals(0, e.current().builds.size)
        assertTrue("approach $maxApproach", maxApproach <= ArousalEngine.UNSTARTED_CAP.toInt())
        assertFalse(e.current().started)
    }

    @Test fun onceHeSaysHeStartedTheSameClimbCanBuild() {
        val e = ArousalEngine()
        feed(e, 0, 120) { 72 }
        e.onMarker(120_000L, setOf("stimulation"))
        val seen = mutableSetOf<ResponsePhase>()
        for (s in 120 until 600) { e.onHeart(s * 1000L, 72 + minOf(34, (s - 120) / 6), 20.0, null); seen += e.current().phase }
        assertTrue(e.current().started)
        assertTrue("phases after he started: $seen", seen.any { it in sexualPhases })
    }

    @Test fun aClimaxHeReportsStillCountsWithoutAStartMark() {
        val e = ArousalEngine()
        feed(e, 0, 300) { 72 }
        e.onMarker(300_000L, setOf("orgasm"))
        assertEquals(1, e.current().climaxes)
        assertEquals(ResponsePhase.Climax, e.current().phase)
    }
}
