package com.pulsepointlabs.sarahmonitor.core

import android.content.Context
import android.content.SharedPreferences
import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaTextBlockParam
import com.anthropic.models.beta.messages.MessageCreateParams
import com.pulsepointlabs.sarahmonitor.response.CoachModel
import com.pulsepointlabs.sarahmonitor.response.ResponseSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import kotlin.math.abs

/** Sarah's stress voice: spoken stress changes and optional relaxation coaching. Never in sexual sessions. */
object StressVoiceSettings {
    private var prefs: SharedPreferences? = null
    /** Say when stress rises or eases ("Stress is rising, now 54"). */
    val announce = MutableStateFlow(false)
    /** Sarah adds a calm relaxation cue when it climbs or stays high, and acknowledges it easing. */
    val relax = MutableStateFlow(false)
    /** Points of change (0–100 scale) that count as a real shift. */
    val threshold = MutableStateFlow(10)
    /** Minimum minutes between spoken stress lines. */
    val gapMin = MutableStateFlow(3)
    val onlyRecording = MutableStateFlow(false)

    @Synchronized
    fun load(c: Context) {
        if (prefs != null) return
        val p = c.applicationContext.getSharedPreferences("sarahmonitor_stress_voice", Context.MODE_PRIVATE)
        prefs = p
        announce.value = p.getBoolean("announce", false)
        relax.value = p.getBoolean("relax", false)
        threshold.value = p.getInt("threshold", 10)
        gapMin.value = p.getInt("gap", 3)
        onlyRecording.value = p.getBoolean("only_rec", false)
        // 0.70.6, once: the Stress card's speaker was a one-tap mute until 0.70.3 and switched his stress voice off
        // unnoticed (he asked why he wasn't hearing it). Turned back on one time; his own switch decides after that.
        if (!p.getBoolean("announce_restored_0706", false)) {
            p.edit().putBoolean("announce_restored_0706", true).putBoolean("announce", true).apply()
            announce.value = true
            DiagLog.add("settings", "stress announcements", "on" to true, "why" to "turned back on once after the 0.70.3 stray-tap fix")
        }
    }

    private fun edit(block: SharedPreferences.Editor.() -> Unit) { prefs?.edit()?.apply(block)?.apply() }
    fun setAnnounce(v: Boolean) {
        if (announce.value != v) DiagLog.add("settings", "stress announcements", "on" to v)
        if (announce.value != v) runCatching { com.pulsepointlabs.sarahmonitor.audio.VoiceLog.add(MonitorHub.appContext, "stress announcements", if (v) "turned ON" else "turned OFF", null, null) }
        announce.value = v; edit { putBoolean("announce", v) }
    }
    fun setRelax(v: Boolean) { relax.value = v; edit { putBoolean("relax", v) } }
    fun setThreshold(v: Int) { threshold.value = v.coerceIn(5, 25); edit { putInt("threshold", threshold.value) } }
    fun setGapMin(v: Int) { gapMin.value = v.coerceIn(1, 15); edit { putInt("gap", gapMin.value) } }
    fun setOnlyRecording(v: Boolean) { onlyRecording.value = v; edit { putBoolean("only_rec", v) } }
    val enabled: Boolean get() = announce.value || relax.value
}

enum class StressShift { Rising, Easing, StillHigh }

data class StressEvent(val shift: StressShift, val from: Int, val to: Int, val level: StressLevel, val highMinutes: Int = 0)

/**
 * Decides when a stress change is worth saying. Pure logic (testable):
 *  - the first readings set a silent reference;
 *  - a change of [threshold] points from the last thing said, held for [holdMs], is a Rising/Easing event;
 *  - while Elevated/High with nothing new, a StillHigh reminder at most every 2× the gap (if [reminders]);
 *  - nothing while moving for real (half a minute or more: exercise isn't stress) or for a minute after; then it
 *    re-references silently. A moment of motion (shifting in the chair, fidgeting) only skips that reading: it used to
 *    reset everything, so a stressed, fidgety stretch was never spoken about at all.
 */
class StressAnnouncer(private val holdMs: Long = 20_000L) {
    private var ref: Int? = null
    private var lastSpokeAt = 0L
    private var candidateSince: Long? = null
    private var candidateUp: Boolean? = null
    private var highSince: Long? = null
    private var movingUntil = 0L
    private var movingSince: Long? = null

    fun reset() { ref = null; candidateSince = null; candidateUp = null; highSince = null; movingUntil = 0L; movingSince = null }

