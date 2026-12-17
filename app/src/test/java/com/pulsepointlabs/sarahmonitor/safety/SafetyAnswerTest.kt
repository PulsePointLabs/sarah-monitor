package com.pulsepointlabs.sarahmonitor.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 0.76.7: only him saying he's okay calls off a check; a stray "okay" from a movie or the room never does. */
class SafetyAnswerTest {
    @Test fun hisOwnAnswerCounts() {
        listOf("I'm okay", "i am ok", "Sarah I'm fine", "im alright", "false alarm", "don't text them", "I'm good, I'm good")
            .forEach { assertEquals(it, "ok", SafetyAlarm.answer(it)) }
    }

    @Test fun strayWordsDoNot() {
        // Lines a movie or someone else in the room says.
        listOf("okay", "ok let's go", "that's fine", "are you okay", "everything's fine here", "okay okay okay", "cancel my order")
            .forEach { assertNull(it, SafetyAlarm.answer(it)) }
    }

    @Test fun helpAlwaysWins() {
        listOf("help", "I'm not okay", "I can't get up", "call 911", "I'm hurt but okay")
            .forEach { assertEquals(it, "help", SafetyAlarm.answer(it)) }
    }

    @Test fun needsLineNamesWhatsOff() {
        val line = SafetyNeeds.line(linkedMapOf(SafetyNeeds.Need.Texting to true, SafetyNeeds.Need.FullScreen to false))
        assertEquals("Texting=on FullScreen=OFF", line)
    }
}
