package com.pulsepointlabs.sarahmonitor.response

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.filled.Accessibility
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pulsepointlabs.sarahmonitor.core.MonitorHub
import com.pulsepointlabs.sarahmonitor.overlay.OverlaySettings
import com.pulsepointlabs.sarahmonitor.ui.MonitorColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/*
 * Chat with Sarah (0.47.0): one message thread, like texting, holding everything they've said to each other: what he
 * typed here, photos he sent, and what he said hands-free (notes, questions, settings), with her replies. Sarah v1's
 * chat was studied for how it works (bubbles, several pictures per message, dictation, autosaved history); none of
 * its code is used.
 */

private val HisBubble = ClimaxPink
private val HerBubble = Color(0xFF16222F)
private val timeFmt = DateTimeFormatter.ofPattern("h:mm a")

/** Top-bar button: opens the chat; a count of her messages he hasn't seen. */
@Composable
fun SarahChatButton(labeled: Boolean, height: Dp) {
    val version by SarahMemory.version.collectAsState()
    val seen by SarahThread.lastSeen.collectAsState()
    val unread = remember(version, seen) { SarahMemory.all().count { it.who == "sarah" && it.t > seen && SarahThread.inChat(it) } }
    val c = ClimaxPink
    Box {
        Row(
            Modifier.height(height)
                .border(1.dp, c.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                .clickable { SarahThread.show() }
                .padding(horizontal = if (labeled) 10.dp else 7.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(Icons.Default.Forum, contentDescription = "Chat with Sarah" + if (unread > 0) ", $unread new" else "", tint = c, modifier = Modifier.size(18.dp))
            if (labeled) Text("Chat", color = c, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        if (unread > 0) Box(
            Modifier.align(Alignment.TopEnd).offset(x = 5.dp, y = (-5).dp).size(17.dp).background(MonitorColors.alarm, CircleShape),
            contentAlignment = Alignment.Center
        ) { Text(if (unread > 9) "9+" else "$unread", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, lineHeight = 10.sp) }
    }
}

/** Her picture in the chat: a soft pink circle with her initial. */
@Composable
fun SarahAvatar(size: Dp) {
    Box(
        Modifier.size(size).background(Brush.linearGradient(listOf(Color(0xFFFF9CC8), Color(0xFFB45BFF))), CircleShape),
        contentAlignment = Alignment.Center
    ) { Text("S", color = Color.White, fontSize = (size.value * 0.46f).sp, fontWeight = FontWeight.Bold) }
}

/** The full-screen chat, drawn over the app. */
@Composable
fun SarahChatScreen(onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val version by SarahMemory.version.collectAsState()
    val busy by SarahThread.busy.collectAsState()
    val failed by SarahThread.failed.collectAsState()
    val hf by MonitorHub.handsFree.status.collectAsState()
    // Seen as soon as it's on screen, and anything new while it stays open.
    LaunchedEffect(version) { SarahThread.markSeen() }
    DisposableEffect(Unit) { onDispose { SarahThread.replyingTo.value = null } }
    // Her automatic stress check-ins stay out of the chat (she still knows she said them).
    val lines = remember(version) { SarahMemory.all().filter(SarahThread::inChat) }
    val thinking = busy || hf.message.startsWith("Thinking")
    val page by SarahThread.page.collectAsState()
    DisposableEffect(Unit) { onDispose { SarahThread.page.value = ChatPage.Thread } }
    val back = { SarahThread.page.value = ChatPage.Thread }
    when (page) {
        ChatPage.Photos -> { Box(Modifier.fillMaxSize().background(MonitorColors.background).safeDrawingPadding()) { PhotosPage(back) }; return }
        ChatPage.Notebook -> { Box(Modifier.fillMaxSize().background(MonitorColors.background).safeDrawingPadding()) { NotebookPage(back) }; return }
        ChatPage.Body -> { Box(Modifier.fillMaxSize().background(MonitorColors.background).safeDrawingPadding()) { BodyAtlasPage(Modifier.fillMaxSize(), onBack = back) }; return }
        ChatPage.Thread -> Unit
    }
    Box(Modifier.fillMaxSize().background(MonitorColors.background).safeDrawingPadding()) {
        Column(Modifier.fillMaxSize()) {
            ChatHeader(onClose, thinking, hf.listening)
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                val w = this.maxWidth.coerceAtMost(860.dp)
                // On DeX the thread stays a readable width in the middle.
                Box(Modifier.widthIn(max = 860.dp).fillMaxSize()) {
                    ChatThread(lines, thinking, failed, w)
                }
            }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(Modifier.widthIn(max = 860.dp).fillMaxWidth()) { ChatComposer() }
            }
        }
    }
}

@Composable
private fun ChatHeader(onClose: () -> Unit, thinking: Boolean, listening: Boolean) {
    val readAloud by SarahThread.readAloud.collectAsState()
    Row(
        Modifier.fillMaxWidth().background(MonitorColors.panel).padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = MonitorColors.text, modifier = Modifier.size(24.dp))
        }
        SarahAvatar(40.dp)
        Column(Modifier.weight(1f)) {
            Text("Sarah", color = MonitorColors.text, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(
                when { thinking -> "typing…"; listening -> "Listening for her name"; else -> "Here with you" },
                color = if (thinking) ClimaxPink else MonitorColors.label, fontSize = 13.sp, maxLines = 1
            )
        }
        Box(
            Modifier.size(44.dp).clip(CircleShape).clickable { SarahThread.setReadAloud(!readAloud); if (readAloud) MonitorHub.audio.hush() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                if (readAloud) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                contentDescription = if (readAloud) "Her replies are read aloud: tap to stop" else "Her replies are silent: tap to have them read aloud",
                tint = if (readAloud) ClimaxPink else MonitorColors.label, modifier = Modifier.size(24.dp)
            )
        }
        var more by remember { mutableStateOf(false) }
        Box {
            Box(Modifier.size(44.dp).clip(CircleShape).clickable { more = true }, contentAlignment = Alignment.Center) {
                Icon(Icons.Default.MoreVert, contentDescription = "Photos, head to toe, her notebook", tint = MonitorColors.text, modifier = Modifier.size(24.dp))
            }
            DropdownMenu(expanded = more, onDismissRequest = { more = false }, containerColor = MonitorColors.panel) {
                DropdownMenuItem(text = { Text("Photos") }, leadingIcon = { Icon(Icons.Default.PhotoLibrary, null, tint = ClimaxPink) }, onClick = { more = false; SarahThread.page.value = ChatPage.Photos })
                DropdownMenuItem(text = { Text("Head to toe") }, leadingIcon = { Icon(Icons.Default.Accessibility, null, tint = ClimaxPink) }, onClick = { more = false; SarahThread.page.value = ChatPage.Body })
                DropdownMenuItem(text = { Text("Sarah's notebook") }, leadingIcon = { Icon(Icons.Default.EditNote, null, tint = ClimaxPink) }, onClick = { more = false; SarahThread.page.value = ChatPage.Notebook })
            }
        }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(MonitorColors.panelBorder))
}

/** One row of the thread. */
private sealed interface Row_ {
    val key: String
    data class Day(val label: String, override val key: String) : Row_
    data class Msg(val line: SarahMemory.Line, val first: Boolean, val last: Boolean, override val key: String) : Row_
    /** A quiet note that she wrote in her notebook or filed a finding (with Undo). */
    data class Note(val text: String, val undone: Boolean, val undo: () -> Unit, val redo: () -> Unit, override val key: String) : Row_
}

/** Her notebook entries and the findings she filed from the chat, as quiet notes in the thread. */
private class NoteAt(val t: Long, val row: Row_.Note)

private fun notesAt(entries: List<SarahNotebook.Entry>, findings: List<AnatomyLog.Finding>): List<NoteAt> =
    entries.filter { it.by == "sarah" }.map { e ->
        val what = when (e.kind) { SarahNotebook.Kind.Lesson -> "Sarah noted a lesson"; SarahNotebook.Kind.Fact -> "Sarah noted a fact"; SarahNotebook.Kind.Flag -> "Sarah flagged for the app"; SarahNotebook.Kind.Word -> "Sarah taught your speech-to-text"; SarahNotebook.Kind.Reminder -> "Sarah will remind you next time you talk" }
        NoteAt(e.t, Row_.Note("$what: ${e.text}", !e.active, { SarahNotebook.retire(e.id) }, { SarahNotebook.restore(e.id) }, "n${e.id}"))
    } + findings.filter { it.source != "photo" }.map { f ->
        val where = AnatomyLog.region(f.region)?.label ?: "Skin"
        NoteAt(f.t, Row_.Note("Filed under $where: ${f.label}", f.removed != null, { AnatomyLog.remove(f.id) }, { AnatomyLog.restore(f.id) }, "f${f.id}"))
    }

private fun rows(lines: List<SarahMemory.Line>, notes: List<NoteAt> = emptyList()): List<Row_> {
    val out = ArrayList<Row_>(lines.size + 16)
    val pending = notes.filter { lines.isNotEmpty() && it.t >= lines.first().t }.sortedBy { it.t }.toMutableList()
    lines.forEachIndexed { i, l ->
        // A note goes after the line it came with (her reply is saved a moment after it).
        while (pending.isNotEmpty() && pending.first().t < l.t - 1_000L) out += pending.removeAt(0).row
        val prev = lines.getOrNull(i - 1)
        val next = lines.getOrNull(i + 1)
        if (SarahThread.newDay(prev?.t, l.t)) out += Row_.Day(SarahThread.dayLabel(l.t), "d${l.t}")
        val first = !SarahThread.sameGroup(prev, l) || SarahThread.newDay(prev?.t, l.t)
        val last = !SarahThread.sameGroup(l, next) || SarahThread.newDay(l.t, next?.t ?: l.t)
        out += Row_.Msg(l, first, last, "m${l.t}${l.who}$i")
    }
    pending.forEach { out += it.row }
    return out
}

@Composable
private fun ChatThread(lines: List<SarahMemory.Line>, thinking: Boolean, failed: SarahThread.Failed?, width: Dp) {
    val notebook by SarahNotebook.entries.collectAsState()
    val findings by AnatomyLog.findings.collectAsState()
    val rows = remember(lines, notebook, findings) { rows(lines, notesAt(notebook, findings)) }
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var viewing by remember { mutableStateOf<Pair<SarahMemory.Line, Int>?>(null) }
    val byTime = remember(lines) { lines.associateBy { it.t } }
    // The message a reply points at, lit up for a moment after tapping the quote.
    var lit by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(lit) { if (lit != null) { kotlinx.coroutines.delay(1_600L); lit = null } }
    // Newest at the bottom (the list runs bottom-up), and it follows new messages while he's at the bottom.
    val atBottom by remember { derivedStateOf { state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset < 400 } }
    LaunchedEffect(rows.size, thinking) {
        // New items push what was at the bottom up a row or two, so "near the bottom" is judged loosely; his own
        // message always brings the thread down to it.
        val newest = lines.lastOrNull()
        val his = newest?.who == "ben" && System.currentTimeMillis() - newest.t < 15_000L
        if (his || state.firstVisibleItemIndex <= 2) state.animateScrollToItem(0)
    }
    if (lines.isEmpty() && !thinking) {
        Column(Modifier.fillMaxSize().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            SarahAvatar(84.dp)
            Spacer(Modifier.height(14.dp))
            Text("Chat with Sarah", color = MonitorColors.text, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                "Type to her, send photos, or just talk hands-free. Everything you say to each other shows up here.",
                color = MonitorColors.label, fontSize = 15.sp, textAlign = TextAlign.Center, lineHeight = 21.sp
            )
        }
        return
    }
    val bubbleMax = (width * 0.8f).coerceAtMost(560.dp)
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = state, reverseLayout = true, modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 10.dp, end = 10.dp, top = 12.dp, bottom = 10.dp)
        ) {
            if (thinking) item(key = "typing") { TypingBubble() }
            val reversed = rows.asReversed()
            items(reversed.size, key = { reversed[it].key }) { i ->
                when (val r = reversed[i]) {
                    is Row_.Day -> DayChip(r.label)
                    is Row_.Note -> NoteChip(r)
                    is Row_.Msg -> Bubble(
                        r.line, r.first, r.last, bubbleMax,
                        failed = failed?.takeIf { it.t == r.line.t && r.line.who == "ben" },
                        quoted = r.line.replyTo?.let(byTime::get),
                        lit = lit == r.line.t,
                        onQuote = { q ->
                            val at = reversed.indexOfFirst { it is Row_.Msg && it.line.t == q.t }
                            if (at >= 0) scope.launch { state.animateScrollToItem(at + if (thinking) 1 else 0); lit = q.t }
                        },
                        onPhoto = { idx -> viewing = r.line to idx }
                    )
                }
            }
        }
        AnimatedVisibility(!atBottom, Modifier.align(Alignment.BottomEnd).padding(14.dp), enter = fadeIn(), exit = fadeOut()) {
            Box(
                Modifier.size(44.dp).background(MonitorColors.panel, CircleShape).border(1.dp, MonitorColors.panelBorder, CircleShape)
                    .clickable { scope.launch { state.animateScrollToItem(0) } },
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Newest messages", tint = MonitorColors.text, modifier = Modifier.size(26.dp)) }
        }
    }
    viewing?.let { (line, start) -> AnnotatedViewer(viewerPhotos(line), start) { viewing = null } }
}

