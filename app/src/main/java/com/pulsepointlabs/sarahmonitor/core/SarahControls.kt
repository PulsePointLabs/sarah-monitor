package com.pulsepointlabs.sarahmonitor.core

import android.content.Context
import com.pulsepointlabs.sarahmonitor.audio.AlertKind
import com.pulsepointlabs.sarahmonitor.audio.AlertMode
import com.pulsepointlabs.sarahmonitor.audio.AlertTone
import com.pulsepointlabs.sarahmonitor.audio.AudioSettings
import com.pulsepointlabs.sarahmonitor.audio.BeatSound
import com.pulsepointlabs.sarahmonitor.audio.VoiceOverOthers
import com.pulsepointlabs.sarahmonitor.overlay.OverlayKind
import com.pulsepointlabs.sarahmonitor.overlay.OverlaySettings
import com.pulsepointlabs.sarahmonitor.response.CoachMode
import com.pulsepointlabs.sarahmonitor.response.ResponseSettings
import com.pulsepointlabs.sarahmonitor.session.HandsFreeSettings
import com.pulsepointlabs.sarahmonitor.session.MicRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Sarah changes the app's settings when he asks (0.46.0), the way a smart speaker runs a house: "Sarah, hide the
 * overlays", "overlays at 50 percent", "louder", "mute the alerts", "set the high heart rate alert to tone only".
 *
 * Common requests are read on the phone (instant, no key, no network). Anything else that sounds like a settings
 * request goes to the quick model with the list of settings and their current values; it answers with changes, which
 * are checked against that list before anything is touched. "Sarah, undo" puts the last change back.
 */
object SarahControls {
    enum class Kind { Toggle, Percent, Choice, Number }

    class Control(
        val id: String,
        /** How she says it ("Overlays", "Your voice volume"). */
        val label: String,
        val kind: Kind,
        val min: Int = 0,
        val max: Int = 100,
        val options: List<String> = emptyList(),
        val note: String = "",
        val get: () -> String,
        val set: (Context, String) -> Unit,
        /** The listening mic has to reopen after this one. */
        val restartsMic: Boolean = false
    )

    data class Change(val id: String, val value: String)

    /** What happened: what she says, a one-line summary for the screen, whether anything changed. */
    data class Outcome(val say: String, val summary: String, val changed: Boolean, val restartMic: Boolean = false)

    private fun onOff(b: Boolean) = if (b) "on" else "off"
    private fun pct(f: Float) = (f * 100).roundToInt().toString()

    private fun overlayId(k: OverlayKind) = "overlay_" + k.name.replace(Regex("([a-z])([A-Z])"), "$1_$2").lowercase()
    private fun alertId(k: AlertKind) = "alert_" + k.name.replace(Regex("([a-z])([A-Z])"), "$1_$2").lowercase()

