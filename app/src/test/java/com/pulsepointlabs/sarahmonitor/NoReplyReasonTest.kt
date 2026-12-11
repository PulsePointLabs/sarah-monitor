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

class ReplyLogTest {
    private val ny = java.time.ZoneId.of("America/New_York")
    private val at = java.time.ZonedDateTime.of(2026, 12, 11, 0, 1, 5, 0, ny).toInstant().toEpochMilli()

    @org.junit.Test fun repliedLine() {
        org.junit.Assert.assertEquals("2026-12-11 00:01:05 · app 9.9.9 · note (talk mode) · replied · Home base · 14.2 s (chat 12.9 s)",
            com.pulsepointlabs.sarahmonitor.response.ReplyLog.line(at, "note (talk mode)", true, "9.9.9", "Home base · 14.2 s (chat 12.9 s)", null, "Home base", ny))
    }

    @org.junit.Test fun noReplyLineSaysWhy() {
        val l = com.pulsepointlabs.sarahmonitor.response.ReplyLog.line(at, "note (talk mode)", false, "9.9.9", null, "400: Your credit balance is too low", "Phone (home base not reachable)", ny)
        org.junit.Assert.assertEquals("2026-12-11 00:01:05 · app 9.9.9 · note (talk mode) · NO REPLY · the Anthropic account is out of credit · raw: 400: Your credit balance is too low · brain: Phone (home base not reachable)", l)
    }
}
