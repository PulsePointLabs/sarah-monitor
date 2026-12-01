package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.BpEntry
import com.pulsepointlabs.sarahmonitor.core.GlucoseEntry
import com.pulsepointlabs.sarahmonitor.core.HealthContext
import com.pulsepointlabs.sarahmonitor.review.AlertCat
import com.pulsepointlabs.sarahmonitor.review.Viewport
import com.pulsepointlabs.sarahmonitor.session.FlagKind
import com.pulsepointlabs.sarahmonitor.session.FlagSeverity
import com.pulsepointlabs.sarahmonitor.session.SessionEntity
import com.pulsepointlabs.sarahmonitor.session.SessionFlag
import com.pulsepointlabs.sarahmonitor.ui.CardType
import com.pulsepointlabs.sarahmonitor.ui.GridLayoutEngine
import com.pulsepointlabs.sarahmonitor.vitals.BodyBand
import com.pulsepointlabs.sarahmonitor.vitals.BodyEntry
import com.pulsepointlabs.sarahmonitor.vitals.BodyStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.42.0: session review zooming and alert groups, body-composition bands, what Sarah knows about his health. */
class ReviewAndHealthTest {
    private val t0 = 1_700_000_000_000L
    private val full = t0 to t0 + 3_600_000L

    @Test fun draggedSelectionZoomsToIt() {
        val v = Viewport.selection(t0 + 600_000L, t0 + 300_000L, full.first, full.second)!!
        assertEquals(t0 + 300_000L, v.startMs)
        assertEquals(t0 + 600_000L, v.endMs)
        // A slip of the finger (under 5 s) isn't a selection.
        assertNull(Viewport.selection(t0 + 1_000L, t0 + 3_000L, full.first, full.second))
        // Short but real: at least 20 s shown, still inside the session.
        val tiny = Viewport.selection(t0, t0 + 8_000L, full.first, full.second)!!
        assertEquals(20_000L, tiny.spanMs)
        assertTrue(tiny.startMs >= full.first)
    }

    @Test fun isolatingAnEventCentersItWithRoomAround() {
        val v = Viewport.isolate(t0 + 1_800_000L, t0 + 1_800_000L, full.first, full.second)
        assertEquals(120_000L, v.spanMs)
        assertTrue(v.shows(t0 + 1_800_000L))
        val long = Viewport.isolate(t0 + 600_000L, t0 + 1_200_000L, full.first, full.second)
        assertEquals(1_800_000L, long.spanMs)
        assertTrue(long.shows(t0 + 600_000L, t0 + 1_200_000L))
        assertFalse(long.shows(t0 + 3_500_000L))
    }

    @Test fun alertsAreGroupedByWhatTheyreAbout() {
        fun f(k: FlagKind) = SessionFlag(k, t0, t0 + 60_000L, FlagSeverity.Notable, "")
        val flags = listOf(f(FlagKind.HrvDrop), f(FlagKind.HrvDrop), f(FlagKind.HighHr), f(FlagKind.HighLoad))
        val groups = AlertCat.present(flags, episodes = 3).toMap()
        assertEquals(7, groups[AlertCat.All])
        assertEquals(2, groups[AlertCat.Hrv])
        assertEquals(1, groups[AlertCat.Heart])
        assertEquals(1, groups[AlertCat.Load])
        assertEquals(3, groups[AlertCat.Phases])
        assertFalse(AlertCat.Glucose in groups)
    }

    @Test fun bodyCompositionBands() {
        assertEquals(BodyBand.Standard, BodyStatus.bmi(24.6))
        assertEquals(BodyBand.High, BodyStatus.bmi(27.0))
        assertEquals(BodyBand.Standard, BodyStatus.bodyFat(18.9, male = true))
        assertEquals(BodyBand.Acceptable, BodyStatus.bodyFat(22.0, male = true))
        assertEquals(BodyBand.Standard, BodyStatus.visceral(7))
        assertEquals(BodyBand.Standard, BodyStatus.water(58.4, male = true))
        assertEquals(BodyBand.Standard, BodyStatus.skeletalMuscle(52.3, male = true))
        assertEquals(BodyBand.Excellent, BodyStatus.protein(18.4))
        assertEquals(BodyBand.Excellent, BodyStatus.metabolicAge(43, 44))
        assertNull(BodyStatus.metabolicAge(43, null))
        assertEquals(24.6, BodyStatus.bmiFrom(75.4, 175.0)!!, 0.1)
    }

