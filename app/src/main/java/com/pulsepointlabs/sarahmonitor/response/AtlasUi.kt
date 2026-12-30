package com.pulsepointlabs.sarahmonitor.response

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pulsepointlabs.sarahmonitor.ui.MonitorColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/*
 * Head to toe, rebuilt in 0.63 from Ben's notes on Dec 10:
 *  - the region list was a fixed sidebar eating a third of the screen: it's a detailed dropdown now, and the left
 *    side is a navigator of what's on the photo and in the region;
 *  - photos zoom (pinch, double-tap, mouse wheel on DeX), show alone or side by side (baseline beside latest only
 *    when they're really different photos from different days), and open full screen in a focus view with callout
 *    bubbles and arrows that keep off the circled anatomy;
 *  - each finding has plain Delete / Edit / View buttons instead of a long menu; View is Sarah's full write-up;
 *  - under the photo: its date (from the photo itself, or set by hand) and what's changed since the baseline.
 */

private val Danger = Color(0xFFFF6B6B)
private val EditTint = Color(0xFFFFC857)

/** When a photo shows the body: its own date when known, else when its first finding was made, else when it was saved. */
internal fun photoDate(name: String, live: List<AnatomyLog.Finding>): Long =
    PhotoInfo.taken(name) ?: live.filter { it.pin?.photo == name }.minOfOrNull { it.t } ?: name.substringBefore('-').toLongOrNull() ?: 0L

private fun sameDay(a: Long, b: Long): Boolean {
    val z = java.time.ZoneId.systemDefault()
    return java.time.Instant.ofEpochMilli(a).atZone(z).toLocalDate() == java.time.Instant.ofEpochMilli(b).atZone(z).toLocalDate()
}

// ---------------------------------------------------------------- zoom -------------------------------------------

/** Zoom and pan of one photo (1x = fitted). */
class ZoomState {
    var scale by mutableFloatStateOf(1f)
    var dx by mutableFloatStateOf(0f)
    var dy by mutableFloatStateOf(0f)
    fun reset() { scale = 1f; dx = 0f; dy = 0f }
}

/**
 * Two fingers zoom; one finger (or the mouse) pans once zoomed; double-tap zooms in and back; the mouse wheel zooms
 * on DeX. Pans stop at the photo's edges. [onTap]: a single tap.
 */
fun Modifier.zoomable(z: ZoomState, onTap: (() -> Unit)? = null): Modifier = this
    .pointerInput(z) {
        awaitPointerEventScope {
            while (true) {
                val e = awaitPointerEvent()
                if (e.type == PointerEventType.Scroll) {
                    val d = e.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                    z.scale = (z.scale * (1f - d * 0.12f)).coerceIn(1f, 6f)
                    if (z.scale == 1f) { z.dx = 0f; z.dy = 0f }
                    e.changes.forEach { it.consume() }
                }
            }
        }
    }
    .pointerInput(z) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            do {
                val event = awaitPointerEvent()
                if (event.changes.size > 1 || z.scale > 1f) {
                    z.scale = (z.scale * event.calculateZoom()).coerceIn(1f, 6f)
                    val pan = event.calculatePan()
                    if (z.scale > 1f) {
                        val mx = (z.scale - 1f) * size.width / 2f; val my = (z.scale - 1f) * size.height / 2f
                        z.dx = (z.dx + pan.x).coerceIn(-mx, mx); z.dy = (z.dy + pan.y).coerceIn(-my, my)
                    } else { z.dx = 0f; z.dy = 0f }
                    event.changes.forEach { c -> if (c.positionChanged()) c.consume() }
                }
            } while (event.changes.any { c -> c.pressed })
        }
    }
    .pointerInput(z, onTap) { detectTapGestures(onTap = { onTap?.invoke() }, onDoubleTap = { if (z.scale > 1f) z.reset() else z.scale = 2.5f }) }

/** A photo for Head to toe: from the phone, else fetched from the home base; [done] once it's been looked for. */
private class PhotoLoad(val img: ImageBitmap?, val done: Boolean)

@Composable
private fun loadPhoto(name: String, px: Int): PhotoLoad {
    val context = LocalContext.current
    val state by produceState(PhotoLoad(null, false), name, px) {
        value = withContext(Dispatchers.IO) {
            if (!SarahPhotos.file(context, name).exists()) com.pulsepointlabs.sarahmonitor.home.HomeBase.fetchPhoto(name)
            PhotoLoad(SarahPhotos.thumbnail(SarahPhotos.file(context, name), px)?.asImageBitmap(), true)
        }
    }
    return state
}

/** A photo with its circles that zooms; a plain note where the photo can't be found anywhere. */
@Composable
private fun ZoomPhoto(name: String, findings: List<AnatomyLog.Finding>, show: Boolean, lit: String?, z: ZoomState, modifier: Modifier, onTap: (() -> Unit)? = null) {
    val load = loadPhoto(name, 2000)
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(Color.Black), contentAlignment = Alignment.Center) {
        val img = load.img
        if (img != null) AnnotatedImage(
            img, findings, show = show, lit = lit,
            modifier = Modifier.fillMaxSize().zoomable(z, onTap).graphicsLayer(scaleX = z.scale, scaleY = z.scale, translationX = z.dx, translationY = z.dy)
        ) else Text(
            if (load.done) "Photo not on this phone or your PC" else "Loading the photo…", color = MonitorColors.dim, fontSize = 13.sp,
            textAlign = TextAlign.Center, modifier = Modifier.padding(12.dp)
        )
    }
}

// ---------------------------------------------------------------- the page ---------------------------------------

/**
 * Head to toe: every region of the body (or the pelvic and genital exam), what's on file, baseline to latest. Pick
 * a region in the dropdown; its photos fill the screen with a navigator of findings beside them (under them on a
 * phone) and what's changed below.
 */
/** 0.69: what Head to toe shows: one region's photos and findings, every photo by day, or the findings worth a look. */
enum class AtlasMode { Regions, Photos, Details }

@Composable
fun BodyAtlasPage(modifier: Modifier = Modifier, onBack: (() -> Unit)? = null, startInGallery: Boolean = false, startMode: AtlasMode? = null) {
    val all by AnatomyLog.findings.collectAsState()
    val info by PhotoInfo.all.collectAsState()
    val version by SarahMemory.version.collectAsState()
    // 0.69: self-contained: findings on a photo he took out of Head to toe don't show.
    val live = remember(all, info) { AtlasGallery.shown(all, info) }
    // Opens on the part of the exam he last worked on: the latest finding's, else (0.67) the latest photo note's.
    var scope by remember { mutableStateOf(
        live.maxByOrNull { it.t }?.let { AnatomyLog.region(it.region)?.scope }
            ?: SarahMemory.all().lastOrNull { it.who == "ben" && it.photos.any { p -> info[p]?.atlas == true } }?.let { AtlasGallery.scopeOfNote(it.text) }
            ?: AnatomyLog.Scope.Body
    ) }
    val sums = remember(live, scope) { AnatomyLog.summaries(live, scope) }
    var picked by remember { mutableStateOf<String?>(null) }
    val regionKey = picked?.takeIf { AnatomyLog.region(it)?.scope == scope }
        ?: sums.filter { it.latest != null }.maxByOrNull { it.latest!!.t }?.region?.key ?: sums.first().region.key
    var shooting by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf(startMode ?: if (startInGallery) AtlasMode.Photos else AtlasMode.Regions) }
    if (onBack != null) BackHandler(onBack = onBack)
    val captions = remember(version) { SarahMemory.all().filter { it.photos.isNotEmpty() }.flatMap { l -> l.photos.map { it to l } }.toMap() }
    val photos = remember(live, info, version, scope) { AtlasGallery.photos(scope, live, SarahMemory.all(), info, { photoDate(it, live) }) }
    val notable = remember(live, scope) { AtlasGallery.noteworthy(scope, live) }
    val onFile = live.size
    val context = LocalContext.current
    // Photos kept before 0.63 get their fingerprint, so a repeat of one is spotted too.
    androidx.compose.runtime.LaunchedEffect(Unit) { withContext(Dispatchers.IO) { PhotoInfo.backfill(context) } }
    Column(modifier.background(MonitorColors.background)) {
        if (onBack != null) PageHeader("Head to toe", if (onFile == 0) "Nothing on file yet" else "$onFile finding${if (onFile == 1) "" else "s"} on file", onBack)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // Side by side needs room both ways: a phone on its side gets the one-column page, scrolling.
            val wide = maxWidth >= 840.dp && maxHeight >= 480.dp
            val roomy = maxWidth >= 560.dp
            val tall = if (wide) (maxHeight - 90.dp).coerceIn(320.dp, 900.dp)
                else if (maxWidth > maxHeight) (maxHeight * 0.9f).coerceIn(240.dp, 640.dp) else (maxHeight * 0.62f).coerceIn(300.dp, 640.dp)
            Column(Modifier.fillMaxSize()) {
                val scopes: @Composable () -> Unit = { AnatomyLog.Scope.entries.forEach { s -> Pill(s.label, scope == s) { scope = s; picked = null } } }
                val views: @Composable () -> Unit = {
                    Pill("All photos · ${photos.size}", mode == AtlasMode.Photos) { mode = if (mode == AtlasMode.Photos) AtlasMode.Regions else AtlasMode.Photos }
                    Pill("Noteworthy · ${notable.first.size}", mode == AtlasMode.Details) { mode = if (mode == AtlasMode.Details) AtlasMode.Regions else AtlasMode.Details }
                }
                if (wide) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    scopes()
                    if (mode == AtlasMode.Regions) RegionPicker(sums, regionKey, Modifier.widthIn(min = 300.dp, max = 460.dp)) { picked = it }
                    views()
                    Spacer(Modifier.weight(1f))
                    AddPhotoButton { shooting = true }
                } else Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // A phone held upright can't fit both parts and Add photo on one line (it clipped to "Add").
                    if (roomy) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        scopes(); views(); Spacer(Modifier.weight(1f)); AddPhotoButton { shooting = true }
                    } else {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            scopes(); Spacer(Modifier.weight(1f)); AddPhotoButton(compact = true) { shooting = true }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { views() }
                    }
                    if (mode == AtlasMode.Regions) RegionPicker(sums, regionKey, Modifier.fillMaxWidth()) { picked = it }
                }
                when (mode) {
                    AtlasMode.Photos -> androidx.compose.runtime.key(scope) { PhotoGallery(scope, photos, live, wide, Modifier.fillMaxSize()) }
                    AtlasMode.Details -> androidx.compose.runtime.key(scope) { NoteworthyView(scope, notable, live, wide, Modifier.fillMaxSize()) }
                    // A fresh view (scrolled to the top) for each region.
                    AtlasMode.Regions -> androidx.compose.runtime.key(regionKey) { RegionView(regionKey, live, captions, wide, tall) }
                }
            }
        }
    }
    if (shooting) SarahPhotoDialog({ shooting = false }, SarahPhotos.Kind.Anatomical, AnatomyLog.region(regionKey), fromAtlas = true, scope = scope)
}

