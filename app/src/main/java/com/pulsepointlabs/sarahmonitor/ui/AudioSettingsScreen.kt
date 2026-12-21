package com.pulsepointlabs.sarahmonitor.ui

import androidx.compose.material.icons.filled.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.pulsepointlabs.sarahmonitor.audio.BeatCategory
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsepointlabs.sarahmonitor.audio.AlertKind
import com.pulsepointlabs.sarahmonitor.audio.AlertMode
import com.pulsepointlabs.sarahmonitor.audio.AlertTone
import com.pulsepointlabs.sarahmonitor.audio.AudioSettings
import com.pulsepointlabs.sarahmonitor.audio.BeatSound
import com.pulsepointlabs.sarahmonitor.audio.VoiceEngine
import com.pulsepointlabs.sarahmonitor.core.MonitorHub

/** A pill-shaped choice; filled when selected. */
@Composable
fun ChoiceChip(label: String, selected: Boolean, color: Color = MonitorColors.pelvic, onClick: () -> Unit) {
    Text(
        (if (selected) "✓ " else "") + label,
        color = if (selected) MonitorColors.background else MonitorColors.text,
        fontSize = 14.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        softWrap = false,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        modifier = Modifier
            .heightIn(min = 40.dp)
            .background(if (selected) color else Color.Transparent, RoundedCornerShape(20.dp))
            .border(1.dp, if (selected) color else color.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChoiceRow(content: @Composable () -> Unit) {
    // Even, full-width rows: no choice stranded alone on the last line.
    EvenGrid(Modifier.fillMaxWidth()) { content() }
}

/** The heartbeat sound as one dropdown, grouped into beeps and other sounds. Picking one plays it once. */
@Composable
private fun BeatSoundPicker(current: BeatSound, onPick: (BeatSound) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp)
                .border(1.dp, MonitorColors.hr.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                .clickable { open = true }
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("Sound", color = MonitorColors.label, fontSize = 13.sp)
                Text(current.label, color = MonitorColors.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
            Text("▾", color = MonitorColors.hr, fontSize = 18.sp)
        }
        DropdownMenu(open, { open = false }, containerColor = MonitorColors.panel) {
            BeatCategory.entries.forEach { cat ->
                Text(cat.label.uppercase(), color = MonitorColors.hr, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp))
                BeatSound.entries.filter { it.category == cat }.forEach { s ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text((if (s == current) "✓ " else "") + s.label, color = if (s == current) MonitorColors.hr else MonitorColors.text,
                                    fontSize = 15.sp, fontWeight = if (s == current) FontWeight.Bold else FontWeight.Normal)
                                if (!s.canFollowHr) Text("Steady pitch", color = MonitorColors.label, fontSize = 13.sp)
                            }
                        },
                        onClick = { open = false; onPick(s) }
                    )
                }
            }
        }
    }
}


/** 0.70.1: where Sarah's sound is going right now (speaker, Bluetooth headphones, the DeX screen) and how loud. */
@Composable
fun PlayingThroughLine() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val out by androidx.compose.runtime.produceState(com.pulsepointlabs.sarahmonitor.audio.VoiceLog.output(context)) {
        while (true) { value = com.pulsepointlabs.sarahmonitor.audio.VoiceLog.output(context); kotlinx.coroutines.delay(2_000L) }
    }
    val muted = out.contains("MUTED")
    Text("Playing through: $out", color = if (muted) MonitorColors.alarm else MonitorColors.label, fontSize = 14.sp,
        fontWeight = if (muted) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.padding(bottom = 6.dp))
}