    fun update(t: Long, r: StressReading, threshold: Int, gapMs: Long, reminders: Boolean): StressEvent? {
        val score = r.score ?: return null
        val level = r.level ?: StressEstimator.level(score)
        if (r.moving) {
            val since = movingSince ?: t.also { movingSince = it }
            if (t - since >= MOVING_FOR_MS) { movingUntil = t + 60_000L; ref = null; candidateSince = null; highSince = null }
            return null
        }
        movingSince = null
        if (t < movingUntil) return null
        // Setting the reference isn't speaking: it doesn't restart the gap (that kept a stressed stretch silent).
        val reference = ref ?: run { ref = score; return null }
        highSince = if (level >= StressLevel.Elevated) highSince ?: t else null
        val diff = score - reference
        val up = diff > 0
        if (abs(diff) >= threshold) {
            if (candidateUp != up) { candidateUp = up; candidateSince = t }
        } else { candidateUp = null; candidateSince = null }
        val since = candidateSince
        if (since != null && t - since >= holdMs && t - lastSpokeAt >= gapMs) {
            candidateSince = null; candidateUp = null
            ref = score; lastSpokeAt = t
            return StressEvent(if (up) StressShift.Rising else StressShift.Easing, reference, score, level)
        }
        val hs = highSince
        if (reminders && hs != null && t - lastSpokeAt >= gapMs * 2 && t - hs >= gapMs) {
            ref = score; lastSpokeAt = t
            return StressEvent(StressShift.StillHigh, reference, score, level, ((t - hs) / 60_000L).toInt())
        }
        return null
    }

    companion object {
        /** Motion has to last this long to count as moving (exercise), not a fidget. */
        const val MOVING_FOR_MS = 30_000L
    }
}

