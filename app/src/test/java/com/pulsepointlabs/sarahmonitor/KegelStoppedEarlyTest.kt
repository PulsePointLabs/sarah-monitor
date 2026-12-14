package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.kegel.KegelRoutine
import com.pulsepointlabs.sarahmonitor.kegel.KegelSession
import com.pulsepointlabs.sarahmonitor.kegel.StepKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dec 10: a 10-rep set he quit after 3 perfect reps scored 100 out of 100. */
class KegelStoppedEarlyTest {
    @Test fun repsNotDoneCountAsZero() {
        val s = KegelSession(KegelRoutine.Holds, 10, 5.0, 5.0, 0)
        var t = 0L
        while (s.at(t).step.rep <= 3) {
            s.sample(t, if (s.at(t).step.kind == StepKind.Hold) 3.6 else 0.1, 4.0, 1.0)
            t += 100
        }
        val r = s.result(t)
        assertEquals(10, r.planned)
        assertTrue("reps done ${r.reps}", r.reps in 3..4)
        assertTrue("score ${r.score}", r.score <= 40)
        assertTrue(r.repsLabel.contains("of 10"))
    }
}
