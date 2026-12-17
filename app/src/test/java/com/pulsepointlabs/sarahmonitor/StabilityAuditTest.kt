package com.pulsepointlabs.sarahmonitor

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import androidx.test.core.app.ApplicationProvider
import com.pulsepointlabs.sarahmonitor.core.DiagLog
import com.pulsepointlabs.sarahmonitor.core.ExitReasons
import com.pulsepointlabs.sarahmonitor.safety.NearMissLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager
import java.io.File

/** 0.76.6 stability audit: Android's exit record in the problem log, a log writer that doesn't rewrite 300 KB per line, near-miss runs folded. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StabilityAuditTest {

    @Test fun aRunOfTheSameNearMissIsOneLinePerHalfMinute() {
        // Dec 16 16:06: one "chaotic: strap still counted N good beats" a second. Two minutes of that.
        val log = NearMissLog()
        val start = 1_797_455_149_441L
        val written = (0 until 120).mapNotNull { i -> log.offer(start + i * 1_000L, "${start + i * 1_000L} chaotic: strap still counted ${19 + i % 4} good beats") }
        assertEquals(4, written.size)
        assertNull("the first says nothing was folded", written[0].second)
        assertEquals(29, written[1].second)
    }

    @Test fun aDifferentNearMissIsLoggedAtOnce() {
        val log = NearMissLog()
        assertTrue(log.offer(0L, "0 chaotic: strap still counted 20 good beats") != null)
        assertTrue(log.offer(1_000L, "1000 no beat: contact lost first") != null)
        assertTrue(log.offer(2_000L, "2000 chaotic: strap still counted 21 good beats") != null)
    }

    @Test fun exitReasonsInPlainWords() {
        assertEquals("not responding", ExitReasons.reasonWord(ApplicationExitInfo.REASON_ANR))
        assertEquals("low memory", ExitReasons.reasonWord(ApplicationExitInfo.REASON_LOW_MEMORY))
        assertEquals("stopped by user", ExitReasons.reasonWord(ApplicationExitInfo.REASON_USER_REQUESTED))
        assertEquals("updated", ExitReasons.reasonWord(16))
        assertEquals("too much battery or CPU", ExitReasons.reasonWord(ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE))
        assertEquals(setOf(30L, 40L), ExitReasons.newSince(listOf(10L, 20L, 30L, 40L), 20L))
    }

    @Test fun androidsExitRecordGoesInTheProblemLogOnce() {
        val c = ApplicationProvider.getApplicationContext<android.app.Application>()
        DiagLog.init(c)
        val am = shadowOf(c.getSystemService(ActivityManager::class.java))
        am.addApplicationExitInfo(ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder().setProcessName(c.packageName)
            .setReason(ApplicationExitInfo.REASON_ANR).setTimestamp(1_797_400_000_000L).setDescription("Input dispatching timed out").build())
        am.addApplicationExitInfo(ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder().setProcessName(c.packageName)
            .setReason(ApplicationExitInfo.REASON_LOW_MEMORY).setTimestamp(1_797_400_100_000L).build())
        val first = ExitReasons.record(c)
        assertEquals(listOf("not responding", "low memory"), first.map { it.reason })
        val logged = DiagLog.text().lines().filter { it.contains("| app | ended |") }
        assertEquals(2, logged.size)
        assertTrue(logged[0], logged[0].contains("reason=\"not responding\"") && logged[0].contains("Input dispatching timed out"))
        assertTrue("already logged ones aren't logged again", ExitReasons.record(c).isEmpty())
    }

    @Test fun theLogFileIsAppendedAndStaysBounded() {
        val c = ApplicationProvider.getApplicationContext<android.app.Application>()
        DiagLog.init(c)
        repeat(7_000) { DiagLog.add("test", "line", "n" to it) }
        DiagLog.flush()
        val lines = File(c.filesDir, "diag_log.txt").readLines().filter { it.isNotBlank() }
        assertTrue("bounded: ${lines.size}", lines.size in 3_000..6_000)
        assertTrue(lines.last().endsWith("n=6999"))
        val nums = lines.filter { it.contains("| test | line |") }.map { it.substringAfterLast("n=").toInt() }
        assertEquals("in order, none twice", nums.sorted().distinct(), nums)
        assertEquals("nothing lost at the end", (nums.first()..6999).toList(), nums)
    }
}
