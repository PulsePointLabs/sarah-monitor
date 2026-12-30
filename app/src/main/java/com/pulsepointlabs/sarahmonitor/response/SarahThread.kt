package com.pulsepointlabs.sarahmonitor.response

import android.content.Context
import android.graphics.Bitmap
import com.pulsepointlabs.sarahmonitor.core.MonitorHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * The one conversation between Ben and Sarah (0.47.0), whichever way it happens: typed in the chat, a photo from the
 * top bar, or said out loud hands-free. Everything lands in [SarahMemory], so the chat shows all of it in order.
 *
 * Typed messages go through the same steps as spoken ones: a settings change ("hide the overlays") is done right
 * away, anything else gets her reply. Photos (up to [MAX_PHOTOS] a message) go to her with what he wrote; for a few
 * minutes afterwards she sees them again with each message, so a follow-up about them works.
 */
object SarahThread {
    /** Photos she looks at in one pass (one reply). More than this go to her in batches, one after another (0.67). */
    const val MAX_PHOTOS = 6
    /** Photos he can pick for one send; she works through them [MAX_PHOTOS] at a time. */
    const val MAX_DRAFT = 60

    /** The photo picker's own limit, kept within [MAX_DRAFT]. */
    fun pickLimit(): Int {
        val system = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 33 || (android.os.Build.VERSION.SDK_INT >= 30 && android.os.ext.SdkExtensions.getExtensionVersion(android.os.Build.VERSION_CODES.R) >= 2))
                android.provider.MediaStore.getPickImagesMaxLimit() else MAX_DRAFT
        }.getOrDefault(MAX_DRAFT)
        return minOf(MAX_DRAFT, system).coerceAtLeast(2)
    }

    /** The count under the photos waiting to go. Pure; unit-tested. */
    fun trayCount(n: Int): String = if (n == 1) "1 photo" else "$n photos"

    /** Said under the photos when there are more than one pass's worth. Pure; unit-tested. */
    fun batchHint(n: Int): String? {
        if (n <= MAX_PHOTOS) return null
        val passes = (n + MAX_PHOTOS - 1) / MAX_PHOTOS
        return "Sarah will go through these $MAX_PHOTOS at a time ($passes batches) after you send. Keep using the app; she'll keep going."
    }

    /**
     * How [n] photos are split for her, with the note each batch carries: his words with the first, and with each later
     * one which photos of the set they are (so she files them with the same note in mind). Pure; unit-tested.
     */
    fun batches(said: String, n: Int): List<Pair<IntRange, String>> {
        if (n <= MAX_PHOTOS) return listOf(0 until n to said)
        val ranges = (0 until n).chunked(MAX_PHOTOS).map { it.first()..it.last() }
        return ranges.mapIndexed { i, r ->
            val part = "Photos ${r.first + 1}–${r.last + 1} of $n"
            r to when {
                i == 0 && said.isBlank() -> "$part (more coming in batches)."
                i == 0 -> "$said ($part; more coming in batches.)"
                said.isBlank() -> "$part, same set."
                else -> "$part, same set: $said"
            }
        }
    }

    /** Runs the later batches of a big send so they keep going when the photo window or chat closes. */
    private val work = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
    /** How long after sending photos she still sees them with his messages. */
    private const val REVISIT_MS = 30 * 60_000L
    /** ...and for how many lines of conversation after them. */
    private const val REVISIT_LINES = 8
    private const val REVISIT_MAX = 4

    /** The chat is showing (full screen over the app). */
    val open = MutableStateFlow(false)

    /** Which of the chat's pages is showing (0.51: the thread, photos, her notebook, head to toe). */
    val page = MutableStateFlow(ChatPage.Thread)

    private val _busy = MutableStateFlow(false)
    /** She's working on a reply to something typed or sent here. */
    val busy: StateFlow<Boolean> = _busy

    private val _failed = MutableStateFlow<Failed?>(null)
    /** His last message didn't get an answer: which one and why (shown under it with Retry). */
    val failed: StateFlow<Failed?> = _failed

    data class Failed(val t: Long, val why: String)

    private val _readAloud = MutableStateFlow(true)
    /** Her replies in the chat are also said out loud (never over a call or voice chat). */
    val readAloud: StateFlow<Boolean> = _readAloud

    private val _lastSeen = MutableStateFlow(Long.MAX_VALUE)
    /** When he last had the chat open: her lines after this are new to him. */
    val lastSeen: StateFlow<Long> = _lastSeen

    /** The earlier message he picked to reply to (shown above the message box until he sends or cancels). */
    val replyingTo = MutableStateFlow<SarahMemory.Line?>(null)

    private var prefs: android.content.SharedPreferences? = null

    fun load(c: Context) {
        if (prefs != null) return
        val p = c.applicationContext.getSharedPreferences("sarahmonitor_sarah_chat", Context.MODE_PRIVATE)
        prefs = p
        // Photos sent before 0.47.0 were saved without being tied to their message: put them back in the thread.
        val kept = SarahPhotos.dir(c).list()?.toList().orEmpty()
        SarahMemory.rewrite { retro(it, kept) }
        _readAloud.value = p.getBoolean("read_aloud", true)
        // First run: nothing before now counts as new.
        _lastSeen.value = p.getLong("last_seen", 0L).takeIf { it > 0 } ?: System.currentTimeMillis().also { p.edit().putLong("last_seen", it).apply() }
    }

    fun setReadAloud(on: Boolean) { _readAloud.value = on; prefs?.edit()?.putBoolean("read_aloud", on)?.apply() }

    fun markSeen() {
        val now = System.currentTimeMillis()
        _lastSeen.value = now
        prefs?.edit()?.putLong("last_seen", now)?.apply()
    }

    fun show() { open.value = true }

    /**
     * Sends what he typed and/or [photos] (already in app storage). His message shows in the chat straight away;
     * her reply follows. False if there was nothing to send.
     */
    suspend fun send(c: Context, text: String, photos: List<File> = emptyList(), kind: SarahPhotos.Kind = SarahPhotos.Kind.General, replyTo: Long? = null): Boolean {
        val said = text.trim()
        if (said.isEmpty() && photos.isEmpty()) return false
        val now = System.currentTimeMillis()
        if (photos.isEmpty()) {
            // Typed settings commands work just like spoken ones.
            if (com.pulsepointlabs.sarahmonitor.session.VoiceCommand.undoes(said)) {
                com.pulsepointlabs.sarahmonitor.core.SarahControls.undoRecent(c)?.let { back ->
                    SarahMemory.add("ben", said, "Setting", now, via = "chat")
                    finish("Put it back. $back.", spoken = true)
                    return true
                }
            }
            val o = com.pulsepointlabs.sarahmonitor.core.SarahControls.handle(c, said)
            if (o != null) {
                if (o.restartMic) MonitorHub.handsFree.restart()
                // 0.78.2: a setting inside a longer message: changed, and she answers the rest (it used to stop here).
                if (!com.pulsepointlabs.sarahmonitor.core.SarahControls.moreThanASetting(said)) {
                    SarahMemory.add("ben", said, "Setting", now, via = "chat")
                    finish(o.say, spoken = true)
                    return true
                }
                SarahMemory.add("ben", said, "Chat", now, via = "chat", replyTo = replyTo)
                SarahMemory.add("sarah", o.say)
                // The setting's said while she thinks about the rest (not before it: that held her reply up).
                work.launch { MonitorHub.audio.say(o.say, urgent = true) }
                answer(c, now)
                return true
            }
            com.pulsepointlabs.sarahmonitor.core.SarahControls.forgetUndo()
        }
        val names = photos.map { it.name }
        val tag = if (photos.isEmpty()) "Chat" else if (kind == SarahPhotos.Kind.Anatomical) "Anatomical photo" else "Photo"
        // 0.67: more than one pass's worth: she goes through them in batches, each its own message and reply, one
        // after another, carried on outside the photo window so closing it doesn't stop her.
        if (photos.size > MAX_PHOTOS) {
            if (MonitorHub.session.value != null) {
                val line = "Sent Sarah ${photos.size} photos (${kind.label.lowercase()})" + if (said.isNotEmpty()) ": $said" else ""
                MonitorHub.markEvent(now, setOf("event"), line,
                    extra = "photo" to org.json.JSONObject().put("files", org.json.JSONArray(names)).put("file", names.first()).put("kind", kind.key), banner = false)
            }
            val app = c.applicationContext
            val plan = batches(said, photos.size)
            work.launch {
                plan.forEachIndexed { i, (range, note) ->
                    val t = now + i
                    SarahMemory.add("ben", note, tag, t, photos = names.slice(range), via = "chat", replyTo = if (i == 0) replyTo else null)
                    // One batch going wrong doesn't stop the rest.
                    runCatching { answer(app, t) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; markFailed(t, it.message) }
                }
            }
            return true
        }
        SarahMemory.add("ben", said, tag, now, photos = names, via = "chat", replyTo = replyTo)
        // Photos sent during a recording are part of that session's record too.
        if (photos.isNotEmpty() && MonitorHub.session.value != null) {
            val line = "Sent Sarah ${if (photos.size == 1) "a photo" else "${photos.size} photos"} (${kind.label.lowercase()})" + if (said.isNotEmpty()) ": $said" else ""
            MonitorHub.markEvent(now, setOf("event"), line,
                extra = "photo" to org.json.JSONObject().put("files", org.json.JSONArray(names)).put("file", names.first()).put("kind", kind.key), banner = false)
        }
        answer(c, now)
        return true
    }

    /** His line at [t] went unanswered: shown under it in plain words, with Retry. Quiet on purpose isn't a failure. */
    fun markFailed(t: Long, problem: String?) {
        val why = SarahChat.noReplyReason(problem) ?: return
        _failed.value = Failed(t, why)
    }

    /** Asks her again for his last unanswered message. */
    suspend fun retry(c: Context) {
        val f = _failed.value ?: return
        _failed.value = null
        answer(c, f.t)
    }

    /** Her reply to his line at [t] (already in memory). */
    private suspend fun answer(c: Context, t: Long) {
        val line = SarahMemory.all().lastOrNull { it.who == "ben" && it.t == t } ?: return
        _busy.value = true
        thinking++
        try {
            val kind = if (line.tag?.contains("Anatomical") == true) "anatomical" else "general"
            val all = SarahMemory.all()
            // The message he's replying to, and the photos that go with it (if any) so she can see them again.
            val quoted = line.replyTo?.let { r -> all.lastOrNull { it.t == r } }
            val reply = if (line.photos.isNotEmpty()) {
                // 0.63: each with its ruler grid, so her circles land on what they name.
                val prepared = PhotoPlacement.prepare(c, line.photos)
                val jpegs = prepared.map { it.jpeg }
                if (jpegs.isEmpty()) { _failed.value = Failed(t, "the photos couldn't be opened"); return }
                SarahChat.replyWithPhotos(jpegs, kind, line.text, replyingTo = quoted, names = line.photos, sentAt = line.t, file = AtlasGallery.filesFindings(line.photos, PhotoInfo.all.value), prepared = prepared.takeIf { it.size == line.photos.size }, context = c, onBody = {
                    // 0.51: a picture of his body sent as "general" is filed as anatomical.
                    if (kind != "anatomical") SarahMemory.rewrite { all -> all.map { if (it.t == t && it.who == "ben") it.copy(tag = "Anatomical photo") else it } }
                })
            } else {
                val earlier = (if (quoted != null) photosOf(quoted, all) else null) ?: photosToRevisit(all.filter { it.t <= t }, t)
                if (earlier != null) {
                    val jpegs = jpegs(c, earlier.photos.takeLast(REVISIT_MAX), 1024)
                    if (jpegs.isNotEmpty()) SarahChat.replyWithPhotos(jpegs, if (earlier.tag?.contains("Anatomical") == true) "anatomical" else "general", line.text, earlierAt = earlier.t, replyingTo = quoted, names = earlier.photos.takeLast(REVISIT_MAX).takeIf { it.size == jpegs.size } ?: emptyList())
                    else SarahChat.reply(line.text, "chat", null, null, quoted)
                } else SarahChat.reply(line.text, "chat", null, null, quoted)
            }
            // 0.53: he sent more while she was thinking (the rest of a thought, or a paste right behind "here's what I
            // wrote"): her reply to that one covers both, so this one is dropped instead of answering half of it.
            // 0.79.1: never for photos: a message typed while she was mid-way through a big set threw away her later
            // batches, so most of the set never showed as reviewed.
            if (line.photos.isEmpty() && newerFromHim(SarahMemory.all(), t)) return
            if (reply == null) { markFailed(t, SarahChat.problem); return }
            // An earlier unanswered message stays marked until she answers something.
            _failed.value = null
            finish(reply, spoken = false)
        } finally { thinking--; _busy.value = thinking > 0 }
    }

    /** Replies being worked on (two quick messages each start one). */
    @Volatile private var thinking = 0

    /** He's sent another chat message (text or photos) since [t]. Pure; unit-tested. */
    fun newerFromHim(lines: List<SarahMemory.Line>, t: Long): Boolean =
        lines.any { it.who == "ben" && it.t > t && it.via == "chat" }

    private suspend fun finish(reply: String, spoken: Boolean) {
        SarahMemory.add("sarah", reply)
        // Short settings answers are always said; chat replies when he wants them read aloud.
        if (spoken || _readAloud.value) MonitorHub.audio.say(reply, urgent = true)
    }

    /**
     * The photo message he's most likely still talking about: his latest one with photos, sent within the last half
     * hour and no more than a few lines back. Null when there isn't one. Pure; unit-tested.
     */
    fun photosToRevisit(lines: List<SarahMemory.Line>, now: Long): SarahMemory.Line? {
        val recent = lines.takeLast(REVISIT_LINES + 1)
        val hit = recent.dropLast(1).lastOrNull { it.who == "ben" && it.photos.isNotEmpty() } ?: return null
        return hit.takeIf { now - it.t <= REVISIT_MS }
    }

    /**
     * The photo message that goes with [quoted]: itself if it carried photos, or, for one of her replies, the photos
     * he'd sent just before that she was answering. Pure; unit-tested.
     */
    fun photosOf(quoted: SarahMemory.Line, lines: List<SarahMemory.Line>): SarahMemory.Line? {
        if (quoted.photos.isNotEmpty()) return quoted
        if (quoted.who != "sarah") return null
        val before = lines.filter { it.t < quoted.t }.takeLast(3)
        return before.lastOrNull { it.who == "ben" && it.photos.isNotEmpty() }?.takeIf { quoted.t - it.t <= 15 * 60_000L }
    }

    /** Lines the chat shows: everything but her automatic stress check-ins. */
    fun inChat(l: SarahMemory.Line): Boolean = l.tag != "Stress"

    private val OLD_PHOTO = Regex("""^Sent you a photo \((general|anatomical)\)(?::\s*(.*))?$""", RegexOption.DOT_MATCHES_ALL)
    private val OLD_STRESS = Regex("""^Stress is (rising|easing|still)\b""")

    /**
     * Fills in what versions before 0.47.0 didn't keep: his "Sent you a photo (anatomical): …" lines get their photo
     * back (the kept file saved closest before it, within half an hour, named "<millis>-<id>.jpg") and read as the
     * photo message with his words; her automatic "Stress is easing…" lines are marked so the chat leaves them out.
     * Lines with nothing to fix come back unchanged. Pure; unit-tested.
     */
    fun retro(lines: List<SarahMemory.Line>, files: List<String>): List<SarahMemory.Line> {
        val stamped = files.mapNotNull { n -> n.substringBefore('-').toLongOrNull()?.let { it to n } }.sortedBy { it.first }
        val used = HashSet<String>()
        lines.forEach { used += it.photos }
        var after = Long.MIN_VALUE
        return lines.map { l ->
            if (l.who == "sarah" && l.tag == null && OLD_STRESS.containsMatchIn(l.text)) return@map l.copy(tag = "Stress")
            if (l.who != "ben") return@map l
            if (l.photos.isNotEmpty()) { after = maxOf(after, l.t); return@map l }
            val m = OLD_PHOTO.find(l.text.trim()) ?: return@map l
            val file = stamped.lastOrNull { (ms, n) -> ms <= l.t && ms > after && l.t - ms <= REVISIT_MS && n !in used }?.second ?: return@map l
            used += file; after = l.t
            l.copy(text = m.groupValues[2].trim(), tag = if (m.groupValues[1] == "anatomical") "Anatomical photo" else "Photo", photos = listOf(file))
        }
    }

    private suspend fun jpegs(c: Context, names: List<String>, maxPx: Int): List<ByteArray> = withContext(Dispatchers.IO) {
        names.mapNotNull { n ->
            SarahPhotos.thumbnail(SarahPhotos.file(c, n), maxPx)?.let { b -> ByteArrayOutputStream().use { out -> b.compress(Bitmap.CompressFormat.JPEG, 85, out); out.toByteArray() } }
        }
    }

    // ---- How the thread is laid out (pure; unit-tested) ----

    /** "Today", "Yesterday", "Thursday", or "Sat, Nov 29" (with the year when it isn't this year). */
    fun dayLabel(t: Long, today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()): String {
        val d = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
        val days = ChronoUnit.DAYS.between(d, today)
        return when {
            days == 0L -> "Today"
            days == 1L -> "Yesterday"
            days in 2..6 -> d.format(DateTimeFormatter.ofPattern("EEEE", Locale.US))
            d.year == today.year -> d.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US))
            else -> d.format(DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US))
        }
    }

    /** A new day starts between these two lines. */
    fun newDay(prev: Long?, t: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean =
        prev == null || Instant.ofEpochMilli(prev).atZone(zone).toLocalDate() != Instant.ofEpochMilli(t).atZone(zone).toLocalDate()

    /** Lines from the same person within two minutes read as one group (tighter spacing, one time stamp). */
    fun sameGroup(a: SarahMemory.Line?, b: SarahMemory.Line?): Boolean =
        a != null && b != null && a.who == b.who && kotlin.math.abs(b.t - a.t) <= 2 * 60_000L
}
