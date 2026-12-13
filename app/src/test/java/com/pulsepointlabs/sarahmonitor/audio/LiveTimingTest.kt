package com.pulsepointlabs.sarahmonitor.audio

import com.pulsepointlabs.sarahmonitor.core.StressEvent
import com.pulsepointlabs.sarahmonitor.core.StressLevel
import com.pulsepointlabs.sarahmonitor.core.StressReading
import com.pulsepointlabs.sarahmonitor.core.StressShift
import com.pulsepointlabs.sarahmonitor.core.StressVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.65.1: a live line plays without dead air. 0.65.0 paused about a second before "mild" in "Stress is rising, now
 * 23, mild." because the stress-word clip was queued behind eleven spare numbers. This test plays every live line
 * through a model of the fetches (each clip takes [latency] to arrive, in the app's lanes: the words all at once, likely
 * readings [SarahVoice.SOON_SLOTS] at a time, spares [SarahVoice.QUEUE_SLOTS] at a time, first in first out; 0.67) and
 * her speech, with the reading moving while she talks, and fails on any stall: a clip that isn't there when the
 * playback reaches it.
 */
class LiveTimingTest {
    private val stress = StressReading(score = 54)

    /** Every live line the app says by itself (the alert lines are the engine's formats with sample numbers). */
    private val lines: List<String> = listOfNotNull(
        StressVoice.localLine(StressEvent(StressShift.Rising, 30, 54, StressLevel.Elevated), stress, announce = true, relax = false),
        StressVoice.localLine(StressEvent(StressShift.Rising, 20, 34, StressLevel.Mild), StressReading(score = 34), announce = true, relax = false),
        StressVoice.localLine(StressEvent(StressShift.Easing, 48, 20, StressLevel.Calm), StressReading(score = 20), announce = true, relax = false),
        StressVoice.localLine(StressEvent(StressShift.StillHigh, 60, 62, StressLevel.Elevated), StressReading(score = 62), announce = true, relax = false),
        "Heart rate {hr|142}, up {hr^112|30} in the last minute. Above 140 for 30 seconds.",
        "Heart rate's down to {hr|58}, under your 60 target.",
        "Heart rate surge: {hr|121}, up {hr^93|28} in 40 seconds.",
        "Heart rate fell fast: {hr|70}, down {hr_96|26} in 30 seconds, under your rest.",
        "Heart rate has climbed and held: {hr|104} now, up {hr^88|16} from the last couple of minutes.",
        "HRV has dropped: RMSSD {rmssd|22}, against a session median of 41.",
        "Load is high, {load|78}.",
        "Your heart's at {hr|96} and stress is around {stress|40}, breathing {breath|14}.",
    )
    private val start = mapOf("hr" to 0.0, "stress" to 0.0, "rmssd" to 0.0, "load" to 0.0, "breath" to 0.0)

    /** What a line's fallbacks say the readings were when it was written. */
    private fun written(line: String): Map<String, Double> {
        val m = start.toMutableMap()
        LiveSlots.parse(line).filterIsInstance<LiveSlots.Part.Live>().filter { it.op == null }.forEach { s ->
            s.fallback?.toDoubleOrNull()?.let { m[LiveSlots.source(s.key)] = it }
        }
        return m
    }

    data class Result(val stallMs: Long, val said: String)

    /**
     * Plays [line]: fetches start at 0, she starts when all the words are in, and each reading moves by [drift] between
     * the line being written and her reaching it. Speech at [msPerChar] a character, a number [numberMs], the track
     * buffer [bufferMs] ahead. [order] is how the clips were asked for (the app's plan unless a test swaps it).
     */
    private fun play(
        line: String, drift: Double, latency: Long, msPerChar: Long = 55, numberMs: Long = 380, bufferMs: Long = 100,
        order: (List<LiveSlots.Part>, (String) -> Double?) -> List<LivePlan.Fetch> = LivePlan::prefetch,
        slots: Int = SarahVoice.QUEUE_SLOTS, jump: Boolean = true, soonSlots: Int = SarahVoice.SOON_SLOTS,
        lanes: (LivePlan.Fetch) -> ClipQueue.Lane = LivePlan::lane,
    ): Result {
        val parts = LiveSlots.parse(line)
        val then = written(line)
        val ready = HashMap<String, Long>()
        var soonN = 0
        var spareN = 0
        order(parts) { then[it] }.forEach { f ->
            val key = (if (f.line) "w|" else "n|") + f.text
            ready[key] = when (lanes(f)) {
                ClipQueue.Lane.Now -> latency
                ClipQueue.Lane.Soon -> latency * (soonN++ / soonSlots + 1)
                ClipQueue.Lane.Spare -> latency * (spareN++ / slots + 1)
            }
        }
        val pauses = LivePlan.pauses(parts)
        val reading = LiveSlots.Reading { k -> then[k]?.plus(drift) }
        var t = parts.mapNotNull { (it as? LiveSlots.Part.Text)?.let { p -> LivePlan.words(p.text).takeIf(String::isNotEmpty) } }
            .maxOfOrNull { ready.getValue("w|$it") } ?: 0L
        var stall = 0L
        val said = StringBuilder()
        parts.forEachIndexed { i, p ->
            t += pauses[i] ?: 0
            when (p) {
                is LiveSlots.Part.Text -> { said.append(p.text); if (pauses[i] != null) t += LivePlan.words(p.text).length * msPerChar }
                is LiveSlots.Part.Live -> {
                    val readAt = t - bufferMs
                    val v = reading.say(p)
                    said.append(v)
                    // A clip still queued when she needs it is fetched straight away (unless the plan under test can't).
                    val queued = ready["n|" + LivePlan.numberClip(v, LivePlan.after(parts, i))]
                    val arrives = if (queued == null) readAt + latency else if (jump && queued > readAt) minOf(queued, readAt + latency) else queued
                    val wait = maxOf(0L, arrives - t)
                    stall += wait
                    t += wait + numberMs
                }
            }
        }
        return Result(stall, said.toString())
    }

