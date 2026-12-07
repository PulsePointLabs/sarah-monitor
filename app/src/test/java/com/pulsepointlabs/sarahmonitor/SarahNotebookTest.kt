package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.response.AnatomyLog
import com.pulsepointlabs.sarahmonitor.response.SarahChat
import com.pulsepointlabs.sarahmonitor.response.SarahNotebook
import com.pulsepointlabs.sarahmonitor.response.SarahNotebook.Kind
import com.pulsepointlabs.sarahmonitor.response.SarahNotebook.Op
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.51: Sarah's notebook (lessons, facts, flags) and the head-to-toe catalog. */
class SarahNotebookTest {
    @Test fun theNotebookLineIsNeverShownOrSaid() {
        val (shown, ops) = SarahNotebook.take("Got it, the cat is gray, not black. Sorry about that.\nNOTEBOOK: {\"add\":\"fact\",\"text\":\"The cat is gray.\"}")
        assertEquals("Got it, the cat is gray, not black. Sorry about that.", shown)
        assertEquals(listOf(Op.Add(Kind.Fact, "The cat is gray.")), ops)
        // A list, a retire, and a finding about his body.
        val (_, more) = SarahNotebook.take("Okay. NOTEBOOK: [{\"add\":\"lesson\",\"text\":\"Ask did you mean when a line sounds like the TV.\"},{\"retire\":\"abc\"}," +
            "{\"add\":\"finding\",\"region\":\"inner thigh\",\"label\":\"Small red papule\",\"detail\":\"He noticed it tonight.\",\"status\":\"new\"}]")
        assertEquals(3, more.size)
        assertTrue(more[1] is Op.Retire)
        assertTrue(more[2] is Op.Finding)
        // Broken JSON after the marker: dropped, still not shown.
        assertEquals("Sure thing." to emptyList<Op>(), SarahNotebook.take("Sure thing. NOTEBOOK: {oops"))
        assertEquals("No notebook here." to emptyList<Op>(), SarahNotebook.take("No notebook here."))
    }

    @Test fun lessonsAreCappedDeduplicatedAndUndoable() {
        var list = emptyList<SarahNotebook.Entry>()
        var t = 1_000_000L
        repeat(SarahNotebook.MAX_LESSONS + 3) { i -> list = SarahNotebook.apply(list, listOf(Op.Add(Kind.Lesson, "Lesson number $i here")), t++, true).first }
        assertEquals(SarahNotebook.MAX_LESSONS, list.count { it.active && it.kind == Kind.Lesson })
        assertFalse(list.first { it.text == "Lesson number 0 here" }.active)   // the oldest made room
        // The same words twice: kept once.
        val (again, added) = SarahNotebook.apply(list, listOf(Op.Add(Kind.Lesson, "lesson number 26 HERE.")), t++, true)
        assertTrue(added.isEmpty()); assertEquals(list.size, again.size)
        // Undo.
        val id = list.last().id
        val (undone, _) = SarahNotebook.apply(list, listOf(Op.Retire(id)), t++, true)
        assertFalse(undone.first { it.id == id }.active)
    }

    @Test fun withLessonsOffHerIdeaBecomesAFlag() {
        val (list, added) = SarahNotebook.apply(emptyList(), listOf(Op.Add(Kind.Lesson, "Keep check-ins shorter after midnight")), 5L, lessonsAllowed = false)
        assertEquals(Kind.Flag, added.single().kind)
        assertTrue(list.single().text.contains("Keep check-ins shorter"))
    }

    @Test fun regionsAreMatchedByWholeWords() {
        assertEquals("inner_thighs", AnatomyLog.regionFor("left inner thigh")?.key)
        assertEquals("scrotum_testes", AnatomyLog.regionFor("Scrotal rugae")?.key)
        assertEquals("glans_meatus", AnatomyLog.regionFor("glans_meatus")?.key)
        assertNull(AnatomyLog.regionFor("warm"))                  // not "arm"
        assertNull(AnatomyLog.regionFor("the balloon"))          // not "ball"
    }

    @Test fun findingsArePinnedToThePhotoTheyreOn() {
        val raw = JSONArray("""[
            {"photo":1,"x":0.42,"y":0.61,"r":0.09,"region":"scrotum_testes","label":"Scrotal rugae","detail":"Even, well defined.","status":"baseline"},
            {"photo":2,"x":0.5,"y":0.3,"region":"foreskin","label":"Foreskin covers glans","status":"baseline"},
            {"photo":1,"x":1.7,"y":0.2,"region":"skin","label":"Off the picture","status":"new"},
            {"photo":1,"region":"nonsense","label":"Small mole on the shaft","status":"weird","concern":true}
        ]""")
        val f = AnatomyLog.parse(raw, listOf("a.jpg", "b.jpg"), 10L)
        assertEquals(4, f.size)
        assertEquals("a.jpg", f[0].pin?.photo); assertEquals(1, f[0].n)
        assertEquals("b.jpg", f[1].pin?.photo); assertEquals(1, f[1].n)          // numbers restart on each photo
        assertNull(f[2].pin)                                                     // kept, not circled
        assertEquals("penile_shaft", f[3].region)                                // filed by its words
        assertEquals(AnatomyLog.Status.New, f[3].status)
        assertTrue(f[3].concern)
        val sums = AnatomyLog.summaries(f, AnatomyLog.Scope.Pelvic)
        assertEquals("Scrotal rugae", sums.first { it.region.key == "scrotum_testes" }.baseline?.label)
        assertTrue(sums.first { it.region.key == "penile_shaft" }.concern)
    }

    @Test fun herPhotoAnswerIsFoundInsideFencesOrNot() {
        assertNotNull(SarahChat.parseJsonObject("```json\n{\"reply\":\"Hi\",\"findings\":[]}\n```"))
        assertNull(SarahChat.parseJsonObject("Just words, no JSON."))
        assertNull(SarahChat.parseJsonObject("{\"nope\":1}"))
    }
}
