package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.audio.LiveSlots
import org.junit.Assert.assertEquals
import org.junit.Test

/** Dec 13, 11:22 PM she said "HRV up a little to 6 milliseconds from 6": the live number matched the old one. */
class SameNumberHoldingTest {
    @Test fun aChangeToTheSameNumberIsSaidAsHolding() {
        assertEquals("HRV holding at 6 milliseconds.", LiveSlots.sameIsHolding("HRV up a little to 6 milliseconds from 6."))
        assertEquals("HRV holding at 6 ms, still low.", LiveSlots.sameIsHolding("HRV up a hair to 6 ms from 6, still low."))
        assertEquals("Stress 12, holding.", LiveSlots.sameIsHolding("Stress 12, from 12."))
        // Real changes are left alone.
        assertEquals("HRV up a little to 7 milliseconds from 6.", LiveSlots.sameIsHolding("HRV up a little to 7 milliseconds from 6."))
        assertEquals("Heart rate 104, down from 109.", LiveSlots.sameIsHolding("Heart rate 104, down from 109."))
        assertEquals("from 16 to 160", LiveSlots.sameIsHolding("from 16 to 160"))
    }
}