    @Test fun sarahKnowsHisHealthAndRecentSessions() {
        val now = t0 + 40 * 86_400_000L
        val body = listOf(
            BodyEntry(now - 35 * 86_400_000L, 76.0),
            BodyEntry(now - 86_400_000L, 75.4, bmi = 24.6, bodyFatPct = 18.9, visceralFat = 7)
        )
        val glucose = listOf(GlucoseEntry(now - 3_600_000L, 92.0, "test"), GlucoseEntry(now - 600_000L, 83.0, "test"))
        val bp = listOf(BpEntry(now - 1_200_000L, 128, 82, 70, false, "test"))
        val sessions = listOf(
            SessionEntity("a", "Session · Sun", now - 2 * 86_400_000L, now - 2 * 86_400_000L + 1_800_000L, averageHr = 96.0, markerCount = 6, category = "General"),
            SessionEntity("live", "Now", now - 60_000L)
        )
        val h = HealthContext.build(now, body, emptyList(), glucose, bp, emptyList(), sessions)
        val b = h.getJSONObject("body")
        assertEquals(166.2, b.getDouble("weight_lb"), 0.1)
        assertEquals(18.9, b.getDouble("body_fat_pct"), 0.01)
        assertEquals(-1.3, b.getDouble("change_30d_lb"), 0.1)
        assertEquals(83, h.getJSONObject("glucose").getInt("last_mg_dl"))
        assertEquals(83, h.getJSONObject("glucose").getInt("day_low"))
        assertEquals("128/82", h.getJSONObject("blood_pressure").getString("last"))
        // The running session isn't "recent history" yet; the finished one is.
        val recent = h.getJSONArray("recent_sessions")
        assertEquals(1, recent.length())
        assertEquals(30, recent.getJSONObject(0).getInt("minutes"))
        assertFalse(h.has("sleep"))
    }

    @Test fun glucoseAroundASessionIsSummedUp() {
        val start = t0 + 3 * 3_600_000L
        val end = start + 3_600_000L
        val readings = listOf(
            GlucoseEntry(start - 3 * 3_600_000L, 140.0, "test"), // too early: not this session
            GlucoseEntry(start - 30 * 60_000L, 96.0, "test"),
            GlucoseEntry(start + 20 * 60_000L, 64.0, "test"),
            GlucoseEntry(start + 50 * 60_000L, 88.0, "test")
        )
        val g = com.pulsepointlabs.sarahmonitor.session.SessionAnalysis.glucoseStats(readings, start, end)!!
        assertEquals(3, g.count)
        assertEquals(1, g.before)
        assertEquals(1, g.outOfRange)
        assertEquals(64.0, g.low, 0.01)
        assertEquals(-8.0, g.change, 0.01)
        assertTrue(g.sentence().startsWith("Glucose went 96 → 88 mg/dL"))
        assertNull(com.pulsepointlabs.sarahmonitor.session.SessionAnalysis.glucoseStats(readings.take(1), start, end))
    }

    @Test fun fillingGapsNeverMakesATallSkinnyCard() {
        val hide = CardType.entries.filter { it.sensor != null }.toSet()
        listOf(GridLayoutEngine.responseLayout, GridLayoutEngine.defaultLayout).forEach { layout ->
            val shown = GridLayoutEngine.settle(layout.map { if (it.type in hide) it.copy(visible = false) else it }, floatUp = false)
            GridLayoutEngine.fillGaps(shown, anywhere = true).filter { it.visible }.forEach { c ->
                val orig = layout.first { it.type == c.type }
                assertTrue("${c.type} ${c.w}x${c.h}", c.h <= orig.h || c.h <= c.w * 1.6)
            }
        }
    }
}
