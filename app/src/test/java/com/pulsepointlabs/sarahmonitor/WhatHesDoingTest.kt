package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.StressVoice
import com.pulsepointlabs.sarahmonitor.core.WhatHesDoing
import com.pulsepointlabs.sarahmonitor.response.SarahChat
import com.pulsepointlabs.sarahmonitor.response.SarahCoach
import com.pulsepointlabs.sarahmonitor.session.LoggedEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.43.2: Sarah put him under the car while he was on the porch getting ready to start. Synthetic notes only. */
class WhatHesDoingTest {
    private val min = 60_000L

    @Test fun plansAreRecognized() {
        listOf(
            "Getting ready to start the oil change",
            "I'm gonna have a little more and then set up the jack stands",
            "Probably going to work on the car later",
            "Decided to postpone that",
            "About to head inside"
        ).forEach { assertTrue(it, WhatHesDoing.mentionsPlans(it)) }
        listOf("I'm back on the front porch, just resting", "Under the car draining the oil now", "Sitting on the porch with a beer")
            .forEach { assertFalse(it, WhatHesDoing.mentionsPlans(it)) }
    }

    @Test fun latestActivityNoteWinsAndAgesOut() {
        val now = 100 * min
        val events = listOf(
            LoggedEvent(now - 40 * min, setOf("activity"), "Getting ready to do the oil change"),
            LoggedEvent(now - 20 * min, setOf("activity", "feel"), "Back on the porch, just resting"),
            LoggedEvent(now - 5 * min, setOf("substance"), "Second beer")
        )
        val b = WhatHesDoing.forSarah(events, now)!!
        assertEquals("Back on the porch, just resting", b.getString("his_latest_word"))
        assertEquals(20.0, b.getDouble("minutes_ago"), 0.01)
        assertTrue(b.getBoolean("may_have_moved_on"))
        assertFalse(b.getBoolean("has_plans_in_it"))
        // No activity note at all: his newest note of any kind.
        assertEquals("Second beer", WhatHesDoing.forSarah(events.takeLast(1), now)!!.getString("his_latest_word"))
        assertEquals(null, WhatHesDoing.forSarah(emptyList(), now))
    }

    @Test fun everySarahPromptCarriesTheRule() {
        listOf(SarahChat.SYSTEM, SarahCoach.SYSTEM_PROMPT, SarahCoach.ANSWER_PROMPT, StressVoice.SYSTEM_PROMPT)
            .forEach { assertTrue(it.contains(WhatHesDoing.RULES)); assertTrue(it.contains("Plans are not actions")) }
        assertFalse(StressVoice.SYSTEM_PROMPT.contains("juggling tasks"))
    }
}
