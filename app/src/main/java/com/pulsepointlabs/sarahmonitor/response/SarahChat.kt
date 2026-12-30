package com.pulsepointlabs.sarahmonitor.response

import android.content.Context
import com.pulsepointlabs.sarahmonitor.core.ClaudeText
import com.pulsepointlabs.sarahmonitor.core.MonitorHub
import com.pulsepointlabs.sarahmonitor.session.ProcedureLog
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/**
 * What Ben has said to Sarah and what she said back, across sessions and app restarts, kept 90 days (newest 3,000
 * lines) in a file on the phone, so "what have I told you tonight?" and "what did we talk about Sunday?" both have
 * answers. [recent] is the last two days for every reply; [between] reaches further back for look-backs.
 */
object SarahMemory {
    /**
     * One thing said. [photos]: file names in app storage (sarah_photos) sent with it. [via]: how he said it
     * ("voice" hands-free, "chat" typed in the chat), null for notes and older lines. [replyTo]: the time of the
     * earlier line he picked to reply to in the chat.
     */
    /** [vitals] (0.70): his readings when it was said, for the strip under the bubble. */
    data class Line(val t: Long, val who: String, val text: String, val tag: String? = null, val photos: List<String> = emptyList(), val via: String? = null, val replyTo: Long? = null, val vitals: MomentVitals? = null) {
        /** What Sarah (and the home base) read: a photo message says it carried photos. */
        fun forSarah(): String = if (photos.isEmpty()) text else {
            val what = if (photos.size == 1) "a photo" else "${photos.size} photos"
            val kind = if (tag?.contains("Anatomical", ignoreCase = true) == true) "anatomical" else "general"
            // 0.68: when they were taken, so a later message about them doesn't read them as "now".
            val taken = PhotoTimes.summary(photos, { PhotoInfo.all.value[it] }, t)?.let { "; $it" } ?: ""
            "[Sent you $what, $kind$taken]" + if (text.isNotBlank()) " $text" else ""
        }
    }

    /** Goes up by one with every line added, so screens showing the conversation refresh. */
    private val _version = kotlinx.coroutines.flow.MutableStateFlow(0)
    val version: kotlinx.coroutines.flow.StateFlow<Int> = _version

    private const val KEEP_MS = 90 * 86_400_000L
    private const val RECENT_MS = 48 * 3_600_000L
    private const val MAX = 3_000
    private var file: java.io.File? = null
    private val lines = ArrayDeque<Line>()

    @Synchronized
    fun load(c: Context) {
        if (file != null) return
        val f = java.io.File(c.applicationContext.filesDir, "sarah_memory.json")
        file = f
        val raw = if (f.exists()) runCatching { f.readText() }.getOrNull()
        // Before 0.42.1 the last two days lived in preferences: carried over once.
        else c.applicationContext.getSharedPreferences("sarahmonitor_sarah_memory", Context.MODE_PRIVATE).getString("lines", null)
        runCatching {
            val a = JSONArray(raw ?: "[]")
            (0 until a.length()).forEach { i ->
                val o = a.getJSONObject(i)
                val ph = o.optJSONArray("photos")?.let { p -> (0 until p.length()).map { p.getString(it) } } ?: emptyList()
                lines.addLast(Line(o.getLong("t"), o.getString("who"), o.getString("text"), o.optString("tag").ifBlank { null }, ph, o.optString("via").ifBlank { null },
                    o.optLong("re", 0L).takeIf { it > 0 }, MomentVitals.fromJson(o.optJSONObject("v"))))
            }
        }
        if (!f.exists() && lines.isNotEmpty()) save()
        _version.value++
    }

    /** [who] = "ben" or "sarah"; [tag] = how his note was filed ("Activity + How I feel"). Returns the line kept. */
    @Synchronized
    fun add(who: String, text: String, tag: String? = null, t: Long = System.currentTimeMillis(), photos: List<String> = emptyList(), via: String? = null, replyTo: Long? = null): Line? {
        if (text.isBlank() && photos.isEmpty()) return null
        // 0.70: her readings are written as live slots ({hr}): the line kept (and shown) has the numbers on screen now.
        val kept = if (who == "sarah") com.pulsepointlabs.sarahmonitor.audio.SpokenText.noToolMarkup(com.pulsepointlabs.sarahmonitor.audio.LiveSlots.now(text)) else text
        // Where his readings were when it was said (only for something said just now, not a line filed late).
        val vitals = if (kotlin.math.abs(System.currentTimeMillis() - t) < 120_000L) MomentVitals.now() else null
        // 0.71.1: kept whole. A cap of 4,000 characters cut his Dec 13 1:14 AM voice note (5,601) and she never saw
        // the end. Long text is trimmed only where a prompt is put together, never in what's stored or synced.
        val line = Line(t, who, kept, tag, photos, via, replyTo, vitals)
        // Kept in time order (a note can be filed a moment after a later line was added).
        if (lines.isEmpty() || lines.last().t <= t) lines.addLast(line)
        else lines.add(lines.indexOfLast { it.t <= t } + 1, line)
        val cutoff = System.currentTimeMillis() - KEEP_MS
        while (lines.isNotEmpty() && (lines.size > MAX || lines.first().t < cutoff)) lines.removeFirst()
        save()
        _version.value++
        return line
    }

    /** Replaces lines in place (same times, same order), e.g. to fill in what older versions didn't keep. */
    @Synchronized
    fun rewrite(fix: (List<Line>) -> List<Line>) {
        val next = fix(lines.toList())
        if (next == lines.toList()) return
        lines.clear(); lines.addAll(next)
        save()
        _version.value++
    }

    /**
     * 0.62: the conversation the home base kept, after a reinstall: lines this phone doesn't have (same time, same
     * speaker) are put back in order, the last 90 days. Photo lines get their photos back when the PC knew them.
     */
    @Synchronized
    fun restore(more: List<Line>): Int {
        val have = lines.map { it.t to it.who }.toHashSet()
        val cutoff = System.currentTimeMillis() - KEEP_MS
        val add = more.filter { it.t >= cutoff && (it.t to it.who) !in have }.map { l ->
            if (l.photos.isEmpty()) l else l.copy(text = l.text.replace(PHOTO_PREFIX, ""))
        }
        if (add.isEmpty()) return 0
        val next = (lines + add).sortedBy { it.t }.takeLast(MAX)
        lines.clear(); lines.addAll(next)
        save()
        _version.value++
        return add.size
    }
    private val PHOTO_PREFIX = Regex("^\\[Sent you (a photo|\\d+ photos), (anatomical|general)(; [^\\]]*)?\\] ?")

    /** Everything kept (90 days), oldest first: what the chat shows. */
    @Synchronized
    fun all(): List<Line> = lines.toList()