/** A message's photos, for the viewer. */
private fun viewerPhotos(l: SarahMemory.Line): List<ViewerPhoto> {
    // Same rule as the Photos page: with findings on some of the pictures, only those are anatomical.
    val pinned = AnatomyLog.findings.value.filter { it.removed == null && it.pin != null }.map { it.pin!!.photo }.toSet()
    val body = l.tag?.contains("Anatomical") == true
    val anyPinned = l.photos.any { it in pinned }
    return l.photos.map { ViewerPhoto(it, l.t, l.text, body && (!anyPinned || it in pinned)) }
}

/** Her quiet note: what she wrote down, with Undo (or Undone, with Redo). Never spoken. */
@Composable
private fun NoteChip(n: Row_.Note) {
    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
        Row(
            Modifier.widthIn(max = 560.dp).clip(RoundedCornerShape(12.dp)).background(MonitorColors.panel)
                .border(1.dp, MonitorColors.panelBorder, RoundedCornerShape(12.dp)).padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.EditNote, contentDescription = null, tint = if (n.undone) MonitorColors.dim else ClimaxPink, modifier = Modifier.size(18.dp))
            Text(
                n.text, color = if (n.undone) MonitorColors.dim else MonitorColors.label, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).padding(horizontal = 8.dp, vertical = 6.dp)
            )
            Text(
                if (n.undone) "Undone · Redo" else "Undo", color = if (n.undone) MonitorColors.dim else ClimaxPink, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { if (n.undone) n.redo() else n.undo() }.padding(horizontal = 10.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun DayChip(label: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
        Text(
            label, color = MonitorColors.label, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.background(MonitorColors.panel, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 4.dp)
        )
    }
}

/** How his line came in, in a few words (said out loud, a note and how it was filed, a setting). */
private fun howSaid(l: SarahMemory.Line): String? {
    val tag = l.tag
    return when {
        tag == "Setting" -> if (l.via == "voice") "Said out loud · Setting" else "Setting"
        tag == "Said" -> "Said out loud"
        tag == "Chat" || tag == "Photo" || tag == "Anatomical photo" -> if (tag == "Anatomical photo") "Anatomical" else null
        tag.isNullOrBlank() -> if (l.via == "voice") "Said out loud" else null
        else -> (if (l.via == "voice") "Said out loud · " else "Note · ") + tag
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bubble(
    l: SarahMemory.Line, first: Boolean, last: Boolean, maxWidth: Dp, failed: SarahThread.Failed?,
    quoted: SarahMemory.Line? = null, lit: Boolean = false, onQuote: (SarahMemory.Line) -> Unit = {}, onPhoto: (Int) -> Unit
) {
    val mine = l.who == "ben"
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    var menu by remember { mutableStateOf(false) }
    var moment by remember { mutableStateOf(false) }
    // 0.70: his voice note as he said it; the play-by-play times stay with the note for Sarah and the review.
    val shownText = remember(l.text) { com.pulsepointlabs.sarahmonitor.session.PlayByPlay.shown(l.text) }
    fun reply() { SarahThread.replyingTo.value = l }
    // Swipe a message to the right to reply to it, like the messaging apps.
    val drag = remember { androidx.compose.animation.core.Animatable(0f) }
    val trigger = with(density) { 64.dp.toPx() }
    val big = 18.dp; val small = 5.dp
    // Corners pinch together on the side of a run of messages from the same person.
    val shape = if (mine) RoundedCornerShape(big, if (first) big else small, if (last) big else small, big)
    else RoundedCornerShape(if (first) big else small, big, big, if (last) big else small)
    val glow by androidx.compose.animation.core.animateFloatAsState(if (lit) 1f else 0f, tween(300), label = "lit")
    Box(Modifier.fillMaxWidth().background(ClimaxPink.copy(alpha = 0.16f * glow))) {
        // The reply arrow that shows up under a swipe.
        if (drag.value > 4f) Icon(
            Icons.AutoMirrored.Filled.Reply, contentDescription = null, tint = ClimaxPink.copy(alpha = (drag.value / trigger).coerceIn(0f, 1f)),
            modifier = Modifier.align(Alignment.CenterStart).padding(start = 6.dp).size(24.dp)
        )
        Column(
            Modifier.fillMaxWidth().padding(top = if (first) 8.dp else 2.dp)
                .graphicsLayer { translationX = drag.value }
                .pointerInput(l.t) {
                    detectHorizontalDragGestures(
                        onDragEnd = { scope.launch { if (drag.value >= trigger) reply(); drag.animateTo(0f) } },
                        onDragCancel = { scope.launch { drag.animateTo(0f) } }
                    ) { change, dx ->
                        change.consume()
                        scope.launch { drag.snapTo((drag.value + dx * 0.6f).coerceIn(0f, trigger * 1.3f)) }
                    }
                },
            horizontalAlignment = if (mine) Alignment.End else Alignment.Start
        ) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!mine) { if (last) SarahAvatar(30.dp) else Spacer(Modifier.width(30.dp)) }
                Box {
                    // 0.51: photos sit on their own, outside the bubble (a bubble sized to the words left a wide empty
                    // pink band beside small pictures), with her findings' legend right under them; then the words.
                    Column(horizontalAlignment = if (mine) Alignment.End else Alignment.Start, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (l.photos.isNotEmpty()) Box(Modifier.combinedClickable(onClick = {}, onLongClick = { menu = true })) { PhotoBlock(l, maxWidth, onPhoto) }
                        if (l.text.isNotBlank() || quoted != null) Column(
                            Modifier.widthIn(max = maxWidth).clip(shape).background(if (mine) HisBubble else HerBubble)
                                // 0.70.3: tap one of her replies to hear it (tap again while she's reading it to stop).
                                // 0.76.5: only the reply she's reading stops her. Any tap on any of her bubbles used to cut
                                // her off mid-sentence (a touch while scrolling to read along was enough), and the movie came back.
                                .combinedClickable(onClick = {
                                    if (!mine) {
                                        val reading = MonitorHub.audio.nowSaying
                                        if (MonitorHub.audio.speaking.value) {
                                            val start = com.pulsepointlabs.sarahmonitor.audio.SpokenText.plain(shownText).take(40)
                                            if (reading != null && start.isNotBlank() && reading.startsWith(start)) MonitorHub.audio.hush("you tapped the reply she was reading")
                                        } else scope.launch { MonitorHub.audio.say(shownText, urgent = true) }
                                    }
                                }, onLongClick = { menu = true }),
                        ) {
                            quoted?.let { q -> Quote(q, onDark = !mine, modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp).clickable { onQuote(q) }) }
                            if (l.text.isNotBlank()) Text(
                                shownText, color = if (mine) MonitorColors.background else MonitorColors.text, fontSize = 16.sp, lineHeight = 22.sp,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                            )
                            else Spacer(Modifier.height(6.dp))
                        }
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = MonitorColors.panel) {
                        DropdownMenuItem(text = { Text("Reply") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.Reply, null, tint = ClimaxPink) }, onClick = { menu = false; reply() })
                        if (l.text.isNotBlank()) DropdownMenuItem(text = { Text("Copy") }, onClick = { menu = false; clipboard.setText(AnnotatedString(shownText)) })
                        DropdownMenuItem(text = { Text("Readings at this moment") }, onClick = { menu = false; moment = true })
                        if (!mine) DropdownMenuItem(text = { Text("Read it aloud") }, onClick = { menu = false; scope.launch { MonitorHub.audio.say(l.text, urgent = true) } })
                        if (l.photos.isNotEmpty()) DropdownMenuItem(text = { Text("View photos") }, onClick = { menu = false; onPhoto(0) })
                    }
                }
            }
            // 0.70: where his readings were when this was said; tap for the full picture at that moment.
            VitalsStrip(l, mine) { moment = true }
            if (moment) MomentDialog(l) { moment = false }
            if (last || failed != null) {
                val how = if (mine) howSaid(l) else null
                Text(
                    listOfNotNull(Instant.ofEpochMilli(l.t).atZone(ZoneId.systemDefault()).format(timeFmt), how).joinToString(" · "),
                    color = MonitorColors.dim, fontSize = 13.sp, maxLines = 1,
                    modifier = Modifier.padding(top = 3.dp, start = if (mine) 0.dp else 40.dp, end = 4.dp)
                )
            }
            if (failed != null) Row(
                Modifier.padding(top = 4.dp).clip(RoundedCornerShape(10.dp)).clickable { scope.launch { SarahThread.retry(context) } }
                    .background(MonitorColors.alarm.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("She didn't answer (${failed.why}). ", color = MonitorColors.alarm, fontSize = 13.sp)
                Text("Retry", color = MonitorColors.text, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/**
 * The earlier message a reply points at: who said it and the start of it (or a little photo), with a pink bar down
 * the side. Inside a bubble ([onDark] for hers, his pink otherwise) and above the message box while he writes.
 */
@Composable
private fun Quote(q: SarahMemory.Line, onDark: Boolean, modifier: Modifier = Modifier) {
    val ink = if (onDark) MonitorColors.text else MonitorColors.background
    Row(
        modifier.clip(RoundedCornerShape(10.dp)).background(if (onDark) Color.White.copy(alpha = 0.07f) else Color.Black.copy(alpha = 0.13f))
            .height(androidx.compose.foundation.layout.IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(if (onDark) ClimaxPink else MonitorColors.background.copy(alpha = 0.55f)))
        Column(Modifier.weight(1f, fill = false).padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(if (q.who == "sarah") "Sarah" else "You", color = if (onDark) ClimaxPink else ink, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(
                q.text.ifBlank { if (q.photos.size == 1) "Photo" else "${q.photos.size} photos" },
                color = ink.copy(alpha = 0.8f), fontSize = 14.sp, lineHeight = 18.sp, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
            )
        }
        q.photos.firstOrNull()?.let { n ->
            val img = rememberPhoto(n, 160)
            Box(Modifier.padding(end = 6.dp).size(40.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.25f))) {
                img?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            }
        }
    }
}

/** Above the message box while he's replying to an earlier message: what it is, and ✕ to drop the reply. */
@Composable
private fun ReplyBar(q: SarahMemory.Line) {
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.AutoMirrored.Filled.Reply, contentDescription = null, tint = ClimaxPink, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text("Replying to " + if (q.who == "sarah") "Sarah" else "yourself", color = MonitorColors.label, fontSize = 13.sp, maxLines = 1)
            Quote(q, onDark = true, modifier = Modifier.padding(top = 3.dp).fillMaxWidth())
        }
        Box(Modifier.size(44.dp).clip(CircleShape).clickable { SarahThread.replyingTo.value = null }, contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Close, contentDescription = "Don't reply to it", tint = MonitorColors.label, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * A message's photos with her findings circled on them, and the legend under them (0.51). One photo shows whole at
 * its own shape; several sit in a tidy grid of rounded tiles.
 */
@Composable
private fun PhotoBlock(l: SarahMemory.Line, maxWidth: Dp, onPhoto: (Int) -> Unit) {
    val all by AnatomyLog.findings.collectAsState()
    val byPhoto = remember(all, l.photos) { l.photos.mapIndexed { i, n -> i to all.filter { it.removed == null && it.pin?.photo == n }.sortedBy { it.n ?: 99 } } }
    val w = maxWidth.coerceAtMost(340.dp)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        PhotoGrid(l.photos, w, byPhoto.associate { l.photos[it.first] to it.second }, onPhoto)
        PhotoLegend(byPhoto, w, onPhoto)
    }
}

/** One photo large; several in a grid of two (the fourth shows "+n" when there are more). */
@Composable
private fun PhotoGrid(names: List<String>, w: Dp, pins: Map<String, List<AnatomyLog.Finding>>, onPhoto: (Int) -> Unit) {
    val corner = RoundedCornerShape(14.dp)
    if (names.size == 1) {
        val img = rememberPhoto(names[0], 1000)
        val ratio = img?.let { (it.width.toFloat() / it.height).coerceIn(0.62f, 1.7f) } ?: 1f
        Box(Modifier.width(w).aspectRatio(ratio).clip(corner).background(MonitorColors.panel).clickable { onPhoto(0) }) {
            img?.let { AnnotatedImage(it, pins[names[0]].orEmpty(), Modifier.fillMaxSize(), crop = true) }
        }
        return
    }
    // Three: one wide, two below. Four or more: two by two, the last showing how many more there are.
    val shown = names.take(4)
    val wide = shown.size == 3
    Column(Modifier.width(w).clip(corner), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        if (wide) {
            val img = rememberPhoto(shown[0], 700)
            Box(Modifier.fillMaxWidth().aspectRatio(1.6f).background(MonitorColors.panel).clickable { onPhoto(0) }) {
                img?.let { AnnotatedImage(it, pins[shown[0]].orEmpty(), Modifier.fillMaxSize(), crop = true) }
            }
        }
        val rest = if (wide) shown.drop(1) else shown
        val offset = if (wide) 1 else 0
        rest.chunked(2).forEachIndexed { r, pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                pair.forEachIndexed { c, n ->
                    val idx = offset + r * 2 + c
                    val img = rememberPhoto(n, 420)
                    Box(Modifier.weight(1f).aspectRatio(1f).background(MonitorColors.panel).clickable { onPhoto(idx) }, contentAlignment = Alignment.Center) {
                        img?.let { AnnotatedImage(it, pins[n].orEmpty(), Modifier.fillMaxSize(), crop = true) }
                        if (idx == 3 && names.size > 4) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                            Text("+${names.size - 4}", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

private val photoCache = android.util.LruCache<String, ImageBitmap>(48)

/** A kept photo, decoded off the main thread and cached. */
@Composable
internal fun rememberPhoto(name: String, px: Int): ImageBitmap? {
    val context = LocalContext.current
    val key = "$name@$px"
    val img by produceState(photoCache.get(key), key) {
        if (value == null) value = withContext(Dispatchers.IO) {
            // 0.63: not on this phone: fetched from the home base, where every photo is kept.
            if (!SarahPhotos.file(context, name).exists()) com.pulsepointlabs.sarahmonitor.home.HomeBase.fetchPhoto(name)
            SarahPhotos.thumbnail(SarahPhotos.file(context, name), px)?.asImageBitmap()?.also { photoCache.put(key, it) }
        }
    }
    return img
}

@Composable
private fun TypingBubble() {
    val t = rememberInfiniteTransition(label = "typing")
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SarahAvatar(30.dp)
        Row(
            Modifier.background(HerBubble, RoundedCornerShape(18.dp)).padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            repeat(3) { i ->
                val a by t.animateFloat(0.25f, 1f, infiniteRepeatable(tween(520, delayMillis = i * 170), RepeatMode.Reverse), label = "dot$i")
                Box(Modifier.size(8.dp).graphicsLayer(alpha = a).background(MonitorColors.label, CircleShape))
            }
        }
    }
}

/** Photos waiting to go with the next message. Shared by the chat and the quick photo button. */
class PhotoDraft {
    val files = mutableStateListOf<File>()
    var kind by mutableStateOf(SarahPhotos.Kind.General)
    /** 0.69: these go to Head to toe (sent from its Add photo); photos sent in the chat stay out of it. */
    var forAtlas = false
    val full get() = files.size >= SarahThread.MAX_DRAFT
    fun discard() { files.forEach { PhotoInfo.forget(it.name); it.delete() }; files.clear() }
}

/**
 * Camera and gallery for a [PhotoDraft]: returns (open camera, open gallery). Overlays step aside while either is
 * open (they'd cover the shutter).
 */
@Composable
fun rememberPhotoPickers(draft: PhotoDraft, onProblem: (String) -> Unit): Pair<() -> Unit, () -> Unit> {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun add(uris: List<Uri>) {
        OverlaySettings.setLent(false)
        if (uris.isEmpty()) return
        scope.launch {
            var bad = 0
            var copies = 0
            val room = SarahThread.MAX_DRAFT - draft.files.size
            uris.take(room).forEach { u ->
                val f = SarahPhotos.import(context, u)
                when {
                    f == null -> bad++
                    // 0.67: the very same photo again (sent before, or picked twice): left out, not just flagged.
                    PhotoInfo.duplicateOf(f.name) != null -> { copies++; PhotoInfo.forget(f.name); f.delete() }
                    else -> draft.files.add(f)
                }
            }
            val notes = listOfNotNull(
                copies.takeIf { it > 0 }?.let { if (it == 1) "Left out one photo you'd already sent or picked" else "Left out $it photos you'd already sent or picked" },
                (uris.size - room).takeIf { it > 0 }?.let { "Up to ${SarahThread.MAX_DRAFT} photos at a time" },
                bad.takeIf { it > 0 }?.let { if (it == 1) "Couldn't open one photo" else "Couldn't open $it photos" }
            )
            if (notes.isNotEmpty()) onProblem(notes.joinToString(" · "))
        }
    }
    var captureUri by remember { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> add(if (ok) listOfNotNull(captureUri) else emptyList()) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(SarahThread.pickLimit())) { add(it) }
    val openCamera: () -> Unit = {
        if (draft.full) onProblem("Up to ${SarahThread.MAX_DRAFT} photos at a time")
        else {
            val f = File(File(context.cacheDir, "shared").apply { mkdirs() }, "sarah-capture-${System.currentTimeMillis()}.jpg")
            val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
            captureUri = uri
            OverlaySettings.setLent(true)
            runCatching { camera.launch(uri) }.onFailure { OverlaySettings.setLent(false); onProblem("No camera app available") }
            Unit
        }
    }
    val openGallery: () -> Unit = {
        if (draft.full) onProblem("Up to ${SarahThread.MAX_DRAFT} photos at a time")
        else {
            OverlaySettings.setLent(true)
            runCatching { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }.onFailure { OverlaySettings.setLent(false); onProblem("No photo picker available") }
            Unit
        }
    }
    return openCamera to openGallery
}

/** The photos waiting to be sent: thumbnails with an ✕ each, and General / Anatomical. */
@Composable
fun PhotoTray(draft: PhotoDraft, onAddMore: (() -> Unit)?) {
    if (draft.files.isEmpty()) return
    val info by PhotoInfo.all.collectAsState()
    var dating by remember { mutableStateOf<File?>(null) }
    dating?.let { f -> PhotoDatePicker(PhotoInfo.taken(f.name), { dating = null }) { PhotoInfo.setTaken(f.name, PhotoInfo.onDay(PhotoInfo.taken(f.name), it, java.time.ZoneId.systemDefault())); dating = null } }
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(draft.files, key = { it.name }) { f ->
                val img by produceState<ImageBitmap?>(null, f) { value = withContext(Dispatchers.IO) { SarahPhotos.thumbnail(f, 300)?.asImageBitmap() } }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(76.dp)) {
                    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).background(MonitorColors.panel)) {
                        img?.let { Image(it, contentDescription = "Photo to send", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                    }
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(3.dp).size(24.dp).background(Color.Black.copy(alpha = 0.7f), CircleShape)
                            .clickable { draft.files.remove(f); PhotoInfo.forget(f.name); f.delete() },
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.Close, contentDescription = "Remove this photo", tint = Color.White, modifier = Modifier.size(16.dp)) }
                }
                // 0.63: when it was taken (from the photo itself when it says); tap to set it, so an older photo lands where it belongs.
                val taken = info[f.name]?.taken
                Text(
                    taken?.let { java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("MMM d, yyyy", java.util.Locale.US)) } ?: "Today",
                    color = if (taken != null && taken < System.currentTimeMillis() - 36 * 3_600_000L) ClimaxPink else MonitorColors.label, fontSize = 13.sp, maxLines = 1,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { dating = f }.padding(horizontal = 4.dp, vertical = 2.dp)
                )
                }
            }
            if (onAddMore != null && !draft.full) item {
                Box(
                    Modifier.size(76.dp).clip(RoundedCornerShape(12.dp)).border(1.dp, ClimaxPink.copy(alpha = 0.5f), RoundedCornerShape(12.dp)).clickable(onClick = onAddMore),
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Default.Add, contentDescription = "Add more photos", tint = ClimaxPink, modifier = Modifier.size(28.dp)) }
            }
        }
        val repeats = draft.files.mapNotNull { f -> PhotoInfo.lookalike(f.name)?.takeIf { o -> draft.files.none { it.name == o } }?.let { f to it } }
        if (repeats.isNotEmpty()) Text(
            if (repeats.size == 1) "One of these looks like a photo you've already sent (${dayOfName(repeats[0].second)}). Remove it if it's the same picture."
            else "${repeats.size} of these look like photos you've already sent. Remove them if they're the same pictures.",
            color = MonitorColors.warn, fontSize = 13.sp, lineHeight = 18.sp
        )
        Text("Tap a date to change it: older photos go into the timeline on the day they were taken.", color = MonitorColors.dim, fontSize = 13.sp, lineHeight = 18.sp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SarahPhotos.Kind.entries.forEach { k ->
                val on = draft.kind == k
                Text(
                    k.label, color = if (on) MonitorColors.background else ClimaxPink, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) ClimaxPink else ClimaxPink.copy(alpha = 0.08f))
                        .border(1.dp, ClimaxPink.copy(alpha = if (on) 1f else 0.5f), RoundedCornerShape(16.dp))
                        .clickable { draft.kind = k }.padding(horizontal = 14.dp, vertical = 7.dp)
                )
            }
            Spacer(Modifier.weight(1f))
            Text(SarahThread.trayCount(draft.files.size), color = MonitorColors.dim, fontSize = 13.sp, maxLines = 1)
        }
        // 0.67: no cap of six; she works through them a batch at a time after he sends.
        SarahThread.batchHint(draft.files.size)?.let { Text(it, color = MonitorColors.label, fontSize = 13.sp, lineHeight = 18.sp) }
    }
}

