package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.audio.SpokenText
import com.pulsepointlabs.sarahmonitor.response.SarahChat
import com.pulsepointlabs.sarahmonitor.response.SarahNotebook
import com.pulsepointlabs.sarahmonitor.response.SarahNotebook.Kind
import com.pulsepointlabs.sarahmonitor.response.SarahNotebook.Op
import com.pulsepointlabs.sarahmonitor.response.SarahPersonality
import com.pulsepointlabs.sarahmonitor.session.RealtimeTranscriber
import com.pulsepointlabs.sarahmonitor.session.SpeechVocab
import com.pulsepointlabs.sarahmonitor.session.WhisperTranscriber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.52: words his speech-to-text listens for, the whole-recording pass, emoji in her texts (never spoken), the moment. */
class SpeechAndTextingTest {
    @Test fun sarahTeachesTheTranscriberAWordWithWhatItWasMisheardAs() {
        val (_, ops) = SarahNotebook.take("Fair enough. NOTEBOOK: {\"add\":\"word\",\"text\":\"Howard Hughes\",\"heard\":\"Power Geese\"}")
        assertEquals(listOf(Op.Add(Kind.Word, "Howard Hughes (heard as Power Geese)")), ops)
        val list = SarahNotebook.apply(emptyList(), ops, 1_000L, true).first
        // The same word again, misheard some other way: still one entry.
        val again = SarahNotebook.apply(list, listOf(Op.Add(Kind.Word, "howard hughes (heard as Howard Hues)")), 2_000L, true).first
        assertEquals(1, again.count { it.active && it.kind == Kind.Word })
        // Names in her facts count too; the misheard part never goes to the transcriber.
        val withFact = SarahNotebook.apply(again, listOf(Op.Add(Kind.Fact, "His car is a sedan he calls Bessie, and his friend Sam helped.")), 3_000L, true).first
        val vocab = SarahNotebook.vocabulary(withFact)
        assertTrue("Howard Hughes" in vocab)
        assertTrue("Bessie" in vocab && "Sam" in vocab)
        assertFalse(vocab.any { "Power Geese" in it })
        // A word that's a single short name is fine; an empty one isn't.
        assertEquals(1, SarahNotebook.take("x NOTEBOOK: {\"add\":\"word\",\"text\":\"Max\"}").second.size)
        assertEquals(0, SarahNotebook.take("x NOTEBOOK: {\"add\":\"word\",\"text\":\" \"}").second.size)
    }

    @Test fun namesComeFromCapitalsThatDontStartASentenceAndShortAcronyms() {
        assertEquals(listOf("Ford", "Ranger", "Bessie", "Sam", "EMT"),
            SpeechVocab.namesIn("Ben's car is a Ford Ranger he calls Bessie, and Sam is an EMT on Sunday."))
        assertEquals(emptyList<String>(), SpeechVocab.namesIn("The dogs sleep in. They like it."))
    }

    @Test fun vocabularyIsDeduplicatedShortAndCapped() {
        val words = SpeechVocab.clean(listOf("max", "Max", " Bessie. ", "a", "this phrase is far too long to be one name"))
        assertEquals(listOf("Max", "Bessie"), words)
        assertEquals(SpeechVocab.MAX, SpeechVocab.clean((1..200).map { "Name$it" }).size)
        assertEquals("", SpeechVocab.promptLine(emptyList()))
        assertEquals(" Names and words he uses: Max, Bessie.", SpeechVocab.promptLine(words))
        // A transcriber reading the vocabulary back on silence is junk, not a note.
        assertTrue(WhisperTranscriber.isJunk("Names and words he uses: Max, Bessie."))
    }

    @Test fun theWholeRecordingReplacesTheDraftUnlessItsClearlyShort() {
        val draft = "the aviator and power geese okay let's hit stop"
        assertTrue(RealtimeTranscriber.wholePassFits(draft, "The Aviator and Howard Hughes. Okay, let's hit stop."))
        assertFalse(RealtimeTranscriber.wholePassFits(draft, "The Aviator."))          // lost most of it
        assertFalse(RealtimeTranscriber.wholePassFits(draft, ""))
        assertFalse(RealtimeTranscriber.wholePassFits(draft, "Thank you for watching"))  // a stock line from noise
    }

    @Test fun herVoiceNeverReadsEmoji() {
        assertEquals("Go make dinner.", SpokenText.plain("Go make dinner 😂."))
        assertEquals("Nice work, that's a win!", SpokenText.plain("Nice work 🙌🏽, that's a win! ❤️"))
        assertEquals("Thumbs up", SpokenText.plain("👍🏻 Thumbs up"))
        // Plain text, degrees, and ellipses are left alone.
        assertEquals("It's 72°F out... nice.", SpokenText.plain("It's 72°F out... nice."))
        assertEquals("", SpokenText.plain("😂😂"))
    }

    @Test fun emojiAreForTextingOnlyAndCanBeTurnedOff() {
        assertTrue("texting only" in SarahPersonality.textingBlock(true))
        assertTrue("Never in notes or questions" in SarahPersonality.textingBlock(true))
        assertEquals("Emoji: never use them.", SarahPersonality.textingBlock(false))
    }

    @Test fun partOfTheDay() {
        assertEquals("late night", SarahChat.partOfDay(23))
        assertEquals("late night", SarahChat.partOfDay(2))
        assertEquals("early morning", SarahChat.partOfDay(6))
        assertEquals("afternoon", SarahChat.partOfDay(14))
        assertEquals("evening", SarahChat.partOfDay(19))
    }
}
