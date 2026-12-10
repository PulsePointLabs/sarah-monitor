package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.response.ResponsePhase
import com.pulsepointlabs.sarahmonitor.session.MarkerEntity
import com.pulsepointlabs.sarahmonitor.session.PhaseSpan
import com.pulsepointlabs.sarahmonitor.session.ProcedureReports
import com.pulsepointlabs.sarahmonitor.session.SessionData
import com.pulsepointlabs.sarahmonitor.session.SessionEntity
import com.pulsepointlabs.sarahmonitor.session.SessionReports
import org.junit.Assert.assertEquals
import org.junit.Test

/** 0.57: what the 0.55 report still got wrong on a real masturbation session (checked against it, not committed). */
class RealSessionFixesTest {
    private val t0 = 1_796_000_000_000L
    private fun m(id: String, sec: Int, types: String, note: String) = MarkerEntity(id, "s", t0 + sec * 1000L, types, types, note)
    private fun session(markers: List<MarkerEntity>) = SessionData(
        SessionEntity("s", "t", t0, t0 + 1_500_000L, category = "Masturbation", details = """{"v":1,"activities":["Masturbation"]}"""),
        emptyList(), emptyList(), emptyList(), markers, emptyList(), emptyList(), false
    )

    private val notes = listOf(
        m("a", 190, "event", "Getting in position on the bed and preparing to insert the sensor."),
        m("b", 440, "sensation", "Applying some lidocaine lubricant before the sensor goes in."),
        m("c", 540, "sensor_placement", "Inserting the sensor."),
        m("d", 700, "sensation", "Those were just test squeezes to watch the monitor."),
        m("e", 790, "stimulation", "Repositioning, starting masturbation."),
        m("f", 890, "stimulation,finding", "Lightly stimulating with my fingers around the glans."),
        m("g", 1130, "stimulation,erection", "Starting stroking with the silicone sleeve."),
        m("h", 1230, "orgasm", "Orgasm.")
    )

    @Test fun lubeAndTestSqueezesDontStartTheStimulationClock() {
        assertEquals(t0 + 790_000L, SessionReports.stimulationStart(session(notes), notes))
    }

    @Test fun handWorkBeforeTheSleeveIsItsOwnStretch() {
        val stim = ProcedureReports.compute(session(notes)).stimulation
        assertEquals(listOf("hand", "silicone sleeve"), stim.map { it.method })
        assertEquals(t0 + 790_000L, stim.first().startMs)
    }

    @Test fun theClimaxStartsNoLaterThanHeSaidIt() {
        val spans = listOf(
            PhaseSpan(ResponsePhase.Building, t0, t0 + 100_000L),
            PhaseSpan(ResponsePhase.Climax, t0 + 100_000L, t0 + 140_000L),
            PhaseSpan(ResponsePhase.Recovery, t0 + 140_000L, t0 + 300_000L)
        )
        val out = SessionReports.alignClimax(spans, t0 + 97_000L)
        assertEquals(t0 + 97_000L, out[0].endMs)
        assertEquals(t0 + 97_000L, out[1].startMs)
        assertEquals(spans, SessionReports.alignClimax(spans, t0 + 120_000L))   // already inside the climax
        assertEquals(spans, SessionReports.alignClimax(spans, null))
    }
}