private val tileTime = java.time.format.DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.US)
private val dayHeader = java.time.format.DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", java.util.Locale.US)
private fun timeOf(t: Long) = java.time.Instant.ofEpochMilli(t).atZone(java.time.ZoneId.systemDefault()).format(tileTime)

/**
 * 0.67: every photo on Head to toe for this part of the exam, newest day first. 0.69: filtered by reviewed area (a
 * sidebar on DeX and wide screens, a row of chips on a phone), and each tile labeled with what Sarah found on it. A
 * photo sent more than once shows once. Tap one to open it full screen; ⋮ takes one out of Head to toe.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhotoGallery(scope: AnatomyLog.Scope, photos: List<AtlasGallery.Photo>, live: List<AnatomyLog.Finding>, wide: Boolean, modifier: Modifier) {
    var area by remember { mutableStateOf<String?>(null) }
    val areas = remember(photos) { AtlasGallery.areas(photos) }
    if (area != null && areas.none { it.key == area }) area = null
    val days = remember(photos, area) { AtlasGallery.byDay(AtlasGallery.filter(photos, area)) }
    var open by remember { mutableStateOf<Int?>(null) }
    var removing by remember { mutableStateOf<AtlasGallery.Photo?>(null) }
    val order = remember(days) { days.flatMap { d -> d.photos.map { it.name } } }
    val context = LocalContext.current
    val queued by AtlasReview.queued.collectAsState()
    val reviewing by AtlasReview.reviewing.collectAsState()
    val reviewProblem by AtlasReview.problem.collectAsState()
    val writingUp by AtlasReview.writing.collectAsState()
    val waiting = remember(photos) { photos.filter { it.waiting } }
    if (photos.isEmpty()) {
        Box(modifier.padding(24.dp), contentAlignment = Alignment.TopCenter) {
            Text("No photos on file for ${scope.label.lowercase()} yet. Tap Add photo to send Sarah some for the exam.", color = MonitorColors.label, fontSize = 15.sp, lineHeight = 21.sp)
        }
        return
    }
    val grid: @Composable (Modifier) -> Unit = { m ->
        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
            columns = androidx.compose.foundation.lazy.grid.GridCells.Adaptive(if (wide) 176.dp else 150.dp),
            modifier = m.padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)
        ) {
            // 0.79.1: photos she never filed anything on get a way to have her go over them.
            if (waiting.isNotEmpty() || reviewing != null || reviewProblem != null || writingUp.isNotEmpty()) item(key = "review", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                ReviewBar(waiting.size, reviewing, writingUp.size, reviewProblem) { AtlasReview.review(context, waiting.flatMap { it.copyNames.take(1) }) }
            }
            days.forEach { d ->
                item(key = "day-${d.date}", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                    val n = d.photos.size; val found = d.photos.sumOf { it.findings.size }
                    FlowRow(Modifier.padding(top = 12.dp, bottom = 2.dp), verticalArrangement = Arrangement.spacedBy(6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(d.date.format(dayHeader), color = MonitorColors.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        CountChip("$n photo${if (n == 1) "" else "s"}", ClimaxPink)
                        if (found > 0) CountChip("$found finding${if (found == 1) "" else "s"}", MonitorColors.label)
                    }
                }
                d.photos.forEach { p ->
                    item(key = p.name) { GalleryTile(p, p.name in queued, onReview = { AtlasReview.review(context, listOf(p.name)) }, onRemove = { removing = p }) { open = order.indexOf(p.name) } }
                }
            }
        }
    }
    if (wide) Row(modifier) {
        AreaSidebar(areas, photos.size, area, Modifier.width(260.dp).fillMaxHeight().padding(start = 12.dp, bottom = 12.dp)) { area = it }
        grid(Modifier.weight(1f).fillMaxHeight())
    } else Column(modifier) {
        LazyRow(Modifier.fillMaxWidth(), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Pill("All · ${photos.size}", area == null) { area = null } }
            items(areas) { a -> Pill("${a.label} · ${a.photos}", area == a.key, if (a.concern) MonitorColors.warn else ClimaxPink) { area = if (area == a.key) null else a.key } }
        }
        grid(Modifier.fillMaxWidth().weight(1f))
    }
    open?.let { i -> FocusView(order, i, live) { open = null } }
    removing?.let { p ->
        ConfirmDialog(
            "Take this photo out of Head to toe?",
            "For photos that aren't anatomy (a pet, a selfie in a robe). It stays in your chat with Sarah; it just won't show here, and the " +
                "${p.findings.size} finding${if (p.findings.size == 1) "" else "s"} Sarah filed on it come off your record.",
            "Take it out", Danger, onNo = { removing = null }
        ) {
            PhotoInfo.setAtlas(p.copyNames, false)
            live.filter { it.pin?.photo in p.copyNames }.forEach { AnatomyLog.remove(it.id) }
            removing = null
        }
    }
}

@Composable
private fun CountChip(text: String, tint: Color) = Text(
    text, color = tint, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1,
    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(tint.copy(alpha = 0.12f)).padding(horizontal = 8.dp, vertical = 2.dp)
)

/** 0.69: the reviewed areas on file for this part, each with how many photos; tap one to see only those. */
@Composable
private fun AreaSidebar(areas: List<AtlasGallery.Area>, total: Int, selected: String?, modifier: Modifier, onPick: (String?) -> Unit) {
    androidx.compose.foundation.lazy.LazyColumn(
        modifier.clip(RoundedCornerShape(14.dp)).background(MonitorColors.panel).border(1.dp, MonitorColors.panelBorder, RoundedCornerShape(14.dp)),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)
    ) {
        item { Text("Reviewed areas", color = MonitorColors.label, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) }
        item { AreaRow("All photos", total, null, selected == null, ClimaxPink, filled = true) { onPick(null) } }
        items(areas) { a ->
            AreaRow(a.label, a.photos, a.key, selected == a.key, if (a.key == AtlasGallery.UNREVIEWED) MonitorColors.dim else if (a.concern) MonitorColors.warn else ClimaxPink, filled = a.key != AtlasGallery.UNREVIEWED) {
                onPick(if (selected == a.key) null else a.key)
            }
        }
    }
}

