package com.pulsepointlabs.sarahhome

import org.junit.Assert.assertEquals
import org.junit.Test

class BrainTimingTest {
    @Test fun oneLineSaysWhereTheTimeWent() {
        val t = Brain.Timing(listOf(4_100L, 8_300L), listOf(41_250), 38_400, 210L)
        assertEquals(12_400L, t.totalMs)
        assertEquals("chat 12.4 s · 2 calls (4.1 + 8.3 s) · look_back 41k chars · sent 38k chars · 210 tokens out · test-model", t.line("test-model"))
        assertEquals("chat 3.0 s · 1 call · no look_back · sent 900 chars · 40 tokens out · m", Brain.Timing(listOf(3_000L), emptyList(), 900, 40L).line("m"))
    }
}
