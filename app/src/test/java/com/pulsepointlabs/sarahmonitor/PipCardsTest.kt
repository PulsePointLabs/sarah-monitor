package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.ui.CardType
import com.pulsepointlabs.sarahmonitor.ui.PipSettings
import org.junit.Assert.assertEquals
import org.junit.Test

/** 0.62: the picture-in-picture window doesn't spend half its space on a sensor that isn't in use. */
class PipCardsTest {
    @Test fun pelvicOnlyWhileTheCivetIsInUse() {
        val chosen = listOf(CardType.HeartRate, CardType.Pelvic)
        assertEquals(listOf(CardType.HeartRate), PipSettings.shown(chosen, emptySet()))
        assertEquals(chosen, PipSettings.shown(chosen, setOf("civet")))
        // Nothing left: show what was chosen anyway.
        assertEquals(listOf(CardType.Pelvic), PipSettings.shown(listOf(CardType.Pelvic), emptySet()))
    }
}
