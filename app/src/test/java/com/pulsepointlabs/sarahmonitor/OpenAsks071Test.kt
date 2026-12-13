package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.response.SarahNotebook
import com.pulsepointlabs.sarahmonitor.response.SarahNotebook.Kind
import com.pulsepointlabs.sarahmonitor.response.SarahNotebook.Op
import com.pulsepointlabs.sarahmonitor.session.Activity
import com.pulsepointlabs.sarahmonitor.session.MarkerTypes
import com.pulsepointlabs.sarahmonitor.session.PlayByPlay
import com.pulsepointlabs.sarahmonitor.session.SessionCategory
import com.pulsepointlabs.sarahmonitor.session.SessionDetails
import com.pulsepointlabs.sarahmonitor.session.SessionKind
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.71: the open asks of Dec 13 (catheter kept apart from sex, one-shot reminders, voice-note line times). */
class OpenAsks071Test {
    // Catheter events are procedures, never sexual events.

    @Test fun aCatheterNoteIsAProcedureStepNotASexualEvent() {
        val cath = MarkerTypes.all.first { it.id == "catheter" }
        assertEquals(MarkerTypes.Group.Procedure, cath.group)
        assertEquals(MarkerTypes.Group.Procedure, MarkerTypes.all.first { it.id == "enema" }.group)
        // The climax family stays sexual.
        listOf("orgasm", "ejaculation", "near").forEach { id -> assertEquals(MarkerTypes.Group.Sexual, MarkerTypes.all.first { it.id == id }.group) }
    }

    @Test fun aMasturbationSessionWithACatheterStillOffersTheCatheterSteps() {
        val groups = MarkerTypes.groupsFor(SessionCategory.Masturbation, listOf(Activity.Masturbation, Activity.Foley))
        val ids = MarkerTypes.offered(groups).map { it.id }
        assertTrue("catheter" in ids); assertTrue("remove" in ids); assertTrue("orgasm" in ids)
        // Without a procedure, a masturbation session offers what it always did.
        assertEquals(SessionCategory.Masturbation.groups, MarkerTypes.groupsFor(SessionCategory.Masturbation, listOf(Activity.Masturbation)))
    }

    @Test fun aStraightCathSessionIsNotSexual() {
        val pvr = SessionDetails(activities = listOf(Activity.StraightCath))
        assertFalse(Activity.climaxLogic(SessionCategory.Exploration, pvr))
        val o = SessionKind.describe(JSONObject(), SessionCategory.Exploration, pvr)
        assertEquals(false, o.getBoolean("sexual_activity"))
        assertEquals("Straight catheter", o.getJSONArray("involves").getString(0))
        // Masturbating with a Foley in is sexual, and still lists the catheter on its own.
        val both = SessionKind.describe(JSONObject(), SessionCategory.Exploration, SessionDetails(activities = listOf(Activity.Foley, Activity.Masturbation)))
        assertEquals(true, both.getBoolean("sexual_activity"))
        assertEquals(2, both.getJSONArray("involves").length())
        // An ordinary day says nothing about sex at all.
        assertFalse(SessionKind.describe(JSONObject(), SessionCategory.General, SessionDetails()).has("sexual_activity"))
    }

    @Test fun madeUpSessionsAreNeverHisHistory() {
        assertTrue(SessionKind.synthetic("Sample exploration (synthetic)"))
        assertTrue(SessionKind.synthetic("Sample session (synthetic)"))
        assertFalse(SessionKind.synthetic("Straight cath, post-void residual"))
        assertFalse(SessionKind.synthetic(null))
    }

    // "Remind me next time I talk."