    @Test fun noLiveLineStallsWhenTheReadingMovesUpToThree() {
        for (line in lines) for (latency in listOf(250L, 500L, 900L, 1500L)) for (d in -3..3) {
            val r = play(line, d.toDouble(), latency)
            assertEquals("stalled ${r.stallMs} ms: \"${r.said}\" (fetch $latency ms, moved $d)", 0L, r.stallMs)
        }
    }

    @Test fun noLiveLineStallsWhenTheReadingMovesUpToFiveOnAnOrdinaryConnection() {
        for (line in lines) for (latency in listOf(250L, 500L, 700L)) for (d in -5..5) {
            val r = play(line, d.toDouble(), latency)
            assertEquals("stalled ${r.stallMs} ms: \"${r.said}\" (fetch $latency ms, moved $d)", 0L, r.stallMs)
        }
    }

    @Test fun theTestCatchesTheZeroSixtyFiveStall() {
        // 0.65.0's order: the words, then each slot's whole spread in turn, all through four queue slots, no jumping.
        val old: (List<LiveSlots.Part>, (String) -> Double?) -> List<LivePlan.Fetch> = { parts, now ->
            parts.mapNotNull { (it as? LiveSlots.Part.Text)?.let { p -> LivePlan.words(p.text).takeIf(String::isNotEmpty) } }.map { LivePlan.Fetch(it, false, true) } +
                parts.flatMapIndexed { i, p ->
                    (p as? LiveSlots.Part.Live)?.let { s -> LivePlan.candidates(s, now(LiveSlots.source(s.key))).map { LivePlan.Fetch(LivePlan.numberClip(it, LivePlan.after(parts, i)), false, false) } } ?: emptyList()
                }
        }
        // 0.65.0's own line (the built-in wording changed in 0.71; the stall it proves is about the order, not the words).
        val rising = "Stress is rising, now {stress|54}, {stresslevel|elevated}."
        val r = play(rising, 0.0, 700L, order = old, slots = 4, jump = false, lanes = { ClipQueue.Lane.Spare })
        assertTrue("the model should have caught 0.65.0's pause before the stress word (got ${r.stallMs} ms)", r.stallMs >= 300)
        assertEquals(0L, play(rising, 0.0, 700L).stallMs)
    }

    @Test fun theOnlyGapBetweenTheNumberAndTheStressWordIsTheComma() {
        val parts = LiveSlots.parse(lines.first()) // Stress is up from 30 to {stress}, {stresslevel}.
        val pauses = LivePlan.pauses(parts)
        val word = parts.indexOfFirst { it is LiveSlots.Part.Live && it.key == "stresslevel" }
        assertEquals(170, pauses[word])
        // The ", " between them makes no sound and adds no pause of its own.
        assertEquals(null, pauses[word - 1])
    }

    @Test fun everyJoinHasOnePauseAndNoneIsLong() {
        for (line in lines) {
            val parts = LiveSlots.parse(line)
            val pauses = LivePlan.pauses(parts)
            assertEquals(parts.size, pauses.size)
            assertEquals("starts at once: $line", 0, pauses.first { it != null })
            assertTrue("a pause over a sentence break in: $line ($pauses)", pauses.all { it == null || it <= 330 })
            // Each slot and each sounding stretch of words gets exactly one; silent punctuation gets none.
            parts.forEachIndexed { i, p ->
                if (p is LiveSlots.Part.Live) assertTrue(pauses[i] != null)
                else assertEquals(LivePlan.words((p as LiveSlots.Part.Text).text).isNotEmpty(), pauses[i] != null)
            }
        }
    }

    @Test fun clipsLoseTheirSilentEndsSoJoinsStayTight() {
        // 300 ms of silence either side of a tone, the way her voice's clips arrive.
        val pad = LivePlan.RATE * 300 / 1000
        val tone = ShortArray(LivePlan.RATE / 5) { if (it % 2 == 0) 6000 else -6000 }
        val clip = ShortArray(pad) + tone + ShortArray(pad)
        val trimmed = LivePlan.trim(clip)
        val keptMs = (trimmed.size - tone.size) * 1000 / LivePlan.RATE
        assertTrue("kept $keptMs ms of silence", keptMs <= 52)
    }

    @Test fun everyNeededClipIsAskedForAndTheNearestComeFirst() {
        for (line in lines) {
            val parts = LiveSlots.parse(line)
            val then = written(line)
            val plan = LivePlan.prefetch(parts) { then[it] }
            // The words and each slot's reading as written are urgent.
            parts.filterIsInstance<LiveSlots.Part.Text>().map { LivePlan.words(it.text) }.filter { it.isNotEmpty() }
                .forEach { w -> assertTrue("$w urgent", plan.any { it.line && it.text == w && it.urgent }) }
            val reading = LiveSlots.Reading { then[it] }
            parts.forEachIndexed { i, p ->
                if (p is LiveSlots.Part.Live) {
                    val clip = LivePlan.numberClip(reading.say(p), LivePlan.after(parts, i))
                    assertTrue("$clip urgent in: $line", plan.any { !it.line && it.text == clip && it.urgent })
                }
            }
            // Nothing urgent comes after something queued.
            val firstQueued = plan.indexOfFirst { !it.urgent }
            if (firstQueued >= 0) assertTrue(plan.drop(firstQueued).none { it.urgent })
        }
    }
}
