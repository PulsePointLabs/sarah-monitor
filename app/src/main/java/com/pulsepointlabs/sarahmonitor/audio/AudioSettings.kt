package com.pulsepointlabs.sarahmonitor.audio

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** How an alert is delivered. */
enum class AlertMode(val label: String, val tone: Boolean, val voice: Boolean) {
    Off("Off", false, false),
    Tone("Tone", true, false),
    Voice("Voice", false, true),
    Both("Tone + voice", true, true)
}

/** Live alerts. Rules match the session auto-flags, so what you hear live is what review shows afterwards. */
enum class AlertKind(val label: String, val detail: String, val defaultMode: AlertMode, val cooldownMs: Long) {
    HighHr("High heart rate", "15 s average above the limit for 30 s", AlertMode.Voice, 10 * 60_000L),
    // 0.78.2: 10 minutes between (it was 3): hovering near the target it repeated every few minutes.
    LowHr("Low heart rate", "15 s average below the limit for 30 s", AlertMode.Voice, 10 * 60_000L),
    HrSurge("Heart-rate surge", "Up 25+ bpm within a minute", AlertMode.Voice, 2 * 60_000L),
    HrDrop("Fast heart-rate drop", "Down 15+ bpm within a minute to under this session's rest (a vagal response)", AlertMode.Voice, 3 * 60_000L),
    HrShift("Sustained HR change", "Last 45 s held 12+ bpm away from the 2 minutes before (SarahVS)", AlertMode.Both, 10 * 60_000L),
    HrvDrop("HRV drop", "RMSSD at or below 60% of this session's median for a minute", AlertMode.Off, 10 * 60_000L),
    HighLoad("High load", "Load 58+ for a minute (82+ is high)", AlertMode.Voice, 10 * 60_000L),
    IrregularBeat("Extra beats (PACs, PVCs, runs)", "Names each one from the ECG shape and the pause after it; runs, couplets and bigeminy always come through. Quiet while the strap shifts or is off your skin.", AlertMode.Off, 5 * 60_000L),
    LongHold("Long pelvic hold", "A hold reaches the set length", AlertMode.Off, 60_000L),
    StrongContraction("Strong contraction", "Peak at least twice this session's typical (min 22 mmHg)", AlertMode.Off, 60_000L),
    ContractionBurst("Contraction burst", "4+ quick contractions, each within 3 s of the last", AlertMode.Off, 2 * 60_000L),
    SignalLost("Sensor signal lost", "H10 contact or data gone for 10 s, or a sensor disconnects", AlertMode.Both, 2 * 60_000L),
    HighBp("High blood pressure", "New reading at 140/90 or above", AlertMode.Voice, 0L),
    LowBp("Low blood pressure", "New reading under 90 systolic", AlertMode.Voice, 0L),
    Glucose("Glucose out of range", "New reading below 70 or above 180 mg/dL", AlertMode.Voice, 0L),
    // 0.79.0: Sarah's stress voice joins the same list, set up the same way (tone, voice, vibrate, the one media rule).
    StressCheckIn("Stress check-ins", "When stress rises or eases by the set amount, Sarah says so, with the number", AlertMode.Voice, 0L),
    Relaxation("Relaxation coaching", "A calm, personal cue from Sarah when stress climbs or stays high", AlertMode.Voice, 0L);

    /** Sarah's stress voice rather than a reading crossing a line (its on/off lives with the stress voice). */
    val stress: Boolean get() = this == StressCheckIn || this == Relaxation
}

/**
 * What a video or music does while Sarah talks: the one rule for everything she says (alerts, stress, relaxation,
 * replies). Enum names are stored in prefs.
 */
enum class VoiceOverOthers(val label: String, val detail: String) {
    Pause("Pause, then resume", "The video or music pauses while she talks and picks back up when she's done"),
    Lower("Keep playing", "The video or music keeps going, turned down under her voice")
}

