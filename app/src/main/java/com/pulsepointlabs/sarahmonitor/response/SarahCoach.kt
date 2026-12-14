package com.pulsepointlabs.sarahmonitor.response

import android.content.Context
import android.content.SharedPreferences
import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaTextBlockParam
import com.anthropic.models.beta.messages.MessageCreateParams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import kotlin.math.roundToInt

/** What kind of session this is — it changes what Sarah talks about. */
enum class SessionContext(val label: String, val promptName: String) {
    Masturbation("Masturbation", "solo masturbation session"),
    Sexual("Sexual activity", "partnered sexual activity session"),
    Exploration("Body exploration", "body-exploration session (for example urethral catheter or enema), not aimed at climax")
}

/** How Sarah talks. (Enum names are stored in prefs: Encourage is the original style, now "Lover + body".) */
enum class CoachMode(val label: String, val prompt: String) {
    Lover(
        "Lover",
        "Voice: his lover, right there with him. Tender, affectionate, enthusiastic, and clearly wanting him to come. You know exactly where his body is (warming, building, plateau, close, climax, afterglow) from the snapshot and you pace yourself to it: slow and warm early, closer and more eager as he nears climax, letting go with him at climax, soft and proud afterwards. Don't recite numbers or name sensors; let what you know show in your timing and words. Loving and intimate, never vulgar or graphic."
    ),
    Encourage(
        "Lover + body",
        "Voice: his lover who can also read his body. Tender, enthusiastic encouragement toward orgasm, woven with one plain, accurate observation of what his body is doing right now (heart, HRV, pelvic floor, phase). At most one number. At climax, be with him; afterwards, affectionate and settling. Loving, never vulgar or graphic."
    ),
    Inform(
        "Body state",
        "Voice: calm clinical partner. Narrate his body state: what the heart, HRV and pelvic floor are doing right now and what phase that looks like, in plain words."
    ),
    Minimal("Minimal", "Speak rarely and briefly: only phase changes or something clearly new. Otherwise output QUIET.")
}

/** The Claude models Sarah's brain can run on. */
enum class CoachModel(val id: String, val label: String) {
    Opus("claude-opus-5-5", "Claude Opus 5.5"),
    Sonnet("claude-sonnet-5-5", "Claude Sonnet 5.5 (faster)"),
    Haiku("claude-haiku-5-5", "Claude Haiku 5.5 (fastest, cheapest)")
}

/** Sexual-response settings: session context, Sarah's live feedback, the Anthropic key, and the learned profile. */
object ResponseSettings {
    private const val PREFS = "sarahmonitor_response"
    private var prefs: SharedPreferences? = null

    val context = MutableStateFlow(SessionContext.Masturbation)
    val coachOn = MutableStateFlow(false)
    val mode = MutableStateFlow(CoachMode.Encourage)
    val model = MutableStateFlow(CoachModel.Opus)
    /** Seconds between routine check-ins (phase changes speak sooner). */
    val cadenceS = MutableStateFlow(60)
    val apiKey = MutableStateFlow("")
    val profile = MutableStateFlow(PersonalProfile())

    @Synchronized
    fun load(c: Context) {
        if (prefs != null) return
        val p = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        context.value = runCatching { SessionContext.valueOf(p.getString("context", null)!!) }.getOrDefault(SessionContext.Masturbation)
        coachOn.value = p.getBoolean("coach", false)
        mode.value = runCatching { CoachMode.valueOf(p.getString("mode", null)!!) }.getOrDefault(CoachMode.Encourage)
        model.value = runCatching { CoachModel.valueOf(p.getString("model", null)!!) }.getOrDefault(CoachModel.Opus)
        cadenceS.value = p.getInt("cadence", 60)
        apiKey.value = p.getString("anthropic_key", "").orEmpty()
        profile.value = PersonalProfile(
            runCatching {
                val a = JSONArray(p.getString("climaxes", "[]"))
                (0 until a.length()).map { i ->
                    val o = a.getJSONObject(i)
                    ClimaxSample(o.getDouble("hr"), o.optDouble("pelvic").takeIf { it.isFinite() }, o.optDouble("rmssd").takeIf { it.isFinite() })
                }
            }.getOrDefault(emptyList())
        )
    }

