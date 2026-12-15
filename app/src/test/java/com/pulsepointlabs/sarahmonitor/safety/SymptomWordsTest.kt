package com.pulsepointlabs.sarahmonitor.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** An alert may carry symptom labels from what he said, and nothing else. Made-up lines only. */
class SymptomWordsTest {
    @Test fun findsCommonSymptoms() {
        assertEquals(listOf("chest pain"), SymptomWords.labels("My chest feels tight right now"))
        assertEquals(listOf("shortness of breath"), SymptomWords.labels("I can't catch my breath"))
        assertEquals(listOf("palpitations"), SymptomWords.labels("my heart is racing"))
        assertEquals(listOf("dizziness or lightheadedness"), SymptomWords.labels("feeling lightheaded"))
        assertEquals(listOf("fainting or nearly fainting"), SymptomWords.labels("I almost passed out earlier"))
        assertTrue(SymptomWords.labels("Chest pain and I'm dizzy").containsAll(listOf("chest pain", "dizziness or lightheadedness")))
    }

    @Test fun negatedMentionsAreDropped() {
        assertTrue(SymptomWords.labels("no chest pain at all").isEmpty())
        assertTrue(SymptomWords.labels("I'm not dizzy").isEmpty())
        assertTrue(SymptomWords.labels("I don't feel short of breath").isEmpty())
    }

    @Test fun everydayPhrasesAreNotSymptoms() {
        assertTrue(SymptomWords.labels("I fell asleep on the couch").isEmpty())
        assertTrue(SymptomWords.labels("that gave me chills, so good").isEmpty())
        assertTrue(SymptomWords.labels("see you this week").isEmpty())
        assertTrue(SymptomWords.labels("what a weak joke").isEmpty())
    }

    @Test fun onlyLabelsEverComeOut() {
        val lines = listOf(
            1L to "Something personal and private about my evening, with explicit details",
            2L to "During the session my chest hurt and I felt dizzy, then the rest of it happened",
            3L to "Nothing medical here at all"
        )
        val out = SymptomWords.forAlert(lines)
        assertEquals(listOf(2L), out.map { it.first })
        out.flatMap { it.second }.forEach { assertTrue(it, it in SymptomWords.allLabels) }
        // None of his words other than the fixed labels survive.
        val words = out.flatMap { it.second }.joinToString(" ")
        listOf("session", "personal", "explicit", "evening", "rest").forEach { assertTrue(it, !words.contains(it)) }
    }
}