@Composable
private fun AreaRow(label: String, n: Int, key: String?, on: Boolean, dot: Color, filled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp).clip(RoundedCornerShape(10.dp))
            .background(if (on) ClimaxPink.copy(alpha = 0.14f) else Color.Transparent).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(Modifier.size(10.dp).background(if (filled) dot else Color.Transparent, CircleShape).border(1.dp, dot, CircleShape))
        Text(label, color = if (on) MonitorColors.text else MonitorColors.text.copy(alpha = 0.85f), fontSize = 14.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text("$n", color = if (on) ClimaxPink else MonitorColors.label, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

/**
 * 0.69: one photo, labeled: the area and time over it, how many findings and how the top one stands on it, and the
 * top finding in words under it ("Not reviewed yet" until Sarah files it).
 */
@Composable
private fun GalleryTile(p: AtlasGallery.Photo, inReview: Boolean, onReview: () -> Unit, onRemove: () -> Unit, onClick: () -> Unit) {
    val img = rememberPhoto(p.name, 420)
    val top = p.top
    var menu by remember { mutableStateOf(false) }
    val edge = if (p.concern) MonitorColors.warn.copy(alpha = 0.8f) else MonitorColors.panelBorder
    Column(Modifier.clip(RoundedCornerShape(14.dp)).background(MonitorColors.panel).border(1.dp, edge, RoundedCornerShape(14.dp)).clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).background(Color.Black), contentAlignment = Alignment.Center) {
            if (img != null) androidx.compose.foundation.Image(img, contentDescription = "Photo from ${dayOf(p.taken)}", contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else Text("Loading…", color = MonitorColors.dim, fontSize = 13.sp)
            // Status of what matters most on it, top left; repeats, top right; findings count, bottom left.
            if (top != null && (top.concern || top.status !in setOf(AnatomyLog.Status.Baseline, AnatomyLog.Status.Unchanged)))
                Box(Modifier.align(Alignment.TopStart).padding(6.dp).background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(10.dp))) { StatusPill(top) }
            if (p.copies > 1) OverlayTag("Sent ${p.copies}×", Modifier.align(Alignment.TopEnd))
            if (p.findings.isNotEmpty()) OverlayTag("◯ ${p.findings.size}", Modifier.align(Alignment.BottomStart), ClimaxPink)
        }
        Column(Modifier.fillMaxWidth().padding(start = 10.dp, end = 2.dp, top = 8.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        inReview -> "Sarah's reviewing…"
                        p.waiting -> "Not reviewed yet"
                        p.regions.isEmpty() -> "Reviewed"
                        p.regions.size == 1 -> p.regions[0]
                        else -> "${p.regions[0]} +${p.regions.size - 1}"
                    },
                    color = if (p.regions.isEmpty()) MonitorColors.label else MonitorColors.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, lineHeight = 18.sp,
                    maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                )
                Box {
                    Icon(Icons.Default.MoreVert, contentDescription = "Photo options", tint = MonitorColors.label,
                        modifier = Modifier.size(32.dp).clip(CircleShape).clickable { menu = true }.padding(6.dp))
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = MonitorColors.panel) {
                        androidx.compose.material3.DropdownMenuItem(text = { Text("Open") }, onClick = { menu = false; onClick() })
                        if (!inReview) androidx.compose.material3.DropdownMenuItem(text = { Text(if (p.waiting) "Have Sarah review it" else "Have Sarah review it again") }, onClick = { menu = false; onReview() })
                        androidx.compose.material3.DropdownMenuItem(text = { Text("Not anatomy: take out of Head to toe", color = Danger) }, onClick = { menu = false; onRemove() })
                    }
                }
            }
            Text(timeOf(p.taken) + if (PhotoInfo.taken(p.name) == null) " · date sent" else "", color = MonitorColors.label, fontSize = 13.sp, maxLines = 1)
            Text(
                top?.label ?: if (inReview) "She'll file what she finds" else if (p.waiting) "Tap ⋮ to have Sarah review it" else "Nothing worth filing on it",
                color = if (top == null) MonitorColors.dim else MonitorColors.text.copy(alpha = 0.85f), fontSize = 13.sp, lineHeight = 17.sp,
                maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = 8.dp)
            )
        }
    }
}

/**
 * 0.79.1: over the photo grid when some photos have nothing filed: how many, a button to have Sarah go over them, and
 * how far along she is. Her findings land on the tiles as each batch comes back.
 */
@Composable
private fun ReviewBar(waiting: Int, progress: AtlasReview.Progress?, writing: Int, problem: String?, onReview: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp).clip(shape).background(MonitorColors.panel).border(1.dp, ClimaxPink.copy(alpha = 0.5f), shape).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                when {
                    progress != null -> "Sarah's reviewing: ${progress.done} of ${progress.total} done"
                    waiting > 0 -> "$waiting photo${if (waiting == 1) "" else "s"} Sarah hasn't reviewed"
                    writing > 0 -> "Sarah's writing up $writing finding${if (writing == 1) "" else "s"}"
                    else -> "Sarah's review hit a snag"
                },
                color = MonitorColors.text, fontSize = 15.sp, fontWeight = FontWeight.Bold
            )
            Text(
                problem ?: if (progress != null || writing > 0) "Findings show on each photo as she finishes it. You can keep using the app." else "She examines them and files what she finds, with a full write-up for each finding.",
                color = if (problem != null) MonitorColors.warn else MonitorColors.label, fontSize = 13.sp, lineHeight = 18.sp
            )
        }
        if (progress == null && waiting > 0) Pill(if (problem != null) "Try again" else "Have Sarah review ${if (waiting == 1) "it" else "them"}", true, onClick = onReview)
        else if (progress == null && writing == 0 && problem != null) Pill("OK", false) { AtlasReview.clearProblem() }
    }
}

@Composable
private fun OverlayTag(text: String, modifier: Modifier, tint: Color = Color.White) = Text(
    text, color = tint, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1,
    modifier = modifier.padding(6.dp).background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(8.dp)).padding(horizontal = 7.dp, vertical = 2.dp)
)

/**
 * 0.69: the details view: findings worth a look (may need care, new, changed, resolved), each with its photo zoomed to
 * the circled spot and Sarah's write-up beside it, then each region's baseline at a glance. Tap a card for the full
 * write-up.
 */
@Composable
private fun NoteworthyView(scope: AnatomyLog.Scope, notable: Pair<List<AnatomyLog.Finding>, List<AnatomyLog.Finding>>, live: List<AnatomyLog.Finding>, wide: Boolean, modifier: Modifier) {
    val (worth, baseline) = notable
    var viewing by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<String?>(null) }
    if (worth.isEmpty() && baseline.isEmpty()) {
        Box(modifier.padding(24.dp), contentAlignment = Alignment.TopCenter) {
            Text("Nothing on file for ${scope.label.lowercase()} yet. Send Sarah photos with Add photo and what she finds shows up here.", color = MonitorColors.label, fontSize = 15.sp, lineHeight = 21.sp)
        }
        return
    }
    androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
        columns = androidx.compose.foundation.lazy.grid.GridCells.Adaptive(if (wide) 560.dp else 320.dp),
        modifier = modifier.padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)
    ) {
        val header: (String, String) -> Unit = { title, sub ->
            item(key = "h-$title", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                Column(Modifier.padding(top = 10.dp)) {
                    Text(title, color = MonitorColors.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text(sub, color = MonitorColors.label, fontSize = 13.sp, lineHeight = 18.sp)
                }
            }
        }
        header("Worth a look · ${worth.size}", if (worth.isEmpty()) "Nothing new, changed or worth watching. Everything on file is baseline." else "Anything that may need care first, then what's new, changed or resolved, newest first.")
        items(worth.size, key = { "w-" + worth[it].id }) { i -> FindingCard(worth[i], live, wide) { viewing = worth[i].id } }
        if (baseline.isNotEmpty()) {
            header("Baseline at a glance · ${baseline.size}", "The latest on file for each area, to compare against.")
            items(baseline.size, key = { "b-" + baseline[it].id }) { i -> FindingCard(baseline[i], live, wide) { viewing = baseline[i].id } }
        }
    }
    viewing?.let { id -> live.firstOrNull { it.id == id }?.let { f -> FindingView(f, live, onClose = { viewing = null }, onEdit = { viewing = null; editing = f.id }) } ?: run { viewing = null } }
    editing?.let { id -> live.firstOrNull { it.id == id }?.let { f -> EditFinding(f) { editing = null } } ?: run { editing = null } }
}