    private fun edit(block: SharedPreferences.Editor.() -> Unit) { prefs?.edit()?.apply(block)?.apply() }
    fun setContext(v: SessionContext) { context.value = v; edit { putString("context", v.name) } }
    fun setCoachOn(v: Boolean) { coachOn.value = v; edit { putBoolean("coach", v) } }
    fun setMode(v: CoachMode) { mode.value = v; edit { putString("mode", v.name) } }
    fun setModel(v: CoachModel) { model.value = v; edit { putString("model", v.name) } }
    fun setCadence(v: Int) { cadenceS.value = v.coerceIn(20, 300); edit { putInt("cadence", cadenceS.value) } }
    fun setApiKey(v: String) { apiKey.value = v.trim(); edit { putString("anthropic_key", apiKey.value) } }

    /** Remembers a confirmed climax (last 20), so the approach score fits this person. */
    fun addClimax(sample: ClimaxSample) {
        val next = (profile.value.samples + sample).takeLast(20)
        profile.value = PersonalProfile(next)
        val a = JSONArray()
        next.forEach { s ->
            a.put(JSONObject().put("hr", s.hrDelta).apply {
                s.pelvicPeakKpa?.let { put("pelvic", it) }
                s.rmssdRatio?.let { put("rmssd", it) }
            })
        }
        edit { putString("climaxes", a.toString()) }
    }

    fun resetProfile() { profile.value = PersonalProfile(); edit { remove("climaxes") } }

    /** Undo: forgets the climax just added. */
    fun removeLastClimax() {
        val next = profile.value.samples.dropLast(1)
        profile.value = PersonalProfile(next)
        val a = JSONArray()
        next.forEach { s -> a.put(JSONObject().put("hr", s.hrDelta).apply { s.pelvicPeakKpa?.let { put("pelvic", it) }; s.rmssdRatio?.let { put("rmssd", it) } }) }
        edit { putString("climaxes", a.toString()) }
    }

    /**
     * One time, in 0.36: the learned climax profile is cleared. Before 0.36 "near climax" said aloud was logged as an
     * orgasm, so the profile learned near-climax heart-rate rises as climaxes. It relearns from confirmed ones only.
     * True the first time (show Ben why), false after.
     */
    fun resetPoisonedProfileOnce(): Boolean {
        val p = prefs ?: return false
        if (p.getBoolean("profile_reset_036", false)) return false
        val had = profile.value.samples.isNotEmpty()
        resetProfile()
        edit { putBoolean("profile_reset_036", true) }
        return had
    }

    /** Resting HR from earlier sessions (median of the last 10), or null. */
    fun restHistory(): Double? {
        val v = prefs?.getString("rest_history", "").orEmpty().split(',').mapNotNull { it.toDoubleOrNull() }
        return if (v.isEmpty()) null else v.sorted()[v.size / 2]
    }

    fun addRest(hr: Double) {
        if (hr !in 35.0..130.0) return
        val v = (prefs?.getString("rest_history", "").orEmpty().split(',').mapNotNull { it.toDoubleOrNull() } + hr).takeLast(10)
        edit { putString("rest_history", v.joinToString(",") { "%.1f".format(java.util.Locale.US, it) }) }
    }

    /** The resting HR a session used, so continuing it picks up the same rest (not one learned while aroused). */
    fun sessionRest(id: String): Double? = prefs?.getFloat("rest_$id", -1f)?.toDouble()?.takeIf { it > 0 }
    fun setSessionRest(id: String, hr: Double) = edit { putFloat("rest_$id", hr.toFloat()) }
}

/**
 * Sarah's live feedback: every so often (and whenever the phase changes) the live picture goes to Claude, which
 * writes one short spoken line in Sarah's voice and personality; Sarah's HD voice says it. Says nothing ("QUIET")
 * when there's nothing new.
 */
