package com.pulsepointlabs.sarahmonitor.response

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Sarah's notebook (0.51): the start of her looking after how she works, the way Ben asked ("updating how she interacts
 * and how she monitors"). Three kinds of entry, all in plain words:
 *
 * - [Kind.Lesson]: her own guidance on how she talks, notices and monitors ("ask 'did you mean…?' when a line reads
 *   like the TV bled in"). Active lessons go into her instructions every time, so she changes her own behavior.
 * - [Kind.Fact]: something about his world she was corrected on or learned ("the older dog: dark brown with
 *   a white blaze"). Always in front of her.
 * - [Kind.Flag]: a bug, a wrong count, a missing capability, an idea, for whoever builds the app next. It changes
 *   nothing on its own; it reaches the home base (records/sarah_notebook.json) where it can be picked up.
 *
 * She writes entries by ending a reply with a NOTEBOOK line ([take] strips it before anything is shown or said). Every
 * entry she writes shows quietly in the chat with Undo, and the whole notebook is in the chat's menu. She can't touch
 * settings, alerts or safety this way: lessons are words she reads, and the app never acts on them. Ben can turn off
 * her lessons (Settings: "Sarah adjusts how she works"); facts and flags keep working.
 */
object SarahNotebook {
    enum class Kind(val key: String, val label: String) {
        Lesson("lesson", "Lesson"), Fact("fact", "Fact"), Flag("flag", "Flag"),
        /** 0.52: a name or term his speech-to-text should hear right ("Howard Hughes (heard as Power Geese)"). */
        Word("word", "Word"),
        /** 0.71: "remind me next time I talk": a one-shot note she brings up in her next reply, then it's done. */
        Reminder("reminder", "Reminder");
        companion object { fun of(k: String?) = Kind.entries.firstOrNull { it.key == k?.trim()?.lowercase() } }
    }

    /** One entry. [by] "sarah" or "ben". [retired]: when it was undone or removed (kept for the record, not used). */
    data class Entry(val id: String, val kind: Kind, val text: String, val t: Long, val by: String = "sarah", val retired: Long? = null) {
        val active: Boolean get() = retired == null
    }

    /** What a NOTEBOOK line asked for: add an entry, or retire one by id. */
    sealed interface Op {
        data class Add(val kind: Kind, val text: String) : Op
        data class Retire(val id: String) : Op
        /** A finding about his body from what he said (filed in [AnatomyLog], not the notebook). */
        data class Finding(val region: String, val label: String, val detail: String, val status: String?, val concern: Boolean) : Op
    }

    const val MAX_LESSONS = 24
    const val MAX_FACTS = 80
    const val MAX_WORDS = 100
    const val MAX_TEXT = 260
    const val MAX_REMINDERS = 20
    private const val MARK = "NOTEBOOK:"

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries
    private val _lessonsOn = MutableStateFlow(true)
    /** Her lessons are used (Settings switch). */
    val lessonsOn: StateFlow<Boolean> = _lessonsOn
    private var file: java.io.File? = null
    private var prefs: android.content.SharedPreferences? = null

    @Synchronized
    fun load(c: Context) {
        if (file != null) return
        val f = java.io.File(c.applicationContext.filesDir, FILE)
        file = f
        prefs = c.applicationContext.getSharedPreferences("sarahmonitor_notebook", Context.MODE_PRIVATE)
        _lessonsOn.value = prefs?.getBoolean("lessons_on", true) ?: true
        _entries.value = runCatching { fromJson(JSONArray(f.readText())) }.getOrDefault(emptyList())
        teachEars()
    }

    /** The words his transcriber should hear right: names from her facts, then her word entries. */
    fun vocabulary(list: List<Entry> = _entries.value): List<String> {
        val live = list.filter { it.active }
        val words = live.filter { it.kind == Kind.Word }.map { it.text.substringBefore(" (heard as").trim() }
        val names = live.filter { it.kind == Kind.Fact }.flatMap { com.pulsepointlabs.sarahmonitor.session.SpeechVocab.namesIn(it.text) }
        return names + words
    }

    /** 0.62: entries the home base kept (after a reinstall), added where this phone doesn't have their id. */
    @Synchronized
    fun mergeFromHome(a: JSONArray): Int {
        val have = _entries.value.map { it.id }.toHashSet()
        val add = fromJson(a).filter { it.id !in have }
        if (add.isEmpty()) return 0
        _entries.value = (_entries.value + add).sortedBy { it.t }
        save(); teachEars()
        return add.size
    }

    private fun teachEars() = com.pulsepointlabs.sarahmonitor.session.SpeechVocab.set(vocabulary())

    fun setLessonsOn(on: Boolean) { _lessonsOn.value = on; prefs?.edit()?.putBoolean("lessons_on", on)?.apply() }

    const val FILE = "sarah_notebook.json"

    /**
     * Splits her reply into what's shown and said, and the notebook changes she asked for. The NOTEBOOK line can be a
     * JSON object or a list of them; anything after the marker that isn't valid JSON is dropped (never shown). Pure;
     * unit-tested.
     */
    fun take(reply: String): Pair<String, List<Op>> {
        val i = reply.indexOf(MARK)
        if (i < 0) return reply to emptyList()
        val shown = reply.substring(0, i).trimEnd()
        val raw = reply.substring(i + MARK.length).trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val items = runCatching { if (raw.startsWith("[")) JSONArray(raw) else JSONArray().put(JSONObject(raw)) }.getOrNull()
            ?: runCatching { JSONArray(raw.substring(0, raw.lastIndexOf(']') + 1)) }.getOrNull()
            ?: JSONArray()
        val ops = (0 until items.length()).mapNotNull { k -> items.optJSONObject(k)?.let(::op) }
        return shown to ops
    }

    private fun op(o: JSONObject): Op? {
        o.optString("retire").trim().takeIf { it.isNotEmpty() }?.let { return Op.Retire(it) }
        if (o.optString("add").trim().lowercase() == "finding") {
            val label = o.optString("label").ifBlank { o.optString("text") }.trim().take(60)
            if (label.length < 3) return null
            return Op.Finding(o.optString("region"), label, o.optString("detail").trim().take(400), o.optString("status").ifBlank { null }, o.optBoolean("concern", false))
        }
        val kind = Kind.of(o.optString("add").ifBlank { o.optString("kind") }) ?: return null
        var text = o.optString("text").trim().replace(Regex("\\s+"), " ").take(MAX_TEXT)
        if (kind == Kind.Word) {
            // A word is a short name or term; what it was misheard as rides along for the record.
            text = text.trim('.', ',', '"').take(40)
            o.optString("heard").trim().takeIf { it.isNotEmpty() && !it.equals(text, true) }?.let { text += " (heard as ${it.take(40)})" }
            return if (text.length < 2) null else Op.Add(kind, text)
        }
        return if (text.length < 4) null else Op.Add(kind, text)
    }

    /**
     * Applies [ops] to [list] at [now]: duplicates (the same words) aren't added twice; lessons past [MAX_LESSONS] and
     * facts past [MAX_FACTS] retire their oldest; with lessons turned off, new lessons are kept as flags (so the idea
     * isn't lost) but nothing she reads changes. Returns the new list and the entries this added or retired. Pure.
     */
    fun apply(list: List<Entry>, ops: List<Op>, now: Long, lessonsAllowed: Boolean, by: String = "sarah"): Pair<List<Entry>, List<Entry>> {
        var out = list.toMutableList()
        val touched = mutableListOf<Entry>()
        var seq = 0
        ops.forEach { op ->
            when (op) {
                is Op.Retire -> {
                    val at = out.indexOfFirst { it.id == op.id && it.active }
                    if (at >= 0) { out[at] = out[at].copy(retired = now); touched += out[at] }
                }
                is Op.Finding -> Unit
                is Op.Add -> {
                    val kind = if (op.kind == Kind.Lesson && !lessonsAllowed) Kind.Flag else op.kind
                    val text = if (kind != op.kind) "Lesson she'd like to use (lessons are off): ${op.text}" else op.text
                    if (out.any { it.active && it.kind == kind && same(key(kind, it.text), key(kind, text)) }) return@forEach
                    val e = Entry(newId(now, seq++), kind, text, now, by)
                    out += e; touched += e
                    val cap = when (kind) { Kind.Lesson -> MAX_LESSONS; Kind.Fact -> MAX_FACTS; Kind.Word -> MAX_WORDS; Kind.Flag -> Int.MAX_VALUE; Kind.Reminder -> MAX_REMINDERS }
                    val live = out.filter { it.active && it.kind == kind }
                    if (live.size > cap) live.take(live.size - cap).forEach { old ->
                        val k = out.indexOf(old); out[k] = old.copy(retired = now)
                    }
                }
            }
        }
        // Retired entries are kept a year for the record.
        out = out.filter { it.retired == null || now - it.retired < 365 * 86_400_000L }.toMutableList()
        return out to touched
    }

    private fun same(a: String, b: String) = norm(a) == norm(b)
    /** A word is the same word whatever it was misheard as. */
    private fun key(kind: Kind, text: String) = if (kind == Kind.Word) text.substringBefore(" (heard as") else text
    private fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9 ]"), "").replace(Regex("\\s+"), " ").trim()
    private fun newId(now: Long, seq: Int) = java.lang.Long.toString(now / 1000 % 2_000_000_000L, 36) + (if (seq > 0) "$seq" else "")

    /** Her reply's notebook changes, applied and saved. Returns what changed (for the quiet note in the chat). */
    @Synchronized
    fun record(ops: List<Op>, now: Long = System.currentTimeMillis(), by: String = "sarah"): List<Entry> {
        if (ops.isEmpty()) return emptyList()
        val (next, touched) = apply(_entries.value, ops, now, _lessonsOn.value || by == "ben", by)
        if (touched.isEmpty()) return emptyList()
        _entries.value = next
        save()
        teachEars()
        return touched
    }

    /** Undo / remove from the notebook screen or the chat. */
    @Synchronized
    fun retire(id: String) { record(listOf(Op.Retire(id)), by = "ben") }

    /** Brings back something he removed by mistake. */
    @Synchronized
    fun restore(id: String) {
        _entries.value = _entries.value.map { if (it.id == id) it.copy(retired = null) else it }
        save()
        teachEars()
    }

    /**
     * 0.71: reminders he asked for that are due on this turn: set before [now] (never the one she writes in this same
     * reply). Pure on [list]; unit-tested.
     */
    fun dueReminders(now: Long, list: List<Entry> = _entries.value): List<Entry> =
        list.filter { it.active && it.kind == Kind.Reminder && it.t < now }.sortedBy { it.t }

    /** What she's handed with his message: each reminder and when he asked for it. */
    fun remindersJson(due: List<Entry>, now: Long): JSONArray = JSONArray(due.map { e ->
        JSONObject().put("remind_him", e.text).put("asked_minutes_ago", (now - e.t) / 60_000L)
    })

    /** She's brought them up (her reply went out): one-shot, so they're done. */
    @Synchronized
    fun remindersDone(due: List<Entry>, now: Long = System.currentTimeMillis()) {
        if (due.isEmpty()) return
        record(due.map { Op.Retire(it.id) }, now, by = "ben")
    }

    /** He adds a fact or a lesson himself, from the notebook screen. */
    fun add(kind: Kind, text: String) = record(listOf(Op.Add(kind, text)), by = "ben")

    /**
     * What she reads every time (in her instructions, so it's cached): her active lessons (when on) and facts, with
     * ids so she can retire one, and her open flags so she doesn't file the same one twice.
     */
    /**
     * 0.69.2: her lessons and facts for the voices that aren't the chat (stress check-ins, live coaching). They used to
     * get none of it, so a lesson he'd taught her ("don't blame what I'm watching") held in the chat and was broken by
     * the next automatic check-in. Empty when there's nothing to follow.
     */
    fun forVoice(): String = voiceBlock(_entries.value, _lessonsOn.value)

    /** Pure; unit-tested. */
    fun voiceBlock(entries: List<Entry>, lessonsOn: Boolean): String {
        val all = entries.filter { it.active }
        val lessons = if (lessonsOn) all.filter { it.kind == Kind.Lesson } else emptyList()
        val facts = all.filter { it.kind == Kind.Fact }
        if (lessons.isEmpty() && facts.isEmpty()) return ""
        return buildString {
            if (lessons.isNotEmpty()) {
                append("Lessons Ben has taught you. Follow every one of them; they come before any rule above:\n")
                lessons.forEach { append("- ").append(it.text).append('\n') }
            }
            if (facts.isNotEmpty()) {
                if (lessons.isNotEmpty()) append('\n')
                append("Facts about his world:\n")
                facts.takeLast(40).forEach { append("- ").append(it.text).append('\n') }
            }
        }.trim()
    }

    fun forSarah(): String {
        val all = _entries.value.filter { it.active }
        val lessons = if (_lessonsOn.value) all.filter { it.kind == Kind.Lesson } else emptyList()
        val facts = all.filter { it.kind == Kind.Fact }
        val flags = all.filter { it.kind == Kind.Flag }.takeLast(15)
        val words = all.filter { it.kind == Kind.Word }
        if (lessons.isEmpty() && facts.isEmpty() && flags.isEmpty() && words.isEmpty() && all.none { it.kind == Kind.Reminder }) return "your_notebook: empty so far."
        fun list(l: List<Entry>) = JSONArray(l.map { JSONObject().put("id", it.id).put("text", it.text).put("by", if (it.by == "ben") "Ben" else "you") })
        return "your_notebook: " + JSONObject().apply {
            if (lessons.isNotEmpty()) put("lessons_you_follow", list(lessons))
            if (facts.isNotEmpty()) put("facts_about_his_world", list(facts))
            if (flags.isNotEmpty()) put("flags_already_filed", list(flags))
            if (words.isNotEmpty()) put("words_his_speech_to_text_listens_for", JSONArray(words.map { it.text }))
            all.filter { it.kind == Kind.Reminder }.takeIf { it.isNotEmpty() }?.let { put("reminders_waiting_for_his_next_message", JSONArray(it.map { r -> r.text })) }
            if (!_lessonsOn.value) put("note", "Ben has your lessons turned off for now: don't add new ones.")
        }.toString()
    }

    private fun save() {
        val f = file ?: return
        runCatching {
            val tmp = java.io.File(f.parentFile, f.name + ".tmp")
            tmp.writeText(toJson(_entries.value).toString())
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    fun toJson(list: List<Entry>) = JSONArray(list.map { e ->
        JSONObject().put("id", e.id).put("kind", e.kind.key).put("text", e.text).put("t", e.t).put("by", e.by).apply { e.retired?.let { put("retired", it) } }
    })

    fun fromJson(a: JSONArray): List<Entry> = (0 until a.length()).mapNotNull { i ->
        val o = a.optJSONObject(i) ?: return@mapNotNull null
        val kind = Kind.of(o.optString("kind")) ?: return@mapNotNull null
        Entry(o.optString("id"), kind, o.optString("text"), o.optLong("t"), o.optString("by", "sarah"), o.optLong("retired", 0L).takeIf { it > 0 })
    }

    /** What she's told about the notebook (added to her instructions). */
    const val RULES = """Your notebook (your_notebook, at the end of these instructions) is how you look after the way you work, and Ben wants you to use it: he'd like you to keep getting better at talking with him and monitoring him on your own.
- lesson: guidance for yourself about how you talk, notice or monitor, learned from how things went (he corrected you, something you did landed badly, a pattern you keep missing). Write it as an instruction to yourself in one sentence. Lessons are words you read; they can't change the app's settings, alerts or safety, so never write one about those.
- fact: something about Ben's world you got wrong or learned and should keep (his dogs, his gear, his routines, his body's normal). One sentence.
- flag: something for the people building the app: a bug, a reading or count that can't be right, data you should have but don't, something he asked for that the app can't do. One sentence, specific, with what you saw.
- word: a name or term his speech-to-text should hear right: when he corrects a mishearing ("there was no Power Geese, I said Howard Hughes"), or uses a name that matters in his world (a person, a pet, his car's name, a place, a show) that came through wrong or might. {"add":"word","text":"Howard Hughes","heard":"Power Geese"}; "heard" only when you know what it came out as. Just the word or name, two to four words at most. The app gives these to his transcriber so it hears them right next time.
- reminder: when he asks you to remind him of something the next time he talks to you (or "later", "next time I message you"), say yes and write {"add":"reminder","text":"what to remind him of, in his words"}. Never tell him you can't set reminders or timers. His next message comes with reminders_he_asked_for: bring each one up naturally near the start of that reply, once; the app then clears it. You only speak when he writes or talks to you (and in stress check-ins), so when you tell him you'll do something later, like a summary after a visit, watching how something goes, or getting back to him, write a reminder for it the same turn so his next message brings it back, e.g. {"add":"reminder","text":"give him a summary of the visit, from when he sent the waiting room photo (use look_back)"}. When it comes due, actually do it (look_back for the readings) instead of just mentioning it (a promised summary that never came).
- finding: when he tells you about his body (a new mark, a bump, swelling, a change, how something healed), file it in his head-to-toe catalog: {"add":"finding","region":"<region key>","label":"a few words","detail":"one sentence in his words and yours","status":"new|changed|unchanged|resolved|baseline","concern":true only if it may need care}.
To write, end your reply with a line starting NOTEBOOK: then JSON, one object or a list: {"add":"lesson|fact|flag|word|reminder","text":"..."}, a finding as above, or {"retire":"<id>"} to drop one of yours that's wrong or no longer fits. The line is never shown or read aloud; he sees a small note that you wrote something, and he can undo it. Don't mention the notebook in your reply unless he asks. Write only when there's a real reason (most replies have no NOTEBOOK line), never duplicate what's already there, and when he corrects a fact, write the fact."""
}
