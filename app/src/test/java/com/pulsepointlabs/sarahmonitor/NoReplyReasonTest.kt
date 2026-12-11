package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.response.SarahChat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NoReplyReasonTest {
    @Test fun outOfCreditIsSaidPlainly() {
        val raw = "400: {\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"Your credit balance is too low to access the Anthropic API."
        assertEquals("the Anthropic account is out of credit", SarahChat.noReplyReason(raw))
        assertEquals("I can't answer right now: the Anthropic account is out of credit. Your note is still logged.", SarahChat.noReplySpoken(raw, true))
        assertEquals("I can't answer right now: the Anthropic account is out of credit.", SarahChat.noReplySpoken(raw, false))
    }

    @Test fun otherCauses() {
        assertEquals("there's no Anthropic key saved", SarahChat.noReplyReason("no Anthropic key saved"))
        assertEquals("the Anthropic key was turned down", SarahChat.noReplyReason("401: invalid x-api-key"))
        assertEquals("Claude is overloaded right now", SarahChat.noReplyReason("529: Overloaded"))
        assertEquals("Claude took too long to answer", SarahChat.noReplyReason("Request timed out"))
        assertEquals("there's no internet connection", SarahChat.noReplyReason("Unable to resolve host api.anthropic.com"))
        assertEquals("Claude didn't answer", SarahChat.noReplyReason(null))
    }

    @Test fun choosingQuietIsNotAFailure() {
        assertNull(SarahChat.noReplyReason("she chose to stay quiet"))
        assertNull(SarahChat.noReplySpoken("she chose to stay quiet", true))
    }
}

class ReplyTimingTest {
    @org.junit.Test fun timingLine() {
        org.junit.Assert.assertEquals("Home base · 14.2 s (chat 12.9 s · 1 call)", SarahChat.timingLine(true, 14_200L, "chat 12.9 s · 1 call", 30_000))
        org.junit.Assert.assertEquals("Phone · 6.0 s (context 30k chars)", SarahChat.timingLine(false, 6_000L, null, 30_500))
    }
}
