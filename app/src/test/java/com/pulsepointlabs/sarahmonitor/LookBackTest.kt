package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.BpEntry
import com.pulsepointlabs.sarahmonitor.core.GlucoseEntry
import com.pulsepointlabs.sarahmonitor.core.LookBack
import com.pulsepointlabs.sarahmonitor.response.SarahChat
import com.pulsepointlabs.sarahmonitor.response.SarahMemory
import com.pulsepointlabs.sarahmonitor.session.FlagKind
import com.pulsepointlabs.sarahmonitor.session.FlagSeverity
import com.pulsepointlabs.sarahmonitor.session.MarkerEntity
import com.pulsepointlabs.sarahmonitor.session.ProcedureLog
import com.pulsepointlabs.sarahmonitor.session.SessionEntity
import com.pulsepointlabs.sarahmonitor.session.SessionFlag
import com.pulsepointlabs.sarahmonitor.vitals.BodyEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** 0.42.1: Sarah looking back over any stretch of time (synthetic data only). */
class LookBackTest {
    private val zone = ZoneId.systemDefault()
    private fun t(s: String) = LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()

    private val day = SessionEntity("s1", "Session · Mon", t("2026-11-30T13:00"), t("2026-11-30T15:00"), averageHr = 82.0, maxHr = 104, markerCount = 2, category = "General")
    private val old = SessionEntity("s0", "Session · Thu", t("2026-11-26T20:00"), t("2026-11-26T20:40"), averageHr = 70.0, markerCount = 1, category = "General")
    private val notes = mapOf(
        "s1" to listOf(
            MarkerEntity("m1", "s1", t("2026-11-30T13:05"), "activity", "Activity", note = "Coffee and emails."),
            MarkerEntity("m2", "s1", t("2026-11-30T14:10"), "state", "How I feel", note = "Frustrated, the code still isn't working.", selfStress = 7)
        ),
        "s0" to listOf(MarkerEntity("m0", "s0", t("2026-11-26T20:10"), "activity", "Activity", note = "Walked the dogs."))
    )
    private val input = LookBack.Inputs(
        sessions = listOf(old, day),
        markers = notes,
        flags = mapOf("s1" to listOf(SessionFlag(FlagKind.HrvDrop, t("2026-11-30T14:00"), t("2026-11-30T14:40"), FlagSeverity.Notable, "RMSSD down to 6 ms for 40 min"))),
        glucose = listOf(GlucoseEntry(t("2026-11-30T12:30"), 98.0, "test"), GlucoseEntry(t("2026-11-30T15:10"), 104.0, "test")),
        bp = listOf(BpEntry(t("2026-11-30T16:00"), 128, 82, 70, false, "test")),
        body = listOf(BodyEntry(t("2026-11-30T12:15"), 75.4)),
        talk = listOf(SarahMemory.Line(t("2026-11-30T14:11"), "ben", "Frustrated, the code still isn't working."), SarahMemory.Line(t("2026-11-30T14:11"), "sarah", "That's a lot at once."))
    )

    @Test fun aShortStretchComesBackInFullDetail() {
        val o = LookBack.build(t("2026-11-30T12:00"), t("2026-11-30T18:00"), t("2026-12-01T09:00"), false, input)
        assertEquals("full detail", o.getString("level"))
        val sessions = o.getJSONArray("sessions")
        assertEquals(1, sessions.length())
        val s = sessions.getJSONObject(0)
        assertEquals(120, s.getInt("minutes"))
        assertEquals(2, s.getJSONArray("notes").length())
        assertTrue(s.getJSONArray("notes").getJSONObject(1).getString("said").startsWith("Frustrated"))
        assertEquals(7, s.getJSONArray("notes").getJSONObject(1).getInt("stress_0_10"))
        assertTrue(s.getJSONArray("flagged").getString(0).contains("HRV drop"))
        assertEquals(2, o.getJSONArray("glucose_mg_dl").length())
        assertTrue(o.getJSONArray("blood_pressure").getString(0).contains("128/82"))
        assertTrue(o.getJSONArray("weigh_ins").getString(0).contains("166.2 lb"))
        assertEquals(2, o.getJSONArray("you_and_him").length())
        assertFalse(o.has("nothing_recorded"))
    }