/**
 * Where he writes: ＋ for camera or gallery, the message box, then the mic (to talk instead of type) or Send once
 * there's something to send. While he talks, his words appear in the box as he says them and get their punctuation
 * at each pause ([LiveDictation]). Used by the chat and by the quick photo window.
 */
@Composable
fun ChatComposer(
    draft: PhotoDraft = remember { PhotoDraft() }, placeholder: String = "Message Sarah", background: Color = MonitorColors.background, onSent: () -> Unit = {},
    initialText: String = "", defaultKind: SarahPhotos.Kind = SarahPhotos.Kind.General
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var field by remember { mutableStateOf(TextFieldValue(initialText, TextRange(initialText.length))) }
    var note by remember { mutableStateOf<String?>(null) }
    var plus by remember { mutableStateOf(false) }
    val voice = remember { com.pulsepointlabs.sarahmonitor.session.LiveDictation(context, scope) }
    val talking = voice.listening || voice.finishing
    val (openCamera, openGallery) = rememberPhotoPickers(draft) { note = it }
    val replying by SarahThread.replyingTo.collectAsState()
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    // Picking a message to reply to puts him straight in the box, keyboard up.
    LaunchedEffect(replying) { if (replying != null && !talking) runCatching { focus.requestFocus() } }
    LaunchedEffect(note) { if (note != null) { kotlinx.coroutines.delay(4_000L); note = null } }
    LaunchedEffect(voice.problem) { voice.problem?.let { note = it } }
    DisposableEffect(Unit) { onDispose { voice.release() } }
    /**
     * Which message is being written. Sending moves on to the next, so dictation that finishes after a send (the
     * polish pass takes a few seconds) can't put the words that were just sent back in the box (0.53 fix).
     */
    var draftNo by remember { mutableStateOf(0) }
    /** Puts the finished words in the box with the cursor at the end, ready to fix a word or keep typing. */
    fun took(t: String, no: Int) { if (no == draftNo) field = TextFieldValue(t, TextRange(t.length)) }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (!it) note = "Microphone permission needed to talk to type" }
    fun dictate() {
        if (voice.finishing) return
        val no = draftNo
        if (voice.listening) { scope.launch { voice.stop()?.let { took(it, no) } }; return }
        if (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(android.Manifest.permission.RECORD_AUDIO); return
        }
        voice.start(field.text) { took(it, no) }
    }
    val canSend = field.text.isNotBlank() || draft.files.isNotEmpty() || (talking && voice.text.isNotBlank())
    fun send() {
        if (!canSend) return
        val photos = draft.files.toList(); val kind = draft.kind
        if (draft.forAtlas) PhotoInfo.setAtlas(photos.map { it.name }, true)
        val replyTo = replying?.t
        draft.files.clear(); draft.kind = defaultKind
        SarahThread.replyingTo.value = null
        val typed = field.text
        draftNo++
        field = TextFieldValue("")
        onSent()
        scope.launch {
            // Still talking: the last words and punctuation go with it. Already finishing (it stopped by itself or he
            // tapped stop): wait for the polished words rather than sending the rough draft.
            val said = when {
                voice.listening -> voice.stop() ?: voice.text
                voice.finishing -> { kotlinx.coroutines.withTimeoutOrNull(30_000L) { while (voice.finishing) kotlinx.coroutines.delay(100L) }; voice.text }
                else -> typed
            }
            SarahThread.send(context, said, photos, kind, replyTo)
        }
    }
    Column(Modifier.fillMaxWidth().background(background)) {
        note?.let { Text(it, color = MonitorColors.warn, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) }
        replying?.let { ReplyBar(it) }
        PhotoTray(draft, onAddMore = { plus = true })
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box {
                RoundIcon(Icons.Default.Add, "Add photos", ClimaxPink, filled = false) { plus = true }
                DropdownMenu(expanded = plus, onDismissRequest = { plus = false }, containerColor = MonitorColors.panel) {
                    DropdownMenuItem(text = { Text("Take a photo") }, leadingIcon = { Icon(Icons.Default.PhotoCamera, null, tint = ClimaxPink) }, onClick = { plus = false; openCamera() })
                    DropdownMenuItem(text = { Text("Choose photos") }, leadingIcon = { Icon(Icons.Default.PhotoLibrary, null, tint = ClimaxPink) }, onClick = { plus = false; openGallery() })
                }
            }
            Box(
                Modifier.weight(1f).heightIn(min = 46.dp).clip(RoundedCornerShape(23.dp)).background(MonitorColors.panel)
                    .border(if (talking) 2.dp else 1.dp, if (talking) ClimaxPink else MonitorColors.panelBorder, RoundedCornerShape(23.dp))
                    .padding(horizontal = 16.dp, vertical = 11.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (talking) LiveWords(voice)
                else {
                    if (field.text.isEmpty()) Text(placeholder, color = MonitorColors.dim, fontSize = 16.sp)
                    BasicTextField(
                        field, { field = it }, Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = placeholder },
                        textStyle = TextStyle(color = MonitorColors.text, fontSize = 16.sp, lineHeight = 22.sp), cursorBrush = SolidColor(ClimaxPink), maxLines = 8
                    )
                }
            }
            if (talking) RoundIcon(Icons.Default.Stop, "Stop talking", MonitorColors.alarm, filled = true, onClick = ::dictate)
            if (canSend) RoundIcon(Icons.AutoMirrored.Filled.Send, "Send", ClimaxPink, filled = true, onClick = ::send)
            else if (!talking) RoundIcon(Icons.Default.Mic, "Talk to type", ClimaxPink, filled = false, onClick = ::dictate)
        }
    }
}

