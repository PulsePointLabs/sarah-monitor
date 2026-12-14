package com.pulsepointlabs.sarahmonitor.response

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pulsepointlabs.sarahmonitor.ui.MonitorColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * 0.51: the pages around the chat. Photos (every picture he's sent her, by day), the full-screen viewer with her
 * findings circled and a small legend, her notebook, and head to toe (his body region by region, baseline to latest).
 */

/** Which page the chat screen shows. */
enum class ChatPage { Thread, Photos, Notebook, Body }

private val dayFmt = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.US)
private val timeFmt = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
internal fun dayOf(t: Long) = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).format(dayFmt)
internal fun whenOf(t: Long) = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).let { it.format(dayFmt) + " · " + it.format(timeFmt) }

/** A circle's color: her pink, amber when it may need care. */
fun findingColor(f: AnatomyLog.Finding): Color = if (f.concern) MonitorColors.warn else ClimaxPink

/** A status in its own color (baseline quiet, new blue, changed orange, resolved green). */
fun statusColor(s: AnatomyLog.Status): Color = when (s) {
    AnatomyLog.Status.Baseline, AnatomyLog.Status.Unchanged -> MonitorColors.label
    AnatomyLog.Status.New -> MonitorColors.sdnn
    AnatomyLog.Status.Changed -> MonitorColors.load
    AnatomyLog.Status.Resolved -> MonitorColors.good
}

/**
 * A photo with her findings circled: thin rings with a soft dark halo (they read on any skin tone), each with its
 * number in a small badge. [crop]: fills the box (thumbnails) instead of fitting it. [lit]: the one to emphasize.
 */
@Composable
fun AnnotatedImage(img: ImageBitmap, findings: List<AnatomyLog.Finding>, modifier: Modifier = Modifier, crop: Boolean = false, show: Boolean = true, lit: String? = null, numbers: Boolean = true) {
    val measurer = rememberTextMeasurer()
    Box(modifier) {
        Image(img, contentDescription = if (findings.isEmpty()) "Photo" else "Photo with ${findings.size} findings circled",
            contentScale = if (crop) ContentScale.Crop else ContentScale.Fit, modifier = Modifier.fillMaxSize())
        if (show && findings.isNotEmpty()) Canvas(Modifier.fillMaxSize()) {
            val iw = img.width.toFloat(); val ih = img.height.toFloat()
            val s = if (crop) maxOf(size.width / iw, size.height / ih) else minOf(size.width / iw, size.height / ih)
            val dx = (size.width - iw * s) / 2f; val dy = (size.height - ih * s) / 2f
            val ring = 1.6.dp.toPx(); val halo = 4.dp.toPx()
            findings.forEach { f ->
                val p = f.pin ?: return@forEach
                val c = Offset(dx + p.x * iw * s, dy + p.y * ih * s)
                // 0.63: an oval that fits the structure (older findings have a circle). 0.71.1 (audit finding 8): drawn
                // at its true size; it used to be blown up to at least 10 dp, so a tiny spot looked bigger than it is.
                // Too small to see as a ring, it's a point: a dot with crosshairs, never a bigger circle.
                val trueRx = p.r * minOf(iw, ih) * s
                val trueRy = (p.ry ?: p.r) * minOf(iw, ih) * s
                val point = maxOf(trueRx, trueRy) < 6.dp.toPx()
                val strong = lit == f.id
                val faded = lit != null && !strong
                val color = findingColor(f).copy(alpha = if (faded) 0.45f else 1f)
                val rx = if (point) 7.dp.toPx() else trueRx
                val ry = if (point) 7.dp.toPx() else trueRy
                if (point) {
                    val arm = 7.dp.toPx(); val gap = 2.5.dp.toPx(); val shadow = Color.Black.copy(alpha = if (faded) 0.2f else 0.5f)
                    for ((a, b) in listOf(Offset(-arm, 0f) to Offset(-gap, 0f), Offset(gap, 0f) to Offset(arm, 0f), Offset(0f, -arm) to Offset(0f, -gap), Offset(0f, gap) to Offset(0f, arm))) {
                        drawLine(shadow, c + a, c + b, strokeWidth = ring + 2.dp.toPx())
                        drawLine(color, c + a, c + b, strokeWidth = ring * if (strong) 1.8f else 1.2f)
                    }
                    drawCircle(shadow, 1.8.dp.toPx(), c); drawCircle(color, 1.2.dp.toPx(), c)
                } else {
                    val tl = Offset(c.x - rx, c.y - ry); val sz = androidx.compose.ui.geometry.Size(rx * 2, ry * 2)
                    drawOval(Color.Black.copy(alpha = if (faded) 0.2f else 0.42f), tl, sz, style = Stroke(halo + if (strong) 2.dp.toPx() else 0f))
                    drawOval(color, tl, sz, style = Stroke(ring * if (strong) 1.8f else 1f))
                }
                if (numbers && f.n != null) {
                    val b = 10.dp.toPx()
                    val at = Offset(c.x + rx * 0.707f, c.y - ry * 0.707f)
                    drawCircle(Color.Black.copy(alpha = 0.55f), b + 1.5.dp.toPx(), at)
                    drawCircle(color, b, at)
                    val t = measurer.measure("${f.n}", TextStyle(color = MonitorColors.background, fontSize = 13.sp, fontWeight = FontWeight.Bold))
                    drawText(t, topLeft = Offset(at.x - t.size.width / 2f, at.y - t.size.height / 2f))
                }
            }
        }
    }
}

