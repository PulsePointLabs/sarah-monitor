package com.pulsepointlabs.sarahmonitor.ui

import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsepointlabs.sarahmonitor.core.MonitorService
import com.pulsepointlabs.sarahmonitor.overlay.OverlayKind
import com.pulsepointlabs.sarahmonitor.overlay.OverlayProfile
import com.pulsepointlabs.sarahmonitor.overlay.OverlaySettings

/** The Settings pages: related things together, one page at a time. */
enum class SettingsPage(val label: String, val short: String, val blurb: String, val color: Color, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Quick("Quick controls", "Quick", "The switches you reach for most", MonitorColors.pelvic, androidx.compose.material.icons.Icons.Default.ToggleOn),
    Sarah("Sarah", "Sarah", "Personality, voice, listening, live feedback", Color(0xFFFF7AB6), androidx.compose.material.icons.Icons.Default.RecordVoiceOver),
    Overlays("Overlays", "Overlays", "Readings floating over other apps", MonitorColors.pelvic, androidx.compose.material.icons.Icons.Default.Layers),
    Sound("Sound & alerts", "Sound", "Heartbeat beep, alarms, which alerts", MonitorColors.warn, androidx.compose.material.icons.Icons.Default.NotificationsActive),
    Devices("Devices", "Devices", "H10, CIVET, Omron, EMG, Howl, glucose", MonitorColors.hr, androidx.compose.material.icons.Icons.Default.Bluetooth),
    Safety("Safety", "Safety", "Fall and heart alerts, who gets a text", Color(0xFFFF4D5E), androidx.compose.material.icons.Icons.Default.HealthAndSafety),
    Recording("Recording & keys", "Recording", "Dictation, OBS, API keys", MonitorColors.sdnn, androidx.compose.material.icons.Icons.Default.Videocam),
    Home("Home base", "Home base", "Your PC: every session kept, Sarah's long memory", MonitorColors.good, androidx.compose.material.icons.Icons.Default.Computer)
}

/**
 * 0.74: Settings rebuilt as one consistent system. Every section is a self-contained card: an icon, a title, a line
 * on what it's for, then its settings in one clean column (a label always sits next to its own switch). Wide windows
 * (DeX, landscape) get a side menu and the page's cards tiled across the width; a phone in portrait gets the page
 * tabs and one card at a time. The old layout cut each card's rows into newspaper columns, which stranded labels
 * away from their switches and left holes, and squeezed the quick switches into the side menu.
 */