/** One finding as a card: its photo zoomed to the circle, the label, how it stands, where and when, and the write-up. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FindingCard(f: AnatomyLog.Finding, live: List<AnatomyLog.Finding>, wide: Boolean, onOpen: () -> Unit) {
    val edge = if (f.concern) MonitorColors.warn.copy(alpha = 0.8f) else MonitorColors.panelBorder
    val region = AnatomyLog.region(f.region)?.label ?: f.region
    val photo: @Composable (Modifier) -> Unit = { m ->
        val name = f.pin?.photo
        if (name != null) FindingCrop(name, live.filter { it.pin?.photo == name }, f, m)
        else Box(m.background(Color.Black), contentAlignment = Alignment.Center) { Text("From your chat with Sarah · no photo", color = MonitorColors.dim, fontSize = 13.sp, modifier = Modifier.padding(12.dp)) }
    }
    val words: @Composable (Modifier) -> Unit = { m ->
        Column(m, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(f.label, color = MonitorColors.text, fontSize = 16.sp, fontWeight = FontWeight.Bold, lineHeight = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                StatusPill(f)
                CountChip(region, ClimaxPink)
                CountChip(dayOf(AnatomyLog.seen(f)) + (f.pin?.photo?.let { n -> PhotoInfo.taken(n)?.let { " · " + timeOf(it) } } ?: ""), MonitorColors.label)
            }
            if (f.detail.isNotBlank()) Text(f.detail, color = MonitorColors.text.copy(alpha = 0.9f), fontSize = 14.sp, lineHeight = 19.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (f.exam.isNotBlank()) Text(f.exam, color = MonitorColors.label, fontSize = 13.sp, lineHeight = 18.sp, maxLines = if (wide) 5 else 4, overflow = TextOverflow.Ellipsis)
            if (f.versus.isNotBlank()) Text("Since baseline: " + f.versus, color = MonitorColors.label, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("View full write-up ›", color = ClimaxPink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
    }
    val shape = RoundedCornerShape(16.dp)
    Box(Modifier.fillMaxWidth().clip(shape).background(MonitorColors.panel).border(1.dp, edge, shape).clickable(onClick = onOpen)) {
        if (wide) Row(Modifier.padding(12.dp).height(230.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            photo(Modifier.width(230.dp).fillMaxHeight().clip(RoundedCornerShape(12.dp)))
            words(Modifier.weight(1f))
        } else Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            photo(Modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(12.dp)))
            words(Modifier.fillMaxWidth())
        }
    }
}

/** A photo zoomed in on one finding's circle, the others faded; still (no gestures), so the list scrolls freely. */
@Composable
private fun FindingCrop(name: String, onPhoto: List<AnatomyLog.Finding>, f: AnatomyLog.Finding, modifier: Modifier) {
    val load = loadPhoto(name, 1400)
    BoxWithConstraints(modifier.clipToBounds().background(Color.Black), contentAlignment = Alignment.Center) {
        val img = load.img
        val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
        if (img != null && w > 0 && h > 0) {
            var k = 1f; var dx = 0f; var dy = 0f
            f.pin?.let { p ->
                val s = minOf(w / img.width, h / img.height)
                val px = (w - img.width * s) / 2 + p.x * img.width * s; val py = (h - img.height * s) / 2 + p.y * img.height * s
                val reach = maxOf(p.r, p.ry ?: p.r) * minOf(img.width, img.height) * s * 2
                k = (0.5f * minOf(w, h) / reach.coerceAtLeast(1f)).coerceIn(1f, 3f)
                dx = -(px - w / 2) * k; dy = -(py - h / 2) * k
            }
            AnnotatedImage(img, onPhoto, lit = f.id, modifier = Modifier.fillMaxSize().graphicsLayer(scaleX = k, scaleY = k, translationX = dx, translationY = dy))
        } else Text(if (load.done) "Photo not on this phone or your PC" else "Loading the photo…", color = MonitorColors.dim, fontSize = 13.sp)
    }
}

/** Camera button on Head to toe: the photo goes to Sarah for the region on screen. */
@Composable
private fun AddPhotoButton(compact: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(20.dp)).background(ClimaxPink.copy(alpha = 0.12f))
            .border(1.dp, ClimaxPink.copy(alpha = 0.6f), RoundedCornerShape(20.dp)).clickable(onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(Icons.Default.PhotoCamera, contentDescription = "Send Sarah a photo for head to toe", tint = ClimaxPink, modifier = Modifier.size(18.dp))
        Text(if (compact) "Add" else "Add photo", color = ClimaxPink, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
    }
}