/**
 * His words while he talks: they scroll up as they come so the newest are always in view. The part that already has
 * its punctuation is bright; the words still arriving are a little dimmer. Underneath, a live mic level and which
 * mic is listening.
 */
@Composable
private fun LiveWords(voice: com.pulsepointlabs.sarahmonitor.session.LiveDictation) {
    val scroll = androidx.compose.foundation.rememberScrollState()
    val text = voice.text
    LaunchedEffect(text, scroll.maxValue) { scroll.animateScrollTo(scroll.maxValue) }
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(scroll)) {
            if (text.isBlank()) Text("Listening… start talking", color = MonitorColors.dim, fontSize = 16.sp)
            else {
                val cut = voice.settled.coerceIn(0, text.length)
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = MonitorColors.text)) { append(text.take(cut)) }
                        withStyle(SpanStyle(color = MonitorColors.text.copy(alpha = 0.62f))) { append(text.drop(cut)) }
                    },
                    fontSize = 16.sp, lineHeight = 22.sp
                )
            }
        }
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MicLevel(if (voice.listening) voice.level else 0f)
            // 0.53: a pause counts down before it stops by itself, so a thinking pause never cuts him off by surprise.
            val left = voice.stopsInMs
            Text(
                when {
                    voice.finishing -> voice.status.ifBlank { "Finishing…" }
                    left != null -> "Still listening · stops in ${(left + 999) / 1000} s"
                    else -> listOf("Listening", voice.mic).filter { it.isNotBlank() }.joinToString(" · ")
                },
                color = if (left != null && left < 1_500) MonitorColors.warn else ClimaxPink, fontSize = 13.sp, maxLines = 1
            )
        }
    }
}