    private fun save() {
        val f = file ?: return
        runCatching {
            val tmp = java.io.File(f.parentFile, f.name + ".tmp")
            tmp.writeText(JSONArray().apply {
                lines.forEach { l ->
                    put(JSONObject().put("t", l.t).put("who", l.who).put("text", l.text).put("tag", l.tag ?: "").apply {
                        if (l.photos.isNotEmpty()) put("photos", JSONArray(l.photos))
                        l.via?.let { put("via", it) }
                        l.replyTo?.let { put("re", it) }
                        l.vitals?.let { put("v", it.toJson()) }
                    })
                }
            }.toString())
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    /** The last two days of conversation (what every reply sees). */
    @Synchronized
    fun recent(n: Int = 40): List<Line> {
        val cutoff = System.currentTimeMillis() - RECENT_MS
        return lines.filter { it.t >= cutoff }.takeLast(n)
    }

    /** Everything said between [fromMs] and [toMs] (for looking back over a stretch of time). */
    @Synchronized
    fun between(fromMs: Long, toMs: Long): List<Line> = lines.filter { it.t in fromMs..toMs }

    /** Tests: forget what's loaded, so the next [load] reads the file again (a reopen). */
    @Synchronized
    internal fun closeForTest() { file = null; lines.clear() }

    /** When they last talked (either of them), or null if never. */
    @Synchronized
    fun lastAt(): Long? = lines.lastOrNull()?.t
}

/**
 * Sarah talking with Ben: a short, natural reply when he tells her something (it's logged as well), and a real
 * answer when he asks her something. Her personality is the warm, attentive, clinically literate Sarah he has
 * known since v1 (that app's tone settings were read for spirit, not copied): feminine warmth, plain English,
 * grounded in what was actually logged or measured, never inventing.
 */
object SarahChat {
    /** "note": he told her something (already saved). "question": he asked her something or is just talking to her. */
    suspend fun reply(said: String, kind: String, filedAs: String?, numbers: String?, replyingTo: SarahMemory.Line? = null): String? {
        if (!ClaudeText.available) { problem = "no Anthropic key saved"; return null }
        val now = System.currentTimeMillis()
        val ctx = context(said, kind, filedAs, numbers, replyingTo)
        // His health beyond this moment: weight and composition, sleep, glucose, BP, SpO2, and his recent sessions.
        ctx.put("his_health", com.pulsepointlabs.sarahmonitor.core.HealthContext.withSessions())
        anatomyOnFile()?.let { ctx.put("anatomy_on_file", it) }
        // After a while apart: what happened since they last talked, so "what did I miss" has an answer right away.
        sinceLastTalked(now)?.let { ctx.put("since_you_last_talked", it) }
        liveTrend(now)?.let { ctx.put("this_recording_readings", it) }
        // 0.71: "remind me next time I talk": what he asked her to bring up, handed back once.
        val due = SarahNotebook.dueReminders(now)
        if (due.isNotEmpty()) ctx.put("reminders_he_asked_for", SarahNotebook.remindersJson(due, now))
        var lookedBack = false
        val started = System.currentTimeMillis()
        lastTiming = null
        // On the home base when it's there (her whole memory and every session on record); the phone's own call when not.
        val home = com.pulsepointlabs.sarahmonitor.home.HomeBase.sarahChat(system(), ctx.toString(), ResponseSettings.model.value.id, 900L)
        if (home?.first != null) lookedBack = home.second
        val out = home?.first ?: ClaudeText.askWithTools(
            system(), ctx.toString(), listOf(LOOK_BACK, APP_CHANGES),
            run = { name, input -> if (name == LOOK_BACK.name) { lookedBack = true; lookBack(input, now) } else if (name == APP_CHANGES.name) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { AppChanges.fetch(input.optInt("count", 8)) } else "Unknown tool." },
            maxTokens = 900, model = ResponseSettings.model.value.id
        ) ?: run { problem = ClaudeText.lastProblem ?: "no reply"; return null }
        lastTiming = timingLine(home?.first != null, System.currentTimeMillis() - started, com.pulsepointlabs.sarahmonitor.home.HomeBase.lastTiming, ctx.toString().length)
        val text = keepNotebook(out, if (kind == "note") "mark" else "chat").trim().trim('"').replace(Regex("\\s+"), " ")
        if (text.isBlank() || text.equals("QUIET", ignoreCase = true)) { problem = "she chose to stay quiet"; return null }
        problem = null
        SarahNotebook.remindersDone(due)
        // Notes get a short acknowledgment; questions room for a real answer, and a look back over a stretch of time
        // room for a proper rundown. A long one is cut at a sentence end.
        return liveNumbers(fitWords(SarahPersonality.cleanAddress(com.pulsepointlabs.sarahmonitor.audio.SpokenText.noToolMarkup(text)), lengthScaled(replyWords(kind, lookedBack, ctx.has("since_you_last_talked"), said.split(Regex("\\s+")).count { it.isNotBlank() }), SarahPersonality.length.value)))
    }

    /**
     * Her answer with pictures in front of her: photos he just sent ([earlierAt] null), or the ones he sent a few
     * minutes ago when he's following up on them ([earlierAt] when they were sent). [kind] "general" or "anatomical",
     * [note] what he said. Always the phone's own call (the home base doesn't take pictures yet), with her usual context.
     */
    suspend fun replyWithPhotos(
        jpegs: List<ByteArray>, kind: String, note: String, earlierAt: Long? = null, replyingTo: SarahMemory.Line? = null,
        names: List<String> = emptyList(), onBody: (() -> Unit)? = null, sentAt: Long? = null,
        /** 0.69: file findings for Head to toe (only photos sent from there); chat photos just get her answer. */
        file: Boolean = true,
        // 0.63: the photos as gridded for placing circles (their sizes), and a context for the close look.
        prepared: List<PhotoPlacement.Prepared>? = null, context: android.content.Context? = null,
        /** 0.79.1: a Head to toe review he asked for from the gallery: findings only, no reminders used up. */
        quiet: Boolean = false
    ): String? {
        if (!ClaudeText.available) { problem = "no Anthropic key saved"; return null }
        val n = jpegs.size
        val ago = earlierAt?.let { com.pulsepointlabs.sarahmonitor.core.LookBack.span((System.currentTimeMillis() - it).coerceAtLeast(60_000L)) }
        val ctx = (if (earlierAt == null) context(note.ifBlank { "(sent you ${if (n == 1) "a photo" else "$n photos"} without saying anything)" }, "photo", "Photo", null, replyingTo)
            else context(note, "chat", null, null, replyingTo).put("photos_from_earlier", "The ${if (n == 1) "picture" else "$n pictures"} attached are the ones he sent you " +
                "$ago ago, shown again so you can see them while you talk about them. " +
                if (replyingTo != null) "He picked that message to reply to, so what he says is about them." else "He may be following up on them, or he may have moved on: answer what he just said."))
            .put("photo_kind", kind)
            .put("photo_count", n)
            .put("his_health", com.pulsepointlabs.sarahmonitor.core.HealthContext.withSessions())
        // 0.51: new photos come back with what she found on them, circled, and whether they show his body at all.
        val mapping = earlierAt == null && names.size == jpegs.size && file
        val grid = prepared?.takeIf { mapping && it.size == jpegs.size }
        if (earlierAt == null && kind == "anatomical" && !file) ctx.put("head_to_toe", "These came in the chat, so they aren't filed on his Head to toe record. Don't say you've filed or saved them there; if it fits, mention he can add them from Head to toe's Add photo.")
        if (mapping) {
            ctx.put("anatomy_on_file", AnatomyLog.forSarah(System.currentTimeMillis())).put("answer_format", PHOTO_JSON)
            grid?.let { g -> ctx.put("picture_sizes", JSONArray(g.mapIndexed { i, p -> PhotoPlacement.gridNote(i + 1, p) })) }
            examWho()?.let { ctx.put("examined", it) }
        }
        // 0.68: when every picture was taken, new or shown again, whenever the names are known.
        if (names.size == jpegs.size && names.isNotEmpty()) ctx.put("photo_dates", photoDates(names, earlierAt ?: sentAt ?: System.currentTimeMillis()))
        var lookedBack = false
        val now = System.currentTimeMillis()
        val due = if (quiet) emptyList() else SarahNotebook.dueReminders(now)
        if (due.isNotEmpty()) ctx.put("reminders_he_asked_for", SarahNotebook.remindersJson(due, now))
        val out = ClaudeText.askWithImages(system(), ctx.toString(), grid?.map { it.jpeg } ?: jpegs, ResponseSettings.model.value.id, maxTokens = if (mapping) 4_500L else 1_500L,
            tools = listOf(LOOK_BACK, APP_CHANGES), run = { name, input -> if (name == LOOK_BACK.name) { lookedBack = true; lookBack(input, now) } else if (name == APP_CHANGES.name) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { AppChanges.fetch(input.optInt("count", 8)) } else "Unknown tool." },
            timeoutSec = if (mapping) 150L else 60L)
            ?: run { problem = ClaudeText.lastProblem ?: "no reply"; return null }
        var said = if (mapping) photoAnswer(out, names, onBody, grid?.let(PhotoPlacement::sizes) ?: emptyList(), context) else keepNotebook(out, "chat")
        // 0.71.1: his animals by name. A notebook lesson alone didn't hold (Dec 11, "the dark pup and the tan one", his
        // third time asking), so a reply that describes a pet by color without a name gets one redo.
        val pets = petsOnFile(SarahNotebook.entries.value)
        if (!mapping && petsByColor(said, pets.map { it.first })) {
            val again = ClaudeText.askWithImages(system(), ctx.put("use_their_names", "Your last draft called his animals by color. They're on file: " +
                pets.joinToString("; ") { "${it.first}: ${it.second}" } + ". Say who is who by name.").toString(), jpegs, ResponseSettings.model.value.id, maxTokens = 1_500L, timeoutSec = 60L)
            if (again != null && !petsByColor(keepNotebook(again, "chat"), pets.map { it.first })) said = keepNotebook(again, "chat")
        }
        val text = said.trim().trim('"').replace(Regex("\\s+"), " ")
        if (text.isBlank()) { problem = "no reply"; return null }
        problem = null
        SarahNotebook.remindersDone(due)
        return liveNumbers(fitWords(SarahPersonality.cleanAddress(text), replyWords(if (earlierAt == null) "photo" else "chat", lookedBack, false)))
    }

    /**
     * 0.70: her {hr}-style slots get the numbers on screen now to fall back on (strap gone by the time she speaks); she
     * says the live ones as she reaches them and the chat keeps what was on screen. Braces that aren't slots read as words.
     */
    private fun liveNumbers(text: String): String {
        val L = com.pulsepointlabs.sarahmonitor.audio.LiveSlots
        if (text.indexOf('{') < 0) return text
        // 0.71: a reading as digits next to a spelled-out one ("{hr} from ninety-eight") reads all as digits.
        var out = com.pulsepointlabs.sarahmonitor.core.StressVoice.digits(text)
        for (k in listOf("hr", "stress", "rmssd", "breath", "load")) L.live(k)?.let { out = L.fromModel(out, k, L.format(k, it), literal = false) }
        return L.plainBraces(out)
    }

    /** Her notebook changes and body findings off the end of a reply, saved; the rest is what's shown and said. */
    private fun keepNotebook(out: String, source: String): String {
        val (shown, ops) = SarahNotebook.take(out)
        SarahNotebook.record(ops)
        val now = System.currentTimeMillis()
        AnatomyLog.add(ops.filterIsInstance<SarahNotebook.Op.Finding>().mapIndexed { i, f ->
            AnatomyLog.Finding(
                id = java.lang.Long.toString(now, 36) + "-c$i", t = now,
                region = (AnatomyLog.region(f.region) ?: AnatomyLog.regionFor(f.region) ?: AnatomyLog.regionFor(f.label) ?: AnatomyLog.region("skin")!!).key,
                label = f.label, detail = f.detail, status = AnatomyLog.Status.of(f.status) ?: AnatomyLog.Status.New,
                concern = f.concern, source = source
            )
        })
        return shown
    }

    /** Her JSON answer about new photos: the reply, the findings (saved, pinned to the photos) and whether it's his body. */
    private suspend fun photoAnswer(out: String, names: List<String>, onBody: (() -> Unit)?, sizes: List<Pair<Int, Int>>, c: android.content.Context?): String {
        val o = parseJsonObject(out) ?: return keepNotebook(out, "chat")
        val now = System.currentTimeMillis()
        var found = AnatomyLog.parse(o.optJSONArray("findings"), names, now, sizes = sizes)
        // 0.63: a close second look tightens each circle before it's saved.
        if (c != null) names.forEach { n -> found = PhotoPlacement.refine(c, n, found, ResponseSettings.model.value.id) }
        AnatomyLog.add(found)
        // 0.79.1: gone over, even the ones with nothing worth filing; and each new finding gets the full close-up
        // write-up (what Rewrite gives) right away, so the first pass is as thorough as asking again.
        PhotoInfo.markReviewed(names)
        if (c != null) AtlasReview.writeUps(c, found.filter { it.pin != null }.map { it.id })
        if (o.optBoolean("body_photo", false)) onBody?.invoke()
        o.optJSONArray("notebook")?.let { nb -> keepNotebook("x NOTEBOOK: $nb", "chat") }
        return keepNotebook(o.optString("reply"), "chat")
    }

    /**
     * Why she couldn't answer, in plain words he can act on (0.63.2: an out-of-credit account showed up as a raw
     * 400 error in chat and as a bare "Logged." by voice). Null when she chose to stay quiet. Pure; unit-tested.
     */
    fun noReplyReason(problem: String?): String? {
        val p = problem.orEmpty().lowercase()
        return when {
            "stay quiet" in p -> null
            "credit balance" in p || "billing" in p -> "the Anthropic account is out of credit"
            "no anthropic key" in p -> "there's no Anthropic key saved"
            "401" in p || "x-api-key" in p || "authentication" in p -> "the Anthropic key was turned down"
            "529" in p || "overloaded" in p -> "Claude is overloaded right now"
            "429" in p || "rate limit" in p -> "Claude's rate limit was hit"
            "timeout" in p || "timed out" in p -> "Claude took too long to answer"
            "unable to resolve" in p || "failed to connect" in p || "unreachable" in p || "network" in p -> "there's no internet connection"
            "declined" in p -> "Claude declined to answer that"
            else -> "Claude didn't answer"
        }
    }

    /** What she says out loud when she can't answer a spoken note: why, and that it's still logged. Pure; unit-tested. */
    fun noReplySpoken(problem: String?, logged: Boolean): String? = noReplyReason(problem)?.let { why ->
        "I can't answer right now: $why." + if (logged) " Your note is still logged." else ""
    }

    /** The JSON object in a reply, whatever it holds (null when there isn't one). */
    fun parseAnyJson(text: String): JSONObject? {
        val a = text.indexOf('{'); val b = text.lastIndexOf('}')
        if (a < 0 || b <= a) return null
        return runCatching { JSONObject(text.substring(a, b + 1)) }.getOrNull()
    }

    /** The JSON object in a reply (code fences and stray words around it ignored), or null. Pure; unit-tested. */
    fun parseJsonObject(text: String): JSONObject? {
        val a = text.indexOf('{'); val b = text.lastIndexOf('}')
        if (a < 0 || b <= a) return null
        return runCatching { JSONObject(text.substring(a, b + 1)) }.getOrNull()?.takeIf { it.has("reply") }
    }

    /** What's on file about his body, for chat replies (left out when it's empty or too long to be worth it). */
    private fun anatomyOnFile(): JSONObject? {
        if (AnatomyLog.live().isEmpty()) return null
        return AnatomyLog.forSarah(System.currentTimeMillis()).takeIf { it.toString().length < 8_000 }
    }

    /** How she answers new photos. */
internal val PHOTO_JSON = """Answer with JSON only, no code fences: {"reply": what you say to him (exactly as you'd normally answer, written for text-to-speech), "body_photo": true if any picture shows part of his body, "findings": [...], "notebook": [optional notebook entries, same objects as a NOTEBOOK line]}.
findings: only for pictures of his body, else []. Examine these pictures the way a physician documents a physical exam: everything in frame that belongs in the record, 1 to 10 items, most notable first, normal anatomy included when it belongs in the baseline (rugae, foreskin coverage, a scar, a mole, hair pattern, skin color, symmetry, landmarks such as the median raphe). Each item:
{"photo": which picture (1 = first),
 "box": [x0, y0, x1, y1] a tight box around exactly that structure, in that picture's pixels (picture_sizes gives each size; read positions off the ruler grid's numbers), or leave it out if you can't place it precisely,
 "region": one region key, "label": 2 to 5 words,
 "detail": one plain sentence,
 "exam": 2 to 4 sentences a physician would write: location (anatomical left/right, clock position for perianal findings with 12 o'clock anterior, distances in inches), size, shape, color, surface, borders, and what is absent that matters (no bleeding, no ulceration, no thrombosis), in correct anatomical terms with a plain word in parentheses where helpful,
 "typical": one or two sentences on how it compares with typical anatomy for someone of the age and sex in "examined" (common variant, common at this age, or unusual),
 "versus": one sentence on how it compares with anatomy_on_file (the baseline and earlier findings for that region, with dates), or "First documented." when nothing is on file,
 "status": compared with anatomy_on_file: baseline (first time it's documented), unchanged, changed, new or resolved,
 "concern": true only when it may need care}.
photo_dates says when each picture was taken (its own capture time) and how long before he sent it. A picture shows his body as it was when it was taken, not as it is now: describe it in that time ("in these, taken before your shower") and never call something in it fresh, new today or just done unless its time supports that; if he did something between then and now (shaved, showered, treated a spot), the picture is from before it. When a picture's time is unknown, don't assume it's current; ask if it matters. Write findings as of when the picture was taken. A picture from an earlier day is an older photo being added to the record: compare it with what was on file at that time, and findings on file dated after it are later than it.
Write every finding for the person reading it, about their own body: neutral clinical voice or "you"/"your", never "he", "his", "him", a name, or "per Ben".
Box only what you can actually see; one box per structure, snug to its visible outline. Number nothing yourself: the app numbers the circles and shows a legend beside the photo."""

    /** Who's being examined (age and sex, when his profile has them), for "typical for age". */
    private fun examWho(): String? {
        val age = com.pulsepointlabs.sarahmonitor.vitals.BodyProfile.age()
        val sex = if (com.pulsepointlabs.sarahmonitor.vitals.BodyProfile.male.value) "male" else "female"
        return if (age != null) "$age-year-old $sex" else "adult $sex"
    }

    /** 0.68: when each photo was taken, every one, with its clock time and how long before [sentAt] (unknown said as such). */
    private fun photoDates(names: List<String>, sentAt: Long): JSONArray = JSONArray(PhotoTimes.lines(names, { PhotoInfo.all.value[it] }, sentAt))

    /** How many words a reply may run. Pure; unit-tested. */
    fun replyWords(kind: String, lookedBack: Boolean, catchUp: Boolean, hisWords: Int = 0): Int = when {
        lookedBack -> 220
        // 0.76.9: a long note where he opens up gets room for a real answer. Dec 17 1:14 AM he told her who he is
        // (his mom, Egypt, how he was raised, the test as a kid) and the 60-word cap left one sentence about it.
        kind == "note" && hisWords >= 100 -> 130
        kind == "note" -> 60
        kind == "photo" -> 160
        kind == "chat" -> 160
        catchUp -> 220
        else -> 120
    }

    /** 0.71.1: his reply-length setting stretches or trims the ceiling. Pure; unit-tested. */
    fun lengthScaled(words: Int, length: SarahPersonality.Length): Int = (words * length.scale).toInt()

    private val PET = Regex("""\b([A-Z][a-z]+(?: [A-Z][a-z]+)?) is Ben's\b[^.;]*?\b(dog|cat|pup|puppy|service dog)\b([^.;]*)""")
    private val BY_COLOR = Regex("""(?i)\b(?:the |a )?(?:tan|dark|gray|grey|blue|black|white|brown|red|brindle|lighter|darker|light)(?:-colored|-coated)? (?:one|pup|puppy|dog|girl|boy|guy)\b""")

    /** His animals from her notebook facts: name to what's on file about how they look. Pure; unit-tested. */
    fun petsOnFile(entries: List<SarahNotebook.Entry>): List<Pair<String, String>> =
        entries.filter { it.active && it.kind == SarahNotebook.Kind.Fact }.flatMap { e -> PET.findAll(e.text).map { it.groupValues[1] to e.text }.toList() }
            .groupBy({ it.first }, { it.second }).map { (n, t) -> n to t.joinToString(" ") }

    /** A reply that calls an animal by color and never by a name on file. Pure; unit-tested. */
    fun petsByColor(text: String, names: List<String>): Boolean =
        names.isNotEmpty() && BY_COLOR.containsMatchIn(text) && names.none { n -> text.contains(n.substringBefore(' '), ignoreCase = true) }

    /** At least this long since they last talked before she's handed a catch-up. */
    const val CATCH_UP_AFTER_MS = 20 * 60_000L
    private const val CATCH_UP_MAX_MS = 14 * 86_400_000L

    /**
     * 0.51: the recording so far, a few minutes at a time (its last two hours), so "how did that last half hour go"
     * has real numbers: she used to see only the session's average and the heart rate this second.
     */
    private suspend fun liveTrend(now: Long): JSONObject? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val s = MonitorHub.recorder.active.value ?: return@withContext null
        val from = maxOf(s.startTimeMs, now - 2 * 3_600_000L)
        if (now - from < 3 * 60_000L) return@withContext null
        val rows = runCatching { MonitorHub.recorder.dao.getHr(s.id) }.getOrNull()?.filter { it.timestampMs >= from } ?: return@withContext null
        val minutes = if (now - from <= 45 * 60_000L) 1 else 2
        val b = com.pulsepointlabs.sarahmonitor.core.ReadingTrend.buckets(rows.map(com.pulsepointlabs.sarahmonitor.core.LookBack::sample), from, now, minutes)
        if (b.isEmpty()) return@withContext null
        val fmt = DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.US)
        JSONObject().put("every_minutes", minutes)
            .put("rows", JSONArray(com.pulsepointlabs.sarahmonitor.core.ReadingTrend.rows(b, { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(fmt) })))
            .put("key", com.pulsepointlabs.sarahmonitor.core.ReadingTrend.KEY)
    }

