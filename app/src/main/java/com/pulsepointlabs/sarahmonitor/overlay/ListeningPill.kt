package com.pulsepointlabs.sarahmonitor.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.filled.Close
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.pulsepointlabs.sarahmonitor.response.ClimaxPink
import com.pulsepointlabs.sarahmonitor.session.ListenState
import com.pulsepointlabs.sarahmonitor.session.ListenState.Phase
import com.pulsepointlabs.sarahmonitor.ui.MonitorColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 0.53: the little pill at the bottom center of the screen while he talks to Sarah by name. It shows she's listening
 * (a ring that pulses with his voice), counts down when he pauses so a tangent never gets cut off by surprise (tap it
 * for more time), says "Got it" the moment she has everything, shows she's working on it, then a check, and it's gone.
 * Over any app (it's a floating window like the overlays), on the phone or DeX, sized for each. Touches outside the
 * pill go straight through.
 */
class ListeningOverlay(private val base: Context, private val scope: CoroutineScope) {
    private var view: android.view.View? = null
    private var owner: PillOwner? = null
    private var wm: WindowManager? = null
    private var removing: kotlinx.coroutines.Job? = null

    fun start() {
        // Its own timers: the check fades, and nothing stays stuck on screen.
        scope.launch {
            ListenState.state.collectLatest { s ->
                when {
                    // 0.70.3: a problem stays to be read; while she's about to talk it stays until her voice starts.
                    s.problem && s.phase != Phase.Listening && s.phase != Phase.Off -> { delay(ListenState.PROBLEM_MS); ListenState.offIfStill(s.seq) }
                    s.waitVoice && (s.phase == Phase.Done || s.phase == Phase.Working) -> { delay(ListenState.VOICE_WAIT_MS); ListenState.offIfStill(s.seq) }
                    else -> when (s.phase) {
                    Phase.Done -> { delay(if (s.doneText != null) ListenState.SAVED_MS else ListenState.DONE_MS); ListenState.offIfStill(s.seq) }
                    Phase.Working -> { delay(ListenState.WORKING_MAX_MS); ListenState.offIfStill(s.seq) }
                    Phase.Heard -> { delay(15_000L); ListenState.offIfStill(s.seq) }
                    else -> Unit
                    }
                }
            }
        }
        scope.launch {
            // 0.64: only over other apps. With Sarah Monitor on screen the top bar's Sarah button shows the same
            // thing in place (the floating pill sat over the monitor's readings while he dictated).
            kotlinx.coroutines.flow.combine(ListenState.state, OverlaySettings.appInFront) { s, front -> s to front }.collect { (s, front) ->
                if (s.phase == Phase.Off || front) {
                    // Let it fade out first.
                    if (view != null && removing?.isActive != true) removing = scope.launch { delay(450L); hide() }
                } else {
                    removing?.cancel(); removing = null
                    if (view == null && OverlaySettings.canDraw(base)) show()
                }
            }
        }
    }

    private fun show() {
        val displayId = OverlayDisplay.targetDisplayId(base)
        val context = OverlayDisplay.overlayContext(base, displayId)
        val w = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val density = context.resources.displayMetrics.density
        val big = displayId != Display.DEFAULT_DISPLAY
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            // Phone: above the chat box and the navigation bar. DeX: just above the taskbar.
            y = ((if (big) 24 else 96) * density).roundToInt()
            title = "Sarah listening"
        }
        val o = PillOwner().also { it.start() }
        val v = ComposeView(context).apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setContent { ListeningPillHost(big) }
        }
        if (runCatching { w.addView(v, params) }.isFailure) { o.destroy(); return }
        view = v; owner = o; wm = w
    }

    private fun hide() {
        view?.let { v -> runCatching { wm?.removeView(v) } }
        owner?.destroy()
        view = null; owner = null; wm = null
    }

    fun stop() = hide()
}

private class PillOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val controller = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = controller.savedStateRegistry
    fun start() { controller.performRestore(null); registry.currentState = Lifecycle.State.RESUMED }
    fun destroy() { registry.currentState = Lifecycle.State.DESTROYED }
}

