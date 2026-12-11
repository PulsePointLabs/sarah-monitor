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
    }

    private fun edit(block: SharedPreferences.Editor.() -> Unit) { prefs?.edit()?.apply(block)?.apply() }
    fun setAnnounce(v: Boolean) { announce.value = v; edit { putBoolean("announce", v) } }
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
     * Says it; returns why it wasn't said (a call, someone else on the mic, he was talking to her), or null. The second
     * argument gets the line as she said it: its number is the one on screen as she reached it (0.65).
     */
    private val speak: suspend (String, (String) -> Unit) -> String?,
    private val scope: CoroutineScope
) {
    private val announcer = StressAnnouncer()
    private val _status = MutableStateFlow("Off")
    val status: StateFlow<String> = _status
    private val _last = MutableStateFlow<String?>(null)
    val last: StateFlow<String?> = _last
    private val recent = ArrayDeque<String>()
    @Volatile private var busy = false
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
                val line = (if (s.relax.value) runCatching { withContext(Dispatchers.IO) { coachLine(e, r, s.announce.value) } }.getOrNull()?.let { com.pulsepointlabs.sarahmonitor.audio.LiveSlots.fromModel(it, "stress", e.to.toString()) } else null)
                    ?: localLine(e, r, s.announce.value, s.relax.value, recent.toList())
                // A chat reply landed while this was being written: drop it.
                if (line != null && justTalked(com.pulsepointlabs.sarahmonitor.response.SarahMemory.recent(6), System.currentTimeMillis())) return@launch
                if (line != null) {
                    _last.value = com.pulsepointlabs.sarahmonitor.audio.LiveSlots.now(line)
                    var said = _last.value ?: line
                    // Part of her conversation with him: her chat replies know she said it, with the number she said.
                    val why = speak(line) { said = it; _last.value = it }
                    recent.addLast(said); while (recent.size > 6) recent.removeFirst()
                    if (why == null) com.pulsepointlabs.sarahmonitor.response.SarahMemory.add("sarah", said, "Stress")
                    // Shown on the Stress voice page, so a silent check-in is never a mystery.
                    _status.value = if (why == null) "Listening · last said at ${java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.US))}" else "Didn't say the last one: $why"
                }
            } finally { busy = false }
        }
    }

    /** ▶ Test: a sample line in the current style. */
    fun test() {
        scope.launch {
            val e = StressEvent(StressShift.Rising, 32, 51, StressLevel.Elevated)
            val r = StressReading(score = 51, level = StressLevel.Elevated, breathsPerMin = 19.0,
                components = listOf(StressComponent("hrv", "HRV", 62, ""), StressComponent("breath", "Breathing", 70, "19 /min")))
            val line = (if (StressVoiceSettings.relax.value) runCatching { withContext(Dispatchers.IO) { coachLine(e, r, StressVoiceSettings.announce.value) } }.getOrNull()?.let { com.pulsepointlabs.sarahmonitor.audio.LiveSlots.fromModel(it, "stress", e.to.toString()) } else null)
                ?: localLine(e, r, announce = true, relax = StressVoiceSettings.relax.value, recent = recent.toList())
            line?.let { l ->
                _last.value = com.pulsepointlabs.sarahmonitor.audio.LiveSlots.now(l)
                var said = _last.value ?: l
                speak(l) { said = it; _last.value = it }?.let { why -> _status.value = "Didn't say it: $why" }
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

        private val BREATH = listOf(
            "Let your breathing slow down. Breathe in for four, and out for six.",
            "Your breathing's quick. Try a slow in, and a longer, softer out.",
            "Easy now. Let the next breath out take its time."
        )
        private val TENSION = listOf(
            "Let your shoulders drop, unclench your jaw, and let your pelvic floor soften.",
            "Check your jaw and shoulders. Let them go a little.",
            "You're holding tension. Let your shoulders fall and your hands loosen."
        )
        // 0.45.1: movement is him moving (up, outside, working), not something to fix. No "be still" advice.
        private val MOVING = listOf(
            "Some of that is just you moving around. One easy breath out anyway.",
            "Part of that rise is movement. Let the next exhale run long.",
            "You're on the move, so take that number with a grain of salt. Easy breath."
        )
        private val GENERAL = listOf(
            "Take a slow breath in, and let a long, easy breath out.",
            "Pause for a second with me. One slow breath.",
            "Nothing has to happen this minute. Slow breath in, slow breath out."
        )
        private val EASING = listOf(
            "That's it, it's coming down. Keep that easy breathing going.",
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

        /** The relaxation cue that fits what's driving it. */
        fun cue(r: StressReading, recent: List<String> = emptyList()): String = when {
            (r.breathsPerMin ?: 0.0) >= 17 -> pick(BREATH, recent)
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
                StressShift.Rising -> "Stress is rising, now {stress|${e.to}}, {stresslevel|$level}."
                StressShift.Easing -> "Stress is easing, down to {stress|${e.to}}."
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

        val SYSTEM_PROMPT = """
You are Sarah, Ben's companion, speaking softly through his earbuds while Sarah Monitor watches his stress during an ordinary, non-sexual stretch of his day. Ben is an adult paramedic and EMS educator with strong physiology knowledge; he has ADHD. The stress estimate (0-100) combines HRV suppression and heart rate above rest that movement doesn't explain (compared with his own rest in the same posture when posture_matched is true), breathing rate and muscle tension. Movement is not part of the number. activity (Still, Light, Active, Walking, Vigorous) and posture (Upright, Reclined, On back, Left side, Right side, Face down) come from the chest strap and are context only: the posture is a guess that is often wrong, so never tell him how he's positioned from it. When you name a likely cause, look at what changed in the last few minutes (what he just said or wrote, what he's doing, moving about); something on board for hours (a joint, a drink, caffeine) doesn't explain a jump over a few minutes while he'd been calm, so don't blame it for one. breathing_shallow means his chest is moving less than his usual in that posture (quick, shallow breathing often feels like not breathing at all); breath_held means the chest has gone still. arousal_context, when present, means he told you he is sexually aroused right now (watching porn, touching himself, turned on): a raised heart rate and a lower HRV are that arousal, not stress. Never coach him to relax, breathe it out or ask what's worrying him then; if you say anything at all, keep it brief and neutral.

Each turn you get JSON: the change (rising, easing or still_high) with the numbers and what is driving it, plus context: the local time, the session (type, minutes in), his notes this session (what he's doing, how he feels, substances), your recent conversation with him, his_health (last night's sleep, glucose, blood pressure, weight), and recent_lines (your last stress check-ins). A short night or a low glucose can be part of the story; mention it only when it fits.

Say one or two short sentences, at most 25 words in all, like someone who has been paying attention, not an alarm:
- Connect it to what's going on only when his own recent words make it plain (he said he's rushing, on a frustrating call, wrestling with code, hasn't eaten). If nothing he said explains it, don't invent a reason or an activity: just notice it with him.
- Talk him down softly with one small, concrete thing that fits the drivers: fast breathing, a slower and longer exhale; tension, let the shoulders, jaw or hands go; suppressed HRV, one slow breath. When activity is Active, Walking or Vigorous, say plainly that part of the heart rate is just him moving; never tell him to be still, and never bring up movement when activity is Still or Light. Shallow breathing: a slower, fuller breath, not "breathe less". Or something from his own notes that helps him (the dogs, a shower, food, a break, the beach). Never the same suggestion twice in a row.
- Easing: a brief, warm acknowledgment; no instruction needed.
- Still high for a while: gentle, never nagging; it's fine to suggest a short pause.
- Early in a session with few notes: simple and present, still not generic.
- If announce is true, mention his stress number once, naturally, written exactly as {stress} (you're up around {stress}): the app fills in the number on his screen at the moment you say it, so never write the digits yourself. If false, no numbers.
- Never diagnose, alarm, lecture, judge substances, or mention sex or arousal.
- Don't reuse openings, phrases or suggestions from recent_lines.
- Written for text-to-speech: no emoji, markdown, quotation marks, lists or preamble.
""".trimIndent() + "\n\n" + WhatHesDoing.RULES
    }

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
        val model = ResponseSettings.model.value
        val ctx = JSONObject()
            .put("event", when (e.shift) { StressShift.Rising -> "rising"; StressShift.Easing -> "easing"; StressShift.StillHigh -> "still_high" })
            .put("announce", announce)
            .put("stress_from", e.from).put("stress_now", e.to).put("level", e.level.label)
            .put("minutes_high", e.highMinutes)
            .put("breaths_per_min", r.breathsPerMin?.let { Math.round(it * 10) / 10.0 })
            .put("drivers_0_100", JSONObject().apply { r.components.forEach { c -> c.score?.let { put(c.key, it) } } })
            .put("activity", r.activity?.label ?: JSONObject.NULL)
            .put("posture", r.posture?.label ?: JSONObject.NULL)
            .put("posture_matched", r.postureMatched)
            .put("breathing_shallow", com.pulsepointlabs.sarahmonitor.core.MonitorHub.response.value.breathShallow)
            .put("breath_held", com.pulsepointlabs.sarahmonitor.core.MonitorHub.response.value.breathHold)
            .put("recent_lines", JSONArray(recent.toList()))
        sessionContext(ctx)
        // Her personality settings (voice, how she addresses him) on top of the stress rules.
        val system = SYSTEM_PROMPT + com.pulsepointlabs.sarahmonitor.response.SarahPersonality.voiceBlock().let { if (it.isBlank()) "" else "\n\n$it" }
        val builder = MessageCreateParams.builder()
            .model(model.id)
            .maxTokens(1_000L)
            .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
            .systemOfBetaTextBlockParams(listOf(BetaTextBlockParam.builder().text(system).cacheControl(BetaCacheControlEphemeral.builder().build()).build()))
            .addUserMessage(ctx.toString())
        if (model != CoachModel.Haiku) builder.addBeta("server-side-fallback-2026-07-01").fallbacksDefault()
        val response = client(key).beta().messages().create(builder.build())
        val stop = response.stopReason().orElse(null)
        if (stop == BetaStopReason.REFUSAL || stop == BetaStopReason.MAX_TOKENS) return null
        val text = response.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString(" ").trim().trim('"', '\'')
        return text.takeIf { it.isNotBlank() && it.split(Regex("\\s+")).size <= 40 }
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
        ctx.put("recent_conversation", JSONArray().apply {
            com.pulsepointlabs.sarahmonitor.response.SarahMemory.recent(12).forEach { l ->
                put(JSONObject().put("minutes_ago", ((now - l.t) / 6_000L) / 10.0).put(if (l.who == "sarah") "sarah" else "ben", l.text))
            }
        })
    }
}