@Composable
fun SettingsScreen(onMessage: (String) -> Unit, modifier: Modifier = Modifier, extra: @Composable ColumnScope.() -> Unit = {}, onHealthConnect: () -> Unit = {}, onCsvImport: () -> Unit = {}) {
    val context = LocalContext.current
    DisposableEffect(Unit) { MonitorService.start(context); onDispose { } }
    var page by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(SettingsPage.Quick) }
    val sections: (SettingsPage) -> List<SettingsTab> = { p ->
        when (p) {
            SettingsPage.Quick -> listOf(SettingsTab("Quick controls") { QuickControls() })
            SettingsPage.Sarah -> listOf(
                SettingsTab("Personality") { com.pulsepointlabs.sarahmonitor.response.SarahPersonalitySection() },
                SettingsTab("Voice") { SarahVoiceSection() },
                SettingsTab("Hands-free") { HandsFreeSection() },
                SettingsTab("Microphone") { MicSection() },
                SettingsTab("Live feedback") { com.pulsepointlabs.sarahmonitor.response.CoachSettingsSection() },
                SettingsTab("Stress voice") { StressVoiceSection() }
            )
            SettingsPage.Overlays -> listOf(SettingsTab("Overlays") { OverlaysSection() })
            SettingsPage.Sound -> listOf(
                SettingsTab("Heartbeat beep") { HeartbeatSoundSection() },
                SettingsTab("Alerts") { AlertsSection() },
                SettingsTab("Which alerts") { AlertListSection() }
            )
            SettingsPage.Devices -> deviceSections(onHealthConnect, onCsvImport, onMessage).zip(listOf("Polar H10", "CIVET", "Omron cuff", "EMG", "Glucose"))
                .map { (sec, name) -> SettingsTab(name) { sec.content() } } +
                SettingsTab("Howl e-stim") { com.pulsepointlabs.sarahmonitor.howl.HowlSettingsSection() }
            SettingsPage.Safety -> listOf(
                SettingsTab("Safety watch") {
                    com.pulsepointlabs.sarahmonitor.safety.SafetyWatchSection()
                    com.pulsepointlabs.sarahmonitor.safety.SafetyPeopleSection()
                },
                SettingsTab("How it checks") {
                    com.pulsepointlabs.sarahmonitor.safety.SafetyCheckSection()
                    com.pulsepointlabs.sarahmonitor.safety.SafetyRulesSection()
                },
                SettingsTab("Recent checks") { com.pulsepointlabs.sarahmonitor.safety.SafetyHistorySection() }
            )
            SettingsPage.Recording -> listOf(
                SettingsTab("Dictation") { VoiceSection(onMessage) },
                SettingsTab("OBS") { ObsSection() },
                SettingsTab("At climax") { ClimaxCaptureSection() },
                SettingsTab("API keys") { ApiKeysSection(onMessage); Column { extra() } },
                SettingsTab("Sample session") { SampleSessionSection(onMessage) }
            )
            SettingsPage.Home -> listOf(SettingsTab("Home base") { HomeBaseSection(onMessage) }, SettingsTab("Problem report") { ProblemReportSection(onMessage) })
        }
    }
    CompositionLocalProvider(LocalCollapsibleSections provides false) {
        androidx.compose.foundation.layout.BoxWithConstraints(modifier) {
            val wide = maxWidth >= 700.dp
            val shortWindow = maxHeight < 560.dp
            if (wide) {
                val railW = if (maxWidth >= 1100.dp) 264.dp else 220.dp
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Column(
                        Modifier.width(railW).fillMaxHeight().verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        SettingsPage.entries.forEach { p -> RailItem(p, p == page, compact = shortWindow) { page = p } }
                    }
                    PageBody(page, sections(page), Modifier.weight(1f).fillMaxHeight(), wide = true, title = !shortWindow)
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    TabGrid(page) { page = it }
                    PageBody(page, sections(page), Modifier.fillMaxWidth().weight(1f), wide = false)
                }
            }
        }
    }
}

@Composable
private fun RailItem(p: SettingsPage, selected: Boolean, compact: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (compact) 40.dp else 52.dp)
            .background(if (selected) p.color.copy(alpha = 0.14f) else Color.Transparent, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(Modifier.size(if (compact) 28.dp else 32.dp).background(p.color.copy(alpha = if (selected) 0.28f else 0.14f), RoundedCornerShape(9.dp)), contentAlignment = Alignment.Center) {
            androidx.compose.material3.Icon(p.icon, contentDescription = null, tint = p.color, modifier = Modifier.size(18.dp))
        }
        Text(p.label, color = if (selected) MonitorColors.text else MonitorColors.label, fontSize = 15.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1, softWrap = false,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (selected) Box(Modifier.size(width = 3.dp, height = 18.dp).background(p.color, RoundedCornerShape(2.dp)))
    }
}

