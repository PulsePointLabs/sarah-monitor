package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.ArousalContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Dec 14, 12:06 AM: a childhood story with "masturbating" in it turned the stress card to Aroused. A story isn't now. */
class ArousalStoryTest {
    @Test fun aStoryFromHisPastIsNotArousalNow() {
        assertNull(ArousalContext.read("I'll never forget, we were on the swing set one day, and we were both understanding what sex meant, exploring our bodies, masturbating."))
        assertNull(ArousalContext.read("When I was a kid I used to watch porn on dial-up."))
        assertNull(ArousalContext.read("The first time I got turned on by a partner was years ago."))
        // Present tense still counts.
        assertEquals(true, ArousalContext.read("I'm watching porn right now."))
        assertEquals(true, ArousalContext.read("I am masturbating with the sleeve."))
    }
}