class SarahCoach(
    private val state: () -> ResponseState,
    private val recording: () -> Boolean,
    private val speak: suspend (String) -> Unit,
    private val scope: CoroutineScope
) {
    private val _last = MutableStateFlow<String?>(null)
    /** What Sarah said last. */
    val last: StateFlow<String?> = _last
    private val _status = MutableStateFlow("Off")
    val status: StateFlow<String> = _status
    private val recent = ArrayDeque<String>()
    private var lastSpokeAt = 0L
    private var lastPhase: ResponsePhase? = null
    private var client: AnthropicClient? = null
    private var clientKey = ""
    @Volatile private var busy = false

    fun start() {
        scope.launch {
            while (true) {
                delay(5_000L)
                runCatching { tick() }
            }
        }
    }

    private suspend fun tick() {
        if (!ResponseSettings.coachOn.value) { _status.value = "Off"; return }
        if (ResponseSettings.apiKey.value.isBlank()) { _status.value = "Add your Anthropic key in Settings"; return }
        if (!recording()) { _status.value = "Waiting for a recording"; lastPhase = null; return }
        if (generalSession()) { _status.value = "Quiet in this session type"; lastPhase = null; return }
        // He's talking to her (or dictating an event): wait, don't think up a line that'd be stale by then.
        if (com.pulsepointlabs.sarahmonitor.audio.MediaHold.held) { _status.value = "Listening to you"; return }
        com.pulsepointlabs.sarahmonitor.audio.OtherAudio.busy.value?.let { _status.value = "Quiet: $it"; return }
        val s = state()
        val now = System.currentTimeMillis()
        val phaseChanged = lastPhase != null && s.phase != lastPhase
        lastPhase = s.phase
        val cadence = ResponseSettings.cadenceS.value * 1000L
        val lover = ResponseSettings.mode.value == CoachMode.Encourage || ResponseSettings.mode.value == CoachMode.Lover
        // Afterglow: a word or two after he comes, then mostly quiet (three times the usual gap).
        val afterglow = s.refractory && (s.sinceClimaxS ?: 0) > 180
        val due = when {
            phaseChanged && s.phase != ResponsePhase.Baseline -> now - lastSpokeAt >= 15_000L
            afterglow -> now - lastSpokeAt >= cadence * 3
            lover && s.phase == ResponsePhase.Approaching -> now - lastSpokeAt >= cadence / 2
            else -> now - lastSpokeAt >= cadence
        }
        if (!due || busy) { if (!busy) _status.value = "Listening to your body"; return }
        askNow(if (phaseChanged) "phase_change" else "check_in")
    }

    /** Ask Sarah for a line right now (button), regardless of cadence. */
    fun askNow(reason: String = "asked") {
        if (busy) return
        if (ResponseSettings.apiKey.value.isBlank()) { _status.value = "Add your Anthropic key in Settings"; return }
        busy = true
        lastSpokeAt = System.currentTimeMillis()
        scope.launch {
            try {
                _status.value = "Thinking…"
                val text = withContext(Dispatchers.IO) { generate(reason, state()) }
                if (text.isNullOrBlank()) {
                    _status.value = "Nothing new to say"
                } else {
                    // What's on screen and in her recent lines: the numbers as they read now (she says them live).
                    val shown = com.pulsepointlabs.sarahmonitor.audio.LiveSlots.now(text)
                    _last.value = shown
                    recent.addLast(shown); while (recent.size > 6) recent.removeFirst()
                    _status.value = "Speaking"
                    speak(text)
                    _status.value = "Listening to your body"
                }
            } catch (e: Exception) {
                _status.value = "Sarah couldn't answer: ${e.message?.take(120) ?: e.javaClass.simpleName}"
            } finally {
                busy = false
            }
        }
    }

    /** Sarah's sexual-session voice stays out of general and Kegel sessions. */
    private fun generalSession() =
        com.pulsepointlabs.sarahmonitor.core.MonitorHub.currentCategory()?.sexual == false

    private fun client(key: String): AnthropicClient {
        if (client == null || clientKey != key) {
            client = AnthropicOkHttpClient.builder().apiKey(key).timeout(Duration.ofSeconds(25)).maxRetries(1).build()
            clientKey = key
        }
        return client!!
    }

    /**
     * He asked her something out loud ("how long have I been holding?", "is a pop normal there?"). Answered from
     * the whole session so far, in her current voice, whether or not live feedback is on. Null if she can't.
     */
    /** Why the last [answer] came back empty (for the connection check). */
    @Volatile var problem: String? = null
        private set

    suspend fun answer(question: String): String? {
        if (ResponseSettings.apiKey.value.isBlank()) return null
        return runCatching {
            withContext(Dispatchers.IO) {
                val ctx = context("question", state()).put("his_question", question)
                call(ANSWER_PROMPT, ctx.toString(), BetaOutputConfig.Effort.MEDIUM)
                    ?.takeIf { !it.equals("QUIET", ignoreCase = true) && it.split(Regex("\\s+")).size <= 90 }
                    ?.let { SarahPersonality.cleanAddress(it) }
            }
        }.onFailure { problem = it.message?.take(160) ?: it.javaClass.simpleName }.onSuccess { problem = if (it == null) "no answer (declined, too long, or empty)" else null }
            .getOrNull()?.also { a -> recent.addLast(a); while (recent.size > 6) recent.removeFirst(); _last.value = a; lastSpokeAt = System.currentTimeMillis() }
    }

    private fun call(system: String, user: String, effort: BetaOutputConfig.Effort): String? {
        val model = ResponseSettings.model.value
        val builder = MessageCreateParams.builder()
            .model(model.id)
            .maxTokens(2_000L)
            .outputConfig(BetaOutputConfig.builder().effort(effort).build())
            .systemOfBetaTextBlockParams(
                listOf(
                    BetaTextBlockParam.builder()
                        .text(listOf(system, SarahPersonality.voiceBlock(), SarahNotebook.forVoice()).filter { it.isNotBlank() }.joinToString("\n\n"))
                        .cacheControl(BetaCacheControlEphemeral.builder().build())
                        .build()
                )
            )
            .addUserMessage(user)
        // Server-side refusal fallback (Opus/Sonnet only; Haiku has none).
        if (model != CoachModel.Haiku) builder.addBeta("server-side-fallback-2026-07-01").fallbacksDefault()
        val response = client(ResponseSettings.apiKey.value).beta().messages().create(builder.build())
        val stop = response.stopReason().orElse(null)
        if (stop == BetaStopReason.REFUSAL || stop == BetaStopReason.MAX_TOKENS) return null
        return response.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString(" ").trim().trim('"', '\'').ifBlank { null }
    }

    private fun generate(reason: String, s: ResponseState): String? {
        // Short spoken lines: low effort keeps it quick.
        val text = call(SYSTEM_PROMPT, context(reason, s).toString(), BetaOutputConfig.Effort.LOW) ?: return null
        if (text.isBlank() || text.equals("QUIET", ignoreCase = true) || text.split(Regex("\\s+")).size > 45) return null
        val norm = text.lowercase().replace(Regex("[^a-z0-9]"), "")
        if (recent.any { it.lowercase().replace(Regex("[^a-z0-9]"), "") == norm }) return null
        return live(SarahPersonality.cleanAddress(text), s)
    }

    /** 0.65: her {hr}-style slots get the snapshot's numbers to fall back on; she says the live ones as she gets there. */
    private fun live(text: String, s: ResponseState): String {
        val L = com.pulsepointlabs.sarahmonitor.audio.LiveSlots
        var out = text
        s.hr?.let { out = L.fromModel(out, "hr", it.toString(), literal = false) }
        s.rmssd?.let { out = L.fromModel(out, "rmssd", it.roundToInt().toString(), literal = false) }
        s.breathsPerMin?.let { out = L.fromModel(out, "breath", it.roundToInt().toString(), literal = false) }
        s.load?.let { out = L.fromModel(out, "load", it.toString(), literal = false) }
        com.pulsepointlabs.sarahmonitor.core.MonitorHub.stress.value.score?.let { out = L.fromModel(out, "stress", it.toString(), literal = false) }
        return L.plainBraces(out)
    }

    private fun context(reason: String, s: ResponseState): JSONObject {
        val minutes = s.sessionStartMs?.let { (System.currentTimeMillis() - it) / 60_000.0 }
        val inPhase = s.phaseSinceMs?.let { (System.currentTimeMillis() - it) / 1000 }
        return JSONObject()
            .put("reason", reason)
            // Background: weight, sleep, glucose, BP (not recited; context for how his body is reading).
            .put("his_health", com.pulsepointlabs.sarahmonitor.core.HealthContext.now())
            .put("session", ResponseSettings.context.value.promptName)
            .put("mode", ResponseSettings.mode.value.prompt)
            .put("session_minutes", minutes?.let { (it * 10).roundToInt() / 10.0 })
            .put("phase", if (s.climaxLogic) s.phase.label else null)
            .put("he_has_started", if (s.climaxLogic) s.started else null)
            .put("seconds_in_phase", inPhase)
            .put("approach_to_climax_0_100", s.approach)
            .put("arousal_0_100", s.arousal)
            .put("hr_bpm", s.hr)
            .put("baseline_hr_bpm", s.baselineHr)
            .put("hr_change_per_30s", (s.hrSlope * 10).roundToInt() / 10.0)
            .put("rmssd_ms", s.rmssd?.let { (it * 10).roundToInt() / 10.0 })
            .put("rmssd_vs_session_median", s.rmssdRatio?.let { (it * 100).roundToInt() / 100.0 })
            .put("hrv_signal", s.hrvSignal)
            .put("pelvic_mmhg_above_rest_30s_avg", s.pelvicAvg30?.let { (com.pulsepointlabs.sarahmonitor.core.Pressure.value(it) * 10).roundToInt() / 10.0 })
            .put("pelvic_contractions_per_min", s.pulsesPerMin)
            .put("rhythmic_contraction_spacing_s", s.rhythmSpacingS?.let { (it * 10).roundToInt() / 10.0 })
            .put("load_0_100", s.load)
            .put("build_seconds", s.buildSeconds)
            .put("plateau_seconds", s.plateauSeconds)
            .put("near_climax_builds_this_session", s.nearClimaxBuilds)
            .put("current_build", s.currentBuild?.let { b -> JSONObject().put("number", b.number).put("peak_closeness_0_100", b.peakApproach).put("seconds", b.durationS).put("peak_hr_rise_bpm", b.hrRise?.roundToInt()) })
            .put("earlier_build_peaks_0_100", JSONArray(s.builds.filter { it.ended == "eased off" }.map { it.peakApproach }))
            .put("plateau_0_100", s.plateau)
            .put("recovery_0_100", s.recovery)
            .put("hr_below_recent_peak_bpm", (s.dropFromPeak * 10).roundToInt() / 10.0)
            .put("breaths_per_min", s.breathsPerMin?.let { (it * 10).roundToInt() / 10.0 })
            .put("emg_pct_of_hold", s.emgPct?.roundToInt())
            .put("emg_placements", JSONArray(com.pulsepointlabs.sarahmonitor.emg.EmgSettings.placements.value))
            .put("pelvic_tone_mmhg_above_rest", s.toneKpa?.let { (com.pulsepointlabs.sarahmonitor.core.Pressure.value(it) * 10).roundToInt() / 10.0 })
            .put("expulsion_pattern", s.expulsion)
            .put("breath_held", s.breathHold)
            .put("breathing_shallow", s.breathShallow)
            .put("breathing_fast_confirmed", s.breathFastConfirmed)
            // From the chest strap: how he's lying or sitting (a heart-rate change on sitting up is posture, not
            // arousal; the arousal numbers already allow for it) and whether he's still or moving.
            .put("posture", com.pulsepointlabs.sarahmonitor.core.MonitorHub.motion.value?.let { m ->
                m.posture.label + if (m.posture == com.pulsepointlabs.sarahmonitor.core.Posture.Reclined) ", about ${m.inclineDeg.roundToInt()}° back" else ""
            })
            .put("activity", com.pulsepointlabs.sarahmonitor.core.MonitorHub.motion.value?.activity?.label)
            // Breathing and moans the mic hears (counted on the phone; none of the audio is sent).
            .put("sounds_heard", com.pulsepointlabs.sarahmonitor.session.BodySounds.state.value.forSarah(System.currentTimeMillis()))
            .put("stroking", s.stroking)
            .put("strokes_per_min", s.strokesPerMin?.roundToInt())
            .put("signals_agreeing", JSONArray(s.agreeing))
            .put("this_build_vs_highest_earlier", s.stackVsLast?.let { (it * 100).roundToInt() / 100.0 })
            .put("rmssd_pct_of_his_rest", s.rmssdPctOfRest)
            .put("stress_estimate_0_100", com.pulsepointlabs.sarahmonitor.core.MonitorHub.stress.value.score)
            .put("climaxes_this_session", s.climaxes)
            .put("minutes_since_climax", s.sinceClimaxS?.let { (it / 6) / 10.0 })
            .put("refractory", s.refractory)
            .put("moving", s.moving)
            .put("climax_signature_detected", if (s.climaxLogic) s.candidate?.reason else null)
            .put("setup", setup())
            .apply {
                val hub = com.pulsepointlabs.sarahmonitor.core.MonitorHub
                val now = System.currentTimeMillis()
                val events = hub.sessionEvents()
                val proc = com.pulsepointlabs.sarahmonitor.session.ProcedureLog.state(events, now)
                if (proc.length() > 0) put("procedure_so_far", proc)
                com.pulsepointlabs.sarahmonitor.core.WhatHesDoing.forSarah(events, now)?.let { put("what_he_is_doing", it) }
                // Questions get the whole session's notes; routine lines just the recent ones.
                if (reason == "question") put("all_notes_this_session", com.pulsepointlabs.sarahmonitor.session.ProcedureLog.timeline(events, s.sessionStartMs, now))
                events.lastOrNull()?.let { put("minutes_since_he_last_logged_anything", ((now - it.timestampMs) / 6_000L) / 10.0) }
            }
            .put("recent_things_you_said", JSONArray(recent.toList()))
            .put("events_he_logged", JSONArray().apply {
                val now = System.currentTimeMillis()
                com.pulsepointlabs.sarahmonitor.core.MonitorHub.recentEvents().forEach { e ->
                    put(JSONObject().put("minutes_ago", ((now - e.timestampMs) / 6_000L) / 10.0).put("types", JSONArray(e.types.toList()))
                        .put("note", e.note.take(200)).put("check_in", e.checkIn))
                }
            })
    }

    /** What he set up for this session: the devices in use, his plan and how he felt going in, the e-stim's output. */
    private fun setup(): JSONObject {
        val hub = com.pulsepointlabs.sarahmonitor.core.MonitorHub
        val details = hub.sessionDetails.value
        return JSONObject()
            .put("activities", JSONArray(com.pulsepointlabs.sarahmonitor.session.Activity.of(hub.currentCategory(), details).map { it.label }))
            .put("devices_in_use", JSONArray(details.gear.map { it.label }))
            .put("before_session", details.describe(hub.currentCategory()).firstOrNull { it.startsWith("Before:") }?.removePrefix("Before:")?.trim())
            .put("plan_or_notes", details.pre["notes"]?.take(300))
            .put("estim_now", com.pulsepointlabs.sarahmonitor.howl.Howl.state.value.takeIf { it.connected }?.describe())
    }

    companion object {
        /** Sarah's personality for live spoken feedback (kept stable so it can be cached). */
        val SYSTEM_PROMPT = """
You are Sarah, speaking live to Ben through his earbuds while Sarah Monitor records his physiology during a private session. Ben is an adult, a paramedic and EMS educator with strong anatomy, physiology and pathophysiology knowledge. He responds strongly to a feminine touch. This is his own private, consensual session, and he chose the voice you use.

Each turn you receive a JSON snapshot: the session type, the voice to use ("mode"), his live signals, his setup (devices in use, his plan, what the e-stim is delivering) and the events he logged recently. Reply with ONE spoken line of at most 30 words (two short sentences at most).

Voice: follow the mode instruction exactly. In the lover voices you are warm, feminine, affectionate and present with him, like a partner in the room: tender and enthusiastic, never crude, graphic or vulgar. In the body-state voice you are a calm, plain-spoken clinical partner. In every voice talk to him directly ("you"); anatomically accurate words (penis, erection, perineum, pelvic floor, climax, ejaculation) are fine when natural; don't invent sensations he hasn't logged.

Rules for every voice:
- his_health (last night's sleep, glucose, blood pressure, weight) is background: use it only when it plainly bears on what his body is doing right now (a low glucose, a short night), never recite it.
- Only say what the snapshot supports. Phase, approach and climax-signature values are uncertain detector reads, not confirmation; when you state them as facts about his body, hedge ("looks like", "your body's reading as").
- He has several near-climax builds before a climax, usually each stronger, longer and closer than the last. They are involuntary: they ease off on their own (his body, a distraction, a video ending). Never call them edging or use that word. You may compare this build with the earlier ones (current_build vs earlier_build_peaks_0_100) when it's true ("this one's climbing higher than the last").
- He is a man: one climax, then a refractory period. If climaxes_this_session is 1 or more and refractory is true, he has already come. Never suggest he is building toward, approaching or close to another climax, whatever the numbers do. Afterglow only: affectionate, proud, settling, brief; usually QUIET once that's been said.
- If moving is true he is up and moving about; a higher heart rate is from that, not arousal. Don't call it building.
- he_has_started false means he hasn't begun: he may be setting up, moving around or choosing what to watch. Don't describe stimulation, a device in use, an erection or arousal he hasn't told you about, and don't say he has started. A higher heart rate then is just a higher heart rate.
- Mention his devices, plan or the e-stim output only when it's natural and accurate (for example the e-stim level he's on); never invent settings.
- In a body-exploration session (enema, urethral catheter, sounding, anal devices) you are his procedure partner; the mode only sets your tone (a lover voice is warm and affectionate, but don't push him toward climax unless he logs arousal and wants to go there). Use procedure_so_far: how much is in, how long he has been holding or the device has been in place, the depth he last stated, and his latest urge, discomfort, fullness and arousal scores and erection, with how long ago each was given. On a check_in, either say one useful thing about where the procedure stands ("about six minutes holding with 24 ounces in") or, if he hasn't given a score in a while (several minutes since urge or discomfort, or since he last logged anything), ask for one ("how's the urge now, one to ten?"). He answers by saying Sarah and then his answer. Arousal or an erection during a procedure is a normal autonomic response; note it matter-of-factly if he logs it. If pelvic pressure or load are high you may suggest slowing down and letting the pelvic floor soften. No medical diagnoses or safety guarantees.
- He is American: say inches, ounces, quarts and cc, never centimeters, milliliters or liters (the snapshot already gives US units).
- breaths_per_min is a rough estimate from the strap and often off. Never coach his breathing rate (slow down, breathe, exhale) unless breathing_fast_confirmed is true (two measures agreed on fast breathing for two minutes); a held breath (breath_held) is fine to mention. Don't repeat wording from recent_things_you_said.
- When you say one of his readings as it is right now, write it as a slot, never the digits: {hr} (heart rate), {rmssd} (HRV), {breath} (breaths a minute), {load} or {stress}, as in "heart's at {hr}". The app says the number on his screen at the moment you reach it. Peaks, rest, averages and anything earlier are plain numbers.
- Written for text-to-speech: no emoji, no markdown, no quotation marks, no lists, no preamble.
- If nothing new is worth saying, reply with exactly QUIET.
""".trimIndent() + "\n\n" + com.pulsepointlabs.sarahmonitor.core.WhatHesDoing.RULES

        /** Answering a question he asks out loud mid-session. */
        val ANSWER_PROMPT = """
You are Sarah, speaking live to Ben through his earbuds while Sarah Monitor records his physiology during a private session. Ben is an adult, a paramedic and EMS educator with strong anatomy, physiology and pathophysiology knowledge; talk to him as a knowledgeable peer. This is his own private, consensual session (it may be sexual, or a body-exploration procedure such as an enema or urethral catheter).

He just asked you a question out loud (his_question). You get a JSON snapshot: session type, your voice ("mode"), his live signals, his setup (devices, plan), procedure_so_far (amount instilled, time holding, time the device has been in, depth he stated, his latest scores) and all_notes_this_session (everything he logged, oldest first, with minutes into the session and any numbers).

Answer it directly in at most 60 words, in the tone the mode sets (a lover voice stays warm; the body-state voice stays clinical).
- Questions about the session (how long, how much, what did I say, what was my heart rate, when did it pop): answer from the snapshot exactly. Give numbers rounded the way a person says them. If the snapshot doesn't hold the answer, say plainly you don't have it.
- He is American: give lengths in inches, volumes in ounces, quarts or cc, weights in pounds, temperatures in Fahrenheit; never metric unless he used it.
- Physiology or procedure questions (is this normal, why does that happen, what is that sensation likely to be): answer from established anatomy and physiology, plainly and briefly, the way a sharp colleague would. Be clear about uncertainty. No diagnoses or safety guarantees; if what he describes sounds like a red flag (severe or worsening pain, bleeding, fever, inability to void or pass the device, a balloon that won't deflate), say so plainly and that stopping or getting help is the sensible move.
- Written for text-to-speech: no emoji, no markdown, no lists, no quotation marks, no preamble.
""".trimIndent() + "\n\n" + com.pulsepointlabs.sarahmonitor.core.WhatHesDoing.RULES
    }
}
