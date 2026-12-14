package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.response.ArousalEngine
import com.pulsepointlabs.sarahmonitor.response.buildLine
import com.pulsepointlabs.sarahmonitor.session.MarkerTypes
import com.pulsepointlabs.sarahmonitor.session.NEAR_ONLY
import com.pulsepointlabs.sarahmonitor.session.SessionCategory
import com.pulsepointlabs.sarahmonitor.session.SessionDetails
import com.pulsepointlabs.sarahmonitor.session.VoiceCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 2: near-climax builds (never "edging"), numbered, each stronger, then the climax. */
class NearClimaxBuildsTest {
    private val sexual = MarkerTypes.all.filter { it.group in SessionCategory.Sexual.groups }.map { it.id }.toSet() + "event"

    private fun feed(e: ArousalEngine, fromS: Int, toS: Int, hr: (Int) -> Int) {
        for (s in fromS until toS) e.onHeart(s * 1000L, hr(s), 20.0, null)
    }

    /** One build: climb to [peak] over 4 minutes, hold a minute, ease back to rest over 2. Returns the end second. */
    private fun build(e: ArousalEngine, at: Int, rest: Int, peak: Int): Int {
        feed(e, at, at + 240) { s -> rest + (peak - rest) * (s - at) / 240 }
        feed(e, at + 240, at + 300) { peak }
        feed(e, at + 300, at + 420) { s -> peak - (peak - rest) * (s - at - 300) / 120 }
        feed(e, at + 420, at + 540) { rest }
        return at + 540
    }

    @Test fun stackedBuildsAreCountedAndNumberedThenTheClimax() {
        val e = ArousalEngine()
        feed(e, 0, 300) { 82 }
        e.onMarker(300_000L, setOf("stimulation"))  // 0.71.1: builds count once he's started
        var t = build(e, 300, 82, 106)
        t = build(e, t, 82, 112)
        t = build(e, t, 82, 118)
        val s = e.current()
        assertEquals(3, s.nearClimaxBuilds)
        assertEquals(listOf(1, 2, 3), s.builds.map { it.number })
        assertTrue(s.builds.all { it.ended == "eased off" })
        // Each one got closer (stacking).
        assertTrue(s.builds.zipWithNext().all { (a, b) -> b.peakApproach >= a.peakApproach })
        assertTrue(s.builds.all { it.hrRise != null && it.durationS > 0 })
        // The fourth ends in a climax: not counted as a near-climax build.
        feed(e, t, t + 240) { x -> 82 + 45 * (x - t) / 240 }
        e.onMarker((t + 240) * 1000L, setOf("orgasm"))
        val after = e.current()
        assertEquals(3, after.nearClimaxBuilds)
        assertEquals("climax", after.builds.last().ended)
    }

    @Test fun sayingNearClimaxMarksTheBuild() {
        val e = ArousalEngine()
        feed(e, 0, 300) { 82 }
        e.onMarker(300_000L, setOf("stimulation"))  // 0.71.1: builds count once he's started
        feed(e, 300, 500) { s -> 82 + (s - 300) / 8 }
        e.onMarker(500_000L, setOf("near"))
        val b = e.current().currentBuild!!
        assertTrue(b.voiced)
        assertEquals(1, b.number)
    }

    @Test fun theGaugeLine() {
        val e = ArousalEngine()
        assertNull(buildLine(e.current()))
        feed(e, 0, 300) { 82 }
        e.onMarker(300_000L, setOf("stimulation"))  // 0.71.1: builds count once he's started
        val t = build(e, 300, 82, 110)
        val one = buildLine(e.current())!!
        assertTrue(one, one.startsWith("1 build · last peak"))
        feed(e, t, t + 300) { s -> 82 + (s - t) / 7 }
        val line = buildLine(e.current())
        assertTrue("$line", line!!.startsWith("Build 2 · peak") && line.contains("(last build"))
    }

    @Test fun backingOffIsANearClimaxBuildNotAnEdge() {
        val t = VoiceCommand.parseLocal("backing off now", sexual, emptyList()).types
        assertTrue("$t", "near" in t)
        assertTrue("near" in VoiceCommand.parseLocal("easing off", sexual, emptyList()).types)
        assertTrue(MarkerTypes.all.none { it.id == "edge" })
    }

    @Test fun oldWrapUpsReadInHisWords() {
        val d = SessionDetails.parse("""{"post":{"outcome":"Edged only"}}""")
        assertEquals(NEAR_ONLY, d.post["outcome"])
    }

    @Test fun hisStackingSessionShape() {
        // §7 fixture: builds rising +18, +28, +23, +36, +32 over a resting HR of about 82.
        val e = ArousalEngine()
        feed(e, 0, 300) { 82 }
        e.onMarker(300_000L, setOf("stimulation"))  // 0.71.1: builds count once he's started
        var t = 300
        listOf(18, 28, 23, 36, 32).forEach { rise -> t = build(e, t, 82, 82 + rise) }
        val s = e.current()
        assertEquals(s.builds.joinToString { "${it.number}:${it.hrRise?.toInt()}:${it.peakApproach}" }, 5, s.nearClimaxBuilds)
    }

    @Test fun hisStrapOnlyNightShape() {
        // §7 fixture: resting about 95, builds peaking at HR 132, 116 and 132 before the climax.
        val e = ArousalEngine()
        feed(e, 0, 300) { 95 }
        e.onMarker(300_000L, setOf("stimulation"))
        var t = 300
        listOf(132, 116, 132).forEach { peak -> t = build(e, t, 95, peak) }
        assertEquals(e.current().builds.joinToString { "${it.number}:${it.hrRise?.toInt()}" }, 3, e.current().nearClimaxBuilds)
    }
}
