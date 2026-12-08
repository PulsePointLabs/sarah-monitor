package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.LookBack
import com.pulsepointlabs.sarahmonitor.core.ReadingTrend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.54: the strap is logged a minute at a time whenever it's on, so Sarah can look back at an evening he never recorded. */
class StrapLogTest {
    private val t0 = 1_796_700_000_000L - Math.floorMod(1_796_700_000_000L, 60_000L)

    /** [n] minutes of a made-up evening: heart rate drifting up and back, stress following it. */
    private fun evening(n: Int) = (0 until n).map { i ->
        val bpm = 80.0 + (if (i < n / 2) i else n - i) * 0.2
        ReadingTrend.Minute(t0 + i * 60_000L, bpm, (bpm - 4).toInt(), (bpm + 6).toInt(), 30.0, 20.0 + i % 10, 14.0, 12.0, 58)
    }

    @Test fun aLineRoundTrips() {
        val m = ReadingTrend.Minute(t0, 91.26, 85, 99, 31.04, null, 14.2, 7.0, 57)
        val back = ReadingTrend.parseMinute(ReadingTrend.minuteLine(m))!!
        assertEquals(t0, back.t); assertEquals(91.3, back.bpm, 0.001); assertEquals(85, back.low); assertEquals(99, back.high)
        assertNull(back.stress); assertEquals(57, back.seconds)
        assertNull(ReadingTrend.parseMinute(ReadingTrend.MINUTE_HEADER))
        assertNull(ReadingTrend.parseMinute("1796700000000,91"))   // a torn last line
    }

    @Test fun minutesBucketLikeRecordings() {
        val rows = evening(60)
        val b = ReadingTrend.minuteBuckets(rows, t0, t0 + 60 * 60_000L, 15)
        assertEquals(4, b.size)
        assertEquals(rows.take(15).minOf { it.low }, b[0].hrLow)
        assertEquals(97, b[0].coverage)   // 58 good seconds a minute
        // An hour with the strap off in the middle leaves those rows out, not zeros.
        val gap = rows.take(15) + rows.drop(45)
        assertEquals(2, ReadingTrend.minuteBuckets(gap, t0, t0 + 60 * 60_000L, 15).size)
        assertTrue(ReadingTrend.wornSummary(rows)!!.startsWith("worn 1 h, hr avg"))
        assertNull(ReadingTrend.wornSummary(emptyList()))
    }

    @Test fun anUnrecordedEveningStillHasHisReadings() {
        val rows = evening(270)   // 5:30 to 10
        val o = LookBack.build(t0, t0 + 270 * 60_000L, t0 + 400 * 60_000L, false, LookBack.Inputs(emptyList(), strap = rows))
        assertFalse(o.has("nothing_recorded"))
        val s = o.getJSONObject("strap_readings")
        assertNotNull(s.optString("whole_stretch"))
        assertEquals(54, s.getJSONArray("every_5_min").length())
        assertTrue(s.getString("key").contains("strap was off"))
    }

    @Test fun noStrapSaysSoPlainly() {
        val o = LookBack.build(t0, t0 + 3_600_000L, t0 + 7_200_000L, false, LookBack.Inputs(emptyList()))
        assertTrue(o.getString("nothing_recorded").contains("strap wasn't on"))
    }

    @Test fun aMonthShowsEachDaysStrapTime() {
        val o = LookBack.build(t0 - 20 * 86_400_000L, t0 + 86_400_000L, t0 + 86_400_000L, false, LookBack.Inputs(emptyList(), strap = evening(90)))
        assertEquals("day by day", o.getString("level"))
        assertTrue(o.toString().contains("worn 1 h 30 min"))
    }
}