/** The pill with its own fade in and out, following [ListenState]. Also used inside the app without overlay permission. */
@Composable
fun ListeningPillHost(big: Boolean, modifier: Modifier = Modifier) {
    val s by ListenState.state.collectAsState()
    val hf by com.pulsepointlabs.sarahmonitor.core.MonitorHub.handsFree.status.collectAsState()
    val shown = remember { MutableTransitionState(false) }
    shown.targetState = s.phase != Phase.Off
    // Keep the last thing it said while it fades out.
    var last by remember { mutableStateOf(s) }
    if (s.phase != Phase.Off) last = s
    AnimatedVisibility(
        shown, modifier,
        enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 2 } + scaleIn(tween(220), initialScale = 0.92f),
        exit = fadeOut(tween(320)) + slideOutVertically(tween(320)) { it / 3 }
    ) {
        ListeningPill(last, hf.message, big)
    }
}

/**
 * One state of the pill. Listening: the ring is full and pulses with his voice; when he pauses it drains over the
 * time she'll wait, turning amber near the end, with the seconds left. Got it / Done: green check. Working: a turning
 * arc and what she's doing ("Thinking…").
 */
@Composable
fun ListeningPill(s: ListenState.State, working: String, big: Boolean, animate: Boolean = true) {
    // 0.58: small and out of the way (the old one was tall and wide enough to cover controls).
    val h = if (big) 44.dp else 40.dp
    val ring = if (big) 24.dp else 22.dp
    val title = if (big) 15.sp else 14.sp
    val small = 13.sp
    val left = if (s.phase == Phase.Listening) ListenState.secondsLeft(s.quietMs, s.needMs) else null
    val fraction = if (s.phase == Phase.Listening) ListenState.ringFraction(s.quietMs, s.needMs) else 1f
    val accent by animateColorAsState(
        when (s.phase) {
            Phase.Listening -> if (left != null && fraction < 0.4f) MonitorColors.warn else ClimaxPink
            Phase.Heard, Phase.Done -> MonitorColors.good
            Phase.Working -> ClimaxPink
            Phase.Off -> MonitorColors.dim
        }, tween(250), label = "pillColor"
    )
    // A brief "+6 s" after he taps for more time.
    var tappedAt by remember { mutableLongStateOf(0L) }
    var plus by remember { mutableStateOf(false) }
    LaunchedEffect(tappedAt) { if (tappedAt > 0) { plus = true; delay(1_200L); plus = false } }
    val tap = remember { MutableInteractionSource() }
    Row(
        Modifier
            .padding(8.dp)
            .shadow(10.dp, RoundedCornerShape(h / 2), clip = false)
            .clip(RoundedCornerShape(h / 2))
            .background(MonitorColors.panel.copy(alpha = 0.94f))
            .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(h / 2))
            // 0.70.1: tap = stop listening (it used to only add time, so a pill stuck listening to a video had no way out).
            .clickable(tap, indication = null, enabled = s.phase in STOPPABLE) {
                com.pulsepointlabs.sarahmonitor.core.MonitorHub.handsFree.stopListening()
            }
            .heightIn(min = h)
            .widthIn(min = 120.dp, max = if (big) 380.dp else 300.dp)
            .padding(start = 9.dp, end = 14.dp)
            .semantics { contentDescription = "Sarah is " + phaseWords(s, working) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        PillRing(s, fraction, accent, ring, animate)
        Column(Modifier.weight(1f, fill = false)) {
            AnimatedContent(phaseTitle(s, working), transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(120)) }, label = "pillTitle") { t ->
                Text(t, color = MonitorColors.text, fontSize = title, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
            // One small line under the title, only when it says something: the last seconds of a pause, or the note that was saved.
            val sub = when {
                plus -> "More time to talk"
                s.phase == Phase.Listening && left != null && left <= 4.0 -> "${"%.0f".format(kotlin.math.ceil(left))} s"
                // 0.70.3: what she's doing behind the scenes, in plain words, until she starts talking.
                s.step != null -> s.step
                s.phase == Phase.Done -> ListenState.savedParts(s.doneText)?.second?.let { "“$it”" }
                else -> null
            }
            if (sub != null) Text(sub, color = if (plus) MonitorColors.good else if (s.problem && s.step == sub) MonitorColors.warn else MonitorColors.label, fontSize = small, maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        if (s.phase in STOPPABLE) StopMark(accent, if (big) 22.dp else 20.dp)
    }
}

private fun phaseTitle(s: ListenState.State, working: String): String = when (s.phase) {
    Phase.Listening -> if (s.answering) "Your answer…" else "Listening"
    Phase.Heard -> "Got it"
    Phase.Working -> "Saving…"
    Phase.Done -> ListenState.savedParts(s.doneText)?.first?.let { "Saved · $it" } ?: "Got it"
    Phase.Off -> ""
}

private fun phaseWords(s: ListenState.State, working: String) = phaseTitle(s, working).lowercase().ifBlank { "idle" }

/** The ring: a track, the arc (full, draining, or turning while she works), and in the middle a dot or a check. */
@Composable
private fun PillRing(s: ListenState.State, fraction: Float, accent: Color, size: androidx.compose.ui.unit.Dp, animate: Boolean = true) {
    val sweep by animateFloatAsState(fraction, tween(110, easing = LinearEasing), label = "pillSweep")
    val level by animateFloatAsState(if (s.phase == Phase.Listening) s.level else 0f, tween(90), label = "pillLevel")
    var turn = 0f
    var breathe = 1f
    if (animate) {
        val spin = rememberInfiniteTransition(label = "pillSpin")
        turn = spin.animateFloat(0f, 360f, infiniteRepeatable(tween(1_100, easing = LinearEasing), RepeatMode.Restart), label = "pillTurn").value
        breathe = spin.animateFloat(0.85f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pillBreathe").value
    }
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val stroke = this.size.minDimension * 0.11f
            val inset = stroke / 2
            val arcSize = Size(this.size.width - stroke, this.size.height - stroke)
            val tl = Offset(inset, inset)
            drawArc(MonitorColors.panelBorder, 0f, 360f, false, tl, arcSize, style = Stroke(stroke))
            when (s.phase) {
                Phase.Working -> drawArc(accent, turn - 90f, 100f, false, tl, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
                Phase.Listening -> drawArc(accent, -90f, 360f * sweep, false, tl, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
                else -> drawArc(accent, -90f, 360f, false, tl, arcSize, style = Stroke(stroke))
            }
            val c = center
            val r = this.size.minDimension
            when (s.phase) {
                Phase.Listening -> {
                    // A dot that swells with his voice (and breathes gently while he's quiet).
                    val dot = r * (0.13f + 0.17f * level.coerceIn(0f, 1f)) * (if (level < 0.15f) breathe else 1f)
                    drawCircle(accent.copy(alpha = 0.25f), dot * 1.7f, c)
                    drawCircle(accent, dot, c)
                }
                Phase.Heard, Phase.Done -> {
                    // A check mark.
                    val p = androidx.compose.ui.graphics.Path().apply {
                        moveTo(c.x - r * 0.18f, c.y + r * 0.01f)
                        lineTo(c.x - r * 0.04f, c.y + r * 0.15f)
                        lineTo(c.x + r * 0.2f, c.y - r * 0.13f)
                    }
                    drawPath(p, accent, style = Stroke(stroke * 1.1f, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                }
                else -> drawCircle(accent.copy(alpha = 0.6f), r * 0.1f, c)
            }
        }
    }
}


/**
 * 0.64: the pill's state inside the app, in the top bar's Sarah button (same height as the bar's buttons): the ring,
 * then "Listening", the last seconds of a pause, "Saving…" or "Saved · Note". Tap while listening for more time.
 * Null when there's nothing to show (the button shows its usual on/off look then).
 */
@Composable
fun ListeningInBar(labeled: Boolean, height: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier, animate: Boolean = true): Boolean {
    val s by ListenState.state.collectAsState()
    val hf by com.pulsepointlabs.sarahmonitor.core.MonitorHub.handsFree.status.collectAsState()
    if (s.phase == Phase.Off) return false
    val left = if (s.phase == Phase.Listening) ListenState.secondsLeft(s.quietMs, s.needMs) else null
    val fraction = if (s.phase == Phase.Listening) ListenState.ringFraction(s.quietMs, s.needMs) else 1f
    val accent by animateColorAsState(
        when (s.phase) {
            Phase.Listening -> if (left != null && fraction < 0.4f) MonitorColors.warn else ClimaxPink
            Phase.Heard, Phase.Done -> MonitorColors.good
            else -> ClimaxPink
        }, tween(250), label = "barPillColor"
    )
    val words = InBarWords.of(s, left)
    val tap = remember { MutableInteractionSource() }
    Row(
        modifier.height(height).clip(RoundedCornerShape(8.dp))
            .background(accent.copy(alpha = 0.16f)).border(1.dp, accent.copy(alpha = 0.8f), RoundedCornerShape(8.dp))
            .clickable(tap, indication = null, enabled = s.phase in STOPPABLE) { com.pulsepointlabs.sarahmonitor.core.MonitorHub.handsFree.stopListening() }
            .padding(start = 6.dp, end = if (labeled) 10.dp else 6.dp)
            .widthIn(max = if (labeled) 260.dp else 140.dp)
            .semantics { contentDescription = "Sarah: " + words + " " + hf.message },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        PillRing(s, fraction, accent, 20.dp, animate)
        Text(if (labeled) words else InBarWords.short(s, left), color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        if (s.phase in STOPPABLE) StopMark(accent, 18.dp)
    }
    return true
}

/** 0.70.1: while she's listening or hasn't acted on it yet, a tap on the pill stops her. */
val STOPPABLE = setOf(Phase.Listening, Phase.Heard, Phase.Working)

/** The ✕ at the end of the pill: tap to stop listening. */
@Composable
private fun StopMark(color: Color, size: androidx.compose.ui.unit.Dp) {
    Box(Modifier.size(size).clip(androidx.compose.foundation.shape.CircleShape).background(color.copy(alpha = 0.22f)), contentAlignment = Alignment.Center) {
        androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.Close, contentDescription = "Stop listening", tint = color, modifier = Modifier.size(size * 0.7f))
    }
}

/** The in-bar pill's words. Pure; tested. */
object InBarWords {
    fun of(s: ListenState.State, left: Double?): String = when (s.phase) {
        Phase.Listening -> (if (s.answering) "Your answer" else "Listening") +
            if (left != null && left <= 4.0) " · ${"%.0f".format(kotlin.math.ceil(left))} s" else ""
        Phase.Heard -> "Got it"
        Phase.Working -> s.step ?: "Saving…"
        Phase.Done -> s.step?.let { st -> (ListenState.savedParts(s.doneText)?.first?.let { "Saved · " } ?: "") + st }
            ?: ListenState.savedParts(s.doneText)?.first?.let { "Saved · $it" } ?: "Got it"
        Phase.Off -> ""
    }
    /** Phone width: one word. */
    fun short(s: ListenState.State, left: Double?): String = when (s.phase) {
        Phase.Listening -> if (left != null && left <= 4.0) "${"%.0f".format(kotlin.math.ceil(left))} s" else "Listening"
        // The same word as the labeled pill: "Got it" until it's actually filed (0.64.2: it said "Saved" too soon).
        Phase.Heard -> "Got it"
        Phase.Done -> if (ListenState.savedParts(s.doneText) != null) "Saved" else "Got it"
        Phase.Working -> "Saving"
        Phase.Off -> ""
    }
}

/** Whether the app is in focus mode (no top bar), for where the in-app listening pill goes. */
object FocusModeNow { val on = androidx.compose.runtime.mutableStateOf(false) }
