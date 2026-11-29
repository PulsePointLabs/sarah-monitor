package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.session.Activity
import com.pulsepointlabs.sarahmonitor.session.MarkerTypes
import com.pulsepointlabs.sarahmonitor.session.ProcedureLog
import com.pulsepointlabs.sarahmonitor.session.SessionCategory
import com.pulsepointlabs.sarahmonitor.session.VoiceCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 5: the plan's must-parse phrases, without a network (Claude gets the same rules in its prompt). */
class ProcedurePhrasesTest {
    private val hybrid = MarkerTypes.all.filter { it.group in SessionCategory.Hybrid.groups }.map { it.id }.toSet() + "event"
    private fun m(s: String) = ProcedureLog.parseLocal(s)
    private fun types(s: String) = VoiceCommand.parseLocal(s, hybrid, emptyList()).types

    @Test fun startingFlaccidSwabbing() {
        assertTrue("prep" in types("starting flaccid, swabbing the glans"))
        assertEquals(1, m("starting flaccid, swabbing the glans").erectionEhs)
    }

    @Test fun gettingHard() = assertEquals(3, m("getting hard as the gel goes in").erectionEhs)

    @Test fun hitchAtTheBulb() {
        val x = m("little hitch at the bulb, four out of ten")
        assertEquals(4, x.resistance)
        assertEquals("bulbar urethra", x.landmark)
        assertTrue("resistance" in types("little hitch at the bulb, four out of ten"))
    }

    @Test fun throughTheSphincter() {
        assertEquals("external sphincter", m("through the sphincter").landmark)
        assertTrue("landmark" in types("through the sphincter"))
    }

    @Test fun urinesBack() {
        assertTrue("urine" in types("urine's back"))
        assertEquals("bladder", m("urine's back").landmark)
    }

    @Test fun anotherTwoFifty() = assertEquals(250, m("another two fifty in").addedMl)

    @Test fun urgeIsASeven() = assertEquals(7, m("urge is a seven").urge)

    @Test fun crampLowOnTheLeft() {
        assertEquals("left lower quadrant", m("cramp low on the left").crampSite)
        assertTrue(types("cramp low on the left").any { it == "cramp" || it == "urge" })
    }

    @Test fun upToAFourteen() {
        assertEquals(14, m("up to a fourteen").hegarMm)
        assertTrue("size_up" in types("up to a fourteen"))
    }

    @Test fun runningTotalAcrossRounds() {
        val events = listOf(250, 250, 250, 250, 250).mapIndexed { i, ml ->
            com.pulsepointlabs.sarahmonitor.session.LoggedEvent(i * 60_000L, setOf("instill"), "another $ml in", com.pulsepointlabs.sarahmonitor.session.Measures(addedMl = ml))
        }
        assertEquals(1250, ProcedureLog.state(events, 300_000L).getInt("instilled_total_cc"))
    }

    @Test fun answersToSarahsQuestions() {
        assertEquals(4, VoiceCommand.bareNumber("a four"))
        assertEquals(7, VoiceCommand.bareNumber("about seven"))
        assertEquals(6, VoiceCommand.bareNumber("6"))
        assertEquals(null, VoiceCommand.bareNumber("not sure"))
    }

    @Test fun activitiesDriveQuickMarksAndClimaxLogic() {
        val d = com.pulsepointlabs.sarahmonitor.session.SessionDetails(activities = listOf(Activity.Foley, Activity.Enema))
        assertTrue(!Activity.climaxLogic(SessionCategory.Exploration, d))
        assertTrue(Activity.climaxLogic(SessionCategory.Exploration, d.copy(activities = listOf(Activity.Foley, Activity.Masturbation))))
        val marks = Activity.quickMarks(listOf(Activity.Foley, Activity.Enema))
        assertTrue(marks.containsAll(listOf("resistance", "landmark", "instill")))
        // Older sessions: activities from the category and gear.
        val old = com.pulsepointlabs.sarahmonitor.session.SessionDetails(gear = listOf(com.pulsepointlabs.sarahmonitor.session.GearItem(type = com.pulsepointlabs.sarahmonitor.session.GearType.Foley)))
        assertEquals(listOf(Activity.Masturbation, Activity.Foley), Activity.of(SessionCategory.Masturbation, old))
    }
}