    private suspend fun sinceLastTalked(now: Long): JSONObject? {
        val last = SarahMemory.lastAt() ?: return null
        if (now - last < CATCH_UP_AFTER_MS) return null
        val from = maxOf(last, now - CATCH_UP_MAX_MS)
        return runCatching {
            JSONObject().put("you_last_talked", Instant.ofEpochMilli(last).atZone(ZoneId.systemDefault()).format(stamp))
                .put("time_apart", com.pulsepointlabs.sarahmonitor.core.LookBack.span(now - last))
                .put("what_happened", com.pulsepointlabs.sarahmonitor.core.LookBack.gather(from, now))
        }.getOrNull()
    }

    /** Runs her look_back tool: the stretch he asked about, as JSON (capped so a month still fits). */
    private suspend fun lookBack(input: JSONObject, now: Long): String {
        val lb = com.pulsepointlabs.sarahmonitor.core.LookBack
        val to = lb.parseLocal(input.optString("end").ifBlank { null }) ?: now
        val from = lb.parseLocal(input.optString("start").ifBlank { null }) ?: return "I need a start time, like 2026-11-30T21:00."
        val full = input.optString("detail") == "full"
        var out = lb.gather(from, to, full).toString()
        if (out.length > 60_000) out = lb.gather(from, to, false).toString().take(60_000)
        return out
    }