/** 0.63: how a finding stands, as a small colored pill (Baseline, Changed, New...; "watch" when it may need care). */
@Composable
fun StatusPill(f: AnatomyLog.Finding) {
    val tint = if (f.concern) MonitorColors.warn else if (f.status in setOf(AnatomyLog.Status.Baseline, AnatomyLog.Status.Unchanged)) MonitorColors.text.copy(alpha = 0.8f) else statusColor(f.status)
    Text(
        f.status.label + if (f.concern) " · watch" else "", color = tint, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, lineHeight = 15.sp,
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(tint.copy(alpha = 0.14f)).border(1.dp, tint.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp)
    )
}

/** One row of the legend: the number in its color, what it is, and (0.63) how it stands in a pill on the right. */
@Composable
internal fun LegendRow(f: AnatomyLog.Finding, expanded: Boolean, onTap: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).let { if (onTap != null) it.clickable(onClick = onTap) else it }.padding(vertical = 4.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        NumberBadge(f)
        Column(Modifier.weight(1f)) {
            // Under a photo it stays one line; in the viewer the whole label shows (wrapping if it has to).
            Text(f.label, color = MonitorColors.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, lineHeight = 19.sp,
                maxLines = if (expanded) 3 else 1, overflow = TextOverflow.Ellipsis)
            if (expanded && f.detail.isNotBlank()) Text(AnatomyLog.youText(f.detail), color = MonitorColors.label, fontSize = 13.sp, lineHeight = 18.sp)
        }
        StatusPill(f)
    }
}

/** A finding's number in its color (a dot when it isn't circled on a photo). */
@Composable
internal fun NumberBadge(f: AnatomyLog.Finding) {
    Box(Modifier.padding(top = 1.dp).size(20.dp).background(findingColor(f), CircleShape), contentAlignment = Alignment.Center) {
        Text(f.n?.toString() ?: "•", color = MonitorColors.background, fontSize = 13.sp, fontWeight = FontWeight.Bold, lineHeight = 13.sp)
    }
}

/**
 * The small legend under a photo in the chat: numbered findings in a few words each. Several photos: grouped by
 * photo. Long lists show the first few and how many more (the viewer has them all).
 */