    @Test fun aLongStretchComesBackDayByDay() {
        val o = LookBack.build(t("2026-11-25T00:00"), t("2026-11-30T23:59"), t("2026-12-01T09:00"), false, input)
        assertEquals("day by day", o.getString("level"))
        val days = o.getJSONArray("days")
        assertEquals(6, days.length())
        val thu = days.getJSONObject(1)
        assertTrue(thu.getString("day").startsWith("Thu Nov 26"))
        assertEquals(1, thu.getJSONArray("sessions").length())
        assertTrue(days.getJSONObject(2).getBoolean("nothing_recorded"))
        val mon = days.getJSONObject(5)
        assertTrue(mon.getString("glucose").contains("2 readings"))
        assertTrue(mon.getJSONArray("sessions").getJSONObject(0).getJSONArray("some_of_his_notes").getString(0).contains("Coffee"))
        // Full detail can be asked for up to a week.
        assertEquals("full detail", LookBack.build(t("2026-11-25T00:00"), t("2026-11-30T23:59"), t("2026-12-01T09:00"), true, input).getString("level"))
    }

    @Test fun anEmptyStretchSaysSo() {
        val o = LookBack.build(t("2026-11-28T08:00"), t("2026-11-28T12:00"), t("2026-12-01T09:00"), false, input)
        assertTrue(o.has("nothing_recorded"))
        assertEquals(0, o.getJSONArray("sessions").length())
    }

    @Test fun readsLocalTimesAndSpans() {
        assertEquals(t("2026-11-30T21:00"), LookBack.parseLocal("2026-11-30T21:00"))
        assertEquals(t("2026-11-30T21:00"), LookBack.parseLocal("2026-11-30 21:00"))
        assertEquals(t("2026-11-30T00:00"), LookBack.parseLocal("2026-11-30"))
        assertNull(LookBack.parseLocal("last night"))
        assertNotNull(LookBack.parseLocal("2026-11-30T21:00:00"))
        assertEquals("3 h 20 min", LookBack.span(200 * 60_000L))
        assertEquals("2 days 4 h", LookBack.span((52 * 60) * 60_000L))
        assertEquals("45 min", LookBack.span(45 * 60_000L))
    }

    @Test fun lookBackToolHasTheShapeTheApiExpects() {
        val json = org.json.JSONObject(com.anthropic.core.jsonMapper().writeValueAsString(com.pulsepointlabs.sarahmonitor.core.ClaudeText.betaTool(SarahChat.LOOK_BACK)))
        assertEquals("look_back", json.getString("name"))
        val schema = json.getJSONObject("input_schema")
        assertEquals("object", schema.getString("type"))
        assertEquals("string", schema.getJSONObject("properties").getJSONObject("start").getString("type"))
        assertEquals("full", schema.getJSONObject("properties").getJSONObject("detail").getJSONArray("enum").getString(1))
        assertEquals("start", schema.getJSONArray("required").getString(0))
    }

    @Test fun catchUpsGetRoomToTalk() {
        assertEquals(60, SarahChat.replyWords("note", lookedBack = false, catchUp = true))
        assertEquals(220, SarahChat.replyWords("note", lookedBack = true, catchUp = false))
        assertEquals(220, SarahChat.replyWords("question", lookedBack = false, catchUp = true))
        assertEquals(120, SarahChat.replyWords("question", lookedBack = false, catchUp = false))
        listOf("Catch me up on what happened today", "Fill me in on last night", "Walk me through yesterday", "Recap my week", "Break it down for me")
            .forEach { assertTrue(it, ProcedureLog.isQuestion(it)) }
        assertFalse(ProcedureLog.isQuestion("Was relaxing on the porch, heading back in"))
    }
}
