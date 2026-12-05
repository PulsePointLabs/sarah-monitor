package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.session.LiveDictation
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveDictationTest {
    @Test fun punctuatedPartThenNewWords() {
        // Nothing punctuated yet: the raw words, none settled.
        assertEquals("so this needs work" to 0, LiveDictation.merge("so this needs work", null))
        // Claude's version of the earlier part, then what he said since.
        val polished = "so this needs to be tweaked a lot" to "So this needs to be tweaked a lot."
        assertEquals("So this needs to be tweaked a lot let's slow down" to 33,
            LiveDictation.merge("so this needs to be tweaked a lot let's slow down", polished))
        // The recognizer re-heard the earlier part differently: fall back to the raw words.
        assertEquals("so this need to be tweaked" to 0, LiveDictation.merge("so this need to be tweaked", polished))
        // Trailing punctuation from the recognizer doesn't break the match.
        assertEquals("Hi there. and more" to 8, LiveDictation.merge("hi there. and more", "hi there." to "Hi there."))
    }
}
