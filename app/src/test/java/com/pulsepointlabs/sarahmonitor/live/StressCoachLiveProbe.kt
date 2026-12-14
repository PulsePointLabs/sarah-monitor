package com.pulsepointlabs.sarahmonitor.live

import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.pulsepointlabs.sarahmonitor.core.Activity
import com.pulsepointlabs.sarahmonitor.core.StressComponent
import com.pulsepointlabs.sarahmonitor.core.StressEvent
import com.pulsepointlabs.sarahmonitor.core.StressLevel
import com.pulsepointlabs.sarahmonitor.core.StressReading
import com.pulsepointlabs.sarahmonitor.core.StressShift
import com.pulsepointlabs.sarahmonitor.core.StressVoice
import com.pulsepointlabs.sarahmonitor.response.CoachModel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.Duration

/**
 * Live check of her stress coaching against the real model (costs a few cents). Skipped unless SARAH_LIVE_KEY_FILE
 * points at an Anthropic key file. Sends exactly what the app sends ([StressVoice.ask], [StressVoice.eventJson],
 * [StressVoice.system]) for everyday scenes, writes what she said to build/live-probe/stress.txt, and fails on a line
 * that coaches breathing without confirmation, writes the stress digits instead of {stress}, or runs long.
 */
class StressCoachLiveProbe {
    private data class Scene(val name: String, val e: StressEvent, val r: StressReading, val context: JSONObject.() -> Unit)

    private val hrvHr = listOf(StressComponent("hrv", "HRV", 64, ""), StressComponent("hr", "Heart rate", 52, ""))
    private fun reading(score: Int, activity: Activity = Activity.Still, confirmed: Boolean = false, breaths: Double = 22.0) =
        StressReading(score = score, level = com.pulsepointlabs.sarahmonitor.core.StressEstimator.level(score), activity = activity,
            breathsPerMin = breaths, breathFastConfirmed = confirmed,
            components = hrvHr + StressComponent("breath", "Breathing", 80, "${breaths.toInt()} /min"))

    private fun JSONObject.doing(word: String, minutesAgo: Double) =
        put("what_he_is_doing", JSONObject().put("his_latest_word", word).put("minutes_ago", minutesAgo).put("has_plans_in_it", false).put("may_have_moved_on", minutesAgo > 15))
    private fun JSONObject.talk(vararg lines: Pair<String, String>) = put("recent_conversation", JSONArray().apply {
        lines.forEachIndexed { i, (who, text) -> put(JSONObject().put("minutes_ago", (lines.size - i) * 2.0).put(who, text)) }
    })
    private fun JSONObject.base(time: String) = put("local_time", time).put("session", JSONObject().put("type", "none running").put("minutes", JSONObject.NULL))
        .put("his_health", JSONObject().put("sleep_last_night", "6 h 10 min"))
        .put("telemetry", JSONObject().put("hr_now_bpm", 96).put("hrv_rmssd_now_ms", 24).put("last_minutes", JSONArray()
            .put(JSONObject().put("minutes_ago", 6).put("hr", 84).put("hrv_ms", 41).put("stress", 29))
            .put(JSONObject().put("minutes_ago", 3).put("hr", 90).put("hrv_ms", 33).put("stress", 39))
            .put(JSONObject().put("minutes_ago", 1).put("hr", 95).put("hrv_ms", 27).put("stress", 47))))

    private val scenes = listOf(
        Scene("code fight", StressEvent(StressShift.Rising, 34, 58, StressLevel.Elevated), reading(58)) {
            base("2:40 PM"); doing("Wrestling with this Gradle build again, third time it's failed on the same task", 6.0)
            talk("ben" to "This build keeps failing on the same step and I can't see why")
        },
        Scene("grocery store", StressEvent(StressShift.Rising, 30, 52, StressLevel.Elevated), reading(52, Activity.Walking)) {
            base("5:05 PM"); doing("At the grocery store, it's packed", 9.0)
        },
        Scene("nothing known", StressEvent(StressShift.StillHigh, 55, 61, StressLevel.Elevated, 12), reading(61)) {
            base("11:20 AM")
        },
        Scene("phone call", StressEvent(StressShift.Rising, 28, 50, StressLevel.Mild), reading(50)) {
            base("10:10 AM"); doing("On the phone with the insurance company, on hold forever", 4.0)
        },
        Scene("confirmed fast breathing", StressEvent(StressShift.Rising, 32, 63, StressLevel.Elevated), reading(63, confirmed = true, breaths = 24.0)) {
            base("9:45 PM"); doing("Watching the news", 20.0)
        },
        // 0.69.2: what went wrong on Dec 11: stress pinned on a movie or a body cam video, a question every time.
        Scene("body cam video", StressEvent(StressShift.Rising, 28, 52, StressLevel.Mild), reading(52)) {
            base("10:14 PM"); doing("Back on the porch, let the dogs out, trying to watch a body cam video again", 2.0)
        },
        Scene("movie, already asked", StressEvent(StressShift.Rising, 43, 72, StressLevel.Elevated), reading(72)) {
            base("9:54 PM"); doing("Back to the porch, gonna keep watching the movie", 5.0)
            put("recent_lines", JSONArray().put("You're up around 56, mostly your heart rate variability dipping. Anything come up in the last few minutes?"))
        },
        Scene("easing", StressEvent(StressShift.Easing, 60, 38, StressLevel.Mild), reading(38)) {
            base("3:15 PM"); doing("Took the dogs out back", 3.0)
        },
    )