@Composable
fun PhotoLegend(byPhoto: List<Pair<Int, List<AnatomyLog.Finding>>>, width: Dp, onOpen: (Int) -> Unit) {
    val total = byPhoto.sumOf { it.second.size }
    if (total == 0) return
    var shown = 0
    Column(
        Modifier.width(width).clip(RoundedCornerShape(12.dp)).background(MonitorColors.panel).border(1.dp, MonitorColors.panelBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        byPhoto.forEach { (idx, list) ->
            if (list.isEmpty() || shown >= 6) return@forEach
            if (byPhoto.size > 1) Text("Photo ${idx + 1}", color = MonitorColors.dim, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 4.dp, top = 2.dp))
            list.take(6 - shown).forEach { f -> LegendRow(f, expanded = false) { onOpen(idx) }; shown++ }
        }
        if (total > shown) Text("+${total - shown} more · tap a photo for all", color = ClimaxPink, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, top = 2.dp).clickable { onOpen(byPhoto.first().first) })
    }
}

/** A photo to show in the viewer: its file, when it was sent, his words with it, and whether it's anatomical. */
data class ViewerPhoto(val name: String, val t: Long, val caption: String, val anatomical: Boolean)

/**
 * Full screen: swipe between photos, pinch to zoom (the circles zoom with the picture), her findings in a legend
 * (beside the photo on a wide screen, under it otherwise). The eye button hides the circles to see the skin plainly.
 */
@Composable
fun AnnotatedViewer(photos: List<ViewerPhoto>, start: Int, onClose: () -> Unit) {
    if (photos.isEmpty()) { onClose(); return }
    val all by AnatomyLog.findings.collectAsState()
    var show by remember { mutableStateOf(true) }
    // Edge to edge: the picture runs under the status bar; the buttons and the legend keep clear of the system bars.
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val pager = rememberPagerState(initialPage = start.coerceIn(0, photos.size - 1)) { photos.size }
        val current = photos[pager.currentPage.coerceIn(0, photos.size - 1)]
        val findings = remember(all, current.name) { all.filter { it.removed == null && it.pin?.photo == current.name }.sortedBy { it.n ?: 99 } }
        var lit by remember(current.name) { mutableStateOf<String?>(null) }
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
            val wide = maxWidth > maxHeight && maxWidth >= 700.dp
            val legendMax = maxHeight * 0.42f
            val legend: @Composable (Modifier) -> Unit = { m ->
                if (findings.isNotEmpty() || current.caption.isNotBlank()) Column(
                    m.background(Color(0xE6060D14)).padding(horizontal = 12.dp, vertical = 10.dp).verticalScroll(rememberScrollState())
                ) {
                    Text(whenOf(current.t) + if (current.anatomical) " · Anatomical" else "", color = MonitorColors.label, fontSize = 13.sp)
                    if (current.caption.isNotBlank()) Text(current.caption, color = MonitorColors.text, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
                    if (findings.isNotEmpty()) {
                        Text("Sarah's findings", color = ClimaxPink, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp, bottom = 2.dp))
                        findings.forEach { f -> LegendRow(f, expanded = true) { lit = if (lit == f.id) null else f.id } }
                        Text("Circles are approximate: placed by Sarah from the photo.", color = MonitorColors.dim, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
            if (wide) Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight()) { Pages(photos, pager, all, show, lit) }
                legend(Modifier.width(340.dp).fillMaxHeight().background(Color(0xE6060D14)).safeDrawingPadding().padding(top = 56.dp))
            } else Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth()) { Pages(photos, pager, all, show, lit) }
                legend(Modifier.fillMaxWidth().heightIn(max = legendMax).background(Color(0xE6060D14)).navigationBarsPadding())
            }
            Row(Modifier.fillMaxWidth().safeDrawingPadding().padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ViewerButton(Icons.Default.Close, "Close", onClose)
                Spacer(Modifier.weight(1f))
                if (photos.size > 1) Text("${pager.currentPage + 1} of ${photos.size}", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 5.dp))
                if (findings.any { it.pin != null }) ViewerButton(if (show) Icons.Default.Visibility else Icons.Default.VisibilityOff, if (show) "Hide the circles" else "Show the circles") { show = !show }
            }
        }
    }
}