/** Phone portrait: every page visible at once in even rows (nothing hidden off the side). */
@Composable
private fun TabGrid(page: SettingsPage, onPick: (SettingsPage) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // Rows of at most three, as even as they come (8 pages: 3, 3, 2).
        val rows = SettingsPage.entries.chunked(3)
        rows.forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { p ->
                    val on = p == page
                    Row(
                        Modifier
                            .weight(1f)
                            .heightIn(min = 46.dp)
                            .background(if (on) p.color.copy(alpha = 0.18f) else MonitorColors.panel, RoundedCornerShape(12.dp))
                            .border(1.dp, if (on) p.color.copy(alpha = 0.8f) else MonitorColors.panelBorder, RoundedCornerShape(12.dp))
                            .clickable { onPick(p) }
                            .padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        androidx.compose.material3.Icon(p.icon, contentDescription = null, tint = p.color, modifier = Modifier.size(18.dp))
                        androidx.compose.foundation.layout.Spacer(Modifier.width(6.dp))
                        Text(p.short, color = if (on) MonitorColors.text else MonitorColors.label, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

/** One section of a page. */
class SettingsTab(val title: String, val content: @Composable () -> Unit)

/** Kept for callers that ask; cards always lay their own rows out in one column now. */
val LocalSectionColumns = androidx.compose.runtime.compositionLocalOf { 1 }

/**
 * One page. Wide: its title, then every card of the page tiled across the width (as many columns as fit at a
 * comfortable reading width). Narrow: a tab per card, one card at a time, full width.
 */
@Composable
private fun PageBody(p: SettingsPage, tabs: List<SettingsTab>, modifier: Modifier, wide: Boolean, title: Boolean = true) {
    var tab by androidx.compose.runtime.saveable.rememberSaveable(p.name) { mutableStateOf(0) }
    val current = tabs.getOrNull(tab) ?: tabs.first()
    androidx.compose.foundation.layout.BoxWithConstraints(modifier) {
        val cols = if (!wide) 1 else (maxWidth / 400.dp).toInt().coerceIn(1, 3)
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // A short window (phone landscape) skips the title: the side menu already shows which page this is.
            if (wide && title) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(44.dp).background(p.color.copy(alpha = 0.16f), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                    androidx.compose.material3.Icon(p.icon, contentDescription = null, tint = p.color, modifier = Modifier.size(24.dp))
                }
                Column {
                    Text(p.label, color = MonitorColors.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text(p.blurb, color = MonitorColors.label, fontSize = 14.sp)
                }
            }
            // Phone: tabs wrap onto a second line instead of running off the edge, so every one is visible.
            @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
            if (!wide && tabs.size > 1) androidx.compose.foundation.layout.FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                tabs.forEachIndexed { i, t -> SubTab(t.title, t === current, p.color) { tab = i } }
            }
            androidx.compose.runtime.key(p, if (wide) "all" else current.title) {
                val scroll = rememberScrollState()
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = 28.dp)) {
                        if (wide) Masonry(cols, Modifier.fillMaxWidth(), gap = 16.dp) { tabs.forEach { it.content() } }
                        else Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { current.content() }
                    }
                    // When there's more below, say so.
                    if (scroll.canScrollForward) Box(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(44.dp)
                            .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, MonitorColors.background)))
                    ) {
                        Text(
                            "More below ▾", color = MonitorColors.label, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.align(Alignment.BottomCenter).background(MonitorColors.panel, RoundedCornerShape(12.dp))
                                .border(1.dp, MonitorColors.panelBorder, RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 3.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SubTab(label: String, selected: Boolean, color: Color, onClick: () -> Unit) {
    Text(
        label,
        color = if (selected) MonitorColors.background else MonitorColors.label,
        fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
        modifier = Modifier
            .heightIn(min = 40.dp)
            .background(if (selected) color else MonitorColors.panel, RoundedCornerShape(20.dp))
            .border(1.dp, if (selected) color else MonitorColors.panelBorder, RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    )
}

/** A label with its control (or a slider with its note), kept together. */
@Composable
fun SettingGroup(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

/**
 * A section's settings in [columns] newspaper-style columns. Not used by Settings any more (it split cards apart);
 * kept for any screen that still wants it.
 */
@Composable
fun ColumnFlow(columns: Int, modifier: Modifier = Modifier, gap: androidx.compose.ui.unit.Dp = 8.dp, colGap: androidx.compose.ui.unit.Dp = 28.dp, content: @Composable () -> Unit) {
    val memo = androidx.compose.runtime.remember { arrayOfNulls<Any>(2) }
    androidx.compose.ui.layout.Layout(content, modifier) { measurables, constraints ->
        val g = gap.roundToPx(); val cg = colGap.roundToPx()
        val n = if (measurables.size < 5) 1 else columns.coerceIn(1, measurables.size)
        val fullW = constraints.boundedWidth(360.dp.roundToPx() * n)
        val colW = ((fullW - cg * (n - 1)) / n).coerceAtLeast(0)
        val placeables = measurables.map { it.measure(androidx.compose.ui.unit.Constraints(minWidth = colW, maxWidth = colW)) }
        val key = measurables.size to n
        @Suppress("UNCHECKED_CAST")
        val groups = (if (memo[0] == key) memo[1] as List<IntRange> else null)
            ?: partition(placeables.map { it.height + g }, n).also { memo[0] = key; memo[1] = it }
        var height = 0
        val spots = ArrayList<Triple<androidx.compose.ui.layout.Placeable, Int, Int>>()
        groups.forEachIndexed { c, range ->
            var y = 0
            range.forEach { i -> val pl = placeables[i]; spots += Triple(pl, c * (colW + cg), y); if (pl.height > 0) y += pl.height + g }
            height = maxOf(height, y - g)
        }
        layout(fullW, height.coerceAtLeast(0)) { spots.forEach { (pl, x, y) -> pl.place(x, y) } }
    }
}

/**
 * Cards packed into [columns] like bricks: each goes under whichever column is shortest so far, so columns end
 * close together and there are no big black holes.
 */
@Composable
fun Masonry(columns: Int, modifier: Modifier = Modifier, gap: androidx.compose.ui.unit.Dp = 12.dp, content: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(content, modifier) { measurables, constraints ->
        val g = gap.roundToPx()
        // Never more columns than cards: a page with one card uses the whole width.
        val n = columns.coerceAtMost(measurables.size).coerceAtLeast(1)
        val fullW = constraints.boundedWidth(360.dp.roundToPx() * n)
        val colW = ((fullW - g * (n - 1)) / n).coerceAtLeast(0)
        val heights = IntArray(n)
        val placed = measurables.map { m ->
            val pl = m.measure(androidx.compose.ui.unit.Constraints(minWidth = colW, maxWidth = colW))
            val c = heights.indices.minBy { heights[it] }
            val y = heights[c]
            if (pl.height > 0) heights[c] += pl.height + g
            Triple(pl, c * (colW + g), y)
        }
        val h = ((heights.maxOrNull() ?: 0) - g).coerceAtLeast(0)
        layout(fullW, h) { placed.forEach { (pl, x, y) -> pl.place(x, y) } }
    }
}

/** Sections can fold into a tappable header (closed by default) where a screen wants that; Settings keeps them open. */
val LocalCollapsibleSections = androidx.compose.runtime.compositionLocalOf { false }

/** The one card every setting lives in: same surface, header, spacing and type on every page. */
@Composable
fun SettingsSection(
    title: String, color: Color, subtitle: String? = null,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val collapsible = LocalCollapsibleSections.current
    var open by androidx.compose.runtime.saveable.rememberSaveable(title) { mutableStateOf(!collapsible) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(MonitorColors.panel, RoundedCornerShape(16.dp))
            .border(1.dp, MonitorColors.panelBorder, RoundedCornerShape(16.dp))
            .padding(horizontal = 18.dp, vertical = if (collapsible && !open) 6.dp else 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().then(if (collapsible) Modifier.heightIn(min = 44.dp).clickable { open = !open } else Modifier),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(Modifier.size(34.dp).background(color.copy(alpha = 0.16f), RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                if (icon != null) androidx.compose.material3.Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(19.dp))
                else Box(Modifier.size(10.dp).background(color, CircleShape))
            }
            Text(title, color = MonitorColors.text, fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f))
            if (collapsible) androidx.compose.material3.Icon(
                if (open) androidx.compose.material.icons.Icons.Default.ExpandLess else androidx.compose.material.icons.Icons.Default.ExpandMore,
                contentDescription = if (open) "Collapse" else "Expand", tint = MonitorColors.label
            )
        }
        if (open) {
            if (subtitle != null) Text(subtitle, color = MonitorColors.label, fontSize = 14.sp, lineHeight = 20.sp)
            androidx.compose.material3.HorizontalDivider(color = MonitorColors.panelBorder, thickness = 1.dp)
            CompositionLocalProvider(LocalSectionColumns provides 1) { content() }
        }
    }
}

/** A small heading inside a card, for a group of rows. */
@Composable
fun SettingHeading(text: String) {
    Text(text.uppercase(), color = MonitorColors.dim, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, modifier = Modifier.padding(top = 4.dp))
}

/** The switches you reach for most: a tile each, as many across as fit. */
@Composable
private fun QuickControls() {
    val context = LocalContext.current
    val overlaysOn by OverlaySettings.on.collectAsState()
    val profile by OverlaySettings.profile.collectAsState()
    val beep by com.pulsepointlabs.sarahmonitor.audio.AudioSettings.beepEnabled.collectAsState()
    val alerts by com.pulsepointlabs.sarahmonitor.audio.AudioSettings.alertsEnabled.collectAsState()
    val announce by com.pulsepointlabs.sarahmonitor.core.StressVoiceSettings.announce.collectAsState()
    val relax by com.pulsepointlabs.sarahmonitor.core.StressVoiceSettings.relax.collectAsState()
    val coach by com.pulsepointlabs.sarahmonitor.response.ResponseSettings.coachOn.collectAsState()
    val handsFree by com.pulsepointlabs.sarahmonitor.session.HandsFreeSettings.enabled.collectAsState()
    val safety by com.pulsepointlabs.sarahmonitor.safety.SafetySettings.enabled.collectAsState()
    val I = androidx.compose.material.icons.Icons.Default
    val pink = Color(0xFFFF7AB6)
    data class Q(val icon: androidx.compose.ui.graphics.vector.ImageVector, val color: Color, val label: String, val detail: String, val on: Boolean, val set: (Boolean) -> Unit)
    val tiles = listOf(
        Q(I.Layers, MonitorColors.pelvic, "Overlays", "Readings float over other apps on the ${profile.label.lowercase()}", overlaysOn) { OverlaySettings.toggle(context); MonitorService.start(context) },
        Q(I.MonitorHeart, MonitorColors.hr, "Heartbeat beep", "A beep with each beat", beep) { com.pulsepointlabs.sarahmonitor.audio.AudioSettings.setBeepEnabled(it) },
        Q(I.NotificationsActive, MonitorColors.warn, "Alerts", "High and low heart rate, long holds", alerts) { com.pulsepointlabs.sarahmonitor.audio.AudioSettings.setAlertsEnabled(it) },
        Q(I.RecordVoiceOver, pink, "Sarah live", "She talks you through sexual sessions", coach) { com.pulsepointlabs.sarahmonitor.response.ResponseSettings.setCoachOn(it) },
        Q(I.Hearing, MonitorColors.sdnn, "Hands-free Sarah", "Say \"Sarah, …\" to log or ask", handsFree) { com.pulsepointlabs.sarahmonitor.session.HandsFreeSettings.setEnabled(it) },
        Q(I.Campaign, StressColor, "Stress updates", "Sarah says when stress rises or eases", announce) { com.pulsepointlabs.sarahmonitor.core.StressVoiceSettings.setAnnounce(it) },
        Q(I.SelfImprovement, StressColor, "Relaxation cues", "A calm cue when stress stays high", relax) { com.pulsepointlabs.sarahmonitor.core.StressVoiceSettings.setRelax(it) },
        Q(I.HealthAndSafety, Color(0xFFFF4D5E), "Safety watch", if (safety) "Watching for falls and dangerous rhythms" else "Set up on the Safety page", safety) {
            if (!it) com.pulsepointlabs.sarahmonitor.safety.SafetySettings.setEnabled(false)
            else if (com.pulsepointlabs.sarahmonitor.safety.SafetySettings.contacts.value.isNotEmpty() && com.pulsepointlabs.sarahmonitor.safety.SafetyAlarm.smsAllowed(context)) com.pulsepointlabs.sarahmonitor.safety.SafetySettings.setEnabled(true)
        }
    )
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cols = (maxWidth / 300.dp).toInt().coerceIn(1, 4)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            tiles.chunked(cols).forEach { row ->
                Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { q -> QuickTile(q.icon, q.color, q.label, q.detail, q.on, q.set, Modifier.weight(1f).fillMaxHeight()) }
                    repeat(cols - row.size) { androidx.compose.foundation.layout.Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun QuickTile(icon: androidx.compose.ui.graphics.vector.ImageVector, color: Color, label: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier) {
    Row(
        modifier
            .heightIn(min = 84.dp)
            .background(if (on) color.copy(alpha = 0.10f) else MonitorColors.panel, RoundedCornerShape(16.dp))
            .border(1.dp, if (on) color.copy(alpha = 0.55f) else MonitorColors.panelBorder, RoundedCornerShape(16.dp))
            .clickable { onChange(!on) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(Modifier.size(40.dp).background(color.copy(alpha = if (on) 0.22f else 0.10f), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            androidx.compose.material3.Icon(icon, contentDescription = null, tint = if (on) color else MonitorColors.dim, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, color = MonitorColors.text, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text(detail, color = MonitorColors.label, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        SettingSwitch(on, onChange)
    }
}

/** A setting's name (and a line on what it does) with its control on the right. */
@Composable
fun SettingRow(label: String, detail: String? = null, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, color = MonitorColors.text, fontSize = 15.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp)
            if (detail != null) Text(detail, color = MonitorColors.label, fontSize = 13.sp, lineHeight = 18.sp)
        }
        trailing()
    }
}

@Composable
fun SettingSlider(label: String, valueText: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int = 0, onChange: (Float) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = MonitorColors.text, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Text(valueText, color = MonitorColors.pelvic, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.background(MonitorColors.pelvic.copy(alpha = 0.12f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
        }
        Slider(
            value = value, onValueChange = onChange, valueRange = range, steps = steps,
            colors = SliderDefaults.colors(thumbColor = MonitorColors.pelvic, activeTrackColor = MonitorColors.pelvic, inactiveTrackColor = MonitorColors.panelBorder)
        )
    }
}

@Composable
fun SettingSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    Switch(
        checked = checked, onCheckedChange = onChange,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White, checkedTrackColor = MonitorColors.pelvic, checkedBorderColor = MonitorColors.pelvic,
            uncheckedThumbColor = MonitorColors.label, uncheckedTrackColor = MonitorColors.background, uncheckedBorderColor = MonitorColors.dim
        )
    )
}

private val overlayEditing = mutableStateOf<OverlayProfile?>(null)

/**
 * Everything about the floating overlays in one place: which screen, on/off, which readings float, and how they
 * look. On a wide window the rows flow into columns across the page.
 */
@Composable
private fun OverlaysSection() {
    val context = LocalContext.current
    // The live preview shows only on this page: on the other Settings pages the overlays covered the settings (and
    // caught taps) on a phone in landscape.
    // 0.62.1: shown over this page again as soon as it opens (as before 0.60), with a button to tuck them away when
    // they sit over a switch.
    val previewing by OverlaySettings.previewing.collectAsState()
    val status by OverlaySettings.status.collectAsState()
    DisposableEffect(Unit) {
        OverlaySettings.setPreviewing(true)
        if (!MonitorService.running) MonitorService.start(context)
        onDispose { OverlaySettings.setPreviewing(false) }
    }
    val current by OverlaySettings.profile.collectAsState()
    val states by OverlaySettings.states.collectAsState()
    var editing by overlayEditing
    val profile = editing ?: current
    val st = states[profile] ?: return
    val canDraw = OverlaySettings.canDraw(context)
    SettingsSection(
        "Floating overlays", MonitorColors.pelvic, icon = androidx.compose.material.icons.Icons.Default.Layers, subtitle =
        "Your readings float over other apps. The phone and DeX each keep their own set, sizes and spots."
    ) {
        SettingGroup {
            if (!canDraw) {
                // A real button (it read as a warning before): Android's own switch, one tap away.
                Text("Android needs your OK once before anything can float over other apps.", color = MonitorColors.label, fontSize = 13.sp)
                androidx.compose.material3.Button(
                    onClick = { context.startActivity(OverlaySettings.permissionIntent(context)) },
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MonitorColors.pelvic, contentColor = MonitorColors.background)
                ) { Text("Allow overlays", fontSize = 15.sp, fontWeight = FontWeight.Bold) }
            } else if (st.on) {
                androidx.compose.material3.OutlinedButton(onClick = { OverlaySettings.setPreviewing(!previewing) }) {
                    Text(if (previewing) "Tuck them away (reach the settings under them)" else "Show them here", color = MonitorColors.pelvic, fontSize = 14.sp)
                }
            }
            if (canDraw && status.isNotBlank()) Text(status, color = if (status.startsWith("Floating")) MonitorColors.good else MonitorColors.warn, fontSize = 14.sp, lineHeight = 19.sp)
            SettingHeading("Settings for")
            ChoiceRow {
                OverlayProfile.entries.forEach { p ->
                    ChoiceChip(p.label + if (p == current) " (this screen)" else "", p == profile) { editing = p }
                }
            }
            SettingRow("Overlays on ${profile.label}") {
                SettingSwitch(st.on) {
                    OverlaySettings.setOn(context, it, profile)
                    MonitorService.start(context)
                }
            }
        }
        SettingGroup {
            SettingHeading("Handling them")
            Text(
                "Drag to move. Drag to the circle to close. Drag a corner to resize. Triple-click, 3-finger tap or middle-click a card to shrink it to a pill; tap the pill to bring it back. " +
                    "Mouse wheel over a card sets its own opacity. Long-press ＋ to show or hide the others. They hide while Sarah Monitor is in front, except on this page.",
                color = MonitorColors.label, fontSize = 13.sp, lineHeight = 18.sp
            )
        }
    }
    SettingsSection("Which readings float", MonitorColors.pelvic, icon = androidx.compose.material.icons.Icons.Default.Tune,
        subtitle = "For ${profile.label.lowercase()}. Each switch adds or removes one overlay.") {
        // 0.60: what the less obvious ones actually do, in a line each.
        fun explain(kind: OverlayKind): String? = when (kind) {
            OverlayKind.Phase -> "Where you are in a sexual response: baseline, building, plateau, climax, recovery. Read from heart rate, HRV, breathing and the pelvic sensor."
            OverlayKind.NearClimax -> "0–100: how close you look to climax right now. Builds count each time you climb toward it."
            OverlayKind.Stress -> "0–100 from HRV and heart rate against your own rest. Tell Sarah you're aroused and it says Aroused instead."
            OverlayKind.Load -> "How hard your body is working, 0–100, from heart rate and HRV. Blank while you're moving."
            else -> null
        }
        @Composable fun kindRow(kind: OverlayKind) = SettingRow(kind.label, explain(kind)) {
            SettingSwitch(kind in st.enabled) {
                OverlaySettings.set(context, kind, it, profile)
                MonitorService.start(context)
            }
        }
        OverlayKind.entries.forEach { kindRow(it) }
    }
    SettingsSection("Look", MonitorColors.pelvic, icon = androidx.compose.material.icons.Icons.Default.Opacity) {
        SettingSlider("Opacity (all overlays)", "${(st.opacity * 100).toInt()}%", st.opacity, OverlaySettings.MIN_OPACITY..1f) {
            OverlaySettings.setOpacity(context, it, profile)
        }
        OverlayLook(st, profile)
    }
}

@Composable
private fun OverlayLook(st: com.pulsepointlabs.sarahmonitor.overlay.OverlayProfileState, profile: OverlayProfile) {
    val context = LocalContext.current
    run {
        SettingRow(
            "Fade readings too",
            if (st.fadeReadings) "Opacity fades the whole overlay" else "Only the background fades; numbers stay solid"
        ) { SettingSwitch(st.fadeReadings) { OverlaySettings.setFadeReadings(context, it, profile) } }
        SettingGroup {
        SettingSlider("＋ button size", "${st.plusSizeDp} dp", st.plusSizeDp.toFloat(), OverlaySettings.MIN_PLUS_DP.toFloat()..OverlaySettings.MAX_PLUS_DP.toFloat()) {
            OverlaySettings.setPlusSize(context, it.toInt(), profile)
        }
        // In-page preview of the ＋ at its real size (the live one updates too while this page is open).
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            Box(
                Modifier
                    .size(st.plusSizeDp.dp)
                    .background(MonitorColors.warn.copy(alpha = st.opacity), CircleShape)
                    .border(2.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text("+", color = MonitorColors.background, fontSize = (st.plusSizeDp * 0.62f).sp, fontWeight = FontWeight.Bold)
            }
        }
        }
    }
}


/** Adds a synthetic session (clearly titled) for checking the session report without a real one. */
@Composable
private fun SampleSessionSection(onMessage: (String) -> Unit) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    SettingsSection("Sample session", MonitorColors.label) {
        Text(
            "Adds \"${com.pulsepointlabs.sarahmonitor.session.SampleSession.TITLE}\" to Sessions: made-up numbers shaped like a real night " +
                "(three near-climax builds stacking, then a climax with 13 pelvic pulses), so you can look over the report. Delete it like any session.",
            color = MonitorColors.label, fontSize = 13.sp
        )
        androidx.compose.material3.OutlinedButton(onClick = {
            scope.launch {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.pulsepointlabs.sarahmonitor.session.SampleSession.add(com.pulsepointlabs.sarahmonitor.core.MonitorHub.recorder.dao) }
                onMessage("Sample session added to Sessions")
            }
        }) { Text("Add a sample session", fontSize = 15.sp) }
        Text(
            "Or a made-up body-exploration session (a Foley passed landmark by landmark, two enema rounds, then stroking with the catheter in), " +
                "to look over the Procedure and Trends tabs.",
            color = MonitorColors.label, fontSize = 13.sp
        )
        androidx.compose.material3.OutlinedButton(onClick = {
            scope.launch {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.pulsepointlabs.sarahmonitor.session.SampleSession.addExploration(com.pulsepointlabs.sarahmonitor.core.MonitorHub.recorder.dao) }
                onMessage("Sample exploration added to Sessions")
            }
        }) { Text("Add a sample exploration", fontSize = 15.sp) }
        Text(
            "Or a made-up ordinary day (a General session: calm, a rushed stretch with stress and an HRV drop, a cigarette break, " +
                "settling), to look over the session review: zoom, tooltips and alerts.",
            color = MonitorColors.label, fontSize = 13.sp
        )
        androidx.compose.material3.OutlinedButton(onClick = {
            scope.launch {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.pulsepointlabs.sarahmonitor.session.SampleSession.addDay(com.pulsepointlabs.sarahmonitor.core.MonitorHub.recorder.dao) }
                onMessage("Sample day added to Sessions")
            }
        }) { Text("Add a sample day", fontSize = 15.sp) }
    }
}

/**
 * 0.70.6: when something goes wrong, one tap copies a report to paste to Claude: the settings that decide whether
 * she's heard, then the last hour of what the app did and why. It also goes to the home base by itself.
 */
@Composable
fun ProblemReportSection(onMessage: (String) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var minutes by remember { mutableStateOf(60) }
    SettingsSection("Problem report", MonitorColors.warn, icon = androidx.compose.material.icons.Icons.Default.BugReport) {
        Text("Something went wrong? Copy this and paste it to Claude. It's what the app did and why, minute by minute: her listening, her answers, every line she said or didn't, media pauses, the mic, alerts. The home base gets a copy by itself too.",
            color = MonitorColors.label, fontSize = 14.sp)
        ChoiceRow {
            listOf(15, 60, 240).forEach { m -> ChoiceChip(if (m < 60) "Last $m min" else "Last ${m / 60} h", minutes == m) { minutes = m } }
        }
        androidx.compose.foundation.layout.Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
            androidx.compose.material3.Button(onClick = {
                val r = com.pulsepointlabs.sarahmonitor.core.DiagLog.report(context, minutes)
                ProblemReport.copy(context, r)
                com.pulsepointlabs.sarahmonitor.home.HomeBase.pushDiagLog()
                onMessage("Problem report copied: paste it to Claude")
            }) { Text("Copy problem report", fontSize = 15.sp) }
            androidx.compose.material3.OutlinedButton(onClick = { ProblemReport.share(context, com.pulsepointlabs.sarahmonitor.core.DiagLog.report(context, minutes)) }) { Text("Share…", fontSize = 15.sp) }
        }
    }
}

/** Copy / share the problem report. */
object ProblemReport {
    fun copy(c: android.content.Context, text: String) {
        val cm = c.getSystemService(android.content.ClipboardManager::class.java)
        cm?.setPrimaryClip(android.content.ClipData.newPlainText("Sarah Monitor problem report", text))
    }
    fun share(c: android.content.Context, text: String) {
        val i = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
            .putExtra(android.content.Intent.EXTRA_SUBJECT, "Sarah Monitor problem report").putExtra(android.content.Intent.EXTRA_TEXT, text)
        c.startActivity(android.content.Intent.createChooser(i, "Send the problem report").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