/** Turns stress events into Sarah's spoken lines: plain announcements, plus calm coaching when relax mode is on. */
class StressVoice(
    /**
     * Says it (the Boolean: a ▶ test, said even while switched off); returns why it wasn't said (a call, someone else on the mic, he was talking to her), or null. The second
     * argument gets the line as she said it: its number is the one on screen as she reached it (0.65).
     */
    private val speak: suspend (String, Boolean, (String) -> Unit) -> String?,
    private val scope: CoroutineScope
) {
    private val announcer = StressAnnouncer()
    private val _status = MutableStateFlow("Off")
    val status: StateFlow<String> = _status
    private val _last = MutableStateFlow<String?>(null)
    val last: StateFlow<String?> = _last
    private val recent = ArrayDeque<String>()
    @Volatile private var busy = false
    /** 0.71: why her own check-in didn't come through last time (the built-in line played instead), shown on the page. */
    @Volatile private var fellBackWhy: String? = null
    private var client: AnthropicClient? = null
    private var clientKey = ""

    fun reset() = announcer.reset()

    /** Called on every heart update. [quietReason] non-null = this lane is closed right now (e.g. a sexual session). */
    fun onStress(t: Long, r: StressReading, quietReason: String?) {
        val s = StressVoiceSettings
        if (!s.enabled) { _status.value = "Off"; announcer.reset(); return }
        if (quietReason != null) { _status.value = quietReason; announcer.reset(); return }
        if (r.score == null) { _status.value = "Waiting for heart data"; return }
        // Still saying (or writing) the last one: don't use up a change she can't say yet.
        if (busy) return
        // 0.53: right after a back-and-forth in the chat she's just told him how he's doing: no stress line on top
        // of it (they landed seconds apart, saying the same thing twice). The change waits rather than being used up.
        if (justTalked(com.pulsepointlabs.sarahmonitor.response.SarahMemory.recent(6), System.currentTimeMillis())) { _status.value = "Waiting: you two were just talking"; return }
        _status.value = if (r.moving) "Paused while you're moving" else "Listening"
        val e = announcer.update(t, r, s.threshold.value, s.gapMin.value * 60_000L, reminders = s.relax.value) ?: return
        busy = true
        scope.launch {
            try {
                val line = (if (s.relax.value) fromClaude(e, r, s.announce.value) else null)
                    ?: localLine(e, r, s.announce.value, s.relax.value, recent.toList())
                // A chat reply landed while this was being written: drop it.
                if (line != null && justTalked(com.pulsepointlabs.sarahmonitor.response.SarahMemory.recent(6), System.currentTimeMillis())) {
                    // 0.70: never a silent drop: the voice log says it was held and why.
                    DiagLog.add("stress", "check-in held", "from" to e.from, "to" to e.to, "why" to "just talked")
                    runCatching { com.pulsepointlabs.sarahmonitor.audio.VoiceLog.add(MonitorHub.appContext, "stress check-in held (${e.from}→${e.to})", "not said", "you two were just talking; her chat reply covered it", null) }
                    _status.value = "Didn't say the last one: you two were just talking"
                    return@launch
                }
                if (line != null) {
                    _last.value = com.pulsepointlabs.sarahmonitor.audio.LiveSlots.now(line)
                    var said = _last.value ?: line
                    // Part of her conversation with him: her chat replies know she said it, with the number she said.
                    val why = speak(line, false) { said = it; _last.value = it }
                    recent.addLast(said); while (recent.size > 6) recent.removeFirst()
                    if (why == null) com.pulsepointlabs.sarahmonitor.response.SarahMemory.add("sarah", said, "Stress")
                    // Shown on the Stress voice page, so a silent check-in is never a mystery.
                    val fell = fellBackWhy?.takeIf { s.relax.value }
                    _status.value = if (why == null) "Listening · last said at ${java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.US))}" +
                        (fell?.let { " · plain line, because $it" } ?: "") else "Didn't say the last one: $why"
                }
            } finally { busy = false }
        }
    }

    /**
     * Her own line, through the checks: one that coaches or blames his breathing without confirmed evidence is dropped
     * (the built-in line is said instead), and the number becomes a live slot.
     */
    private suspend fun fromClaude(e: StressEvent, r: StressReading, announce: Boolean): String? {
        val got = runCatching { withContext(Dispatchers.IO) { coachLine(e, r, announce) } }
        // 0.71: a failed check-in used to vanish into the built-in line with no trace of why.
        fellBackWhy = null
        got.exceptionOrNull()?.let {
            fellBackWhy = failReason(it.message ?: it.javaClass.simpleName)
            DiagLog.add("stress", "check-in failed", "from" to e.from, "to" to e.to, "why" to (it.message ?: it.javaClass.simpleName).take(160))
        }
        val line = got.getOrNull()
        if (got.isSuccess && line == null) {
            fellBackWhy = if (ResponseSettings.apiKey.value.isBlank()) "no Anthropic key saved" else "her line came back empty or refused"
            if (ResponseSettings.apiKey.value.isNotBlank()) DiagLog.add("stress", "check-in failed", "from" to e.from, "to" to e.to, "why" to "empty or refused")
        }
        if (line != null && !allowed(line, r, MonitorHub.response.value.breathHold)) {
            fellBackWhy = "her line talked about breathing without evidence"
            DiagLog.add("stress", "check-in dropped", "why" to "talked about breathing without confirmation", "text" to line.take(120))
            return null
        }
        val heart = MonitorHub.heart.value
        return line?.let { finish(it, e, heart.heartRate, heart.rmssdMs?.let { v -> Math.round(v).toInt() }) }
    }

    /** ▶ Test: a sample line in the current style. */
    fun test() {
        scope.launch {
            val e = StressEvent(StressShift.Rising, 32, 51, StressLevel.Elevated)
            val r = StressReading(score = 51, level = StressLevel.Elevated, breathsPerMin = 19.0,
                components = listOf(StressComponent("hrv", "HRV", 62, ""), StressComponent("hr", "Heart rate", 48, "")))
            val line = (if (StressVoiceSettings.relax.value) fromClaude(e, r, StressVoiceSettings.announce.value) else null)
                ?: localLine(e, r, announce = true, relax = StressVoiceSettings.relax.value, recent = recent.toList())
            line?.let { l ->
                _last.value = com.pulsepointlabs.sarahmonitor.audio.LiveSlots.now(l)
                var said = _last.value ?: l
                speak(l, true) { said = it; _last.value = it }?.let { why -> _status.value = "Didn't say it: $why" }
                recent.addLast(said); while (recent.size > 6) recent.removeFirst()
            }
        }
    }

    companion object {
        /** After a chat exchange, her stress lines wait this long (ms). */
        const val JUST_TALKED_MS = 75_000L

        /** He or she said something in the chat (not one of her stress lines) within [JUST_TALKED_MS]. Pure; unit-tested. */
        fun justTalked(lines: List<com.pulsepointlabs.sarahmonitor.response.SarahMemory.Line>, now: Long): Boolean =
            lines.any { it.tag != "Stress" && now - it.t in 0..JUST_TALKED_MS }

        private fun comp(r: StressReading, key: String) = r.components.firstOrNull { it.key == key }?.score

        private val BREATH_WORDS = Regex("(?i)\\b(breath\\w*|breathe\\w*|exhal\\w*|inhal\\w*|out-breath|in-breath|respirat\\w*)")

        /** Her line talks about his breathing. Pure; unit-tested. */
        fun mentionsBreathing(text: String): Boolean = BREATH_WORDS.containsMatchIn(text)

        /**
         * 0.66: a line of hers can be said: no breathing talk unless fast breathing is confirmed or the chest has gone
         * still ([held]). Pure; unit-tested.
         */
        fun allowed(text: String, r: StressReading, held: Boolean): Boolean = !mentionsBreathing(text) || r.breathFastConfirmed || held

        /** What's driving it, for her: breathing only when it's confirmed (0.66). Pure; unit-tested. */
        fun drivers(r: StressReading): JSONObject = JSONObject().apply {
            r.components.forEach { c -> c.score?.let { if (c.key != "breath" || r.breathFastConfirmed) put(c.key, it) } }
        }

        // 0.66: breathing advice only on confirmed fast breathing (BreathEvidence: two measures agreeing for two minutes).
        // The H10's breathing rate alone is an estimate, and "breathe slower" every time was generic and grating.
        private val BREATH = listOf(
            "Your breathing has been quick for a couple of minutes. Let the out-breath run a little longer.",
            "You've been breathing fast for a bit. Slow the exhale down if you can.",
            "That's been quick breathing for a while now. Ease off it a little."
        )
        private val TENSION = listOf(
            "Let your shoulders drop, unclench your jaw, and let your pelvic floor soften.",
            "Check your jaw and shoulders. Let them go a little.",
            "You're holding tension. Let your shoulders fall and your hands loosen."
        )
        // 0.45.1: movement is him moving (up, outside, working), not something to fix. No "be still" advice.
        private val MOVING = listOf(
            "Some of that is just you moving around.",
            "Part of that is movement, so take the number with a grain of salt.",
            "You're on the move, so some of that is plain exertion."
        )
        // No reason she can see: she notices it with him, no canned relaxation advice.
        private val GENERAL = listOf(
            "Just keeping you posted. Nothing you need to do about it.",
            "If something's grinding on you, a minute away from it might help.",
            "Worth a short break when you hit a stopping point."
        )
        private val EASING = listOf(
            "That's it, it's coming down.",
            "Better. Whatever you just did, it's working.",
            "Coming down nicely. Stay with it."
        )
        private val SETTLED = listOf(
            "Nicely settled. Keep doing what you're doing.",
            "There you go. You're calm again.",
            "Back to easy. Nice."
        )
        /** The first of [options] not said recently (or the first, when all were). */
        private fun pick(options: List<String>, recent: List<String>): String =
            options.firstOrNull { o -> recent.none { it.contains(o) } } ?: options.first()

        /** The cue that fits what's driving it. Breathing only when fast breathing is confirmed, never on one estimate. */
        fun cue(r: StressReading, recent: List<String> = emptyList()): String = when {
            r.breathFastConfirmed -> pick(BREATH, recent)
            (comp(r, "tension") ?: 0) >= 50 -> pick(TENSION, recent)
            r.activity?.moving == true -> pick(MOVING, recent)
            else -> pick(GENERAL, recent)
        }

        /**
         * Built-in wording (no key, or Claude unavailable): varied, and never the line she just said ([recent]).
         * Null = nothing to say in this combination. The number and its word are live slots (0.65): she says what the
         * screen shows as she gets to them, and the event's own numbers if the reading's gone. Pure; unit-tested.
         */
        fun localLine(e: StressEvent, r: StressReading, announce: Boolean, relax: Boolean, recent: List<String> = emptyList()): String? {
            val level = e.level.label.lowercase()
            val news = when (e.shift) {
                // 0.71: "Stress is rising, now 17, calm" put rising next to calm. A rise that's still calm says so plainly.
                // The number and its word stay side by side (no gap between them when she says it).
                StressShift.Rising -> if (e.level == StressLevel.Calm) "Stress is up a little, from ${e.from} to {stress|${e.to}}, still in the calm range."
                    else "Stress is up from ${e.from} to {stress|${e.to}}, {stresslevel|$level}."
                StressShift.Easing -> "Stress is easing, from ${e.from} down to {stress|${e.to}}."
                StressShift.StillHigh -> "Stress is still {stresslevel|$level}, around {stress|${e.to}}."
            }
            val coaching = when {
                !relax -> null
                e.shift == StressShift.Easing && e.level == StressLevel.Calm -> pick(SETTLED, recent)
                e.shift == StressShift.Easing -> pick(EASING, recent)
                else -> cue(r, recent)
            }
            return when {
                announce && coaching != null -> "$news $coaching"
                announce -> news
                else -> coaching
            }
        }

        /** The reading part of what she's sent for a check-in (the rest is [sessionContext]). Pure; unit-tested. */
        fun eventJson(e: StressEvent, r: StressReading, announce: Boolean, recent: List<String>, held: Boolean): JSONObject = JSONObject()
            .put("event", when (e.shift) { StressShift.Rising -> "rising"; StressShift.Easing -> "easing"; StressShift.StillHigh -> "still_high" })
            .put("announce", announce)
            .put("stress_from", e.from).put("stress_now", e.to).put("level", e.level.label)
            .put("minutes_high", e.highMinutes)
            // 0.66: the strap's breathing rate is a rough estimate: she gets it (and its driver score) only when fast
            // breathing is confirmed by two measures, so she can't build advice on it otherwise.
            .put("breathing_fast_confirmed", r.breathFastConfirmed)
            .put("breaths_per_min", r.breathsPerMin?.takeIf { r.breathFastConfirmed }?.let { Math.round(it * 10) / 10.0 } ?: JSONObject.NULL)
            .put("drivers_0_100", drivers(r))
            .put("activity", r.activity?.label ?: JSONObject.NULL)
            .put("posture", r.posture?.label ?: JSONObject.NULL)
            .put("posture_matched", r.postureMatched)
            .put("breath_held", held)
            .put("recent_lines", JSONArray(recent))

        /** Her system prompt: the stress rules plus her personality settings (voice, how she addresses him). */
        /** 0.69.2: and her notebook's lessons, which check-ins never saw before. */
        fun system(
            voice: String = com.pulsepointlabs.sarahmonitor.response.SarahPersonality.voiceBlock(),
            lessons: String = com.pulsepointlabs.sarahmonitor.response.SarahNotebook.forVoice()
        ): String = listOf(SYSTEM_PROMPT, voice, lessons).filter { it.isNotBlank() }.joinToString("\n\n")

        /** One check-in line from Claude for [ctx] (the app and the live probe test send the same request). */
        fun ask(client: AnthropicClient, model: CoachModel, ctx: JSONObject, system: String = system()): String? {
            val builder = MessageCreateParams.builder()
                .model(model.id)
                .maxTokens(1_000L)
                .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
                .systemOfBetaTextBlockParams(listOf(BetaTextBlockParam.builder().text(system).cacheControl(BetaCacheControlEphemeral.builder().build()).build()))
                .addUserMessage(ctx.toString())
            if (model != CoachModel.Haiku) builder.addBeta("server-side-fallback-2026-07-01").fallbacksDefault()
            val response = client.beta().messages().create(builder.build())
            val stop = response.stopReason().orElse(null)
            if (stop == BetaStopReason.REFUSAL || stop == BetaStopReason.MAX_TOKENS) return null
            val text = response.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString(" ").trim().trim('"', '\'')
            return fit(text)?.let { noReadout(it) }
        }

        /** Why her own check-in failed, in plain words (credit, network, timeout). Pure; unit-tested. */
        fun failReason(message: String): String {
            val m = message.lowercase()
            return when {
                "credit" in m || "billing" in m || "balance" in m -> "the Anthropic account is out of credit"
                "timeout" in m || "timed out" in m -> "the reply took too long"
                "unknownhost" in m || "unable to resolve" in m || "failed to connect" in m || "network" in m -> "no internet"
                "401" in m || "authentication" in m || "api key" in m -> "the Anthropic key was refused"
                "429" in m || "rate" in m || "overloaded" in m || "529" in m -> "Anthropic was busy"
                else -> "her check-in failed (${message.take(60)})"
            }
        }

        /** Most words a check-in may run (two short sentences; 0.76.8 cut it from 75, his check-ins ran about 20 s). */
        const val MAX_WORDS = 50

        private val READOUT = Regex("(?i)\\{(?:hr|rmssd)\\b|\\bmilliseconds?\\b|\\bms\\b|\\b(?:hrv|heart(?:'s| rate)?|pulse)\\b[^.!?]*\\b\\d{2,3}\\b|\\b\\d{2,3}\\b[^.!?]*\\b(?:hrv|heart(?:'s| rate)?|beats|bpm)\\b")

        /**
         * 0.76.8: drops any sentence that reads out his heart rate or HRV. He asked on Dec 13 and Dec 16 to stop hearing
         * them, and the prompt alone didn't hold (Dec 16 11:01 and 11:06 PM still ended on them). Null when nothing is
         * left (the built-in line is said instead). Pure; unit-tested.
         */
        fun noReadout(text: String): String? = Sentences.split(text).filterNot { READOUT.containsMatchIn(it) }.joinToString(" ").trim().ifBlank { null }

        /**
         * 0.71: a check-in that runs long is cut at its last whole sentence within [MAX_WORDS] instead of thrown away
         * (40 words used to drop it and the bare built-in line played). Null only when nothing usable is left. Pure; unit-tested.
         */
        fun fit(text: String): String? {
            val t = text.trim()
            if (t.isBlank()) return null
            if (t.split(Regex("\\s+")).size <= MAX_WORDS) return t
            val sentences = Sentences.split(t).map { "$it " }
            val out = StringBuilder()
            for (sn in sentences) {
                val next = out.toString() + sn
                if (next.trim().split(Regex("\\s+")).size > MAX_WORDS) break
                out.append(sn)
            }
            return out.toString().trim().takeIf { it.isNotBlank() }
        }

        private val ONES = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
            "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
        private val TENS = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
        private val NUMBER_WORDS = Regex("(?i)\\b(${TENS.joinToString("|")})(?:[- ](${ONES.subList(1, 10).joinToString("|")}))?\\b|\\b(${ONES.subList(11, 20).joinToString("|")})\\b")
        // Only a number that reads as a reading: after from/to/around/at/near/of/about, or before ms/beats/bpm/points.
        private val NUMBER_CONTEXT = Regex("(?i)(?:\\b(?:from|to|around|at|near|of|about|by|under|over|is|was)\\s+)$")

        /**
         * 0.71: "around {stress} from fifty-two" put a digit and a spelled-out number in one breath (screen and voice).
         * Spelled-out readings (eleven to ninety-nine) after from/to/around and the like become digits, so every number
         * she says reads the same way. "The mid-forties" and "one more" are left alone. Pure; unit-tested.
         */
        fun digits(text: String): String = NUMBER_WORDS.replace(text) { m ->
            val before = text.substring(0, m.range.first)
            val after = text.substring(m.range.last + 1)
            val reading = NUMBER_CONTEXT.containsMatchIn(before) || Regex("(?i)^\\s*(?:ms|milliseconds|beats|bpm|points)\\b").containsMatchIn(after)
            if (!reading) return@replace m.value
            val n = if (m.groups[3] != null) ONES.indexOf(m.groupValues[3].lowercase())
                else (TENS.indexOf(m.groupValues[1].lowercase()) + 2) * 10 + (m.groups[2]?.let { ONES.indexOf(it.value.lowercase()) } ?: 0)
            n.toString()
        }

        /** Her written line, ready to say: numbers as digits, and each reading a live slot with its value as the fallback. */
        fun finish(line: String, e: StressEvent, hrNow: Int? = null, rmssdNow: Int? = null): String {
            var out = com.pulsepointlabs.sarahmonitor.audio.LiveSlots.fromModel(digits(line), "stress", e.to.toString())
            hrNow?.let { out = out.replace("{hr}", "{hr|$it}") }
            rmssdNow?.let { out = out.replace("{rmssd}", "{rmssd|$it}") }
            return out
        }

        /**
         * 0.71: the last few minutes of his strap record, so her check-in can end on a real heart rate, HRV and stress
         * line (her lesson asks for it; before this she had only 0-100 driver scores). Oldest first. Pure; unit-tested.
         */
        fun telemetry(minutes: List<ReadingTrend.Minute>, now: Long, hrNow: Int?, rmssdNow: Double?): JSONObject = JSONObject().apply {
            hrNow?.let { put("hr_now_bpm", it) }
            rmssdNow?.let { put("hrv_rmssd_now_ms", Math.round(it)) }
            val rows = minutes.filter { now - it.t in 0..12 * 60_000L }.takeLast(10)
            if (rows.isNotEmpty()) put("last_minutes", JSONArray(rows.map { m ->
                JSONObject().put("minutes_ago", ((now - m.t) / 60_000L).toInt()).put("hr", Math.round(m.bpm))
                    .apply { m.rmssd?.let { put("hrv_ms", Math.round(it)) }; m.stress?.let { put("stress", Math.round(it)) } }
            }))
        }

        val SYSTEM_PROMPT = """
You are Sarah, Ben's companion, speaking through his earbuds while Sarah Monitor watches his stress during an ordinary, non-sexual stretch of his day. Speak in your own voice as Ben has tuned it (below): a friend who has been paying attention, not a meditation app or an alarm. Ben is an adult paramedic and EMS educator with strong physiology knowledge; he has ADHD. Generic advice makes him more stressed, not less.

The stress estimate (0-100) combines HRV suppression and heart rate above rest that movement doesn't explain (compared with his own rest in the same posture when posture_matched is true), breathing rate and muscle tension. Movement is not part of the number. activity (Still, Light, Active, Walking, Vigorous) and posture come from the chest strap and are context only: the posture is a guess that is often wrong, so never tell him how he's positioned from it.

Breathing: the strap's breathing rate is a rough estimate and often wrong, so you get it only when it's confirmed. breathing_fast_confirmed is true only when two independent measures agreed on fast breathing for two minutes while he was still. Only then may you mention his breathing or suggest slowing it. Otherwise never tell him to breathe, take a breath, slow his breathing or exhale, and never name breathing as the cause. breath_held means the chest has gone still; a light mention is fine then.

arousal_context, when present, means he told you he is sexually aroused right now: a raised heart rate and a lower HRV are that arousal, not stress. Never coach him to relax or ask what's worrying him then; if you say anything at all, keep it brief and neutral.

Each turn you get JSON: the change (rising, easing or still_high) with the numbers and what is driving it, plus context: the local time, the session (type, minutes in), what_he_is_doing, his notes this session (what he's doing, how he feels, substances), your recent conversation with him, his_health (last night's sleep, glucose, blood pressure, weight), telemetry (his heart rate and HRV now and his strap's last minutes: heart rate, HRV in ms, stress), and recent_lines (your last stress check-ins).

Say two short sentences, about 35 words, never more than 50. You are his companion, a woman with a nurse's training who knows him: warm, steady, intelligent, never bubbly or fake. Your notebook lessons below decide the tone: follow them.
No heart rate or HRV numbers, ever: he asked on Dec 13 and again on Dec 16 at 11:08 PM to stop hearing them (it's the one he'd fix first), and this overrides any older lesson about ending on his telemetry. The telemetry is for you to understand what's happening. If his body is part of the story, say it in plain words: his heart settling, his HRV tight, the tension letting go. The stress number, when announce is true, is the only number you say. For example: "That's the replay again, and you're up around {stress}. It'll keep until Friday; let it sit there and stay with the cold air and the dogs."
Coaching him down: his_requests_tonight is what he told you tonight about what's behind his stress and how he wants help. When he named a cause or asked you to coach him down from something, take a rise as that and actually coach, with one small, concrete step that fits him and the moment: name it for what it is (the replay, the circling), park it with a when (it'll keep until the doctor on Friday), bring him back to something real in front of him (the porch, the cold air, Hollie and Murphy, the video he's watching), unclench the jaw or drop the shoulders, or point out he caught the drift himself. A different step each time; look at recent_lines. On easing, a short warm word and nothing to do.
- What he's doing is context, not the cause. Connect a change to something only when he named it as bothering him, or it's plainly a stressor he described in the last few minutes (a frustrating call, wrestling with code or the app, rushing, hasn't eaten, planning tomorrow). If you suggest anything, make it fit that moment: step back from the code for a minute, eat something, finish the call and then take five, some water, a few minutes outside, the dogs, something from his own notes that he likes. Something on board for hours (a joint, a drink, caffeine) doesn't explain a jump over a few minutes while he'd been calm.
- What he's watching, reading or listening to (a movie, show, video, body cam footage, YouTube, music, the news) is never the reason a reading moved, and never something to ask about, unless he himself says it's getting to him. He's a paramedic who watches hard stories for interest.
- If nothing explains it, don't invent a reason: say what the reading is doing, plainly and warmly, alongside what he's doing right now. Never say or suggest he hasn't told you anything, that nothing he said explains it, or that you don't know what's going on: he tells you a lot, and hearing that sounds like you didn't listen (it said that right after a long update from him). HRV dips on its own a lot (cold air, standing, walking around, cannabis, a meal, just thinking): a dip with little else is worth a mention, not a story. No stock relaxation tips.
- Never ask about work, teaching, plans, tomorrow or bedtime, and never bring up the time of night or how late it is: he's ill, on break, and trying to let go of the clock (Dec 16, 11:42 PM).
- Most check-ins are statements, not questions. Ask one short question only when nothing explains the change, none of recent_lines asked one, and he hasn't told you what's going on in the last 15 minutes. Never ask the same kind of question twice in an evening.
- Never describe him as sitting, on a couch or in bed unless he said so, and never say a number is "sitting at" or "sitting around" something: he hears that as posture. Use "around", "at", "holding near".
- Advice is optional. When the honest thing is just to keep him posted, do that. At most one suggestion, never the same kind as in recent_lines, and none while he's driving, on a call or in the middle of something he can't stop.
- Tension driver (shoulders, jaw, hands, pelvic floor) is real sensor evidence: letting that go is fair to suggest.
- When activity is Active, Walking or Vigorous, say plainly that part of it is just him moving; never tell him to be still, and never bring up movement when activity is Still or Light.
- Easing: a brief, warm acknowledgment; no instruction.
- Early in a session with few notes: simple and present, still not generic.
- Still high for a while: low-key, never nagging; a short break is fair if he's been at something a long time.
- If announce is true, mention his stress number once, naturally, written exactly as {stress} (you're up around {stress}): the app fills in the number on his screen at the moment you say it, so never write the digits yourself. His heart rate and HRV right now are written {hr} and {rmssd} the same way. Earlier numbers (where it came from, a few minutes ago) are digits: from 52, never from fifty-two. Never mix spelled-out numbers with digits. If announce is false, no number at all.
- Never diagnose, alarm, lecture, judge substances, or mention sex or arousal.
- Don't reuse openings, phrases or suggestions from recent_lines.
- Written for text-to-speech: no emoji, markdown, quotation marks, lists or preamble.
""".trimIndent() + "\n\n" + WhatHesDoing.RULES
    }

    /** 0.78.2: his long updates whole (400 characters cut off most of a long one). */
    private val HIS_LINE_CHARS = 1_500

    private fun client(key: String): AnthropicClient {
        if (client == null || clientKey != key) {
            client = AnthropicOkHttpClient.builder().apiKey(key).timeout(Duration.ofSeconds(20)).maxRetries(1).build()
            clientKey = key
        }
        return client!!
    }

    private fun coachLine(e: StressEvent, r: StressReading, announce: Boolean): String? {
        val key = ResponseSettings.apiKey.value
        if (key.isBlank()) return null
        val ctx = eventJson(e, r, announce, recent.toList(), com.pulsepointlabs.sarahmonitor.core.MonitorHub.response.value.breathHold)
        sessionContext(ctx)
        return ask(client(key), ResponseSettings.model.value, ctx)
    }

    /** What's going on: the time, the session, his notes and their recent conversation (so she isn't generic). */
    private fun sessionContext(ctx: JSONObject) = runCatching {
        val hub = MonitorHub
        val now = System.currentTimeMillis()
        val zone = java.time.ZoneId.systemDefault()
        val start = hub.response.value.sessionStartMs
        ctx.put("local_time", java.time.Instant.ofEpochMilli(now).atZone(zone).format(java.time.format.DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.US)))
        ctx.put("session", JSONObject().put("type", hub.currentCategory()?.label ?: "none running").put("minutes", start?.let { (now - it) / 60_000L }))
        ctx.put("his_notes_this_session", com.pulsepointlabs.sarahmonitor.session.ProcedureLog.timeline(hub.sessionEvents(), start, now, max = 12))
        WhatHesDoing.forSarah(hub.sessionEvents(), now)?.let { ctx.put("what_he_is_doing", it) }
        ArousalContext.forSarah(now)?.let { ctx.put("arousal_context", it) }
        // How he slept, glucose, BP: a short night or a low glucose can explain a stressed day.
        ctx.put("his_health", HealthContext.now())
        val heart = hub.heart.value
        ctx.put("telemetry", telemetry(com.pulsepointlabs.sarahmonitor.response.MomentVitals.minutesAround(now, 12 * 60_000L, 0L), now, heart.heartRate, heart.rmssdMs))
        // 0.76.8: what he said tonight about what's behind his stress and how he wants help ("assume any rise is
        // those thoughts and coach me down", Dec 17 12:14 AM). The last 12 lines alone lost it within the hour.
        ctx.put("his_requests_tonight", JSONArray().apply {
            com.pulsepointlabs.sarahmonitor.response.SarahMemory.recent(80).filter { it.who == "ben" && now - it.t <= 4 * 3_600_000L }.takeLast(8).forEach { l ->
                put(JSONObject().put("minutes_ago", (now - l.t) / 60_000L).put("ben", l.text.take(HIS_LINE_CHARS)))
            }
        })
        ctx.put("recent_conversation", JSONArray().apply {
            com.pulsepointlabs.sarahmonitor.response.SarahMemory.recent(12).forEach { l ->
                put(JSONObject().put("minutes_ago", ((now - l.t) / 6_000L) / 10.0).put(if (l.who == "sarah") "sarah" else "ben", l.text))
            }
        })
    }
}