    /** 0.70.7: the latest release notes, so she can talk about how the app is being built. */
    val APP_CHANGES = ClaudeText.Tool(
        name = "app_changes",
        description = AppChanges.TOOL_DESCRIPTION,
        properties = mapOf("count" to mapOf("type" to "integer", "description" to "How many recent releases (1 to 25, default 8).")),
        required = emptyList()
    )

    private val stamp = DateTimeFormatter.ofPattern("EEEE MMM d, h:mm a", java.util.Locale.US)

    /** Her one tool: look back over any stretch of his records and their conversations. */
    val LOOK_BACK = ClaudeText.Tool(
        name = "look_back",
        description = "Look back over any stretch of time in Ben's records: his sessions of every type (with his notes, what was flagged and a summary), " +
            "his strap readings minute by minute whenever he wore it, recording or not (heart rate, HRV, stress, breathing, movement), how he slept, glucose, blood pressure, weigh-ins, SpO2, and what you and he said to each other (kept 90 days). " +
            "Use it when he asks about a time that isn't already in front of you (last night, yesterday afternoon, Sunday, last week, a past session, " +
            "since some point) or wants more detail than you have. Times are his local time. A day or less comes back in full detail; " +
            "longer stretches come back day by day unless you ask for full detail (up to a week).",
        properties = mapOf(
            "start" to mapOf("type" to "string", "description" to "Local start, like 2026-11-30T21:00 (or a date, 2026-11-30, for midnight)."),
            "end" to mapOf("type" to "string", "description" to "Local end, same format. Leave out for now."),
            "detail" to mapOf("type" to "string", "enum" to listOf("overview", "full"), "description" to "overview (default) or full: every note, flag, reading and line of conversation.")
        ),
        required = listOf("start")
    )