    @Test fun aReminderComesBackOnceOnHisNextMessage() {
        val setAt = 1_000_000L
        val (list, added) = SarahNotebook.apply(emptyList(), listOf(Op.Add(Kind.Reminder, "Put dinner in the oven")), setAt, lessonsAllowed = true)
        assertEquals(Kind.Reminder, added.single().kind)
        // Not on the turn she wrote it in.
        assertTrue(SarahNotebook.dueReminders(setAt, list).isEmpty())
        // On his next message.
        val due = SarahNotebook.dueReminders(setAt + 4 * 60_000L, list)
        assertEquals("Put dinner in the oven", due.single().text)
        val j = SarahNotebook.remindersJson(due, setAt + 4 * 60_000L).getJSONObject(0)
        assertEquals("Put dinner in the oven", j.getString("remind_him")); assertEquals(4, j.getInt("asked_minutes_ago"))
        // Once she's said it, it's done.
        val (after, _) = SarahNotebook.apply(list, due.map { Op.Retire(it.id) }, setAt + 5 * 60_000L, lessonsAllowed = true)
        assertTrue(SarahNotebook.dueReminders(setAt + 10 * 60_000L, after).isEmpty())
    }

    @Test fun sheReadsAReminderLineFromHerReply() {
        val (shown, ops) = SarahNotebook.take("Sure, I'll bring it up next time you talk to me.\nNOTEBOOK: {\"add\":\"reminder\",\"text\":\"Put dinner in the oven\"}")
        assertEquals("Sure, I'll bring it up next time you talk to me.", shown)
        assertEquals(Op.Add(Kind.Reminder, "Put dinner in the oven"), ops.single())
        assertTrue(SarahNotebook.RULES.contains("reminder"))
        assertTrue(SarahNotebook.RULES.contains("Never tell him you can't set reminders"))
    }

    // Voice-note line times.

    @Test fun aWordTimeThatFitsNeitherReadingIsDropped() {
        val rate = 16_000L
        val lo = 600 * rate; val hi = 640 * rate
        assertEquals(620 * rate, PlayByPlay.sampleIn(620 * rate, 500 * rate, lo, hi))   // since it was made
        assertEquals(620 * rate, PlayByPlay.sampleIn(120 * rate, 500 * rate, lo, hi))   // since its reset
        // Before: 300 s + the reset at 500 s = 800 s, minutes past the note. Now dropped.
        assertNull(PlayByPlay.sampleIn(300 * rate, 500 * rate, lo, hi))
    }

    @Test fun lineTimesStayInsideTheNoteAndInOrder() {
        // The shape of the bug (made-up words): the recogniser heard "well" as "all" early on, the same word comes
        // again later in the note, and one stray word carries a time minutes past the note.
        val t0 = 1_000_000_000L
        fun w(s: Double, word: String) = PlayByPlay.Word(t0 + (s * 1000).toLong(), word)
        val words = listOf(
            w(0.0, "sarah"), w(0.5, "the"), w(1.0, "kettle"), w(1.5, "is"), w(2.0, "on"), w(2.5, "for"), w(4.0, "two"), w(4.5, "cups"),
            w(5.0, "all"), w(5.5, "three"), w(6.0, "cups"), w(9.0, "he's"), w(9.5, "like"), w(10.0, "the"), w(15.0, "i"), w(15.5, "think"),
            w(16.0, "about"), w(17.0, "well"), w(17.5, "water"), w(18.0, "first"), w(30.0, "yes"),
            w(276.0, "well")   // from a later note
        )
        val text = "Sarah, the kettle is on for two cups. Well, three cups. He's like the neighbor who always drops by. " +
            "I think about well water first. Yes."
        val kept = PlayByPlay.inWindow(words, t0, t0 + 32_000L)
        assertFalse(kept.any { it.atMs > t0 + 40_000L })
        val lines = PlayByPlay.lines(text, kept)
        assertEquals(5, lines.size)
        lines.zipWithNext().forEach { (a, b) -> assertTrue("${a.text} ${a.atMs} > ${b.text} ${b.atMs}", a.atMs <= b.atMs) }
        assertTrue(lines.all { it.atMs in t0..(t0 + 32_000L) })
        assertEquals(t0 + 9_000L, lines[2].atMs)   // "He's like" where he said it
    }
}