@Composable
private fun ViewerButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.5f)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun Pages(photos: List<ViewerPhoto>, pager: androidx.compose.foundation.pager.PagerState, all: List<AnatomyLog.Finding>, show: Boolean, lit: String?) {
    HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
        var scale by remember { mutableFloatStateOf(1f) }
        var dx by remember { mutableFloatStateOf(0f) }
        var dy by remember { mutableFloatStateOf(0f) }
        val name = photos[page].name
        val img = rememberPhoto(name, 2000)
        val pins = remember(all, name) { all.filter { it.removed == null && it.pin?.photo == name } }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            img?.let {
                AnnotatedImage(
                    it, pins, show = show, lit = lit,
                    modifier = Modifier.fillMaxSize()
                        // Two fingers zoom; one finger pans only once zoomed (otherwise it swipes to the next photo).
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                do {
                                    val event = awaitPointerEvent()
                                    if (event.changes.size > 1 || scale > 1f) {
                                        scale = (scale * event.calculateZoom()).coerceIn(1f, 5f)
                                        val pan = event.calculatePan()
                                        if (scale > 1f) { dx += pan.x; dy += pan.y } else { dx = 0f; dy = 0f }
                                        event.changes.forEach { c -> if (c.positionChanged()) c.consume() }
                                    }
                                } while (event.changes.any { c -> c.pressed })
                            }
                        }
                        .pointerInput(Unit) { detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; dx = 0f; dy = 0f } else scale = 2.5f }) }
                        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = dx, translationY = dy)
                )
            }
        }
    }
}

/** The chat's pages share this top bar: back, a title, a line under it, and room for a control on the right. */
@Composable
fun PageHeader(title: String, subtitle: String?, onBack: () -> Unit, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().background(MonitorColors.panel).padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = MonitorColors.text, modifier = Modifier.size(24.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = MonitorColors.text, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            subtitle?.let { Text(it, color = MonitorColors.label, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        trailing()
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(MonitorColors.panelBorder))
}

@Composable
internal fun Pill(label: String, on: Boolean, color: Color = ClimaxPink, onClick: () -> Unit) {
    Text(
        label, color = if (on) MonitorColors.background else color, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) color else color.copy(alpha = 0.08f))
            .border(1.dp, color.copy(alpha = if (on) 1f else 0.5f), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 7.dp)
    )
}

// ---------------------------------------------------------------- Photos ----------------------------------------

/** Every photo he's sent her, newest first, by day; All / Anatomical / General. */
@Composable
fun PhotosPage(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val version by SarahMemory.version.collectAsState()
    val all by AnatomyLog.findings.collectAsState()
    var filter by remember { mutableStateOf(0) }
    var viewing by remember { mutableStateOf<Int?>(null) }
    val pinned = remember(all) { all.filter { it.removed == null && it.pin != null }.groupingBy { it.pin!!.photo }.eachCount() }
    val photos = remember(version, pinned) {
        SarahMemory.all().filter { it.who == "ben" && it.photos.isNotEmpty() }.flatMap { l ->
            // A body photo sent with something else (an arm and a plant): only the pictures she found something on are anatomical.
            val body = l.tag?.contains("Anatomical") == true
            val anyPinned = l.photos.any { (pinned[it] ?: 0) > 0 }
            l.photos.map { ViewerPhoto(it, l.t, l.text, body && (!anyPinned || (pinned[it] ?: 0) > 0)) }
        }.asReversed()
    }
    val shown = when (filter) { 1 -> photos.filter { it.anatomical }; 2 -> photos.filter { !it.anatomical }; else -> photos }
    Column(Modifier.fillMaxSize().background(MonitorColors.background)) {
        PageHeader("Photos", "${photos.size} sent to Sarah · copied to your PC", onBack)
        // On a wide screen the filters and the grid share one centered column.
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) { Column(Modifier.widthIn(max = 1100.dp).fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("All", filter == 0) { filter = 0 }
            Pill("Anatomical", filter == 1) { filter = 1 }
            Pill("General", filter == 2) { filter = 2 }
        }
        if (shown.isEmpty()) {
            Text(if (photos.isEmpty()) "No photos yet. Send one from the chat with ＋." else "None of these yet.", color = MonitorColors.label, fontSize = 15.sp, modifier = Modifier.padding(20.dp))
            return@Column
        }
        run {
            LazyVerticalGrid(
                GridCells.Adaptive(118.dp), Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 10.dp, end = 10.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                var lastDay: String? = null
                shown.forEachIndexed { i, p ->
                    val day = dayOf(p.t)
                    if (day != lastDay) {
                        lastDay = day
                        item(key = "d$day", span = { GridItemSpan(maxLineSpan) }) {
                            Text(day, color = MonitorColors.label, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp, start = 2.dp))
                        }
                    }
                    item(key = "p${p.name}$i") { PhotoTile(p, pinned[p.name] ?: 0, showKind = filter == 0) { viewing = i } }
                }
            }
        }
        } }
    }
    viewing?.let { AnnotatedViewer(shown, it) { viewing = null } }
}