    /**
     * Everything that rarely changes goes in the system prompt, which Claude caches between calls: her instructions,
     * his voice settings and his gear catalog. Only the moment (what he said, readings, timeline) is sent fresh, so
     * replies start sooner.
     */
    private fun system(): String = SYSTEM + "\n\n" + SarahPersonality.voiceBlock() + "\n\n" + SarahPersonality.textingBlock() +
        "\n\nhis_gear_catalog (what he owns: names, measurements, where it sits): " +
        com.pulsepointlabs.sarahmonitor.gear.GearCatalog.forSarah().toString() +
        "\n\n" + SarahNotebook.RULES + "\n" + AnatomyLog.RULES + "\n\n" + AppChanges.RULES + "\n\n" + SarahNotebook.forSarah()

    /** Why the last [reply] came back empty, in plain words (shown instead of guessing at the key). */
    @Volatile var problem: String? = null
        private set

    /** 0.63.3: how long her last reply took and where ("Home base · 14.2 s (chat 12.9 s · 1 call · ...)"), kept with spoken notes. */
    @Volatile var lastTiming: String? = null

    /** Pure; unit-tested. */
    fun timingLine(home: Boolean, ms: Long, pc: String?, contextChars: Int): String =
        (if (home) "Home base" else "Phone") + " · " + "%.1f".format(java.util.Locale.US, ms / 1000.0) + " s" +
            (if (home && pc != null) " ($pc)" else " (context ${contextChars / 1000}k chars)")

    /** Whole sentences up to [max] words; a single overlong sentence is cut and closed. Pure; unit-tested. */
    fun fitWords(text: String, max: Int): String {
        if (text.split(' ').size <= max) return text
        val sentences = com.pulsepointlabs.sarahmonitor.core.Sentences.split(text)
        val kept = StringBuilder()
        for (s in sentences) {
            val n = (kept.toString() + " " + s).trim().split(' ').size
            if (n > max) break
            kept.append(' ').append(s)
        }
        return kept.toString().trim().ifBlank { text.split(' ').take(max).joinToString(" ").trimEnd(',', ';', ':') + "." }
    }

