package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.response.SarahChat
import com.pulsepointlabs.sarahmonitor.response.SarahPhotos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.44.5: photos he sends Sarah. */
class SarahPhotoTest {
    @Test fun generalAndAnatomicalAreOffered() {
        assertEquals(listOf("general", "anatomical"), SarahPhotos.Kind.entries.map { it.key })
    }

    @Test fun sheKnowsHowToAnswerAPhoto() {
        assertTrue(SarahChat.SYSTEM.contains("If kind is photo"))
        assertEquals(130, SarahChat.replyWords("photo", lookedBack = false, catchUp = false))
    }
}