@Composable
fun HeartbeatSoundSection() {
    val enabled by AudioSettings.beepEnabled.collectAsState()
    val sound by AudioSettings.beepSound.collectAsState()
    val volume by AudioSettings.beepVolume.collectAsState()
    val pitch by AudioSettings.beepPitch.collectAsState()
    val followHr by AudioSettings.beepFollowsHr.collectAsState()
    val everyN by AudioSettings.beepEveryN.collectAsState()
    val rhythm by AudioSettings.followRhythm.collectAsState()
    val onlyRec by AudioSettings.beepOnlyRecording.collectAsState()
    val muteContact by AudioSettings.muteOnContactLoss.collectAsState()
    val over by AudioSettings.beepOverOtherAudio.collectAsState()
    SettingsSection("Heartbeat sound", MonitorColors.hr, icon = androidx.compose.material.icons.Icons.Default.MonitorHeart) {
        PlayingThroughLine()
        SettingGroup {
            SettingRow("Beep with each heartbeat") { SettingSwitch(enabled) { AudioSettings.setBeepEnabled(it) } }
            BeatSoundPicker(sound) { AudioSettings.setBeepSound(it); MonitorHub.audio.previewBeat(it) }
            if (sound.canFollowHr) {
                SettingRow("Pitch follows heart rate", if (followHr) "Higher as your heart rate climbs, lower as it settles, like a bedside monitor" else "Same pitch at any heart rate") {
                    SettingSwitch(followHr) { AudioSettings.setBeepFollowsHr(it) }
                }
            }
        }
        SettingSlider("Volume", "${(volume * 100).toInt()}%", volume, 0f..1f) { AudioSettings.setBeepVolume(it) }
        SettingSlider("Pitch", (if (pitch > 0) "+" else "") + "$pitch semitones", pitch.toFloat(), -6f..6f, steps = 11) {
            AudioSettings.setBeepPitch(it.toInt())
        }
        SettingGroup {
            SettingHeading("Play")
            ChoiceRow {
                listOf(1 to "Every beat", 2 to "Every 2nd", 4 to "Every 4th").forEach { (n, label) ->
                    ChoiceChip(label, everyN == n, MonitorColors.hr) { AudioSettings.setBeepEveryN(n) }
                }
            }
        }
        SettingRow("Follow the real rhythm", if (rhythm) "Beats use the strap's RR intervals — extra beats and pauses are audible (about 1 s behind)" else "Steady beat at the current heart rate") {
            SettingSwitch(rhythm) { AudioSettings.setFollowRhythm(it) }
        }
        SettingRow("Only while recording") { SettingSwitch(onlyRec) { AudioSettings.setBeepOnlyRecording(it) } }
        SettingRow("Dip other audio for each beat", "Music and videos lower briefly under the beep") { SettingSwitch(over) { AudioSettings.setBeepOverOtherAudio(it) } }
    }
}

/**
 * 0.79.0: the one place for everything Sarah says out loud: alerts, stress check-ins, relaxation cues and her replies.
 * Her voice, how loud, what a video or music does while she talks (pause and resume, or keep playing under her),
 * the alert tone, and the master switches. Up to 0.78 these were spread over four cards on two pages, and her stress
 * lines followed one media setting while alerts and replies ignored it.
 */