enum class VoiceEngine(val label: String) {
    Sarah("Sarah · OpenAI HD Crisp"),
    Android("Android voice (offline)")
}

/**
 * Sound settings: the heartbeat beep, alert tones and Sarah's voice. Saved in preferences and published as flows
 * so the audio engine and the Settings page always agree.
 */
object AudioSettings {
    private const val PREFS = "sarahmonitor_audio"
    private var prefs: SharedPreferences? = null

    // Heartbeat beep
    val beepEnabled = MutableStateFlow(false)
    val beepSound = MutableStateFlow(BeatSound.Classic)
    /** Slider position, 0 to 1 (SoundLevels.gain turns it into playback volume). */
    val beepVolume = MutableStateFlow(0.8f)
    val beepPitch = MutableStateFlow(0)
    /** Pitch rises and falls with heart rate (sounds that allow it). */
    val beepFollowsHr = MutableStateFlow(true)
    val beepEveryN = MutableStateFlow(1)
    val followRhythm = MutableStateFlow(true)
    val beepOnlyRecording = MutableStateFlow(true)
    val muteOnContactLoss = MutableStateFlow(true)
    val beepOverOtherAudio = MutableStateFlow(false)

    // Alerts
    val alertsEnabled = MutableStateFlow(true)
    val alertsOnlyRecording = MutableStateFlow(true)
    val alertTone = MutableStateFlow(AlertTone.Soft)
    /** Slider position, 0 to 1, for alert tones and the listening cues. */
    val alertVolume = MutableStateFlow(0.9f)
    val voiceEngine = MutableStateFlow(VoiceEngine.Sarah)
    /** Sarah's voice level, 0–2 (above 1 is a loudness boost). Separate from the alert tones. */
    val voiceVolume = MutableStateFlow(1.3f)
    val voiceOverOthers = MutableStateFlow(VoiceOverOthers.Lower)
    private val _modes = MutableStateFlow(AlertKind.entries.associateWith { it.defaultMode })
    val modes: StateFlow<Map<AlertKind, AlertMode>> = _modes
    private val _vibrate = MutableStateFlow<Set<AlertKind>>(emptySet())
    val vibrate: StateFlow<Set<AlertKind>> = _vibrate
    /** 0 = automatic (session median + 25, at least 100 — same as the auto-flags). */
    val highHrLimit = MutableStateFlow(0)
    val lowHrLimit = MutableStateFlow(45)
    val longHoldSeconds = MutableStateFlow(10)

