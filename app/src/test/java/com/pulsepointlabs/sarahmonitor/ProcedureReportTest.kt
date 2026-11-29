package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.session.LandmarkPass
import com.pulsepointlabs.sarahmonitor.session.MarkerEntity
import com.pulsepointlabs.sarahmonitor.session.ProcedureReports
import com.pulsepointlabs.sarahmonitor.session.SampleSession
import com.pulsepointlabs.sarahmonitor.session.SessionCategory
import com.pulsepointlabs.sarahmonitor.session.SessionData
import com.pulsepointlabs.sarahmonitor.session.SessionEntity
import com.pulsepointlabs.sarahmonitor.session.Trends
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 5: the procedure report and Trends, on synthetic sessions only. */
class ProcedureReportTest {
    private val t0 = 1_700_000_000_000L
    private val sample = SampleSession.exploration("x", t0).data()
    private val r = ProcedureReports.compute(sample)

    @Test fun landmarksInOrderWithTimesAndResistance() {
        assertEquals(listOf("meatus", "fossa navicularis", "bulbar urethra", "external sphincter", "bladder"), r.landmarks.map { it.name })
        val bulb = r.landmarks.first { it.name == "bulbar urethra" }
        assertEquals(80, bulb.timeToPassS)
        assertEquals(4, bulb.resistance)
        // "Sphincter's tight, six": he's at the sphincter then, with resistance 6 (it's reached once, not again at "through").
        val sph = r.landmarks.first { it.name == "external sphincter" }
        assertEquals(6, sph.resistance)
        assertEquals(t0 + 440_000L, sph.atMs)
        assertEquals(6, r.maxResistance)
        assertEquals("bladder", r.deepest)
        // Resistance said at the previous landmark doesn't carry to the next one.
        assertNull(r.landmarks.first { it.name == "bladder" }.resistance)
        assertEquals(3, r.landmarks.last().ehs)
    }

    @Test fun landmarkBodyResponse() {
        val sph = r.landmarks.first { it.name == "external sphincter" }
        assertTrue("tone peak ${sph.tonePeak}", (sph.tonePeak ?: 0.0) > 0.8)
        assertNotNull(sph.toneReleaseS)
        assertTrue("HR change ${sph.hrChange}", (sph.hrChange ?: 0.0) > 5)
        assertTrue("RMSSD drops ${sph.rmssdChange}", (sph.rmssdChange ?: 0.0) < 0)
    }

    @Test fun enemaRoundsWithRunningTotalRetentionUrgesCramps() {
        assertEquals(2, r.enema.size)
        val one = r.enema[0]
        assertEquals(750, one.totalMl)
        assertEquals(200, one.retentionS)
        assertEquals(listOf(7, 8), one.urges.map { it.second })
        assertEquals("left lower quadrant", one.cramps.single().second)
        assertEquals(500, r.enema[1].totalMl)
        assertEquals(1_250, r.enemaTotalMl)
        // The balloon's 10 cc never counts as enema volume.
        assertTrue(r.enema.none { it.startMs == t0 + 570_000L })
    }

    @Test fun stimulationTimeline() {
        assertEquals(listOf("hand", "silicone sleeve"), r.stimulation.map { it.method })
        val sleeve = r.stimulation[1]
        assertEquals(1, sleeve.nearClimaxNotes)
        assertEquals(1, sleeve.climaxes)
        assertTrue((sleeve.hrRise ?: 0.0) > 20)
        assertEquals("shaft", r.stimulation[0].site)
    }

    @Test fun indwellingFromBladderToRemoval() {
        assertEquals(2_640 - 540, r.indwellingS)
        assertTrue(!r.indwellingOpen)
    }

    @Test fun hegarLadder() {
        val id = "h"
        fun m(sec: Int, types: String, words: String, measures: String) =
            MarkerEntity("$sec", id, t0 + sec * 1000L, types, types, words, snapshot = """{"voice":{"raw":"$words","measures":$measures}}""")
        val d = SessionData(
            SessionEntity(id, "s", t0, t0 + 900_000L, category = SessionCategory.Exploration.name), emptyList(), emptyList(), emptyList(),
            listOf(
                m(60, "insert", "starting with a twelve", """{"hegar_mm":12,"depth_cm":10}"""),
                m(200, "size_up", "up to a fourteen", """{"hegar_mm":14}"""),
                m(260, "resistance", "five out of ten", """{"resistance_0_10":5,"depth_cm":12.5}"""),
                m(500, "size_up", "up to a sixteen", """{"hegar_mm":16}"""),
                m(800, "remove", "out", "{}")
            ),
            emptyList(), emptyList(), false
        )
        val h = ProcedureReports.compute(d).hegar
        assertEquals(listOf(12, 14, 16), h.map { it.sizeMm })
        assertEquals(listOf(140, 300, 300), h.map { it.heldS })
        assertEquals(12.5, h[1].depthCm!!, 0.01)
        assertEquals(5, h[1].resistance)
        assertNull(h[2].resistance)
    }

    @Test fun trendsCarryNAndCompareCatheterizedSessions() {
        val ses = (0 until 3).map { SampleSession.exploration("e$it", t0 + it * 86_400_000L).data() }
        val plain = SampleSession.exploration("p", t0 + 5 * 86_400_000L).let { p ->
            p.copy(p.session.copy(details = """{"v":1,"activities":["Masturbation"]}""")).data()
        }
        val tr = Trends.compute(ses + plain, current = ses.last())
        assertEquals(4, tr.sessions)
        val hand = tr.methods.first { it.method == "hand" }
        assertEquals(4, hand.segments)
        assertEquals(4, hand.sessions)
        assertEquals(4, hand.hrRiseN)
        val cath = tr.combos.first { it.label == "With a catheter in" }
        assertEquals(3, cath.sessions)
        assertEquals(3, cath.timeToClimaxN)
        assertEquals(42.0, cath.timeToClimaxMin!!, 0.01)
        assertEquals(1, tr.combos.first { it.label == "Without" }.sessions)
        // vs your last N: the current session isn't in its own history.
        val bulb = tr.landmarks.first { it.name == "bulbar urethra" }
        assertEquals(3, bulb.resistanceN)
        assertEquals(4, bulb.now?.resistance)
        assertTrue(tr.small(bulb.resistanceN))
    }

    @Test fun versusHistory() {
        val now = listOf(LandmarkPass("bulbar urethra", 0, 60, 3, null, null, null, null, null))
        val past = listOf(listOf(LandmarkPass("bulbar urethra", 0, 80, 5, null, null, null, null, null)), listOf(LandmarkPass("bulbar urethra", 0, 70, 4, null, null, null, null, null)))
        assertEquals(4.5 to 2, ProcedureReports.versusHistory(now, past)["bulbar urethra"])
    }

    private fun SampleSession.Parts.copy(session: SessionEntity) = SampleSession.Parts(session, hr, pelvic, markers)
}