@Composable
fun SarahSoundSection() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val enabled by AudioSettings.alertsEnabled.collectAsState()
    val onlyRec by AudioSettings.alertsOnlyRecording.collectAsState()
    val engine by AudioSettings.voiceEngine.collectAsState()
    val volume by AudioSettings.voiceVolume.collectAsState()
    val over by AudioSettings.voiceOverOthers.collectAsState()
    val tone by AudioSettings.alertTone.collectAsState()
    val toneVolume by AudioSettings.alertVolume.collectAsState()
    val problem by MonitorHub.audio.voiceProblem.collectAsState()
    val fellBack by com.pulsepointlabs.sarahmonitor.audio.SarahVoice.lastFallback.collectAsState()
    var aimOk by remember { mutableStateOf(com.pulsepointlabs.sarahmonitor.core.NowPlaying.granted(context)) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) aimOk = com.pulsepointlabs.sarahmonitor.core.NowPlaying.granted(context) }
        lifecycle.lifecycle.addObserver(o); onDispose { lifecycle.lifecycle.removeObserver(o) }
    }
    val pink = Color(0xFFFF7AB6)
    SettingsSection("How Sarah sounds", pink, icon = androidx.compose.material.icons.Icons.Default.GraphicEq,
        subtitle = "One set of rules for everything she says: alerts, stress check-ins, relaxation and her replies.") {
        PlayingThroughLine()
        SettingRow("Alerts on", "Every alert, stress check-in and relaxation cue") { SettingSwitch(enabled) { AudioSettings.setAlertsEnabled(it) } }
        SettingRow("Only while recording") { SettingSwitch(onlyRec) { AudioSettings.setAlertsOnlyRecording(it) } }
        SettingGroup {
            SettingHeading("When she talks over a video or music")
            ChoiceRow { com.pulsepointlabs.sarahmonitor.audio.VoiceOverOthers.entries.forEach { v -> ChoiceChip(v.label, v == over, pink) { AudioSettings.setVoiceOverOthers(v) } } }
            Text(over.detail, color = MonitorColors.label, fontSize = 13.sp)
            if (!aimOk) SettingRow("Resume the right app", "Needs Notification access, once, so she restarts exactly what was playing. It only reads what's playing.") {
                androidx.compose.material3.TextButton(onClick = { runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } }) { Text("Allow", color = pink) }
            }
        }
        SettingGroup {
            SettingSlider(if (over == com.pulsepointlabs.sarahmonitor.audio.VoiceOverOthers.Lower) "Her voice over the video" else "Her voice",
                "${(volume * 100).toInt()}%" + if (volume > 1f) " boost" else "", volume, 0.1f..2f) { AudioSettings.setVoiceVolume((it * 20).toInt() / 20f) }
            Text("Follows your media volume. Above 100% boosts her over loud audio.", color = MonitorColors.label, fontSize = 13.sp)
        }
        SettingGroup {
            SettingHeading("Her voice")
            ChoiceRow { VoiceEngine.entries.forEach { e -> ChoiceChip(e.label, e == engine, pink) { AudioSettings.setVoiceEngine(e) } } }
        }
        SettingGroup {
            SettingHeading("Alert tone")
            ChoiceRow { AlertTone.entries.forEach { t -> ChoiceChip(t.label, t == tone, MonitorColors.warn) { AudioSettings.setAlertTone(t); MonitorHub.audio.previewTone(t) } } }
        }
        SettingSlider("Alert tone volume", "${(toneVolume * 100).toInt()}%", toneVolume, 0f..1f) { AudioSettings.setAlertVolume(it) }
        ChoiceRow { ChoiceChip("▶ Test: tone, voice and the media rule", false, pink) { MonitorHub.audio.testSound() } }
        if (problem != null) Text(problem!!, color = MonitorColors.warn, fontSize = 13.sp)
        // Kept after she's back to her HD voice, so a drift to the phone's voice can be explained afterward.
        if (problem == null && fellBack != null) Text(fellBack!!, color = MonitorColors.label, fontSize = 13.sp)
    }
}

/** 0.79.0: the alert list's groups, in the order they show. */
private val ALERT_GROUPS = listOf(
    "Heart" to listOf(AlertKind.HighHr, AlertKind.LowHr, AlertKind.HrSurge, AlertKind.HrDrop, AlertKind.HrShift, AlertKind.HrvDrop, AlertKind.HighLoad, AlertKind.IrregularBeat),
    "Stress and relaxation" to listOf(AlertKind.StressCheckIn, AlertKind.Relaxation),
    "Blood pressure and glucose" to listOf(AlertKind.HighBp, AlertKind.LowBp, AlertKind.Glucose),
    "Pelvic floor" to listOf(AlertKind.LongHold, AlertKind.StrongContraction, AlertKind.ContractionBurst),
    "Sensors" to listOf(AlertKind.SignalLost)
)

/**
 * Every alert as the same card: what it is, ▶ to hear it, how it's delivered (off, tone, voice, both) and vibrate,
 * and its own limit right under it when it has one. Stress check-ins and relaxation are cards like the rest.
 */
@Composable
fun AlertListSection() {
    val modes by AudioSettings.modes.collectAsState()
    val vibrate by AudioSettings.vibrate.collectAsState()
    // The stress voice's switches decide those two cards' Off.
    val announce by com.pulsepointlabs.sarahmonitor.core.StressVoiceSettings.announce.collectAsState()
    val relax by com.pulsepointlabs.sarahmonitor.core.StressVoiceSettings.relax.collectAsState()
    @Suppress("UNUSED_VARIABLE") val watch = Triple(modes, announce, relax)
    SettingsSection("What she tells you", MonitorColors.warn, icon = androidx.compose.material.icons.Icons.Default.Checklist) {
        ALERT_GROUPS.forEach { (group, kinds) ->
            SettingHeading(group)
            kinds.forEach { kind -> AlertCard(kind, AudioSettings.mode(kind), kind in vibrate) }
        }
    }
}