/** The region chooser: the one on screen with its latest finding; open it for every region and where each stands. */
@Composable
private fun RegionPicker(sums: List<AnatomyLog.Summary>, selected: String, modifier: Modifier, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val s = sums.firstOrNull { it.region.key == selected } ?: return
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).background(MonitorColors.panel)
                .border(1.dp, ClimaxPink.copy(alpha = 0.6f), RoundedCornerShape(12.dp)).clickable { open = true }.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            RegionDot(s)
            Column(Modifier.weight(1f)) {
                Text(s.region.label, color = MonitorColors.text, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(regionLine(s), color = MonitorColors.label, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Default.ArrowDropDown, contentDescription = "Choose a region", tint = ClimaxPink, modifier = Modifier.size(28.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = MonitorColors.panel, modifier = Modifier.widthIn(min = 320.dp, max = 480.dp)) {
            Text("${sums.count { it.count > 0 }} of ${sums.size} regions have a baseline", color = MonitorColors.label, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
            sums.forEach { r ->
                Row(
                    Modifier.fillMaxWidth().clickable { open = false; onPick(r.region.key) }
                        .background(if (r.region.key == selected) ClimaxPink.copy(alpha = 0.1f) else Color.Transparent).padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    RegionDot(r)
                    Column(Modifier.weight(1f)) {
                        Text(r.region.label, color = if (r.count > 0) MonitorColors.text else MonitorColors.label, fontSize = 15.sp, fontWeight = if (r.count > 0) FontWeight.Bold else FontWeight.Normal, maxLines = 1)
                        Text(regionLine(r), color = if (r.count > 0) MonitorColors.label else MonitorColors.dim, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (r.count > 0) Text("${r.count}", color = MonitorColors.label, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

private fun regionLine(s: AnatomyLog.Summary): String {
    val l = s.latest ?: return "No baseline yet"
    return "${s.count} finding${if (s.count == 1) "" else "s"} · ${s.photos.size} photo${if (s.photos.size == 1) "" else "s"} · latest ${dayOf(AnatomyLog.seen(l))}: ${l.label}"
}

@Composable
private fun RegionDot(s: AnatomyLog.Summary) {
    val latest = s.latest
    val c = when {
        latest == null -> Color.Transparent
        s.concern -> MonitorColors.warn
        latest.status in setOf(AnatomyLog.Status.New, AnatomyLog.Status.Changed) -> statusColor(latest.status)
        else -> ClimaxPink
    }
    Box(Modifier.size(10.dp).background(c, CircleShape).border(1.dp, if (latest == null) MonitorColors.dim else c, CircleShape))
}

/** One region: the photo stage, the navigator of findings and the data under the photo; dialogs for each action. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RegionView(key: String, live: List<AnatomyLog.Finding>, captions: Map<String, SarahMemory.Line>, wide: Boolean, tall: Dp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val region = AnatomyLog.region(key) ?: return
    val mine = remember(live, key) { live.filter { it.region == key }.sortedBy(AnatomyLog::seen) }
    val photos = remember(mine) { mine.mapNotNull { it.pin?.photo }.distinct().sortedBy { photoDate(it, live) } }
    var chosen by remember(key) { mutableStateOf<String?>(null) }
    val current = chosen?.takeIf { it in photos } ?: photos.lastOrNull()
    var compareChosen by remember(key) { mutableStateOf<String?>(null) }
    // The photo to compare with: the one picked, else the earliest that's really another photo from another day.
    val compare = current?.let { cur ->
        compareChosen?.takeIf { it in photos && it != cur }
            ?: photos.firstOrNull { it != cur && !sameDay(photoDate(it, live), photoDate(cur, live)) && PhotoInfo.lookalike(cur) != it }
            ?: photos.firstOrNull { it != cur }
    }
    val worthComparing = compare != null && current != null && !sameDay(photoDate(compare, live), photoDate(current, live)) && PhotoInfo.lookalike(current) != compare
    var side by remember(key) { mutableStateOf<Boolean?>(null) }
    val sideBySide = compare != null && (side ?: worthComparing)
    var lit by remember(key) { mutableStateOf<String?>(null) }
    var rings by remember { mutableStateOf(true) }
    var focus by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var redoing by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val zCur = remember(current) { ZoomState() }
    val zCmp = remember(compare) { ZoomState() }
    val onPhoto: (String) -> List<AnatomyLog.Finding> = { n -> live.filter { it.pin?.photo == n }.sortedBy { it.n ?: 99 } }

    val stage: @Composable (Modifier) -> Unit = { m ->
        Column(m, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // The stage's own controls.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (photos.size >= 2) {
                    Pill("Single", !sideBySide) { side = false }
                    Pill("Side by side", sideBySide) { side = true }
                }
                Spacer(Modifier.weight(1f))
                if (current != null) {
                    StageButton(if (rings) Icons.Default.Visibility else Icons.Default.VisibilityOff, if (rings) "Hide circles" else "Show circles") { rings = !rings }
                    StageButton(Icons.Default.AutoFixHigh, if (redoing) "Placing…" else "Redo circles", enabled = !redoing) {
                        redoing = true
                        scope.launch {
                            val moved = PhotoPlacement.redo(context, current, ResponseSettings.model.value.id)
                            note = if (moved == null) "Couldn't redo the circles: ${PhotoPlacement.problem}" else if (moved == 0) "Sarah kept the circles where they were." else "Sarah moved $moved circle${if (moved == 1) "" else "s"}."
                            redoing = false
                        }
                    }
                    StageButton(Icons.Default.Fullscreen, "Full screen") { focus = true }
                }
            }
            note?.let { Text(it, color = MonitorColors.label, fontSize = 13.sp, modifier = Modifier.clickable { note = null }) }
            if (current == null) Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(10.dp)).background(MonitorColors.panel), contentAlignment = Alignment.Center) {
                Text(
                    if (mine.isEmpty()) "Nothing on file for ${region.label.lowercase()} yet. Add a photo of it (or tell Sarah about it) and its baseline starts here."
                    else "No photo for this region yet; its findings came from the chat. Add a photo to see them circled.",
                    color = MonitorColors.label, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(20.dp)
                )
            } else Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (sideBySide && compare != null) Column(Modifier.weight(1f).fillMaxHeight()) {
                    PhotoCaption(if (compare == photos.first()) "Baseline" else "Earlier", compare, live, photos, onStep = { d ->
                        val others = photos.filter { it != current }
                        compareChosen = others[((others.indexOf(compare) + d) % others.size + others.size) % others.size]
                    })
                    ZoomPhoto(compare, onPhoto(compare), rings, lit, zCmp, Modifier.fillMaxWidth().weight(1f))
                }
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    PhotoCaption(if (current == photos.last() && photos.size > 1) "Latest" else if (current == photos.first()) "Baseline" else "Photo", current, live, photos, null)
                    ZoomPhoto(current, onPhoto(current), rings, lit, zCur, Modifier.fillMaxWidth().weight(1f))
                }
            }
            if (photos.size > 1) LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(photos, key = { it }) { n ->
                    // Two photos the same day are told apart by their time.
                    val sameDayToo = photos.count { o -> sameDay(photoDate(o, live), photoDate(n, live)) } > 1
                    Thumb(n, live, n == current, n == compare && sideBySide, sameDayToo) { chosen = n; lit = null }
                }
            }
        }
    }

    val navigator: @Composable (Modifier, Boolean) -> Unit = { m, scrolls ->
        Column((if (scrolls) m.verticalScroll(rememberScrollState()) else m), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(region.label, color = MonitorColors.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(
                if (mine.isEmpty()) "No baseline yet." else "${mine.size} finding${if (mine.size == 1) "" else "s"} since ${dayOf(AnatomyLog.seen(mine.first()))}" +
                    if (photos.isNotEmpty()) " · ${photos.size} photo${if (photos.size == 1) "" else "s"}" else "",
                color = MonitorColors.label, fontSize = 13.sp
            )
            val here = current?.let(onPhoto).orEmpty()
            // 0.64: Sarah reads the findings here out loud (name and what it is, in number order).
            if (mine.isNotEmpty()) ReadAloud("the findings in ${region.label}", { (here + mine.filter { it !in here }.asReversed()).flatMap { FindingSpeech.parts(it, full = false) } })
            if (here.isNotEmpty()) {
                SectionTitle("On this photo")
                here.forEach { f -> FindingRow(f, lit == f.id, { lit = if (lit == f.id) null else f.id }, { deleting = f.id }, { editing = f.id }, { viewing = f.id }) }
            }
            val elsewhere = mine.filter { it !in here }.asReversed()
            if (elsewhere.isNotEmpty()) {
                SectionTitle(if (here.isEmpty()) "Findings" else "Elsewhere in this region")
                elsewhere.forEach { f ->
                    FindingRow(f, false, { f.pin?.photo?.let { chosen = it; lit = f.id } }, { deleting = f.id }, { editing = f.id }, { viewing = f.id })
                }
            }
        }
    }

    val data: @Composable (Modifier) -> Unit = { m ->
        FlowRow(m, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (current != null) PhotoPanel(current, captions[current], live, Modifier.widthIn(min = 280.dp, max = 520.dp))
            ChangesPanel(mine, Modifier.widthIn(min = 280.dp, max = 520.dp)) { viewing = it }
        }
    }

    if (wide) Row(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        navigator(Modifier.width(340.dp).fillMaxHeight().padding(end = 12.dp, bottom = 12.dp), true)
        Box(Modifier.width(1.dp).fillMaxHeight().background(MonitorColors.panelBorder))
        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(start = 12.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            stage(Modifier.fillMaxWidth().height(tall))
            data(Modifier.fillMaxWidth())
        }
    } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        stage(Modifier.fillMaxWidth().height(tall))
        navigator(Modifier.fillMaxWidth(), false)
        data(Modifier.fillMaxWidth())
    }

    if (focus && current != null) FocusView(photos, photos.indexOf(current), live) { focus = false }
    viewing?.let { id -> live.firstOrNull { it.id == id }?.let { f -> FindingView(f, live, { viewing = null }, { viewing = null; editing = f.id }) } ?: run { viewing = null } }
    editing?.let { id -> live.firstOrNull { it.id == id }?.let { f -> EditFinding(f) { editing = null } } ?: run { editing = null } }
    deleting?.let { id ->
        live.firstOrNull { it.id == id }?.let { f ->
            ConfirmDialog("Delete \"${f.label}\"?", "It comes off this region and its photo. The photo itself is kept.", "Delete", Danger, { deleting = null }) { AnatomyLog.remove(f.id); deleting = null }
        } ?: run { deleting = null }
    }
}

@Composable
private fun SectionTitle(t: String) = Text(t, color = ClimaxPink, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))

@Composable
private fun StageButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.heightIn(min = 38.dp).clip(RoundedCornerShape(19.dp)).background(MonitorColors.panel).border(1.dp, MonitorColors.panelBorder, RoundedCornerShape(19.dp))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(icon, contentDescription = label, tint = if (enabled) MonitorColors.text else MonitorColors.dim, modifier = Modifier.size(18.dp))
        Text(label, color = if (enabled) MonitorColors.text else MonitorColors.dim, fontSize = 13.sp, maxLines = 1)
    }
}

/** Over a photo: which it is and its date; on the compared side, arrows to step through the other photos. */
@Composable
private fun PhotoCaption(label: String, name: String, live: List<AnatomyLog.Finding>, photos: List<String>, onStep: ((Int) -> Unit)?) {
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("$label · ${dayOf(photoDate(name, live))}", color = MonitorColors.label, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1)
        if (onStep != null && photos.size > 2) {
            Icon(Icons.Default.ChevronLeft, contentDescription = "Compare with an earlier photo", tint = MonitorColors.label, modifier = Modifier.size(28.dp).clip(CircleShape).clickable { onStep(-1) })
            Icon(Icons.Default.ChevronRight, contentDescription = "Compare with a later photo", tint = MonitorColors.label, modifier = Modifier.size(28.dp).clip(CircleShape).clickable { onStep(1) })
        }
    }
}

@Composable
private fun Thumb(name: String, live: List<AnatomyLog.Finding>, main: Boolean, compared: Boolean, withTime: Boolean, onClick: () -> Unit) {
    val img = rememberPhoto(name, 200)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)).background(MonitorColors.panel)
                .border(if (main || compared) 2.dp else 1.dp, if (main) ClimaxPink else if (compared) MonitorColors.label else MonitorColors.panelBorder, RoundedCornerShape(8.dp))
                .clickable(onClick = onClick)
        ) { img?.let { androidx.compose.foundation.Image(it, contentDescription = "Photo from ${dayOf(photoDate(name, live))}", contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize()) } }
        Text(java.time.Instant.ofEpochMilli(photoDate(name, live)).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern(if (withTime) "MMM d, h:mm a" else "MMM d", java.util.Locale.US)),
            color = if (main) ClimaxPink else MonitorColors.label, fontSize = 13.sp)
    }
}

/** A finding in the navigator: number, what it is, a line of detail, its status pill, and Delete / Edit / View. */
@Composable
private fun FindingRow(f: AnatomyLog.Finding, selected: Boolean, onSelect: () -> Unit, onDelete: () -> Unit, onEdit: () -> Unit, onView: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (selected) ClimaxPink.copy(alpha = 0.10f) else MonitorColors.panel)
            .border(1.dp, if (selected) ClimaxPink.copy(alpha = 0.7f) else MonitorColors.panelBorder, RoundedCornerShape(12.dp))
            .clickable(onClick = onSelect).padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 6.dp)
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberBadge(f)
            Column(Modifier.weight(1f)) {
                Text(f.label, color = MonitorColors.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, lineHeight = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (f.detail.isNotBlank()) Text(AnatomyLog.youText(f.detail), color = MonitorColors.label, fontSize = 13.sp, lineHeight = 18.sp, maxLines = if (selected) 6 else 2, overflow = TextOverflow.Ellipsis)
            }
            StatusPill(f)
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(dayOf(AnatomyLog.seen(f)) + if (f.source == "photo") "" else if (f.source == "mark") " · note" else " · chat",
                color = MonitorColors.dim, fontSize = 13.sp, maxLines = 1, modifier = Modifier.weight(1f).padding(start = 28.dp))
            ActionIcon(Icons.Default.DeleteOutline, "Delete", Danger, onDelete)
            ActionIcon(Icons.Default.Edit, "Edit", EditTint, onEdit)
            ActionIcon(Icons.Default.OpenInFull, "View", ClimaxPink, onView)
        }
    }
}

@Composable
private fun ActionIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tint: Color, onClick: () -> Unit) {
    Box(
        Modifier.size(36.dp).clip(CircleShape).background(tint.copy(alpha = 0.12f)).border(1.dp, tint.copy(alpha = 0.45f), CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(18.dp)) }
}