@Composable
private fun PhotoTile(p: ViewerPhoto, pins: Int, showKind: Boolean, onClick: () -> Unit) {
    val img = rememberPhoto(p.name, 420)
    Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp)).background(MonitorColors.panel).clickable(onClick = onClick)) {
        img?.let { Image(it, contentDescription = (if (p.anatomical) "Anatomical photo" else "Photo") + if (pins > 0) ", $pins findings" else "", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        if (showKind && p.anatomical) Box(Modifier.align(Alignment.BottomStart).padding(5.dp)) { Tag("Anatomical") }
        // How many findings Sarah circled on it: a small ring and the count.
        if (pins > 0) Row(
            Modifier.align(Alignment.TopEnd).padding(5.dp).background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(10.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(Modifier.size(10.dp).border(1.5.dp, ClimaxPink, CircleShape))
            Text("$pins", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, lineHeight = 13.sp)
        }
    }
}

@Composable
private fun Tag(text: String) {
    Text(text, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1,
        modifier = Modifier.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp)).padding(horizontal = 6.dp, vertical = 1.dp))
}

// ---------------------------------------------------------------- Notebook --------------------------------------

/** Her notebook: lessons she follows, facts she keeps, flags for the app. He can remove any, or add his own. */
@Composable
fun NotebookPage(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val entries by SarahNotebook.entries.collectAsState()
    val on by SarahNotebook.lessonsOn.collectAsState()
    var removed by remember { mutableStateOf<SarahNotebook.Entry?>(null) }
    val live = entries.filter { it.active }
    Column(Modifier.fillMaxSize().background(MonitorColors.background)) {
        PageHeader("Sarah's notebook", "How she works, what she knows, what she's flagged", onBack)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(Modifier.widthIn(max = 860.dp).fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MonitorColors.panel).border(1.dp, MonitorColors.panelBorder, RoundedCornerShape(12.dp)).padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Sarah adjusts how she works", color = MonitorColors.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            Text(
                                if (on) "She writes lessons for herself from how things go and follows them. Each shows in the chat with Undo. She can't change settings, alerts or safety this way."
                                else "Off: she follows only the lessons below that you wrote. Her own ideas are kept as flags.",
                                color = MonitorColors.label, fontSize = 13.sp, lineHeight = 18.sp
                            )
                        }
                        com.pulsepointlabs.sarahmonitor.ui.SettingSwitch(on) { SarahNotebook.setLessonsOn(it) }
                    }
                }
                removed?.let { r ->
                    item(key = "undo") {
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(ClimaxPink.copy(alpha = 0.1f)).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Removed: " + r.text, color = MonitorColors.label, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text("Undo", color = ClimaxPink, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 10.dp).clickable { SarahNotebook.restore(r.id); removed = null })
                        }
                    }
                }
                listOf(
                    SarahNotebook.Kind.Reminder to "Reminders for the next time you talk",
                    SarahNotebook.Kind.Lesson to "Lessons she follows",
                    SarahNotebook.Kind.Fact to "Facts she keeps",
                    SarahNotebook.Kind.Word to "Words your speech-to-text listens for",
                    SarahNotebook.Kind.Flag to "Flagged for the app (copied to the home base)"
                ).forEach { (kind, title) ->
                    val list = live.filter { it.kind == kind }.sortedByDescending { it.t }
                    item(key = "h${kind.key}") { Text(title, color = ClimaxPink, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp, start = 2.dp)) }
                    if (list.isEmpty()) item(key = "e${kind.key}") {
                        Text(when (kind) {
                            SarahNotebook.Kind.Lesson -> "None yet. When something she does doesn't land, tell her; she'll write herself a lesson."
                            SarahNotebook.Kind.Fact -> "None yet. Correct her on something about your world and she'll keep it."
                            SarahNotebook.Kind.Word -> "None yet. When a name comes through wrong (\"Power Geese\" for Howard Hughes), tell her the right one; your transcriber gets it from then on."
                            SarahNotebook.Kind.Flag -> "Nothing flagged."
                            SarahNotebook.Kind.Reminder -> "None waiting. Ask her to remind you of something next time you talk and she'll bring it up in her next reply."
                        }, color = MonitorColors.dim, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(start = 2.dp))
                    }
                    items(list, key = { it.id + it.kind.key }) { e -> NotebookRow(e) { SarahNotebook.retire(e.id); removed = e } }
                }
                item(key = "add") { AddToNotebook() }
            }
        }
    }
}

