package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.ReadingTrend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.51: Sarah sees a stretch minute by minute, not just the session's average. Synthetic numbers only. */
class ReadingTrendTest {
    private fun s(t: Long, bpm: Int, contact: Boolean = true) = ReadingTrend.Sample(t, bpm, 40.0, 30, 14.0, 6.0, contact)

    @Test fun aHalfHourMinuteByMinute() {
        // 30 minutes, heart rate climbing a beat a minute, with a 3-minute gap where the strap slipped.
        val samples = (0 until 1_800).filter { it / 60 !in 10..12 }.map { s(it * 1000L, 70 + it / 60) }
        val b = ReadingTrend.buckets(samples, 0L, 1_800_000L)
        assertEquals(1, ReadingTrend.bucketMinutes(1_800_000L))
        assertEquals(27, b.size)                               // the gap is left out, not shown as zero
        assertEquals(70, b.first().hrAvg)
        assertEquals(99, b.last().hrAvg)
        assertEquals(100, b.first().coverage)
        val rows = ReadingTrend.rows(b, { "${it / 60_000}m" })
        assertEquals("0m hr 70 rmssd 40 stress 30 br 14.0 move 6", rows.first())
    }

    @Test fun longStretchesUseBiggerBucketsAndStayShort() {
        assertEquals(5, ReadingTrend.bucketMinutes(4 * 3_600_000L))
        assertEquals(30, ReadingTrend.bucketMinutes(20 * 3_600_000L))
        val samples = (0 until 6 * 3_600).map { s(it * 1000L, 72) }
        val b = ReadingTrend.buckets(samples, 0L, 6 * 3_600_000L, minutes = 1)
        assertEquals(360, b.size)
        assertEquals(60, ReadingTrend.rows(b, { it.toString() }).size)
    }

    @Test fun noContactIsNotAReading() {
        val samples = (0 until 120).map { s(it * 1000L, if (it < 60) 72 else 180, contact = it < 60) }
        val b = ReadingTrend.buckets(samples, 0L, 120_000L, minutes = 1)
        assertEquals(1, b.size)
        assertTrue(b.all { it.hrHigh!! < 100 })
    }
}