@Composable
private fun Panel(title: String, modifier: Modifier, content: @Composable () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).background(MonitorColors.panel).border(1.dp, MonitorColors.panelBorder, RoundedCornerShape(12.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(title, color = ClimaxPink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        content()
    }
}

/** Under the photo: when it was taken (and Change date), the note sent with it, and a warning when it's a repeat. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhotoPanel(name: String, caption: SarahMemory.Line?, live: List<AnatomyLog.Finding>, modifier: Modifier) {
    val info by PhotoInfo.all.collectAsState()
    val i = info[name]
    var picking by remember { mutableStateOf(false) }
    Panel("This photo", modifier) {
        val taken = photoDate(name, live)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(whenOf(taken), color = MonitorColors.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(when (i?.src) { "photo" -> "Date from the photo itself"; "you" -> "Date set by you"; else -> "Dated when it was sent" }, color = MonitorColors.label, fontSize = 13.sp)
            }
            StageButton(Icons.Default.Event, "Change date") { picking = true }
        }
        val n = live.count { it.pin?.photo == name }
        Text("$n finding${if (n == 1) "" else "s"} circled", color = MonitorColors.label, fontSize = 13.sp)
        caption?.text?.takeIf { it.isNotBlank() }?.let { Text("Your note: $it", color = MonitorColors.text, fontSize = 13.sp, lineHeight = 18.sp) }
        PhotoInfo.lookalike(name)?.let { other ->
            Text("Looks like the same picture as the one from ${dayOf(photoDate(other, live))}.", color = MonitorColors.warn, fontSize = 13.sp)
        }
    }
    if (picking) PhotoDatePicker(photoDate(name, live), { picking = false }) {
        PhotoInfo.setTaken(name, PhotoInfo.onDay(PhotoInfo.taken(name) ?: photoDate(name, live), it, java.time.ZoneId.systemDefault())); picking = false
    }
}

/** Since the baseline: how many findings stand where, and what's new or changed (tap one for its write-up). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChangesPanel(mine: List<AnatomyLog.Finding>, modifier: Modifier, onView: (String) -> Unit) {
    Panel("Since the baseline", modifier) {
        if (mine.isEmpty()) { Text("Nothing on file yet.", color = MonitorColors.label, fontSize = 13.sp); return@Panel }
        Text("First documented ${dayOf(AnatomyLog.seen(mine.first()))} · last looked ${dayOf(AnatomyLog.seen(mine.last()))}", color = MonitorColors.label, fontSize = 13.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            AnatomyLog.Status.entries.forEach { s ->
                val n = mine.count { it.status == s }
                if (n > 0) Text("${s.label} $n", color = statusColor(s).let { if (s == AnatomyLog.Status.Baseline || s == AnatomyLog.Status.Unchanged) MonitorColors.text else it }, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(statusColor(s).copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 3.dp))
            }
            val watch = mine.count { it.concern }
            if (watch > 0) Text("Watch $watch", color = MonitorColors.warn, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(MonitorColors.warn.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 3.dp))
        }
        val moving = mine.filter { it.status in setOf(AnatomyLog.Status.New, AnatomyLog.Status.Changed, AnatomyLog.Status.Resolved) || it.concern }.asReversed()
        if (moving.isEmpty()) Text("No changes since the baseline.", color = MonitorColors.label, fontSize = 13.sp)
        moving.take(6).forEach { f ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onView(f.id) }.padding(vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(f.label, color = MonitorColors.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    StatusPill(f)
                }
                Text(AnatomyLog.youText(f.versus.ifBlank { f.detail }), color = MonitorColors.label, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ConfirmDialog(title: String, body: String, yes: String, tint: Color, onNo: () -> Unit, onYes: () -> Unit) {
    Dialog(onDismissRequest = onNo) {
        Column(
            Modifier.widthIn(max = 440.dp).clip(RoundedCornerShape(16.dp)).background(MonitorColors.panel).border(1.dp, tint.copy(alpha = 0.6f), RoundedCornerShape(16.dp)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(title, color = MonitorColors.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(body, color = MonitorColors.label, fontSize = 14.sp, lineHeight = 20.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                Text("Cancel", color = MonitorColors.label, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onNo).padding(horizontal = 14.dp, vertical = 10.dp))
                Text(yes, color = MonitorColors.background, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(tint).clickable(onClick = onYes).padding(horizontal = 16.dp, vertical = 10.dp))
            }
        }
    }
}

// ---------------------------------------------------------------- View: the full write-up ------------------------

/**
 * One finding in depth: the photo zoomed onto it, and Sarah's physician-level write-up (the exam, how it compares
 * with typical anatomy at the user's age, how it compares with the baseline), plus everything earlier in its region.
 */
@Composable
private fun FindingView(f: AnatomyLog.Finding, live: List<AnatomyLog.Finding>, onClose: () -> Unit, onEdit: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(MonitorColors.background).safeDrawingPadding()) {
            val wide = maxWidth > maxHeight && maxWidth >= 700.dp
            val photoH = maxHeight * 0.45f
            val photo: @Composable (Modifier) -> Unit = { m ->
                val p = f.pin
                if (p == null) Box(m.background(MonitorColors.panel), contentAlignment = Alignment.Center) { Text("This finding came from the chat; it isn't on a photo.", color = MonitorColors.label, fontSize = 14.sp, modifier = Modifier.padding(16.dp)) }
                else FocusedPhoto(p.photo, live.filter { it.pin?.photo == p.photo }, f, m)
            }
            val text: @Composable (Modifier) -> Unit = { m ->
                Column(m.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NumberBadge(f)
                        Text(f.label, color = MonitorColors.text, fontSize = 19.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        StatusPill(f)
                    }
                    Text("${AnatomyLog.region(f.region)?.label ?: f.region} · seen ${whenOf(AnatomyLog.seen(f))}", color = MonitorColors.label, fontSize = 13.sp)
                    Text(AnatomyLog.youText(f.detail), color = MonitorColors.text, fontSize = 15.sp, lineHeight = 21.sp)
                    if (f.exam.isBlank()) Text("Sarah hasn't written the full exam for this one yet.", color = MonitorColors.label, fontSize = 14.sp)
                    WriteUpSection("Exam", f.exam)
                    WriteUpSection("Compared with typical anatomy", f.typical)
                    WriteUpSection("Compared with your baseline", f.versus)
                    problem?.let { Text(it, color = MonitorColors.warn, fontSize = 13.sp) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ReadAloud("this write-up", { FindingSpeech.parts(f, full = true) })
                        val writingNow by AtlasReview.writing.collectAsState()
                        val drafting = busy || f.id in writingNow
                        if (f.pin != null) Pill(if (drafting) "Sarah's writing…" else if (f.exam.isBlank()) "Have Sarah write it up" else "Rewrite", !drafting) {
                            if (!drafting) { busy = true; problem = null; scope.launch { if (AnatomyExam.writeUp(context, f, ResponseSettings.model.value.id) == null) problem = "Couldn't write it up: ${AnatomyExam.problem}"; busy = false } }
                        }
                        Pill("Edit", false, EditTint, onEdit)
                    }
                    val earlier = live.filter { it.region == f.region && it.id != f.id }.sortedByDescending(AnatomyLog::seen)
                    if (earlier.isNotEmpty()) {
                        SectionTitle("Also on file for this region")
                        earlier.take(12).forEach { e ->
                            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(dayOf(AnatomyLog.seen(e)), color = MonitorColors.dim, fontSize = 13.sp, modifier = Modifier.width(112.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(e.label, color = MonitorColors.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                    Text(AnatomyLog.youText(e.detail), color = MonitorColors.label, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                StatusPill(e)
                            }
                        }
                    }
                }
            }
            if (wide) Row(Modifier.fillMaxSize()) {
                photo(Modifier.weight(1f).fillMaxHeight())
                text(Modifier.width(460.dp).fillMaxHeight().background(MonitorColors.panel))
            } else Column(Modifier.fillMaxSize()) {
                photo(Modifier.fillMaxWidth().height(photoH))
                text(Modifier.fillMaxWidth().weight(1f).background(MonitorColors.panel))
            }
            Box(Modifier.padding(8.dp).size(48.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White, modifier = Modifier.size(24.dp))
            }
        }
    }
}

@Composable
private fun WriteUpSection(title: String, body: String) {
    if (body.isBlank()) return
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, color = ClimaxPink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Text(AnatomyLog.youText(body), color = MonitorColors.text, fontSize = 15.sp, lineHeight = 22.sp)
    }
}

/** A photo opened zoomed onto one finding (its ring emphasized), free to zoom and pan from there. */
@Composable
private fun FocusedPhoto(name: String, onPhoto: List<AnatomyLog.Finding>, f: AnatomyLog.Finding, modifier: Modifier) {
    val load = loadPhoto(name, 2000)
    val z = remember(f.id) { ZoomState() }
    var aimed by remember(f.id) { mutableStateOf(false) }
    BoxWithConstraints(modifier.clipToBounds().background(Color.Black), contentAlignment = Alignment.Center) {
        val img = load.img
        val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
        if (img != null && !aimed && w > 0 && h > 0) {
            f.pin?.let { p ->
                val s = minOf(w / img.width, h / img.height)
                val px = (w - img.width * s) / 2 + p.x * img.width * s; val py = (h - img.height * s) / 2 + p.y * img.height * s
                val reach = maxOf(p.r, p.ry ?: p.r) * minOf(img.width, img.height) * s * 2
                val k = (0.42f * minOf(w, h) / reach.coerceAtLeast(1f)).coerceIn(1f, 4f)
                z.scale = k; z.dx = -(px - w / 2) * k; z.dy = -(py - h / 2) * k
            }
            aimed = true
        }
        if (img != null) AnnotatedImage(img, onPhoto, lit = f.id, modifier = Modifier.fillMaxSize().zoomable(z).graphicsLayer(scaleX = z.scale, scaleY = z.scale, translationX = z.dx, translationY = z.dy))
        else Text(if (load.done) "Photo not on this phone or your PC" else "Loading the photo…", color = MonitorColors.dim, fontSize = 13.sp)
    }
}

// ---------------------------------------------------------------- Edit -------------------------------------------

/** His corrections: what it is, the detail, how it stands, where it's filed, and where its circle sits (tap the photo). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditFinding(f: AnatomyLog.Finding, onClose: () -> Unit) {
    var label by remember { mutableStateOf(f.label) }
    var detail by remember { mutableStateOf(AnatomyLog.youText(f.detail)) }
    var status by remember { mutableStateOf(f.status) }
    var concern by remember { mutableStateOf(f.concern) }
    var region by remember { mutableStateOf(f.region) }
    var pin by remember { mutableStateOf(f.pin) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.padding(12.dp).widthIn(max = 1000.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MonitorColors.panel).border(1.dp, EditTint.copy(alpha = 0.6f), RoundedCornerShape(16.dp))) {
            val wide = maxWidth >= 760.dp
            val fields: @Composable (Modifier) -> Unit = { m ->
                Column(m.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Edit finding", color = MonitorColors.text, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Text("Cancel", color = MonitorColors.label, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClose).padding(horizontal = 14.dp, vertical = 10.dp))
                        Text("Save", color = MonitorColors.background, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(ClimaxPink).clickable {
                            AnatomyLog.edit(f.id) { it.copy(label = label.trim().ifBlank { it.label }, detail = detail.trim(), status = status, concern = concern, region = region, pin = pin) }
                            onClose()
                        }.padding(horizontal = 18.dp, vertical = 10.dp))
                    }
                    EditField("What it is", label, 1) { label = it.take(60) }
                    EditField("Detail", detail, 5) { detail = it.take(400) }
                    Text("How it stands", color = MonitorColors.label, fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        AnatomyLog.Status.entries.forEach { s -> Pill(s.label, status == s, statusColor(s).let { if (it == MonitorColors.label) ClimaxPink else it }) { status = s } }
                        Pill("Worth watching", concern, MonitorColors.warn) { concern = !concern }
                    }
                    // Its own exam first.
                    AnatomyLog.Scope.entries.sortedBy { if (it == AnatomyLog.region(f.region)?.scope) 0 else 1 }.forEach { sc ->
                        Text("Filed under: ${sc.label}", color = MonitorColors.label, fontSize = 13.sp)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            AnatomyLog.REGIONS.filter { it.scope == sc }.forEach { r -> Pill(r.label, region == r.key) { region = r.key } }
                        }
                    }
                }
            }
            val place: @Composable (Modifier) -> Unit = { m -> pin?.let { p -> PlaceCircle(p, m) { pin = it } } }
            if (wide && pin != null) Row(Modifier.fillMaxWidth().heightIn(max = 720.dp)) {
                place(Modifier.weight(1f).padding(12.dp))
                fields(Modifier.width(400.dp))
            } else Column(Modifier.fillMaxWidth().heightIn(max = 760.dp).verticalScroll(rememberScrollState())) {
                place(Modifier.fillMaxWidth().padding(12.dp))
                fields(Modifier.fillMaxWidth().heightIn(max = 2000.dp))
            }
        }
    }
}

@Composable
private fun EditField(title: String, value: String, lines: Int, onChange: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, color = MonitorColors.label, fontSize = 13.sp)
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(MonitorColors.background).border(1.dp, MonitorColors.panelBorder, RoundedCornerShape(10.dp)).padding(12.dp)) {
            BasicTextField(value, onChange, Modifier.fillMaxWidth(), textStyle = TextStyle(color = MonitorColors.text, fontSize = 15.sp, lineHeight = 21.sp), cursorBrush = SolidColor(ClimaxPink), maxLines = lines, singleLine = lines == 1)
        }
    }
}

/** Where the circle sits: tap the photo to move it there; the slider sizes it. */
@Composable
private fun PlaceCircle(p: AnatomyLog.Pin, modifier: Modifier, onChange: (AnatomyLog.Pin) -> Unit) {
    val load = loadPhoto(p.photo, 1600)
    val img = load.img
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Tap the photo where it is. The slider sizes the circle.", color = MonitorColors.label, fontSize = 13.sp)
        if (img == null) { Text(if (load.done) "Photo not on this phone or your PC" else "Loading the photo…", color = MonitorColors.dim, fontSize = 13.sp); return@Column }
        val ratio = img.width.toFloat() / img.height
        BoxWithConstraints(Modifier.fillMaxWidth().heightIn(max = 560.dp).let { if (ratio > 0) it.then(Modifier.aspectRatioSafe(ratio)) else it }) {
            val shown = AnatomyLog.Finding("edit", 0L, "skin", "", "", AnatomyLog.Status.Baseline, pin = p, n = null)
            val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
            AnnotatedImage(img, listOf(shown), lit = "edit", numbers = false, modifier = Modifier.fillMaxSize().pointerInput(p) {
                detectTapGestures { at ->
                    val s = minOf(w / img.width, h / img.height)
                    val ox = (w - img.width * s) / 2; val oy = (h - img.height * s) / 2
                    val x = ((at.x - ox) / (img.width * s)).coerceIn(0f, 1f); val y = ((at.y - oy) / (img.height * s)).coerceIn(0f, 1f)
                    onChange(p.copy(x = x, y = y))
                }
            })
        }
        val ry = p.ry ?: p.r
        Slider(
            value = p.r, onValueChange = { v -> onChange(p.copy(r = v, ry = ry * (v / p.r.coerceAtLeast(0.001f)))) }, valueRange = 0.02f..0.45f,
            colors = SliderDefaults.colors(thumbColor = ClimaxPink, activeTrackColor = ClimaxPink)
        )
    }
}