@Composable
private fun AlertCard(kind: AlertKind, mode: AlertMode, vibrates: Boolean) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(MonitorColors.background.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
            .border(1.dp, if (mode != AlertMode.Off) MonitorColors.warn.copy(alpha = 0.45f) else MonitorColors.panelBorder, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(kind.label, color = MonitorColors.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(kind.detail, color = MonitorColors.label, fontSize = 12.sp)
            }
            Text("▶", color = MonitorColors.warn, fontSize = 18.sp,
                modifier = Modifier.clickable { if (kind.stress) MonitorHub.stressVoice.test() else MonitorHub.audio.testAlert(kind) }.padding(8.dp))
        }
        // One row on any screen: how it's delivered, then vibrate.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).border(1.dp, MonitorColors.warn.copy(alpha = 0.45f), RoundedCornerShape(10.dp))) {
                AlertMode.entries.forEach { m ->
                    val on = m == mode
                    Text(if (m == AlertMode.Both) "Both" else m.label, color = if (on) MonitorColors.background else MonitorColors.text,
                        fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.weight(1f).heightIn(min = 40.dp)
                            .background(if (on) MonitorColors.warn else Color.Transparent, RoundedCornerShape(10.dp))
                            .clickable { AudioSettings.choose(kind, m) }
                            .padding(vertical = 11.dp))
                }
            }
            Text("Buzz", color = if (vibrates) MonitorColors.background else MonitorColors.label, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                modifier = Modifier.heightIn(min = 40.dp)
                    .background(if (vibrates) MonitorColors.warn else Color.Transparent, RoundedCornerShape(10.dp))
                    .border(1.dp, MonitorColors.warn.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    .clickable { AudioSettings.setVibrate(kind, !vibrates) }
                    .padding(horizontal = 12.dp, vertical = 11.dp))
        }
        AlertLimit(kind)
    }
}

/** The one limit a card has, if it has one, right under its own delivery. */
@Composable
private fun AlertLimit(kind: AlertKind) {
    when (kind) {
        AlertKind.HighHr -> {
            val highHr by AudioSettings.highHrLimit.collectAsState()
            SettingSlider("Limit", if (highHr == 0) "Auto" else "$highHr bpm", if (highHr == 0) 80f else highHr.toFloat(), 80f..220f) {
                AudioSettings.setHighHrLimit(if (it < 90f) 0 else Math.round(it))
            }
            Text(if (highHr == 0) "Auto: 25 above this session's typical heart rate (never below 100). Slide all the way left for Auto."
                else "Above $highHr for 30 seconds. Slide all the way left for Auto.", color = MonitorColors.label, fontSize = 12.sp)
        }
        AlertKind.LowHr -> {
            val lowHr by AudioSettings.lowHrLimit.collectAsState()
            SettingSlider("Limit", "$lowHr bpm", lowHr.toFloat(), 35f..110f) { AudioSettings.setLowHrLimit(Math.round(it)) }
            Text(if (lowHr >= 60) "A target: she tells you when you've been under $lowHr for 30 seconds." else "Under $lowHr for 30 seconds.", color = MonitorColors.label, fontSize = 12.sp)
        }
        AlertKind.LongHold -> {
            val hold by AudioSettings.longHoldSeconds.collectAsState()
            SettingSlider("Hold length", "$hold s", hold.toFloat(), 5f..30f) { AudioSettings.setLongHoldSeconds(it.toInt()) }
        }
        AlertKind.StressCheckIn -> {
            val s = com.pulsepointlabs.sarahmonitor.core.StressVoiceSettings
            val threshold by s.threshold.collectAsState()
            val gap by s.gapMin.collectAsState()
            SettingSlider("When it changes by", "$threshold pts", threshold.toFloat(), 5f..25f) { s.setThreshold(Math.round(it)) }
            SettingSlider("At most every", "$gap min", gap.toFloat(), 1f..15f) { s.setGapMin(Math.round(it)) }
            StressStatusLine()
        }
        AlertKind.Relaxation -> StressStatusLine()
        else -> Unit
    }
}

/** What the stress voice is doing, or the last thing she said, so a quiet check-in is never a mystery. */
@Composable
private fun StressStatusLine() {
    val status by MonitorHub.stressVoice.status.collectAsState()
    val last by MonitorHub.stressVoice.last.collectAsState()
    val on = com.pulsepointlabs.sarahmonitor.core.StressVoiceSettings.announce.collectAsState().value || com.pulsepointlabs.sarahmonitor.core.StressVoiceSettings.relax.collectAsState().value
    val shown = if (status == "Off" && on) "Waiting for heart data" else status
    Text(last?.let { "Last: “$it”" } ?: shown, color = if (last != null) MonitorColors.text else MonitorColors.label, fontSize = 12.sp)
}
