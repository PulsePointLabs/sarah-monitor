package com.pulsepointlabs.sarahmonitor.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pulsepointlabs.sarahmonitor.session.HandsFreeSettings
import kotlinx.coroutines.delay

/**
 * A short in-app pop-up: [title], how it was filed ([chips], or [filed] as one line), his words, Sarah's [reply], an
 * optional quiet footnote, and an optional button ([actionLabel], e.g. "Undo").
 */
data class Notice(
    val title: String, val filed: String, val words: String, val footnote: String? = null, val atMs: Long = System.currentTimeMillis(),
    val actionLabel: String? = null, val action: (() -> Unit)? = null,
    /** How it was filed, one label each ("Activity", "How I feel", "urge 7/10"). */
    val chips: List<String> = emptyList(),
    /** What Sarah said back, if anything. */
    val reply: String? = null,
    /** An event he logged (by voice or by tapping): these follow the pop-ups switch in the top bar. */
    val event: Boolean = false,
    /** Came from Sarah (hands-free), not a tap. */
    val voice: Boolean = false
)

private val SARAH = Color(0xFFFF7AB6)

/** How long a pop-up stays: a little longer when it has a button to reach. */
private fun holdMs(n: Notice) = if (n.action != null) 9_000L else 6_000L

/**
 * Pop-up at the bottom of the app for [notice]: a compact card that hides by itself (a thin bar shows the time left)
 * or on tap. Logged events don't show while Sarah's pop-ups are switched off (the top-bar button); they're stored
 * all the same. Lives above every screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NoticeHost(notice: Notice?, onDismiss: (Notice) -> Unit, modifier: Modifier = Modifier) {
    val popups by HandsFreeSettings.popups.collectAsState()
    val visible = notice?.takeIf { !it.event || popups }
    var shown by remember { mutableStateOf<Notice?>(null) }
    if (visible != null) shown = visible
    val left = remember { Animatable(1f) }
    LaunchedEffect(notice, visible) {
        if (notice == null) return@LaunchedEffect
        if (visible == null) { onDismiss(notice); return@LaunchedEffect }
        left.snapTo(1f)
        left.animateTo(0f, tween(holdMs(visible).toInt(), easing = LinearEasing))
        delay(150L)
        onDismiss(notice)
    }
    // At the bottom, so it never covers the top bar (Record, Mark, the toggles).
    Box(modifier.fillMaxSize().safeDrawingPadding().padding(bottom = 16.dp), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(
            visible = visible != null,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut()
        ) {
            val n = shown ?: return@AnimatedVisibility
            val accent = when {
                n.voice -> SARAH
                n.event -> MonitorColors.good
                else -> MonitorColors.pelvic
            }
            val shape = RoundedCornerShape(14.dp)
            // A short screen (phone landscape) gets a tighter card: one line of his words, two of hers.
            val short = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 500
            Column(
                Modifier.padding(horizontal = 12.dp).widthIn(max = 520.dp).fillMaxWidth()
                    .shadow(12.dp, shape)
                    .clip(shape)
                    .background(MonitorColors.panel)
                    .border(1.dp, accent.copy(alpha = 0.55f), shape)
                    .clickable { onDismiss(n) }
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    // Header: what happened, and the button.
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            when { n.voice -> Icons.Default.Mic; n.event -> Icons.Default.EditNote; else -> Icons.Default.Info },
                            contentDescription = null, tint = accent, modifier = Modifier.size(18.dp)
                        )
                        Text(n.title, color = accent, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        if (n.chips.isEmpty() && n.filed.isNotBlank()) Text(
                            n.filed, color = MonitorColors.text, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                        ) else Spacer(Modifier.weight(1f))
                        if (n.action != null && n.actionLabel != null) Text(
                            n.actionLabel, color = MonitorColors.warn, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                            modifier = Modifier
                                .border(1.dp, MonitorColors.warn.copy(alpha = 0.8f), RoundedCornerShape(8.dp))
                                .clickable { n.action.invoke(); onDismiss(n) }
                                .padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }
                    // How it was filed: labels, like the chips everywhere else in the app.
                    if (n.chips.isNotEmpty()) FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), maxLines = if (short) 1 else 2
                    ) {
                        n.chips.forEach { c ->
                            Text(
                                c, color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                                modifier = Modifier.background(accent.copy(alpha = 0.14f), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    // His words, then Sarah's reply: a couple of lines each (the whole thing is in the session).
                    if (n.words.isNotBlank()) Text(
                        "“${n.words.trim()}”", color = MonitorColors.text, fontSize = 14.sp, lineHeight = 19.sp,
                        maxLines = if (short) 1 else 2, overflow = TextOverflow.Ellipsis
                    )
                    n.reply?.takeIf { it.isNotBlank() }?.let { r ->
                        Text(
                            buildAnnotatedString {
                                withStyle(SpanStyle(color = SARAH, fontWeight = FontWeight.Bold)) { append("Sarah  ") }
                                append(r.trim())
                            },
                            color = MonitorColors.label, fontSize = 14.sp, lineHeight = 19.sp, maxLines = if (short) 2 else 3, overflow = TextOverflow.Ellipsis
                        )
                    }
                    n.footnote?.let {
                        Text(it, color = MonitorColors.label, fontSize = 13.sp, fontStyle = FontStyle.Italic, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                // Time left before it hides.
                Box(Modifier.fillMaxWidth(left.value).height(2.dp).background(accent.copy(alpha = 0.7f)))
            }
        }
    }
}

/** "Activity + How I feel" → ["Activity", "How I feel"], plus extras, without repeats. Pure; unit-tested. */
fun noticeChips(typeLabel: String, vararg extra: String?): List<String> =
    (typeLabel.split(" + ") + extra.filterNotNull().flatMap { it.split(" · ") })
        .map { it.trim().replaceFirstChar { c -> c.uppercase() } }.filter { it.isNotBlank() }
        .distinctBy { it.lowercase() }