/** aspectRatio that never throws on a bad value. */
private fun Modifier.aspectRatioSafe(r: Float): Modifier = if (r.isFinite() && r > 0f) this.then(Modifier.aspectRatio(r)) else this

// ---------------------------------------------------------------- Focus view -------------------------------------

/**
 * Full screen: the photo as large as it goes, its circles, and a callout bubble per finding with an arrow to its
 * ring, placed by [CalloutLayout] off the circled anatomy (in the dark margin when there is one). Zoom and pan as
 * anywhere; the bubbles follow. Tap a bubble for its detail. Buttons hide the bubbles or the circles.
 */
@Composable
private fun FocusView(photos: List<String>, start: Int, live: List<AnatomyLog.Finding>, onClose: () -> Unit) {
    var index by remember { mutableStateOf(start.coerceIn(0, photos.size - 1)) }
    val name = photos[index]
    var bubbles by remember { mutableStateOf(true) }
    var rings by remember { mutableStateOf(true) }
    var open by remember(name) { mutableStateOf<String?>(null) }
    var viewing by remember { mutableStateOf<String?>(null) }
    val z = remember(name) { ZoomState() }
    val findings = remember(live, name) { live.filter { it.pin?.photo == name }.sortedBy { it.n ?: 99 } }
    val load = loadPhoto(name, 2400)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
            val img = load.img
            val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
            if (img != null) AnnotatedImage(img, findings, show = rings, lit = open,
                modifier = Modifier.fillMaxSize().zoomable(z) { open = null }.graphicsLayer(scaleX = z.scale, scaleY = z.scale, translationX = z.dx, translationY = z.dy))
            else Text(if (load.done) "Photo not on this phone or your PC" else "Loading the photo…", color = MonitorColors.dim, fontSize = 14.sp, modifier = Modifier.align(Alignment.Center))
            if (img != null && bubbles && findings.isNotEmpty()) {
                val s = minOf(w / img.width, h / img.height)
                val ox = (w - img.width * s) / 2; val oy = (h - img.height * s) / 2
                fun sx(x: Float) = w / 2 + (x - w / 2) * z.scale + z.dx
                fun sy(y: Float) = h / 2 + (y - h / 2) * z.scale + z.dy
                val shown = findings.filter { it.pin != null }.map { f ->
                    val p = f.pin!!
                    val short = minOf(img.width, img.height) * s * z.scale
                    f to CalloutLayout.Ring(sx(ox + p.x * img.width * s), sy(oy + p.y * img.height * s), (p.r * short).coerceAtLeast(10f), ((p.ry ?: p.r) * short).coerceAtLeast(10f))
                }.filter { (_, r) -> r.x in 0f..w && r.y in 0f..h }
                val bw = with(density) { 230.dp.toPx() }
                val inner = with(density) { (230 - 48).dp.toPx() }.toInt()
                val sizes = shown.map { (f, _) ->
                    val lab = measurer.measure(f.label, TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, lineHeight = 18.sp), maxLines = 2, constraints = Constraints(maxWidth = inner))
                    val det = if (open == f.id && f.detail.isNotBlank()) measurer.measure(AnatomyLog.youText(f.detail), TextStyle(fontSize = 13.sp, lineHeight = 18.sp), maxLines = 6, constraints = Constraints(maxWidth = inner)).size.height else 0
                    bw to (lab.size.height + det + with(density) { 46.dp.toPx() })
                }
                val image = CalloutLayout.Box(sx(ox), sy(oy), sx(ox + img.width * s), sy(oy + img.height * s))
                val spots = CalloutLayout.layout(w, h, shown.map { it.second }, sizes, image, with(density) { 10.dp.toPx() })
                Canvas(Modifier.fillMaxSize()) {
                    shown.forEachIndexed { i, (f, r) ->
                        val (l, t) = spots[i]; val (bW, bH) = sizes[i]
                        val box = CalloutLayout.Box(l, t, l + bW, t + bH)
                        val (ex, ey) = CalloutLayout.edgePoint(r, box.cx, box.cy)
                        val (fx, fy) = CalloutLayout.bubbleEdge(box, ex, ey)
                        val c = findingColor(f)
                        drawLine(Color.Black.copy(alpha = 0.55f), Offset(fx, fy), Offset(ex, ey), strokeWidth = 4.dp.toPx())
                        drawLine(c, Offset(fx, fy), Offset(ex, ey), strokeWidth = 1.6.dp.toPx())
                        // The arrowhead at the ring.
                        val ang = kotlin.math.atan2(ey - fy, ex - fx); val hl = 9.dp.toPx()
                        val path = Path().apply {
                            moveTo(ex, ey)
                            lineTo(ex - hl * kotlin.math.cos(ang - 0.45f), ey - hl * kotlin.math.sin(ang - 0.45f))
                            lineTo(ex - hl * kotlin.math.cos(ang + 0.45f), ey - hl * kotlin.math.sin(ang + 0.45f))
                            close()
                        }
                        drawPath(path, c)
                    }
                }
                shown.forEachIndexed { i, (f, _) ->
                    val (l, t) = spots[i]
                    Column(
                        Modifier.offset { IntOffset(l.roundToInt(), t.roundToInt()) }.width(230.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xD9081018))
                            .border(1.dp, findingColor(f).copy(alpha = 0.7f), RoundedCornerShape(10.dp)).clickable { open = if (open == f.id) null else f.id }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            NumberBadge(f)
                            Text(f.label, color = MonitorColors.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (open == f.id && f.detail.isNotBlank()) Text(AnatomyLog.youText(f.detail), color = MonitorColors.label, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 6, modifier = Modifier.padding(start = 28.dp))
                        Row(Modifier.padding(start = 28.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusPill(f)
                            if (open == f.id) Text("Full write-up", color = ClimaxPink, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { viewing = f.id })
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().safeDrawingPadding().padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FocusButton(Icons.Default.Close, "Close", onClick = onClose)
                Spacer(Modifier.weight(1f))
                if (photos.size > 1) {
                    FocusButton(Icons.Default.ChevronLeft, "Earlier photo") { index = (index - 1 + photos.size) % photos.size }
                    Text("${dayOf(photoDate(name, live))} · ${index + 1} of ${photos.size}", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 5.dp))
                    FocusButton(Icons.Default.ChevronRight, "Later photo") { index = (index + 1) % photos.size }
                }
                if (findings.isNotEmpty()) ReadAloudRound { findings.flatMap { FindingSpeech.parts(it, full = false) } }
                FocusButton(if (bubbles) Icons.Default.ChatBubbleOutline else Icons.Default.ChatBubbleOutline, if (bubbles) "Hide the labels" else "Show the labels", on = bubbles) { bubbles = !bubbles }
                FocusButton(if (rings) Icons.Default.Visibility else Icons.Default.VisibilityOff, if (rings) "Hide the circles" else "Show the circles", on = rings) { rings = !rings }
            }
        }
    }
    viewing?.let { id -> live.firstOrNull { it.id == id }?.let { f -> FindingView(f, live, { viewing = null }, { viewing = null }) } }
}

