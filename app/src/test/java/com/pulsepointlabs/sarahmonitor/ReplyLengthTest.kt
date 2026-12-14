package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.SarahControls
import com.pulsepointlabs.sarahmonitor.response.SarahChat
import com.pulsepointlabs.sarahmonitor.response.SarahPersonality
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dec 13, 1:20 AM he asked for replies "long form, short form when applicable"; she said that setting didn't exist. */
class ReplyLengthTest {
    @Test fun theSettingShapesHerReplies() {
        val note = SarahChat.replyWords("note", false, false)
        assertTrue(SarahChat.lengthScaled(note, SarahPersonality.Length.Short) < note)
        assertTrue(SarahChat.lengthScaled(note, SarahPersonality.Length.Natural) > note)
        assertTrue(SarahChat.lengthScaled(note, SarahPersonality.Length.Long) > SarahChat.lengthScaled(note, SarahPersonality.Length.Natural))
        assertTrue(SarahPersonality.promptBlock(length = SarahPersonality.Length.Natural).contains("Let the moment set the length"))
    }

    @Test fun heCanAskForItByVoice() {
        assertTrue(SarahControls.soundsLikeSetting("make your replies longer when it fits"))
        assertTrue(SarahControls.all.any { it.id == "reply_length" })
    }
}