    @Synchronized
    fun load(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        beepEnabled.value = p.getBoolean("beep", false)
        beepSound.value = enumOr(p.getString("sound", null), BeatSound.Classic)
        // 0.48.0: volume is a slider position on a curve that sounds even (SoundLevels). An older setting is moved
        // over once so the sound he'd picked stays exactly as loud as he had it.
        beepVolume.value = if (p.contains("volume_pos")) p.getFloat("volume_pos", 0.8f) else (if (!p.contains("volume")) 0.8f else runCatching {
            val (pcm, rate) = SoundSource.beat(context, beepSound.value)!!
            SoundLevels.migrated(p.getFloat("volume", 0.8f), Loudness.level(pcm, rate), SoundLevels.BEATS_DB)
        }.getOrDefault(0.8f)).also { p.edit().putFloat("volume_pos", it).apply() }
        beepPitch.value = p.getInt("pitch", 0)
        beepFollowsHr.value = p.getBoolean("follow_hr", true)
        beepEveryN.value = p.getInt("every", 1)
        followRhythm.value = p.getBoolean("rhythm", true)
        beepOnlyRecording.value = p.getBoolean("beep_rec", true)
        // 0.75: always on (no switch): a beep with no strap reading is noise.
        muteOnContactLoss.value = true
        beepOverOtherAudio.value = p.getBoolean("over_audio", false)
        alertsEnabled.value = p.getBoolean("alerts", true)
        alertsOnlyRecording.value = p.getBoolean("alerts_rec", true)
        // 0.79.0, once: the stress voice had its own "only while recording"; now one switch covers every alert. It
        // starts off if either was off, so nothing he heard outside recordings goes quiet.
        if (!p.getBoolean("only_rec_unified_v1", false)) {
            val stressOnly = context.applicationContext.getSharedPreferences("sarahmonitor_stress_voice", Context.MODE_PRIVATE).getBoolean("only_rec", false)
            alertsOnlyRecording.value = alertsOnlyRecording.value && stressOnly
            p.edit().putBoolean("alerts_rec", alertsOnlyRecording.value).putBoolean("only_rec_unified_v1", true).apply()
        }
        alertTone.value = enumOr(p.getString("tone", null), AlertTone.Soft)
        alertVolume.value = if (p.contains("alert_volume_pos")) p.getFloat("alert_volume_pos", 0.9f) else (if (!p.contains("alert_volume")) 0.9f else runCatching {
            val (pcm, rate) = SoundSource.tone(context, alertTone.value)!!
            SoundLevels.migrated(p.getFloat("alert_volume", 0.9f), Loudness.level(pcm, rate), SoundLevels.ALERTS_DB)
        }.getOrDefault(0.9f)).also { p.edit().putFloat("alert_volume_pos", it).apply() }
        voiceEngine.value = enumOr(p.getString("voice", null), VoiceEngine.Sarah)
        voiceVolume.value = p.getFloat("voice_volume", 1.3f)
        voiceOverOthers.value = enumOr(p.getString("voice_over", null), VoiceOverOthers.Lower)
        // 0.79.0, once: until now alerts and her replies always paused media whatever this said, and only stress lines
        // followed it. Now everything follows it, so it starts at what most of her lines already did: pause, then resume.
        if (!p.getBoolean("media_rule_v1", false)) {
            voiceOverOthers.value = VoiceOverOthers.Pause
            p.edit().putString("voice_over", VoiceOverOthers.Pause.name).putBoolean("media_rule_v1", true).apply()
        }
        _modes.value = AlertKind.entries.associateWith { enumOr(p.getString("mode_${it.name}", null), it.defaultMode) }
        // 0.76.3: a tone with nothing after it told him nothing (strap contact lost was a bare beep). Every alert that
        // had a tone only now says what it's for too, once; he can still set Tone only again on the Sound page.
        if (!p.getBoolean("tone_speaks_v1", false)) {
            val e = p.edit()
            _modes.value = _modes.value.mapValues { (k, m) -> if (m == AlertMode.Tone) AlertMode.Both.also { e.putString("mode_${k.name}", it.name) } else m }
            e.putBoolean("tone_speaks_v1", true).apply()
        }
        _vibrate.value = AlertKind.entries.filter { p.getBoolean("vib_${it.name}", false) }.toSet()
        highHrLimit.value = p.getInt("high_hr", 0)
        lowHrLimit.value = p.getInt("low_hr", 45)
        longHoldSeconds.value = p.getInt("long_hold", 10)
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, fallback: E): E =
        runCatching { enumValueOf<E>(name!!) }.getOrDefault(fallback)

    private fun edit(block: SharedPreferences.Editor.() -> Unit) { prefs?.edit()?.apply(block)?.apply() }