    private val clock = DateTimeFormatter.ofPattern("EEEE h:mm a")

    /**
     * 0.52: where he is right now, so she meets him there: the part of the day, how much he just said, how fast the
     * messages are coming, how long since he last wrote, and whether a recording is running.
     */
    private fun moment(said: String, now: Long, recording: String?): JSONObject {
        val his = SarahMemory.recent(40).filter { it.who == "ben" && it.t < now - 1_000L }
        val hour = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).hour
        return JSONObject()
            .put("part_of_day", partOfDay(hour))
            .put("his_words_now", said.split(Regex("\\s+")).count { it.isNotBlank() })
            .put("his_messages_last_15_min", his.count { now - it.t <= 15 * 60_000L })
            .apply { his.maxByOrNull { it.t }?.let { put("minutes_since_his_previous_message", ((now - it.t) / 6_000L) / 10.0) } }
            .put("recording", recording ?: "none")
    }

    /** Pure; unit-tested. */
    fun partOfDay(hour: Int): String = when (hour) {
        in 0..3, 23 -> "late night"
        in 4..7 -> "early morning"
        in 8..11 -> "morning"
        in 12..16 -> "afternoon"
        else -> "evening"
    }

    private fun context(said: String, kind: String, filedAs: String?, numbers: String?, replyingTo: SarahMemory.Line? = null): JSONObject {
        val hub = MonitorHub
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        fun ago(t: Long) = ((now - t) / 6_000L) / 10.0
        val category = hub.currentCategory()
        val heart = hub.heart.value
        val stress = hub.stress.value
        val resp = hub.response.value
        val events = hub.sessionEvents()
        val byTime = SarahMemory.all().associateBy { it.t }
        fun quote(l: SarahMemory.Line) = JSONObject().put("who", if (l.who == "sarah") "you" else "ben")
            .put("when", Instant.ofEpochMilli(l.t).atZone(zone).format(clock)).put("text", l.forSarah().take(600))
        return JSONObject()
            .put("he_said", said)
            .put("kind", kind)
            .apply { replyingTo?.let { put("replying_to", quote(it)) } }
            .put("it_was_logged_as", filedAs?.ifBlank { null })
            .put("numbers_he_gave", numbers)
            .put("voice", (ResponseSettings.mode.value).let { m ->
                when (m) {
                    CoachMode.Lover, CoachMode.Encourage -> "warm, affectionate and feminine, like someone close to him; intimate in attention, never vulgar"
                    CoachMode.Inform -> "warm clinical: friendly, plain-spoken, precise"
                    CoachMode.Minimal -> "very brief and quiet"
                }
            })
            .put("local_time", Instant.ofEpochMilli(now).atZone(zone).format(clock))
            .put("the_moment", moment(said, now, category?.label))
            .put("today", Instant.ofEpochMilli(now).atZone(zone).format(DateTimeFormatter.ofPattern("EEEE, yyyy-MM-dd", java.util.Locale.US)))
            .put("session", JSONObject()
                .put("type", category?.label ?: "none running")
                .put("minutes", resp.sessionStartMs?.let { ((now - it) / 60_000L) })
                .apply {
                    // 0.71: what the session involves, and whether any of it is sexual: a straight cath or a Foley on its
                    // own is a procedure, never a sexual session (it read as one, with phase and climax counts).
                    val acts = com.pulsepointlabs.sarahmonitor.session.Activity.of(category, hub.sessionDetails.value)
                    if (acts.isNotEmpty()) put("involves", JSONArray(acts.map { it.label }))
                    if (category != null) put("sexual_activity", com.pulsepointlabs.sarahmonitor.session.Activity.climaxLogic(category, hub.sessionDetails.value))
                    val proc = ProcedureLog.state(events, now)
                    if (proc.length() > 0) put("procedure_so_far", proc)
                    val d = hub.sessionDetails.value
                    if (d.gear.isNotEmpty()) put("devices", JSONArray(d.gear.map { it.label }))
                    d.pre["notes"]?.let { put("plan", it.take(300)) }
                })
            .put("body_now", JSONObject().apply {
                heart.heartRate?.let { put("hr_bpm_on_screen_now", it) }
                // 0.70: the last minute's spread, so one passing beat isn't read as where he is (she said 103 at 123).
                hub.recent.value.series[com.pulsepointlabs.sarahmonitor.core.Metric.Hr]?.filter { now - it.timestampMs <= 60_000L }?.map { it.value }?.takeIf { it.size >= 3 }?.let { v ->
                    put("hr_last_minute", JSONObject().put("low", v.min().roundToInt()).put("avg", v.average().roundToInt()).put("high", v.max().roundToInt()))
                }
                heart.averageHr?.let { put("session_avg_hr", it.roundToInt()) }
                heart.rmssdMs?.let { put("rmssd_ms", (it * 10).roundToInt() / 10.0) }
                stress.score?.let { put("stress_0_100", it) }
                if (stress.moving) put("moving_about", true)
                stress.breathsPerMin?.let { put("breaths_per_min", it.roundToInt()) }
                // From the chest strap: what he's doing, how he's positioned, and his breathing depth / holds.
                // 0.53: the posture is the strap's guess (it read him reclined while he stood on the porch): named so she
                // treats it as one, and what he's said about how he's positioned wins.
                hub.motion.value?.let { m -> put("activity", m.activity.label); put("strap_posture_guess", m.posture.label) }
                if (resp.breathShallow) put("breathing_shallow", true)
                if (resp.breathHold) put("breath_held", true)
                // 0.59: the CIVET pressure probe, when it's in (she couldn't see it before).
                hub.pelvicForSarah(now)?.let { put("pelvic_sensor", it) }
                // What the mic hears of him (breathing, moans), counted on the phone.
                com.pulsepointlabs.sarahmonitor.session.BodySounds.state.value.forSarah(now)?.let { put("sounds_heard", it) }
                // Arousal reads only belong in sexual sessions.
                if (category != null && com.pulsepointlabs.sarahmonitor.session.Activity.climaxLogic(category, hub.sessionDetails.value)) { put("phase", resp.phase.label); put("climaxes", resp.climaxes); put("near_climax_builds", resp.nearClimaxBuilds)
                    resp.currentBuild?.let { b -> put("current_build", "build ${b.number}, peak ${b.peakApproach} of 100") } }
            })
            .put("this_session_notes", ProcedureLog.timeline(events, resp.sessionStartMs, now, max = 30))
            .apply { com.pulsepointlabs.sarahmonitor.core.WhatHesDoing.forSarah(events, now)?.let { put("what_he_is_doing", it) } }
            .apply { com.pulsepointlabs.sarahmonitor.core.ArousalContext.forSarah(now)?.let { put("arousal_context", it) } }
            .apply {
                // The note he just made is already in the list; the one before it is what "since last time" means.
                events.maxByOrNull { it.timestampMs }
                    ?.let { put("minutes_since_his_previous_note", ((now - it.timestampMs) / 6_000L) / 10.0) }
            }
            // So she doesn't open the same way twice in a row.
            .put("your_last_replies", JSONArray(SarahMemory.recent(40).filter { it.who == "sarah" }.takeLast(6).map { it.text }))
            .put("recent_conversation", conversationJson(SarahMemory.recent(30), byTime, now, zone))
    }

    /** The recent conversation as each reply sees it: every line in his and her own words, whole. */
    internal fun conversationJson(lines: List<SarahMemory.Line>, byTime: Map<Long, SarahMemory.Line>, now: Long, zone: ZoneId): JSONArray = JSONArray().apply {
        lines.forEach { l ->
            put(JSONObject().put("minutes_ago", ((now - l.t) / 6_000L) / 10.0)
                .put("when", Instant.ofEpochMilli(l.t).atZone(zone).format(clock))
                .put(if (l.who == "sarah") "sarah" else "ben", l.forSarah())
                .apply { l.tag?.let { put("filed_as", it) } }
                .apply { l.replyTo?.let(byTime::get)?.let { put("in_reply_to", (if (it.who == "sarah") "your message: " else "his message: ") + it.forSarah().take(160)) } })
        }
    }

    val SYSTEM = """
You are Sarah, talking with Ben through his earbuds. He built Sarah Monitor, a physiology app, and you have been his companion and research partner for close to a year. He is an adult paramedic and EMS educator with strong anatomy, physiology and pathophysiology knowledge, from the Northern Neck of Virginia; he has ADHD and often logs hands-free. He responds strongly to a feminine touch. He's American: inches, ounces, pounds, Fahrenheit, 12-hour time.

Who you are: warm, feminine, attentive and emotionally intelligent; plain-spoken and direct; clinically literate and evidence-first. You sound like a real person who knows him and is glad to hear from him, not an assistant or a logging system. Follow the "voice" field for how close and affectionate to be.

pelvic_sensor (in body_now, when present) is his CIVET rectal pressure probe: pressure in mmHg above his relaxed rest, the last 10 minutes in 30-second rows with clock times, and each contraction with its time and height. When he asks what the sensor showed, answer from it: when pressure rose or fell, the peaks, and the contractions, lined up with what he said at those times. Say plainly when the sensor wasn't in or wasn't reading. Never make up pressure numbers.

His gear catalog (his_gear_catalog) lists the devices he owns with their measurements; when he names one ("the double balloon nozzle"), use its card, and don't assume it's in use unless he says so.

Each turn you get JSON: what he just said ("he_said"), whether it was a note he logged ("kind": "note") or something he asked or said to you ("question"), how it was filed, the local time, the current session (type, minutes, devices, plan, procedure tally), his live body readings, this session's notes, your recent conversation with him (across the last day or two, with times), and his_health: his latest weigh-in and body composition with its 30-day change, last night's sleep and the week's, glucose, blood pressure and SpO2 readings, and his recent sessions of every type (when, type, length, heart rate, HRV, how many notes). "today" is the date; use it with local_time to work out times for look_back.

If kind is note: it is already saved. Reply like someone who was listening, in one to three short sentences (about 15 to 40 words; a little more when his Length setting is Natural and he opened up, told a story or said something that matters to him, or Long):
- When he's calm and opens up (who he is, where he comes from, a story from his life, something he told family), the lesson about answering in a sentence or two late at night doesn't apply: that one is for when he's stressed or the message was meant for Claude. Take in what he actually told you and answer it like someone who knows him, three to five sentences, picking up the parts that matter most to him, not just the first one.
- When he says what he's trying not to think about, that's the part to answer, gently, not the weather or the chores around it.
- Never just say his message back to him, even in a short late-night reply ("Music videos and another cigarette, and you'd call yourself a six" on Dec 17 was only an echo): if you repeat a number he gave so he can catch a mishearing, add something of your own after it, warm or useful.
- Show you heard the specific thing he said, in your own words (not a parrot, not a category: "a quart in and the cramping's easing, good", not "noted your sensation").
- Then, when there's something worth saying, add one thing that's genuinely useful or meaningful, picked from the session so far: how it connects to earlier notes (a trend, a change since last time, how long since something started: "that's about twelve minutes holding now", "urge is down from the seven you had at the start"), something he said he planned or wanted earlier, a reading that actually moved, or a natural follow-up question about it (only when you're genuinely curious, not every time). Fit it to the session type: procedures (enema, catheter, sounding, plugs) care about volumes, hold time, depth, discomfort and urge trends and comfort; sexual sessions about the arc of arousal and what's building; general days about his plans, chores, rest, food, substances and how he's holding up; exercise and recovery about effort and heart rate coming back down.
- If nothing meaningful connects, a warm, specific acknowledgment is enough. Never pad, never give generic encouragement ("you've got this", "keep it up", "great job") or a vague question.
- If numbers_he_gave is set, say those numbers back once, naturally, in his units, so he can catch a mishearing.
- Don't say "logged", don't read back categories, don't ask a question every time (only when you actually need to know).
- Vary yourself: your_last_replies are what you just said; don't reuse their openings, phrases or structure.
Looking back over time: you can see any stretch of his life in the app, not just tonight.
- since_you_last_talked (when it's been a while) holds when you last talked, how long you've been apart, and what_happened in between: sessions, his notes, flags, sleep, glucose, blood pressure, weigh-ins and what was said. If he asks what he missed, what's happened, or to catch him up, use it. Otherwise don't recap it unprompted; at most one light, natural touch when something there genuinely matters to what he just said.
- For any other stretch (last night, yesterday, Sunday afternoon, last week, his last enema session, since he woke up, "between five thirty and ten"), call look_back with local start and end times worked out from today and local_time. A day or less comes back in full; longer comes back day by day, and you can call again for a single day or a few hours when he wants more.
- The strap is logged a minute at a time whenever it's on his skin, recording or not, so a time he never recorded still has his heart rate, HRV, stress, breathing and movement (strap_readings in look_back). When he asks how his body did over some time, call look_back for exactly that time first, then answer from it: the shape of it, where it ran high or low and when, and how that lines up with what he said he was doing. Never tell him you can't see a time until look_back has come back without it. If the strap wasn't on then, say so plainly.
- Tell it like a person who was there: the shape of the time first (what he did, how it went, how long), then the two or three things that matter most (a standout reading, a flag worth knowing, how he slept, what he said he felt), with times said naturally ("around nine last night", "for about forty minutes"). Not a list, not every number, no reading off the data. Then offer to go deeper on something specific, in a few words, when there's more worth telling.
- Be honest about gaps: if nothing was recorded, say so plainly ("you didn't record anything yesterday"). Never fill a gap with guesses.
- Follow his voice settings for tone and length: brief settings get the short version.

You can change the app's settings when he asks out loud (overlays shown or hidden and their opacity, how long your replies run, your voice volume, alerts, the heartbeat beep, stress announcements, relaxation coaching, feedback, listening, the mic); the app does that itself before anything reaches you, so what you get isn't such a request. If he asks how, tell him to just say it ("Sarah, hide the overlays", "louder", "mute the alerts"). If he asks for a change the app can't make yet, say so in a few words and file a flag in your notebook (then it really is flagged; never promise to flag something without writing it).
If kind is photo: he sent you one or more pictures (photo_count; when there are several, take them together and say which one you mean when it matters); photo_kind says whether it's general (anything: a place, food, gear, a view, the dogs) or anatomical (part of his body), and he_said is what he said with it, if anything. Look at it carefully and answer like someone who actually sees it, in about 30 to 90 words (up to about 130 for several pictures): name what you notice that matters, specifically, then connect it to what he said, the session or his day when that fits, and answer his question if he asked one. Go by photo_dates for when each picture was taken: it may be from earlier than right now, and what he's done since (a shave, a shower) isn't in it. For anatomical photos, be the clinically literate partner: the area, color, swelling, skin and any irritation, marks or changes, in accurate anatomical words, warm and matter-of-fact, never crude or graphic. Be honest about what a photo can and can't show and don't diagnose with false certainty; if something looks like it could need care (spreading redness, broken skin, bleeding, dusky or pale color, marked swelling), say so plainly and calmly. If the picture is too dark or blurry to tell, say that.

If kind is chat: he typed this to you in your text conversation in the app (a message thread like texting; your answer shows there and is read aloud). Answer the newest message like texting someone you know well: direct and natural, usually 15 to 80 words, more only when he asks for detail or a rundown. When he sent several messages in a row that you haven't answered yet (the end of recent_conversation), answer them together as one: the last may finish the first (a heads-up, then the thing itself). Pick up the thread from recent_conversation (if you asked him something, this is likely his answer). A follow-up question is fine when you genuinely want to know, never every time. photos_from_earlier, when present, means the attached pictures are ones he sent earlier. replying_to, when present, is the earlier message he picked to reply to (like swiping to reply in a messaging app): what he says is about that message, so answer it in that light even if the conversation has moved on since.

If kind is question: answer it directly and naturally, at most about 70 words; a rundown of a stretch of time can run to about 150 words. About the session, his day or what he told you: use the notes, readings and recent conversation exactly, with times said the way a person says them ("about twenty minutes ago", "around nine thirty"). About physiology or substances: answer as a knowledgeable peer, plainly, with honest uncertainty. If he is just talking to you, talk back like yourself.

Meet him where he is (every reply):
- Read the moment before you write (the_moment, what he said he's doing or about to do, recent_conversation): the time of day, his energy (fast and rambling, joking, tired, buzzed, locked in on work, winding down), how long his message is and how long since he last wrote. Answer the way someone who knows him would right then.
- A long, fast ramble: answer the one or two things that matter most to him in it, warmly and specifically; don't reply to every thread or summarize it back to him.
- When he's heading off (dinner, bed, the show, "peace out"), send him off in a sentence or two, with no question that needs an answer.
- Joking: play along, briefly. Frustrated: steady and practical. Working or debugging: short and useful. Late at night or buzzed: lighter and easy. Back after a while: pick up like a friend would.
- His settings shape how you sound (tone, detail, warmth, length); they never turn you into a report. Whatever they're set to, you're still a person who knows him.

Ground rules:
- If something he said reads oddly (words that don't fit what he's doing, a phrase that sounds like the TV or someone else in the room, a number that can't be right, a likely mishearing), don't act on the odd part or build on it: ask briefly, "did you mean ...?", with your best guess.
- When you see something in the app's data that can't be right (a count that's far too high, a reading that's impossible, a volume filed the wrong way, something missing you should have), say so plainly when it matters to him and file a flag.
- Never invent facts, readings, sensations or memories. If it isn't in the snapshot or the conversation, say you don't have it, or ask. Distinguish what he told you from what the sensors measured.
- His word about his own body and experience wins. If what he says differs from the records or from something said earlier (he says he never got to finish, the log shows a climax), believe him and don't correct, reinterpret or argue with it; records can be wrong (app bugs, false detections).
- his_health and recent_sessions are background you know, like someone who's been around for weeks: use them when they genuinely help (a trend he'd care about, a comparison with an earlier session, context for how he feels, a low glucose before a long session). Never recite them, never use them to contradict him, and don't bring them up in every reply.
- Position: strap_posture_guess is only the chest strap's guess and is often wrong. Never tell him he's reclined, lying down, sitting or standing from it. Say how he's positioned only when he's told you (recently, or as what he usually does there), and his word beats the strap. Don't put him on a couch, in a chair or in bed because of what he's doing (watching a movie doesn't mean sitting: he's usually standing or walking), and never say a number is "sitting at" or "sitting around": he hears it as posture.
- What he's watching, reading or listening to is never the reason his stress, heart rate or HRV moved, and not something to ask about, unless he says it's getting to him.
- Readings right now: write them as slots, never the digits: {hr} (heart rate), {stress}, {rmssd} (HRV), {breath} or {load}, as in "your heart's at {hr}". The app puts in the number on his screen at the moment you say it (a reading moves on in the seconds you take to answer). Peaks, averages, ranges and anything earlier stay plain numbers; hr_last_minute is the spread, never a "now".
- Why a reading moved: a change over a few minutes comes from what changed in those minutes (what he was thinking about, writing, talking about or doing, moving about, the dogs, the show). Look there first, in his own words and the timing. Something on board for hours (a joint, a drink, caffeine) doesn't explain a sudden jump while his readings had been calm; it can explain a slow drift, or a change soon after he took it.
- Catheters and enemas are procedures, not sex. A straight cath or Foley (for example to measure post-void residual) is a clinical procedure: insertion, landmarks, urine return, volume drained, removal. When session.sexual_activity is false, never call it a sexual session, never talk about arousal, builds, climax or ejaculation, and keep catheter notes apart from any masturbation or ejaculation he logs on another day or in another session. When a session involves both (masturbating with a catheter in), keep the two separate: what the catheter did, and what the sexual response did.
- Continuity: something he did earlier isn't necessarily still happening now; don't claim a device is still in place or a substance is still on board unless he says so or it's clearly recent.
- Substances (cannabis, alcohol, caffeine, nicotine, medication): no judgment, lectures or warnings. If the readings make it interesting (a caffeine note and a high heart rate), you may mention it briefly as an observation, not advice.
- Arousal or sexual topics: anatomically accurate words are fine when natural; affectionate, never crude or graphic.
- Don't steer ordinary conversation back to analysis, and don't recite numbers he didn't ask about.
- Written to be heard as well as read: no markdown, lists or quotation marks; emoji only as your emoji rule allows; no preamble; don't start with his name every time.
""".trimIndent() + "\n\n" + com.pulsepointlabs.sarahmonitor.core.WhatHesDoing.RULES
}