/** Five little bars that rise with his voice. */
@Composable
private fun MicLevel(level: Float) {
    val shown by androidx.compose.animation.core.animateFloatAsState(level, androidx.compose.animation.core.tween(90), label = "mic")
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf(0.5f, 0.8f, 1f, 0.8f, 0.5f).forEachIndexed { i, w ->
            val h = (4f + 12f * (shown * w * (if (i % 2 == 0) 1f else 1.15f)).coerceIn(0f, 1f))
            Box(Modifier.size(width = 3.dp, height = h.dp).clip(RoundedCornerShape(2.dp)).background(ClimaxPink))
        }
    }
}

@Composable
private fun RoundIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, color: Color, filled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(46.dp).clip(CircleShape).background(if (filled) color else color.copy(alpha = 0.1f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, contentDescription = label, tint = if (filled) MonitorColors.background else color, modifier = Modifier.size(22.dp)) }
}

/**
 * The thread from [sinceT] on, small: the quick photo window shows what he sent and her answers, so he can reply
 * right there.
 */
@Composable
fun MiniThread(sinceT: Long, modifier: Modifier = Modifier) {
    val version by SarahMemory.version.collectAsState()
    val busy by SarahThread.busy.collectAsState()
    val failed by SarahThread.failed.collectAsState()
    val lines = remember(version) { SarahMemory.all().filter { it.t >= sinceT && SarahThread.inChat(it) } }
    val rows = remember(lines) { rows(lines).filterIsInstance<Row_.Msg>() }
    val state = rememberLazyListState()
    var viewing by remember { mutableStateOf<Pair<SarahMemory.Line, Int>?>(null) }
    LaunchedEffect(rows.size, busy) { state.animateScrollToItem(0) }
    BoxWithConstraints(modifier) {
        val w = maxWidth
        LazyColumn(state = state, reverseLayout = true, modifier = Modifier.fillMaxWidth()) {
            if (busy) item(key = "typing") { TypingBubble() }
            val r = rows.asReversed()
            items(r.size, key = { r[it].key }) { i ->
                val m = r[i]
                Bubble(m.line, m.first, m.last, (w * 0.82f), failed?.takeIf { it.t == m.line.t && m.line.who == "ben" }, quoted = m.line.replyTo?.let { r -> lines.lastOrNull { it.t == r } }) { idx -> viewing = m.line to idx }
            }
        }
    }
    viewing?.let { (line, start) -> AnnotatedViewer(viewerPhotos(line), start) { viewing = null } }
}