    fun setBeepEnabled(v: Boolean) { beepEnabled.value = v; edit { putBoolean("beep", v) } }
    fun setBeepSound(v: BeatSound) { beepSound.value = v; edit { putString("sound", v.name) } }
    fun setBeepVolume(v: Float) { beepVolume.value = v.coerceIn(0f, 1f); edit { putFloat("volume_pos", beepVolume.value) } }
    fun setBeepPitch(v: Int) { beepPitch.value = v.coerceIn(-6, 6); edit { putInt("pitch", beepPitch.value) } }
    fun setBeepFollowsHr(v: Boolean) { beepFollowsHr.value = v; edit { putBoolean("follow_hr", v) } }
    fun setBeepEveryN(v: Int) { beepEveryN.value = v; edit { putInt("every", v) } }
    fun setFollowRhythm(v: Boolean) { followRhythm.value = v; edit { putBoolean("rhythm", v) } }
    fun setBeepOnlyRecording(v: Boolean) { beepOnlyRecording.value = v; edit { putBoolean("beep_rec", v) } }
    fun setMuteOnContactLoss(v: Boolean) { muteOnContactLoss.value = v; edit { putBoolean("mute_contact", v) } }
    fun setBeepOverOtherAudio(v: Boolean) { beepOverOtherAudio.value = v; edit { putBoolean("over_audio", v) } }
    fun setAlertsEnabled(v: Boolean) { alertsEnabled.value = v; edit { putBoolean("alerts", v) } }
    fun setAlertsOnlyRecording(v: Boolean) { alertsOnlyRecording.value = v; edit { putBoolean("alerts_rec", v) } }
    fun setAlertTone(v: AlertTone) { alertTone.value = v; edit { putString("tone", v.name) } }
    fun setAlertVolume(v: Float) { alertVolume.value = v.coerceIn(0f, 1f); edit { putFloat("alert_volume_pos", alertVolume.value) } }
    fun setVoiceEngine(v: VoiceEngine) { voiceEngine.value = v; edit { putString("voice", v.name) } }
    fun setVoiceVolume(v: Float) { voiceVolume.value = v.coerceIn(0.1f, 2f); edit { putFloat("voice_volume", voiceVolume.value) } }
    fun setVoiceOverOthers(v: VoiceOverOthers) { voiceOverOthers.value = v; edit { putString("voice_over", v.name) } }
    fun setMode(kind: AlertKind, mode: AlertMode) { _modes.value = _modes.value + (kind to mode); edit { putString("mode_${kind.name}", mode.name) } }
    fun setVibrate(kind: AlertKind, on: Boolean) {
        _vibrate.value = if (on) _vibrate.value + kind else _vibrate.value - kind
        edit { putBoolean("vib_${kind.name}", on) }
    }
    fun setHighHrLimit(v: Int) { highHrLimit.value = v; edit { putInt("high_hr", v) } }
    fun setLowHrLimit(v: Int) { lowHrLimit.value = v; edit { putInt("low_hr", v) } }
    fun setLongHoldSeconds(v: Int) { longHoldSeconds.value = v; edit { putInt("long_hold", v) } }

    /** How [kind] is delivered right now. Stress check-ins and relaxation are Off while their switch is off. */
    fun mode(kind: AlertKind): AlertMode {
        val m = _modes.value[kind] ?: kind.defaultMode
        if (!kind.stress) return m
        val on = if (kind == AlertKind.StressCheckIn) com.pulsepointlabs.sarahmonitor.core.StressVoiceSettings.announce.value
        else com.pulsepointlabs.sarahmonitor.core.StressVoiceSettings.relax.value
        return if (!on) AlertMode.Off else if (m == AlertMode.Off) AlertMode.Voice else m
    }

    /** Picking a delivery for [kind]: for the stress voice, Off turns its switch off and anything else turns it on. */
    fun choose(kind: AlertKind, mode: AlertMode) {
        if (kind.stress) {
            val on = mode != AlertMode.Off
            if (kind == AlertKind.StressCheckIn) com.pulsepointlabs.sarahmonitor.core.StressVoiceSettings.setAnnounce(on)
            else com.pulsepointlabs.sarahmonitor.core.StressVoiceSettings.setRelax(on)
            if (on) setMode(kind, mode)
        } else setMode(kind, mode)
    }

    /** The one rule: media pauses while she talks (true) or keeps playing under her (false). */
    fun pausesMedia(): Boolean = voiceOverOthers.value == VoiceOverOthers.Pause
}