@Composable
private fun FocusButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, on: Boolean = true, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).background(Color.Black.copy(alpha = if (on) 0.55f else 0.3f)).border(1.dp, Color.White.copy(alpha = if (on) 0.3f else 0.1f), CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = label, tint = if (on) Color.White else Color.White.copy(alpha = 0.5f), modifier = Modifier.size(24.dp))
    }
}


// ---------------------------------------------------------------- Read aloud (0.64) ---------------------------

/**
 * What Sarah reads for a finding, one piece per paragraph (her HD voice takes about 4,000 characters a line): its
 * number and name, what it is and where it stands, and with [full] her whole write-up. Pure; tested.
 */
internal object FindingSpeech {
    fun parts(f: AnatomyLog.Finding, full: Boolean): List<String> {
        val head = (f.n?.let { "Number $it. " } ?: "") + f.label.trim().trimEnd('.') + ". " +
            AnatomyLog.youText(f.detail).trim().let { if (it.isBlank()) "" else it.trimEnd('.') + ". " } +
            "Status: ${f.status.label.lowercase()}." + if (f.concern) " Worth showing a clinician." else ""
        if (!full) return listOf(head.trim())
        return listOf(head.trim()) + listOf("The exam" to f.exam, "Compared with typical anatomy" to f.typical, "Compared with your baseline" to f.versus)
            .filter { it.second.isNotBlank() }
            .flatMap { (t, b) -> chunks("$t. " + AnatomyLog.youText(b).trim()) }
    }

    /** Splits a long paragraph at sentence ends so no piece passes [MAX] characters. */
    fun chunks(text: String, max: Int = MAX): List<String> {
        if (text.length <= max) return listOf(text)
        val out = mutableListOf<String>(); val cur = StringBuilder()
        text.split(Regex("(?<=[.!?])\\s+")).forEach { s ->
            if (cur.isNotEmpty() && cur.length + s.length + 1 > max) { out += cur.toString(); cur.clear() }
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(s.take(max))
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }

    const val MAX = 3_500
}

/** One reading at a time, app-wide: a second tap (or another speaker button) stops it. */
private object Reader {
    val job = mutableStateOf<kotlinx.coroutines.Job?>(null)
    val owner = mutableStateOf<String?>(null)
    fun stop() { job.value?.cancel(); job.value = null; owner.value = null; com.pulsepointlabs.sarahmonitor.core.MonitorHub.audio.hush() }
    fun read(scope: kotlinx.coroutines.CoroutineScope, key: String, parts: List<String>, onProblem: (String) -> Unit) {
        stop()
        owner.value = key
        job.value = scope.launch {
            try {
                for (p in parts) com.pulsepointlabs.sarahmonitor.core.MonitorHub.audio.say(p, urgent = true)?.let { onProblem(it); return@launch }
            } finally { if (owner.value == key) { owner.value = null; job.value = null } }
        }
    }
}

@Composable
private fun rememberReader(key: String, parts: () -> List<String>): Pair<Boolean, () -> Unit> {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val reading = Reader.owner.value == key
    androidx.compose.runtime.DisposableEffect(key) { onDispose { if (Reader.owner.value == key) Reader.stop() } }
    return reading to {
        if (reading) Reader.stop()
        else Reader.read(scope, key, parts()) { why -> android.widget.Toast.makeText(context, "Sarah can't read it right now: $why", android.widget.Toast.LENGTH_LONG).show() }
    }
}

/** "Read aloud" with a speaker; "Stop reading" while she reads. */
@Composable
private fun ReadAloud(what: String, parts: () -> List<String>) {
    val (reading, toggle) = rememberReader(what, parts)
    Row(
        Modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(18.dp)).background(if (reading) ClimaxPink else ClimaxPink.copy(alpha = 0.08f))
            .border(1.dp, ClimaxPink.copy(alpha = if (reading) 1f else 0.6f), RoundedCornerShape(18.dp))
            .clickable(onClick = toggle).padding(horizontal = 12.dp)
            .semantics { contentDescription = if (reading) "Stop reading" else "Read $what aloud" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(if (reading) Icons.Default.Stop else Icons.Default.VolumeUp, contentDescription = null, tint = if (reading) MonitorColors.background else ClimaxPink, modifier = Modifier.size(20.dp))
        Text(if (reading) "Stop reading" else "Read aloud", color = if (reading) MonitorColors.background else ClimaxPink, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** The same, as a round button on the full-screen photo. */
@Composable
private fun ReadAloudRound(parts: () -> List<String>) {
    val (reading, toggle) = rememberReader("this photo", parts)
    FocusButton(if (reading) Icons.Default.Stop else Icons.Default.VolumeUp, if (reading) "Stop reading" else "Read these findings aloud", on = true, onClick = toggle)
}
