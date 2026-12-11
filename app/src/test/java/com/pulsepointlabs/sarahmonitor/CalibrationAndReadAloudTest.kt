package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.CaptureKind
import com.pulsepointlabs.sarahmonitor.core.PelvicProcessor
import com.pulsepointlabs.sarahmonitor.kegel.KegelRoutine
import com.pulsepointlabs.sarahmonitor.kegel.KegelSession
import com.pulsepointlabs.sarahmonitor.kegel.StepKind
import com.pulsepointlabs.sarahmonitor.overlay.InBarWords
import com.pulsepointlabs.sarahmonitor.response.AnatomyLog
import com.pulsepointlabs.sarahmonitor.response.FindingSpeech
import com.pulsepointlabs.sarahmonitor.session.ListenState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

/** 0.64: calibration that runs itself, the Kegel set's own floor, movement skipped, findings read aloud, the in-bar pill. */
class CalibrationAndReadAloudTest {
    private val step = 100L
    private fun feed(p: PelvicProcessor, from: Long, seconds: Double, kpa: (Long) -> Double): Long {
        var t = from; val end = from + (seconds * 1000).toLong()
        while (t < end) { p.ingest(t, kpa(t)); t += step }
        return t
    }

    @Test fun autoReferenceIsTheStrongerHalfOfHisSqueezes() {
        assertNull(PelvicProcessor.autoReferenceOf(listOf(4.0, 3.8), 0.3))
        // Weak blips (under twice the threshold) don't count; the median of the stronger half does.
        assertEquals(4.0, PelvicProcessor.autoReferenceOf(listOf(0.2, 1.0, 4.0, 4.2, 3.8), 0.3)!!, 1e-9)
    }

    @Test fun squeezesTeachTheReferenceWithNoCapture() {
        val p = PelvicProcessor().apply { autoSeat = true }
        var t = feed(p, 0, 7.0) { 22.0 + 0.03 * sin(it / 300.0) }
        assertNull(p.ingest(t, 22.0).autoReferenceKpa)
        repeat(4) {
            t = feed(p, t, 2.0) { 25.0 }
            t = feed(p, t, 3.0) { 22.0 }
        }
        val s = p.ingest(t, 22.0)
        assertEquals(4, s.pulseCount)
        assertEquals(3.0, s.autoReferenceKpa!!, 0.2)
        assertEquals(s.autoReferenceKpa, s.bestReferenceKpa)
    }

    @Test fun aTwitchNoLongerFailsARestCapture() {
        val p = PelvicProcessor()
        var t = feed(p, 0, 3.0) { 20.0 }
        p.startCapture(CaptureKind.Rest, t)
        // Steady, with one short squeeze in the middle (a twitch).
        t = feed(p, t, 5.5) { if (it in (t + 2_000)..(t + 2_300)) 23.0 else 20.0 + 0.05 * sin(it / 200.0) }
        val s = p.ingest(t, 20.0)
        assertEquals(20.0, s.restKpa!!, 0.1)
    }

    @Test fun theSetFollowsADriftingRest() {
        // Long holds, 3 reps. After the first rep his resting level creeps up 2 kPa and stays there.
        val start = 0L
        val k = KegelSession(KegelRoutine.Holds, 3, 5.0, 5.0, start)
        val windows = k.stepWindows()
        var t = start
        while (t < windows.last().third) {
            val (st, _, _) = windows.first { t in it.second until it.third }
            val drift = if (t > windows.first { it.first.rep == 1 && it.first.kind == StepKind.Hold }.third) 2.0 else 0.0
            val above = drift + if (st.kind == StepKind.Hold) 3.0 else 0.0
            k.sample(t, above, null, 0.3)
            t += 50
        }
        assertEquals(2.0, k.floorKpa, 0.05)
        // Relaxing on the new level is a relax, once the floor has caught up (the first relax after the drift isn't).
        val r = k.result(t)
        assertTrue("relax ${r.relaxQualityPct}", (r.relaxQualityPct ?: 0) >= 50)
        assertEquals(100, k.repScores().last().onTargetPct)
    }

    @Test fun movingMomentsArentScored() {
        val k = KegelSession(KegelRoutine.Holds, 1, 5.0, 5.0, 0L, setReferenceKpa = 3.0)
        // During the hold he shifts on the table: pressure jumps but the strap says he's moving.
        var t = 3_000L
        while (t < 8_000L) { k.sample(t, 0.0, null, 0.3, moveMg = 80.0); t += 50 }
        assertTrue(k.movedSamples > 50)
        assertTrue(k.repScores().isEmpty())
        // Still again: scored, against the set's fixed reference.
        k.sample(8_100L, 2.5, 99.0, 0.3, moveMg = 8.0)
        assertEquals(3.0, k.reference(99.0)!!, 1e-9)
    }

    @Test fun findingsReadAsPlainSentences() {
        val f = AnatomyLog.Finding("a", 0L, "forearm", "Freckle", "A small flat brown spot.", AnatomyLog.Status.Unchanged, n = 2,
            exam = "Uniform color. " + "Even border. ".repeat(400), typical = "Common at any age.")
        val short = FindingSpeech.parts(f, full = false)
        assertEquals(listOf("Number 2. Freckle. A small flat brown spot. Status: unchanged."), short)
        val full = FindingSpeech.parts(f, full = true)
        assertTrue(full.size >= 3)
        assertTrue(full.all { it.length <= FindingSpeech.MAX })
        assertTrue(full.any { it.startsWith("The exam.") })
        assertTrue(full.last().startsWith("Compared with typical anatomy."))
    }

    @Test fun inBarPillWords() {
        val listening = ListenState.State(phase = ListenState.Phase.Listening)
        assertEquals("Listening", InBarWords.of(listening, null))
        assertEquals("Listening · 3 s · tap for more", InBarWords.of(listening, 2.4))
        assertEquals("3 s", InBarWords.short(listening, 2.4))
        assertEquals("Saving…", InBarWords.of(ListenState.State(phase = ListenState.Phase.Working), null))
    }
}
