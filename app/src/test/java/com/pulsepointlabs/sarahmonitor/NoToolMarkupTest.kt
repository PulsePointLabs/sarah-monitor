package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.audio.SpokenText
import org.junit.Assert.assertEquals
import org.junit.Test

/** Dec 10, 2:30 AM she read a tool call out loud. */
class NoToolMarkupTest {
    @Test fun aToolCallWrittenAsTextIsNeverSaidOrShown() {
        val line = "Stress stayed calm through all three screenshots. <invoke name=\"look_back\"> <parameter name=\"start\">2026-12-10T02:17</parameter> <parameter name=\"end\">2026-12-10T02:30</parameter> </invoke>"
        assertEquals("Stress stayed calm through all three screenshots.", SpokenText.plain(line))
        assertEquals("Stress stayed calm through all three screenshots.", SpokenText.noToolMarkup(line))
        // A cut-off one at the end too.
        assertEquals("All good.", SpokenText.noToolMarkup("All good. <function_calls><invoke name=\"notebook\">"))
        // Ordinary text with a less-than sign is untouched.
        assertEquals("Heart rate < 60 is low for you.", SpokenText.noToolMarkup("Heart rate < 60 is low for you."))
    }
}
