package com.pulsepointlabs.sarahmonitor.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechChunksTest {
    @Test fun shortLineIsOnePiece() = assertEquals(listOf("Heart rate 72, steady."), SpeechChunks.split("Heart rate 72, steady."))

    @Test fun longReplyKeepsEveryWordInOrderAndFitsTheVoiceLimit() {
        val text = (1..120).joinToString(" ") { "This is sentence number $it, said in a calm and steady voice." }
        val parts = SpeechChunks.split(text)
        assertTrue(parts.size > 2)
        assertTrue(parts[0].length <= SpeechChunks.FIRST)
        assertTrue(parts.all { it.length <= SpeechChunks.REST })
        assertTrue(parts.all { it.endsWith(".") })
        assertEquals(text, parts.joinToString(" "))
    }

    @Test fun oneHugeSentenceIsStillCut() {
        val text = (1..900).joinToString(" ") { "word" } + "."
        val parts = SpeechChunks.split(text)
        assertTrue(parts.all { it.length <= SpeechChunks.REST })
        assertEquals(text.split(" ").size, parts.sumOf { it.split(" ").size })
    }
}
