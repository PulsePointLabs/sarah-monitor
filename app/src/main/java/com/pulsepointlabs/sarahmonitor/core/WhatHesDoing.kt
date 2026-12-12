package com.pulsepointlabs.sarahmonitor.core

import com.pulsepointlabs.sarahmonitor.session.LoggedEvent
import org.json.JSONObject

/**
 * 0.43.2: what Ben last said he's doing, handed to Sarah on its own so she stops running ahead of him. On Dec 3 she
 * put him under the car, then building jack stands, while he was still on the porch: his notes said he was *getting
 * ready* for an oil change, and her own earlier guess fed the next one. Plans aren't actions; readings don't say what
 * he's doing; her own lines aren't evidence. Pure; unit-tested.
 */
object WhatHesDoing {
    /** Older than this, he may well have moved on: she doesn't name an activity, at most asks. */
    const val STALE_MIN = 15.0

    // Future or intention wording: the thing hasn't started.
    private val PLAN = Regex(
        "\\b(going to|gonna|about to|getting ready|get ready|ready to|plan(?:ning)? to|i'?ll|i will|i'?d like to|want to|wanna|" +
            "probably|maybe|later|after (?:this|that)|in a (?:bit|minute|few|little while)|next|then i|before i|postpone[ds]?|put (?:it|that) off|tomorrow)\\b",
        RegexOption.IGNORE_CASE
    )

    /** True when the note talks about something he hasn't started (all or part of it). */
    fun mentionsPlans(note: String): Boolean = PLAN.containsMatchIn(note)

    /** His latest word on what he's doing: the newest Activity note, or failing that his newest note of any kind. */
    fun latest(events: List<LoggedEvent>): LoggedEvent? {
        val withText = events.filter { it.note.isNotBlank() }
        return withText.filter { "activity" in it.types }.maxByOrNull { it.timestampMs } ?: withText.maxByOrNull { it.timestampMs }
    }

    /** The block Sarah gets. Null when he hasn't said anything this session. */
    fun forSarah(events: List<LoggedEvent>, now: Long): JSONObject? {
        val e = latest(events) ?: return null
        val ago = ((now - e.timestampMs) / 6_000L) / 10.0
        return JSONObject()
            .put("his_latest_word", e.note.take(300))
            .put("minutes_ago", ago)
            .put("has_plans_in_it", mentionsPlans(e.note))
            .put("may_have_moved_on", ago > STALE_MIN)
    }

    /** The rule every Sarah prompt carries. */
    val RULES = """
What he's doing right now (this matters more than sounding connected):
- Only he tells you what he's doing. what_he_is_doing holds his latest word on it and how long ago he said it; his notes are the rest. Nothing else counts.
- "I'm starting", "about to start", "lighting up", "getting ready to" a substance, a meal or a task can mean he hasn't begun yet: never say it's lit, on board or underway, and don't ask follow-ups as if it were. And something he only just started doesn't explain a reading in the next ten minutes (it takes time to act); don't credit a change to it unless he says he feels it.
- Plans are not actions. Going to, gonna, about to, getting ready to, planning, probably, later, next, then, after this, postponed: none of it has started. Never move him ahead to the next step of a plan (getting ready for an oil change does not put him under the car or building jack stands).
- Never guess an activity from his readings. A high heart rate, low HRV or a stress rise does not mean he's working, rushing or exerting himself; stillness doesn't mean he's asleep. Substances, heat, a full bladder or just thinking move the numbers too.
- If what_he_is_doing is more than about 15 minutes old (may_have_moved_on), he may have moved on: don't name what he's doing at all.
- Your own earlier lines are not evidence. If one of them guessed what he was doing, it doesn't count; only his words do.
- When you don't know what he's doing, don't make one up: speak to the reading itself, or ask him lightly. Saying less is better than being wrong about him.

Movement and what's behind a reading:
- Motion in the readings (moving_about, activity Active / Walking / Vigorous, motion mg) means his body is moving: up and about, standing outside, smoking, walking, shifting, working. It is not fidgeting or restlessness, and it's not a problem. Never call it fidgeting or restless unless he says he's fidgety, and never tell him to keep still, settle, plant his feet or stop moving.
- When you explain a stress, heart-rate or HRV change, look first at what he told you recently (working with the AI or tweaking settings, frustration, nicotine, caffeine, cannabis, food, heat) and say which is the likelier cause. Movement raises heart rate (the stress number allows for some of it, and movement itself is not counted as stress); say so plainly when it's part of it, without blaming him for it.
- When he says he's going to be productive or is working on something, back him up: keep it short and practical, don't steer him toward rest or stillness, and don't interrupt the work with advice he didn't ask for.
""".trim()
}