@Composable
private fun NotebookRow(e: SarahNotebook.Entry, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MonitorColors.panel).border(1.dp, MonitorColors.panelBorder, RoundedCornerShape(12.dp))
            .padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(e.text, color = MonitorColors.text, fontSize = 15.sp, lineHeight = 21.sp)
            Text((if (e.by == "ben") "You" else "Sarah") + " · " + whenOf(e.t), color = MonitorColors.dim, fontSize = 13.sp, modifier = Modifier.padding(top = 3.dp))
        }
        Box(Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onRemove), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Close, contentDescription = "Remove", tint = MonitorColors.label, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun AddToNotebook() {
    var text by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(SarahNotebook.Kind.Fact) }
    Column(
        Modifier.fillMaxWidth().padding(top = 14.dp).clip(RoundedCornerShape(12.dp)).background(MonitorColors.panel).border(1.dp, MonitorColors.panelBorder, RoundedCornerShape(12.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Add your own", color = MonitorColors.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Fact", kind == SarahNotebook.Kind.Fact) { kind = SarahNotebook.Kind.Fact }
            Pill("Lesson", kind == SarahNotebook.Kind.Lesson) { kind = SarahNotebook.Kind.Lesson }
            Pill("Word", kind == SarahNotebook.Kind.Word) { kind = SarahNotebook.Kind.Word }
        }
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(MonitorColors.background).border(1.dp, MonitorColors.panelBorder, RoundedCornerShape(10.dp)).padding(12.dp)) {
            if (text.isEmpty()) Text(when (kind) {
                SarahNotebook.Kind.Fact -> "I'm left-handed"
                SarahNotebook.Kind.Word -> "A name to hear right, like Howard Hughes"
                else -> "Keep late-night check-ins to a sentence"
            }, color = MonitorColors.dim, fontSize = 15.sp)
            BasicTextField(text, { text = it.take(if (kind == SarahNotebook.Kind.Word) 40 else SarahNotebook.MAX_TEXT) }, Modifier.fillMaxWidth(), textStyle = TextStyle(color = MonitorColors.text, fontSize = 15.sp, lineHeight = 21.sp), cursorBrush = SolidColor(ClimaxPink), maxLines = 4)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            val min = if (kind == SarahNotebook.Kind.Word) 2 else 4
            Pill("Save", text.trim().length >= min) { if (text.trim().length >= min) { SarahNotebook.add(kind, text.trim().take(if (kind == SarahNotebook.Kind.Word) 40 else SarahNotebook.MAX_TEXT)); text = "" } }
        }
    }
}