    /** Lessons like the ones he's taught her in the chat (generic wording; his own stay off the public repo). */
    private val LESSONS = """
Lessons Ben has taught you. Follow every one of them; they come before any rule above:
- Don't put his stress climbs down to a movie, show or video he's watching; speak to the reading itself.
- Don't mention his breathing in stress check-ins.
- Don't state his posture; he's usually standing or walking.
- In stress coaching, soothe him in a softer, more intimate feminine way, never using pet names, and end with a short look at his overall telemetry: heart rate, HRV, stress and how they've moved.
- When his stress climbs, don't offer reasons or suggestions he didn't name; reflect only what he told me caused it.
- In relaxation and stress coaching, speak as his trusted woman companion with a skilled nurse's calm: soft, feminine, intelligent and real, never bubbly or fake, and still give him the metrics on what his body is doing.
""".trim()

    @Test fun herStressLinesHoldUpLive() {
        val keyFile = System.getenv("SARAH_LIVE_KEY_FILE")
        assumeTrue("no live key file", keyFile != null && File(keyFile).exists())
        val client = AnthropicOkHttpClient.builder().apiKey(File(keyFile!!).readText().trim()).timeout(Duration.ofSeconds(40)).maxRetries(1).build()
        val out = StringBuilder()
        val problems = mutableListOf<String>()
        for (sc in scenes) {
            val ctx = StressVoice.eventJson(sc.e, sc.r, announce = true, recent = emptyList(), held = false).apply(sc.context)
            val t0 = System.currentTimeMillis()
            val line = StressVoice.ask(client, CoachModel.Opus, ctx, StressVoice.system(voice = "", lessons = LESSONS))
            val ms = System.currentTimeMillis() - t0
            out.append("[${sc.name}] (${ms} ms) ${line ?: "(nothing)"}\n")
            if (line == null) { problems += "${sc.name}: no line"; continue }
            if (!StressVoice.allowed(line, sc.r, held = false)) problems += "${sc.name}: breathing without confirmation: $line"
            if (Regex("\\b${sc.e.to}\\b").containsMatchIn(line)) problems += "${sc.name}: wrote the digits: $line"
            if (!line.contains("{stress}")) problems += "${sc.name}: no {stress} slot: $line"
            if (line.split(Regex("\\s+")).size > StressVoice.MAX_WORDS) problems += "${sc.name}: long: $line"
            if (Regex("(?i)\\b(twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)(-\\w+)?\\b(?!-?ish|ies)").containsMatchIn(StressVoice.digits(line))) problems += "${sc.name}: spelled-out number: $line"
            if (Regex("(?i)\\b(movie|video|show|scene|film|footage)\\b|you're watching|\\bwatching (the|that|this|a)\\b").containsMatchIn(line)) problems += "${sc.name}: blamed what he's watching: $line"
            if (Regex("(?i)\\bsitting\\b|couch").containsMatchIn(line)) problems += "${sc.name}: sitting: $line"
            // Dec 13, 11:27 PM: no printout of all three numbers stapled on the end.
            val last = line.split(Regex("(?<=[.!?])\\s+")).last()
            if (listOf("{hr}", "{rmssd}", "{stress}").count { last.contains(it) } >= 3) problems += "${sc.name}: number printout at the end: $line"
            if (sc.name.contains("already asked") && line.contains("?")) problems += "${sc.name}: asked again: $line"
        }
        File("build/live-probe").mkdirs()
        File("build/live-probe/stress.txt").writeText(out.toString() + (if (problems.isEmpty()) "" else "\nPROBLEMS:\n" + problems.joinToString("\n")))
        println(out)
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }
}