    /** Every setting she can change, with how to read and set it. */
    val all: List<Control> by lazy {
        buildList {
            add(Control("overlays", "Overlays", Kind.Toggle, note = "master switch for every floating overlay on this screen; off = hide them all",
                get = { onOff(OverlaySettings.on.value && !OverlaySettings.othersHidden.value) },
                set = { c, v -> val on = v == "on"; OverlaySettings.setOn(c, on); if (on) OverlaySettings.setOthersHidden(false) }))
            add(Control("overlay_opacity", "Overlay opacity", Kind.Percent, 20, 100, note = "lower = more see-through",
                get = { pct(OverlaySettings.opacity.value) }, set = { c, v -> OverlaySettings.setOpacity(c, v.toInt() / 100f) }))
            add(Control("overlay_fade_readings", "Fading the readings too", Kind.Toggle, note = "off = only the card background fades",
                get = { onOff(OverlaySettings.fadeReadings.value) }, set = { c, v -> OverlaySettings.setFadeReadings(c, v == "on") }))
            OverlayKind.entries.forEach { k ->
                add(Control(overlayId(k), if (k == OverlayKind.MarkEvent) "The plus button" else "The ${k.label.substringBefore(" (").lowercase()} overlay", Kind.Toggle,
                    note = "whether this overlay is one of those shown",
                    // 0.71.1: "on" only when it's really on screen. The master switch was off at 1 AM Dec 14, each overlay
                    // still read "on", so "put the stress overlay back" changed nothing and she said it was showing.
                    get = { onOff(k in OverlaySettings.enabled.value && OverlaySettings.on.value && !OverlaySettings.othersHidden.value) },
                    set = { c, v -> OverlaySettings.set(c, k, v == "on"); if (v == "on") { OverlaySettings.setOn(c, true); OverlaySettings.setOthersHidden(false) } }))
            }
            add(Control("voice_volume", "My voice", Kind.Percent, 10, 200, note = "Sarah's speaking volume; above 100 is a boost",
                get = { pct(AudioSettings.voiceVolume.value) }, set = { _, v -> AudioSettings.setVoiceVolume(v.toInt() / 100f) }))
            add(Control("voice_over_others", "Other audio while I talk", Kind.Choice, options = VoiceOverOthers.entries.map { it.name },
                note = "the one rule for everything I say: Pause = pause the video or music and resume it after, Lower = keep it playing under my voice",
                get = { AudioSettings.voiceOverOthers.value.name }, set = { _, v -> AudioSettings.setVoiceOverOthers(VoiceOverOthers.valueOf(v)) }))
            add(Control("alerts", "Alerts", Kind.Toggle, note = "every live alert (heart rate, load, signal lost…)",
                get = { onOff(AudioSettings.alertsEnabled.value) }, set = { _, v -> AudioSettings.setAlertsEnabled(v == "on") }))
            add(Control("alerts_only_recording", "Alerts only while recording", Kind.Toggle,
                get = { onOff(AudioSettings.alertsOnlyRecording.value) }, set = { _, v -> AudioSettings.setAlertsOnlyRecording(v == "on") }))
            add(Control("alert_volume", "Alert volume", Kind.Percent, 0, 100,
                get = { pct(AudioSettings.alertVolume.value) }, set = { _, v -> AudioSettings.setAlertVolume(v.toInt() / 100f) }))
            add(Control("alert_tone", "The alert tone", Kind.Choice, options = AlertTone.entries.map { it.name },
                get = { AudioSettings.alertTone.value.name }, set = { _, v -> AudioSettings.setAlertTone(AlertTone.valueOf(v)) }))
            AlertKind.entries.forEach { k ->
                add(Control(alertId(k), "The ${k.label.lowercase()} alert", Kind.Choice, options = AlertMode.entries.map { it.name },
                    note = k.detail + "; Off, Tone, Voice, or Both",
                    get = { AudioSettings.mode(k).name }, set = { _, v -> AudioSettings.choose(k, AlertMode.valueOf(v)) }))
            }
            add(Control("high_hr_limit", "The high heart rate limit", Kind.Number, 0, 220, note = "bpm; 0 = automatic",
                get = { AudioSettings.highHrLimit.value.toString() }, set = { _, v -> AudioSettings.setHighHrLimit(v.toInt()) }))
            add(Control("low_hr_limit", "The low heart rate limit", Kind.Number, 30, 100, note = "bpm",
                get = { AudioSettings.lowHrLimit.value.toString() }, set = { _, v -> AudioSettings.setLowHrLimit(v.toInt()) }))
            add(Control("heartbeat_beep", "The heartbeat beep", Kind.Toggle,
                get = { onOff(AudioSettings.beepEnabled.value) }, set = { _, v -> AudioSettings.setBeepEnabled(v == "on") }))
            add(Control("beep_volume", "Beep volume", Kind.Percent, 0, 100,
                get = { pct(AudioSettings.beepVolume.value) }, set = { _, v -> AudioSettings.setBeepVolume(v.toInt() / 100f) }))
            add(Control("beep_sound", "The beep sound", Kind.Choice, options = BeatSound.entries.map { it.name },
                get = { AudioSettings.beepSound.value.name }, set = { _, v -> AudioSettings.setBeepSound(BeatSound.valueOf(v)) }))
            add(Control("beep_only_recording", "Beep only while recording", Kind.Toggle,
                get = { onOff(AudioSettings.beepOnlyRecording.value) }, set = { _, v -> AudioSettings.setBeepOnlyRecording(v == "on") }))
            add(Control("beep_over_other_audio", "Beeping over other audio", Kind.Toggle,
                get = { onOff(AudioSettings.beepOverOtherAudio.value) }, set = { _, v -> AudioSettings.setBeepOverOtherAudio(v == "on") }))
            add(Control("live_feedback", "My live feedback", Kind.Toggle, note = "Sarah's spoken check-ins during sexual sessions",
                get = { onOff(ResponseSettings.coachOn.value) }, set = { _, v -> ResponseSettings.setCoachOn(v == "on") }))
            add(Control("feedback_style", "My feedback style", Kind.Choice, options = CoachMode.entries.map { it.name },
                note = CoachMode.entries.joinToString(", ") { "${it.name} = ${it.label}" },
                get = { ResponseSettings.mode.value.name }, set = { _, v -> ResponseSettings.setMode(CoachMode.valueOf(v)) }))
            add(Control("reply_length", "My reply length", Kind.Choice, options = com.pulsepointlabs.sarahmonitor.response.SarahPersonality.Length.entries.map { it.name },
                note = "how long her replies run: " + com.pulsepointlabs.sarahmonitor.response.SarahPersonality.Length.entries.joinToString(", ") { "${it.name} = ${it.blurb.lowercase()}" },
                get = { com.pulsepointlabs.sarahmonitor.response.SarahPersonality.length.value.name },
                set = { _, v -> com.pulsepointlabs.sarahmonitor.response.SarahPersonality.setLength(com.pulsepointlabs.sarahmonitor.response.SarahPersonality.Length.valueOf(v)) }))
            add(Control("check_in_seconds", "Time between check-ins", Kind.Number, 20, 300, note = "seconds",
                get = { ResponseSettings.cadenceS.value.toString() }, set = { _, v -> ResponseSettings.setCadence(v.toInt()) }))
            add(Control("stress_announce", "Stress announcements", Kind.Toggle, note = "saying when stress rises or eases",
                get = { onOff(StressVoiceSettings.announce.value) }, set = { _, v -> StressVoiceSettings.setAnnounce(v == "on") }))
            add(Control("stress_relax", "Relaxation cues", Kind.Toggle,
                get = { onOff(StressVoiceSettings.relax.value) }, set = { _, v -> StressVoiceSettings.setRelax(v == "on") }))
            add(Control("always_listening", "Always listening", Kind.Toggle, note = "during recordings she takes notes without hearing her name",
                get = { onOff(HandsFreeSettings.alwaysListen.value) }, set = { _, v -> HandsFreeSettings.setAlwaysListen(v == "on") }))
            add(Control("listen_anytime", "Listening for my name outside recordings", Kind.Toggle,
                get = { onOff(HandsFreeSettings.anytime.value) }, set = { _, v -> HandsFreeSettings.setAnytime(v == "on") }))
            add(Control("hands_free", "Hands-free listening", Kind.Toggle, note = "off = she stops listening entirely (turned back on in Settings)",
                get = { onOff(HandsFreeSettings.enabled.value) }, set = { _, v -> HandsFreeSettings.setEnabled(v == "on") }))
            add(Control("talk_back", "Talking back to your notes", Kind.Toggle, note = "off = plain confirmations",
                get = { onOff(HandsFreeSettings.talk.value) }, set = { _, v -> HandsFreeSettings.setTalk(v == "on") }))
            add(Control("popups", "Pop-ups", Kind.Toggle, note = "the banner after each logged event",
                get = { onOff(HandsFreeSettings.popups.value) }, set = { _, v -> HandsFreeSettings.setPopups(v == "on") }))
            add(Control("microphone", "The microphone", Kind.Choice, options = MicRoute.Choice.entries.map { it.name },
                note = MicRoute.Choice.entries.joinToString(", ") { "${it.name} = ${it.label}" },
                get = { MicRoute.choice.value.name }, set = { c, v -> MicRoute.setChoice(c, MicRoute.Choice.valueOf(v)) }, restartsMic = true))
        }
    }

    fun control(id: String): Control? = all.firstOrNull { it.id == id }

    // ---- Checking a value against what the setting allows (pure) ----

    /** [raw] as a value [c] accepts, or null. Percents and numbers are clamped into range. Pure; unit-tested. */
    fun normalize(kind: Kind, min: Int, max: Int, options: List<String>, raw: String): String? {
        val v = raw.trim().removeSuffix("%").trim()
        return when (kind) {
            Kind.Toggle -> when (v.lowercase()) { "on", "true", "yes", "1" -> "on"; "off", "false", "no", "0" -> "off"; else -> null }
            Kind.Percent, Kind.Number -> v.toDoubleOrNull()?.roundToInt()?.coerceIn(min, max)?.toString()
            Kind.Choice -> options.firstOrNull { it.equals(v, ignoreCase = true) }
        }
    }

    fun normalize(c: Control, raw: String) = normalize(c.kind, c.min, c.max, c.options, raw)

    // ---- Reading common requests on the phone (pure) ----

    private val NUMBERS = mapOf(
        "zero" to 0, "ten" to 10, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60,
        "seventy" to 70, "eighty" to 80, "ninety" to 90, "hundred" to 100, "a hundred" to 100, "one hundred" to 100, "half" to 50,
        "full" to 100, "max" to 100, "maximum" to 100
    )
    private val UNITS = mapOf("one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9)

    /** A percent he gave ("50", "50%", "fifty percent", "seventy five", "half"), or null. Pure. */
    fun percentIn(text: String): Int? {
        Regex("\\b(\\d{1,3})\\s*(?:%|percent)?").find(text)?.let { return it.groupValues[1].toInt() }
        val m = Regex("\\b(a hundred|one hundred|hundred|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|ten|fifteen|half|full|max(?:imum)?)(?:[ -](one|two|three|four|five|six|seven|eight|nine))?\\b").find(text) ?: return null
        val tens = NUMBERS[m.groupValues[1]] ?: return null
        return tens + (UNITS[m.groupValues[2]] ?: 0)
    }

    private val LEAD = Regex("^(?:(?:hey|okay|ok|please|can you|could you|would you|will you|go ahead and|i want you to|i'd like you to|let's|lets|now)\\s+)+")
    private val TAIL = Regex("(?:\\s+(?:please|for me|now|thanks|thank you|right now|real quick))+$")

    /** Lowercase, plain words, without "can you … please". Pure. */
    fun plain(command: String): String {
        var c = command.lowercase().replace('’', '\'').replace(Regex("[^a-z0-9%' -]"), " ").replace(Regex("\\s+"), " ").trim()
        repeat(2) { c = c.replace(LEAD, "").replace(TAIL, "").trim() }
        return c
    }

    private val OFF = Regex("\\b(?:turn|switch|shut|put)\\s+(?:\\S+\\s+){0,4}?off\\b|\\b(?:turn|switch|shut) off\\b|^(?:hide|close|dismiss|clear|disable|stop|mute|silence|kill|remove|lose|get rid of|no more|take away|take down)\\b|\\boff$")
    private val ON = Regex("\\b(?:turn|switch|put)\\s+(?:\\S+\\s+){0,4}?(?:back )?on\\b|\\b(?:turn|switch) on\\b|^(?:show|unhide|bring back|bring up|enable|start|unmute|resume|put up|open|display|give me)\\b|\\b(?:back )?on$")

    /** Whether he's switching something on (true), off (false), or neither (null). Pure. */
    fun direction(c: String): Boolean? {
        val off = OFF.containsMatchIn(c); val on = ON.containsMatchIn(c)
        return if (off == on) null else on
    }

    private val OVERLAY_WORD = Regex("\\b(?:overlays?|floating (?:cards?|windows?)|floaters?|pop-?outs?)\\b")
    private val OVERLAY_NAMES: List<Pair<Regex, OverlayKind>> = listOf(
        Regex("\\bheart rate variability\\b|\\bhrv\\b") to OverlayKind.Hrv,
        Regex("\\bheart ?rate\\b|\\bhr\\b|\\bpulse\\b") to OverlayKind.HeartRate,
        Regex("\\bnear[- ]?climax\\b") to OverlayKind.NearClimax,
        Regex("\\bpelvic floor\\b|\\bemg\\b") to OverlayKind.Emg,
        Regex("\\bblood pressure\\b|\\bbp\\b") to OverlayKind.BloodPressure,
        Regex("\\bpelvic\\b|\\bpressure\\b|\\bcivet\\b") to OverlayKind.Pelvic,
        Regex("\\b(?:physiological )?load\\b") to OverlayKind.Load,
        Regex("\\bstress\\b") to OverlayKind.Stress,
        Regex("\\b(?:arousal )?phase\\b|\\barousal\\b") to OverlayKind.Phase,
        Regex("\\bbreathing\\b|\\brespiration\\b|\\bmotion\\b") to OverlayKind.Respiration,
        Regex("\\be[ck]g\\b") to OverlayKind.Ecg,
        Regex("\\bplus\\b|\\bmark(?: event)?(?: button)?\\b") to OverlayKind.MarkEvent
    )

    private val IMPERATIVE = Regex("^(?:turn|switch|shut|put|hide|show|unhide|close|dismiss|clear|disable|enable|stop|start|mute|unmute|silence|kill|remove|bring|give|display|open|resume|no more|get rid of|take|lose|set|make|raise|lower|bump|increase|decrease|crank|boost|reduce|volume|opacity|overlays?|alerts?|alarms?|beep|always|pop|live|feedback|your volume|your voice|more|less|a little|a bit|louder|quieter|softer|speak|talk|be|i can'?t hear|you'?re too|you are too)\\b")
    /** Procedure numbers and words: "volume" there is mL, not loudness. */
    private val PROCEDURE = Regex("\\b(?:ml|milliliters?|cc|ccs|ounces?|oz|quarts?|pints?|liters?|litres?|cups?|enema|bag|bladder|instill\\w*|inches?|cm|balloon|catheter|foley|e-?stim|howl)\\b")

    /** Names an overlay, longest first; each match is blanked so "heart rate variability" isn't also "heart rate". */
    private fun overlaysNamed(c: String): List<OverlayKind> {
        var rest = c.replace(OVERLAY_WORD, " ")
        val out = mutableListOf<OverlayKind>()
        for ((r, k) in OVERLAY_NAMES) if (r.containsMatchIn(rest)) { out += k; rest = rest.replace(r, " ") }
        return out
    }

    private val UP = Regex("\\b(?:up|louder|raise|increase|higher|crank|boost|speak up|more volume|can't hear|cant hear|too quiet|too soft)\\b")
    private val DOWN = Regex("\\b(?:down|quieter|softer|lower|decrease|reduce|less volume|too loud)\\b")

    /**
     * The settings changes in a short, plain request, read without Claude, or null when it isn't one of these.
     * [current] gives a setting's value now (for "louder", "more see-through"). Pure; unit-tested.
     */
    fun parseLocal(command: String, current: (String) -> String?): List<Change>? {
        val c = plain(command)
        if (c.isBlank() || c.split(' ').size > 12) return null
        // Only a plain instruction ("turn…", "hide…", "louder"), never a note that happens to share a word
        // ("I'm getting softer", "the volume's at 500 cc"). "Don't hide the overlays": not for here either.
        if (!IMPERATIVE.containsMatchIn(c) || PROCEDURE.containsMatchIn(c)) return null
        if (Regex("\\b(?:don't|dont|do not|never|not)\\b").containsMatchIn(c)) return null
        val dir = direction(c)
        fun step(id: String, up: Boolean, by: Int): Change? = current(id)?.toIntOrNull()?.let { Change(id, (it + if (up) by else -by).toString()) }

        // Opacity: "overlays at 50 percent", "make the overlays more see-through", "opacity to seventy".
        val opacityWords = Regex("\\b(?:opacity|opaque|transparen\\w*|see[- ]?through|solid|faded?|fainter)\\b")
        if (opacityWords.containsMatchIn(c) || (OVERLAY_WORD.containsMatchIn(c) && Regex("\\b(?:at|to)\\s+\\S+\\s*(?:%|percent)").containsMatchIn(c))) {
            percentIn(c)?.let { return listOf(Change("overlay_opacity", it.toString())) }
            if (Regex("\\b(?:fully|completely|totally|all the way) (?:opaque|solid)\\b|\\bfull opacity\\b|\\bnot (?:see[- ]?through|transparent)\\b").containsMatchIn(c)) return listOf(Change("overlay_opacity", "100"))
            val clearer = Regex("\\bmore (?:transparent|see[- ]?through|faded)\\b|\\bless (?:opaque|solid)\\b|\\bfainter\\b|\\b(?:fade|lower|reduce|decrease|turn down) (?:the |them |it )?(?:overlays? )?(?:opacity)?\\b|\\bopacity down\\b").containsMatchIn(c)
            val bolder = Regex("\\bless (?:transparent|see[- ]?through|faded)\\b|\\bmore (?:opaque|solid)\\b|\\b(?:raise|increase|turn up) (?:the )?(?:overlays? )?opacity\\b|\\bopacity up\\b").containsMatchIn(c)
            if (clearer != bolder) return listOfNotNull(step("overlay_opacity", bolder, 20))
            return null
        }

        // Overlays: "hide the overlays", "show the heart rate overlay", "turn off the HRV overlay", "overlays off".
        if (OVERLAY_WORD.containsMatchIn(c) && dir != null) {
            val kinds = overlaysNamed(c)
            if (kinds.isEmpty() || Regex("\\ball (?:the |my )?overlays\\b|\\bevery ?(?:thing|overlay)\\b").containsMatchIn(c)) return listOf(Change("overlays", onOff(dir)))
            return kinds.map { Change(overlayId(it), onOff(dir)) }
        }

        // Volumes: her voice (the default), the alerts, the heartbeat beep.
        val volumeAsk = Regex("\\bvolume\\b|^(?:(?:talk|speak|be|go) )?(?:a (?:little|bit|touch) )?(?:louder|quieter|softer)$|^speak up$|\\b(?:you'?re|you are) too (?:loud|quiet|soft)\\b|\\bcan'?t hear you\\b|\\bturn (?:yourself|you|your voice|the alerts?|the alarms?|the beeps?|the beeping|the heart ?beat(?: beep)?) (?:up|down)\\b").containsMatchIn(c)
        if (volumeAsk) {
            val id = when {
                Regex("\\balerts?\\b|\\balarms?\\b").containsMatchIn(c) -> "alert_volume"
                Regex("\\bbeeps?\\b|\\bbeeping\\b|\\bheart ?beat\\b").containsMatchIn(c) -> "beep_volume"
                else -> "voice_volume"
            }
            percentIn(c)?.takeIf { Regex("\\bto\\b|\\bat\\b|%|percent|^\\S+ volume \\d").containsMatchIn(c) }?.let { return listOf(Change(id, it.toString())) }
            val up = UP.containsMatchIn(c); val down = DOWN.containsMatchIn(c)
            if (up == down) return null
            val by = if (Regex("\\b(?:a (?:little|bit|touch|tad)|slightly|a little bit)\\b").containsMatchIn(c)) 10 else if (Regex("\\b(?:a lot|way|much)\\b").containsMatchIn(c)) 40 else 20
            return listOfNotNull(step(id, up, by))
        }

        if (dir == null) return null
        // Switches, several in one breath ("turn off stress announcements and relaxation coaching"). The specific ones
        // are checked first and their words used up, so "relaxation coaching" isn't also read as "coaching" (0.51:
        // that turned off her live feedback instead, and the stress announcements were never reached).
        val found = mutableListOf<Change>()
        var rest = c
        val words = c.split(' ').size
        fun take(r: Regex, id: String, maxWords: Int = 12) {
            if (words <= maxWords && r.containsMatchIn(rest)) { found += Change(id, onOff(dir)); rest = r.replace(rest, " ") }
        }
        take(Regex("\\bstress (?:announcements?|updates?|alerts?|voice|call-? ?outs?|check-? ?ins?|readouts?)\\b|\\b(?:the )?announcements?\\b"), "stress_announce")
        take(Regex("\\brelax\\w* (?:cues?|coaching|tips?|prompts?|reminders?|suggestions?)\\b|\\bbreathing (?:cues?|coaching|prompts?|reminders?)\\b"), "stress_relax")
        // Alerts and the beep: "mute the alerts", "turn off the alerts", "alerts back on", "turn the beep off".
        take(Regex("\\b(?:alerts|alarms)\\b"), "alerts", maxWords = 9)
        // 0.71.1: "turn off all sounds" (Dec 8) was filed as a note: every sound the app makes on its own goes quiet.
        if (Regex("\\b(?:all (?:the |of the |your |my )?(?:sounds?|noises?|audio)|every (?:sound|noise)|all (?:the )?beeps and alerts)\\b").containsMatchIn(rest) && words <= 12) {
            listOf("alerts", "heartbeat_beep", "stress_announce", "stress_relax").forEach { found += Change(it, onOff(dir)) }
            rest = " "
        }
        // "Turn off heartbeat beat" (Dec 8, a mishearing of beep) is the beep too.
        take(Regex("\\b(?:the |my )?(?:heart ?beat )?(?:beep|beeps|beeping|heart ?beat sound)\\b|\\bheart ?beat beat\\b|^(?:turn|switch) (?:off|on) (?:the )?heart ?beat$|^(?:turn|switch) (?:the )?heart ?beat (?:off|on)$"), "heartbeat_beep", maxWords = 9)
        take(Regex("\\balways[- ](?:on )?listening\\b"), "always_listening")
        take(Regex("\\bpop-? ?ups?\\b"), "popups")
        take(Regex("\\b(?:live )?feedback\\b|\\bcheck-? ?ins\\b|\\bcoaching\\b"), "live_feedback")
        return found.distinctBy { it.id }.ifEmpty { null }
    }

    /**
     * Sounds like he's asking to change a setting, so it's worth asking Claude (who may still say it isn't one).
     * Pure; unit-tested.
     */
    fun soundsLikeSetting(command: String): Boolean {
        val c = plain(command)
        if (PROCEDURE.containsMatchIn(c) && !Regex("\\b(?:overlays?|opacity|alerts?|beeps?|your voice|feedback|settings?)\\b").containsMatchIn(c)) return false
        val thing = Regex("\\b(?:replies|reply|responses?|answers?|long form|short form|overlays?|opacity|transparen\\w*|see[- ]?through|volume|louder|quieter|softer|mute|unmute|alerts?|alarms?|beeps?|beeping|tones?|pop-? ?ups?|feedback|check-? ?ins?|coaching|listening|microphone|mic|your voice|setting|settings|threshold|limit|stress announcements?|relaxation cues?|hands-? ?free)\\b").containsMatchIn(c)
        val ask = Regex("^(?:show|hide|turn|switch|set|change|make|put|mute|unmute|silence|raise|lower|bump|increase|decrease|crank|dim|enable|disable|stop|start|use|go|no more|less|more|louder|quieter|softer)\\b|\\b(?:turn|switch|set|change|make|put|mute|unmute|raise|lower|bump|increase|decrease|enable|disable)\\b").containsMatchIn(c)
        return thing && ask
    }

    // ---- Asking Claude ----

    internal const val SYSTEM = """You turn a spoken request to Sarah (the assistant in Ben's health-monitor app) into changes to the app's settings.
You get the settings (id | what it is | type and allowed values | current value), then what he said.
Reply with JSON only: {"changes":[{"id":"...","value":"..."}],"say":"..."}.
- Only change what he clearly asked you to change. What he says he'll do himself ("I'm going to turn off my time announcements", "I'll hide the clock") is a note, not a request to you: reply {"changes":[]}. Never hide or turn off something he says he wants to keep watching or using.
- Only change what he clearly asked for. Values: "on"/"off" for toggles, a whole number for percents and numbers, one listed option (exactly as written) for choices.
- Relative requests ("louder", "a bit more see-through", "turn it down") step from the current value: about 20 points for percents unless he says how much ("a little" about 10, "a lot" about 40).
- "Hide everything" or "overlays off" is the overlays master switch. Showing one overlay also turns the master switch on.
- "say" is her short spoken confirmation in plain words, at most 12 words, no names, saying the new value (in percent where it's a percent).
- If he isn't asking you to change a setting (a note about his body or what he's doing, a question, just mentioning a setting), reply {"changes":[]}.
- If he is asking for a setting change that isn't in the list, reply {"changes":[],"unsupported":true,"say":"a short plain line saying you can't change that one by voice yet"}.
- "say" must only claim the changes in "changes". Never say something was changed that isn't listed there."""

    /** Settings and their current values, one per line, for Claude. */
    fun catalog(): String = all.joinToString("\n") { c ->
        val type = when (c.kind) {
            Kind.Toggle -> "on/off"
            Kind.Percent -> "percent ${c.min}-${c.max}"
            Kind.Number -> "number ${c.min}-${c.max}"
            Kind.Choice -> "one of ${c.options.joinToString(", ")}"
        }
        "${c.id} | ${c.label}${c.note.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""} | $type | now ${runCatching { c.get() }.getOrDefault("?")}"
    }

    /** Claude's answer as checked changes plus what she'd say; null when it isn't a settings request. Pure; unit-tested. */
    fun parseClaude(json: String, controls: List<Control> = all): Pair<List<Change>, String?>? = runCatching {
        val o = JSONObject(json.substring(json.indexOf('{'), json.lastIndexOf('}') + 1))
        val say = o.optString("say").trim().takeIf { it.isNotBlank() && it != "null" }
        val a = o.optJSONArray("changes")
        val changes = (0 until (a?.length() ?: 0)).mapNotNull { i ->
            val ch = a!!.optJSONObject(i) ?: return@mapNotNull null
            val c = controls.firstOrNull { it.id == ch.optString("id") } ?: return@mapNotNull null
            normalize(c, ch.optString("value"))?.let { Change(c.id, it) }
        }
        if (changes.isEmpty() && !o.optBoolean("unsupported", false)) null else changes to say
    }.getOrNull()

    // ---- Applying, saying, undoing ----

    private var lastUndo: List<Change> = emptyList()
    private var lastAt = 0L

    /** How she says a setting's new value. */
    fun describe(c: Control, value: String): String = when {
        c.id == "overlays" -> if (value == "on") "Overlays are back on" else "Overlays hidden"
        c.id.startsWith("overlay_") && c.kind == Kind.Toggle && c.id != "overlay_fade_readings" -> c.label + if (value == "on") " is on" else " is off"
        c.kind == Kind.Toggle -> "${c.label} ${if (value == "on") "on" else "off"}"
        c.kind == Kind.Percent -> "${c.label} at $value percent"
        c.kind == Kind.Number -> "${c.label} set to $value" + if (c.id == "high_hr_limit" && value == "0") " (automatic)" else ""
        else -> "${c.label}: " + when (c.id) {
            "feedback_style" -> CoachMode.entries.firstOrNull { it.name == value }?.label ?: value
            "microphone" -> MicRoute.Choice.entries.firstOrNull { it.name == value }?.label ?: value
            "alert_tone" -> AlertTone.entries.firstOrNull { it.name == value }?.label?.substringBefore(" (") ?: value
            "beep_sound" -> BeatSound.entries.firstOrNull { it.name == value }?.label ?: value
            else -> if (c.id.startsWith("alert_")) AlertMode.entries.firstOrNull { it.name == value }?.label ?: value else value
        }
    }

    private suspend fun apply(context: Context, changes: List<Change>): List<Pair<Control, String>> = withContext(Dispatchers.Main) {
        val undo = mutableListOf<Change>()
        val done = changes.mapNotNull { ch ->
            val c = control(ch.id) ?: return@mapNotNull null
            val v = normalize(c, ch.value) ?: return@mapNotNull null
            val before = runCatching { c.get() }.getOrNull()
            runCatching { c.set(context, v) }.getOrElse { return@mapNotNull null }
            before?.let { undo += Change(c.id, it) }
            c to v
        }
        if (done.isNotEmpty()) { lastUndo = undo.reversed(); lastAt = System.currentTimeMillis() }
        done
    }

    /**
     * Handles [command] if it's a settings request: changes it and returns what she says; null when it isn't one
     * (it goes on as a note or a question).
     */
    suspend fun handle(context: Context, command: String, beforeApply: suspend () -> Unit = {}): Outcome? {
        // Every setting she reads reflects what's saved (each load runs once).
        AudioSettings.load(context); OverlaySettings.load(context); MicRoute.load(context)
        ResponseSettings.load(context); StressVoiceSettings.load(context); HandsFreeSettings.load(context)
        com.pulsepointlabs.sarahmonitor.response.SarahPersonality.load(context)
        var changes = parseLocal(command) { id -> control(id)?.let { runCatching { it.get() }.getOrNull() } }
        var say: String? = null
        if (changes == null) {
            if (!soundsLikeSetting(command) || !ClaudeText.available) return null
            val answer = ClaudeText.ask(SYSTEM, "Settings:\n${catalog()}\n\nHe said: $command", maxTokens = 400) ?: return null
            val parsed = parseClaude(answer) ?: return null
            changes = parsed.first; say = parsed.second
            if (changes.isEmpty()) return Outcome(say ?: "I can't change that one by voice yet.", "Couldn't change: $command", false)
        }
        if (changes.isEmpty()) return Outcome("I couldn't change that.", "Couldn't change: $command", false)
        beforeApply()
        val done = apply(context, changes)
        if (done.isEmpty()) return Outcome("I couldn't change that.", "Couldn't change: $command", false)
        val summary = done.joinToString("; ") { (c, v) -> describe(c, v) }
        val extra = when {
            done.any { (c, v) -> c.id.startsWith("overlay") && c.kind == Kind.Toggle && v == "on" } && !OverlaySettings.canDraw(context) ->
                " They need the draw-over-apps permission first; it's in Settings, Overlays."
            done.any { (c, v) -> c.id.startsWith("overlay") && c.kind == Kind.Toggle && v == "on" } && OverlaySettings.appInFront.value && !OverlaySettings.previewing.value ->
                " You'll see them when you leave the app."
            done.any { (c, v) -> c.id == "hands_free" && v == "off" } -> " Turn me back on in Settings, Sarah, Hands-free."
            else -> ""
        }
        // 0.71.1: her words come from what actually changed, never from the model's own line (it claimed "time
        // announcements are off" on Dec 14, a setting she doesn't have).
        val said = summary.replaceFirstChar { it.uppercase() } + "."
        return Outcome(said + extra, summary, true, done.any { it.first.restartsMic })
    }

    /**
     * 0.78.2: a message that carries a settings request and more besides (a long update that ended with "turn on
     * stress announcements" got only "Stress announcements on.", and asking again for a reply got only another
     * setting confirmation). Those still change the setting, and she answers the rest.
     * Pure; unit-tested.
     */
    fun moreThanASetting(command: String): Boolean {
        val words = command.trim().split(Regex("\\s+")).count { it.any(Char::isLetterOrDigit) }
        val asksReply = Regex("(?i)\\b(reply|respond|answer)\\b.*\\b(last|message|that|me)\\b").containsMatchIn(command)
        return words >= MORE_WORDS || asksReply
    }
    private const val MORE_WORDS = 20

    /** "Sarah, undo" right after a change (within 5 minutes) puts the settings back. What was put back, or null. */
    suspend fun undoRecent(context: Context): String? {
        if (lastUndo.isEmpty() || System.currentTimeMillis() - lastAt > 5 * 60_000L) return null
        val back = lastUndo
        lastUndo = emptyList()
        val done = apply(context, back)
        lastUndo = emptyList()
        return done.joinToString("; ") { (c, v) -> describe(c, v) }.ifBlank { null }
    }

    /** Forget the undo (once something else was logged, "undo" means that). */
    fun forgetUndo() { lastUndo = emptyList() }
}