/** The day a kept photo was taken (or sent), for short notes. */
internal fun dayOfName(name: String): String = (PhotoInfo.taken(name) ?: name.substringBefore('-').toLongOrNull() ?: 0L).let {
    java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("MMM d, yyyy", java.util.Locale.US))
}

/** 0.63: a calendar for the day a photo was taken; [onPick] gets that day's midnight UTC, as the picker gives it. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun PhotoDatePicker(initial: Long?, onDismiss: () -> Unit, onPick: (Long) -> Unit) {
    val start = (initial ?: System.currentTimeMillis()).let { java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate().atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli() }
    val st = androidx.compose.material3.rememberDatePickerState(initialSelectedDateMillis = start)
    androidx.compose.material3.DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = { Text("Save", color = ClimaxPink, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable { st.selectedDateMillis?.let(onPick) ?: onDismiss() }.padding(horizontal = 14.dp, vertical = 10.dp)) },
        dismissButton = { Text("Cancel", color = MonitorColors.label, fontSize = 15.sp, modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onDismiss).padding(horizontal = 14.dp, vertical = 10.dp)) },
        colors = androidx.compose.material3.DatePickerDefaults.colors(containerColor = MonitorColors.panel)
    ) { androidx.compose.material3.DatePicker(st, colors = androidx.compose.material3.DatePickerDefaults.colors(containerColor = MonitorColors.panel)) }
}
