package com.pulsepointlabs.sarahmonitor.audio

import kotlin.math.roundToInt

/**
 * 0.65: live numbers in what Sarah says. A line is written seconds before she gets to its number (Claude writing it,
 * the voice being made, the words in front of it), and a rising stress or heart rate has moved on by then: she said
 * 54 while the screen read 58. A line now carries a slot instead of the number, `{stress}`, and the number is read
 * from the same value the screen shows right as she reaches it (see [SarahVoice]).
 *
 * Slots:
 *  - `{key}`: the value on screen now (hr, stress, rmssd, load, breath) or a word for it (stresslevel).
 *  - `{key^B}`: how far it is above B now ("up {hr^93}"); `{key_B}`: how far below B.
 *  - `|text` at the end: what to say when the reading is gone (strap off) or a change no longer goes that way.
 *
 * Within one line, the first slot of a key reads it live and later ones reuse that reading, so "{hr}, up {hr^93}"
 * always adds up. Lines are written with the reading first for that reason. Pure apart from [live]; unit-tested.
 */
object LiveSlots {
    sealed class Part {
        data class Text(val text: String) : Part()
        data class Live(val key: String, val op: Char?, val base: Double?, val fallback: String?) : Part()
    }

    /** The readings a slot can name, as the screen shows them. */
    val KEYS = setOf("hr", "stress", "stresslevel", "rmssd", "load", "breath")
    private val SLOT = Regex("\\{([a-z]+)(?:([\\^_])(-?\\d+(?:\\.\\d+)?))?(?:\\|([^{}]*))?\\}")

    fun parse(text: String): List<Part> {
        val out = mutableListOf<Part>()
        var at = 0
        for (m in SLOT.findAll(text)) {
            val key = m.groupValues[1]
            if (key !in KEYS) continue
            if (m.range.first > at) out += Part.Text(text.substring(at, m.range.first))
            out += Part.Live(key, m.groupValues[2].firstOrNull(), m.groupValues[3].toDoubleOrNull(), m.groups[4]?.value)
            at = m.range.last + 1
        }
        if (at < text.length) out += Part.Text(text.substring(at))
        return out
    }

    fun has(text: String): Boolean = parse(text).any { it is Part.Live }

    /** The number key a slot reads (the level word reads stress). */
    fun source(key: String) = if (key == "stresslevel") "stress" else key

    /** The value as the screen prints it. */
    fun format(key: String, v: Double): String = when (key) {
        "rmssd", "breath" -> "%.0f".format(v)
        else -> v.roundToInt().toString()
    }

    /**
     * One line's readings: the first read of each key is kept for the rest of the line. [read] gives a key's value now
     * (null = none on screen).
     */
    class Reading(private val read: (String) -> Double?) {
        private val seen = HashMap<String, Double?>()
        fun value(key: String): Double? = seen.getOrPut(key) { read(key) }

        /** What to say for [slot] right now. */
        fun say(slot: Part.Live): String {
            val v = value(source(slot.key)) ?: return slot.fallback ?: "--"
            return when {
                slot.key == "stresslevel" -> stressWord(v.roundToInt())
                slot.op == '^' && slot.base != null -> (v - slot.base).roundToInt().takeIf { it >= 1 }?.toString() ?: slot.fallback ?: "0"
                slot.op == '_' && slot.base != null -> (slot.base - v).roundToInt().takeIf { it >= 1 }?.toString() ?: slot.fallback ?: "0"
                else -> format(slot.key, v)
            }
        }
    }

    /** The stress word the Stress overlay shows, lower case for speech. */
    fun stressWord(score: Int): String = com.pulsepointlabs.sarahmonitor.overlay.StateWords.stress(score)!!.text.lowercase()

    /** Every slot filled from [read] at once (the text shown on screen, or a voice that can't wait for each one). */
    fun resolve(text: String, read: (String) -> Double?): String {
        val r = Reading(read)
        return parse(text).joinToString("") { p -> when (p) { is Part.Text -> p.text; is Part.Live -> r.say(p) } }
    }

    /** [text] with its slots filled from the screen now. */
    fun now(text: String): String = if (text.indexOf('{') < 0) text else sameIsHolding(resolve(text, ::live))

    private val SAME = Regex("""\b(?:(?:up|down|back up|back down)(?: (?:a little|a touch|a hair|slightly))? to |at )(\d+(?:\.\d+)?)((?: ?(?:milliseconds|ms|bpm|beats a minute))?),? from \1\b(?:(?: ?(?:milliseconds|ms|bpm))?)""")
    private val SAME_BARE = Regex("""\b(\d+(?:\.\d+)?)((?: ?(?:milliseconds|ms|bpm))?),? (?:up |down )?from \1\b(?:(?: ?(?:milliseconds|ms|bpm))?)""")

    /**
     * 0.71.1: a live slot can fill with the same number it's compared with ("HRV up a little to 6 milliseconds from 6",
     * Dec 13 11:22 PM). Said that way it's nonsense: it's holding. Pure; unit-tested.
     */
    fun sameIsHolding(text: String): String =
        SAME_BARE.replace(SAME.replace(text) { m -> "holding at ${m.groupValues[1]}${m.groupValues[2]}" }) { m -> "${m.groupValues[1]}${m.groupValues[2]}, holding" }

    /**
     * A line Claude wrote: `{stress}` gets the number it was given as its fallback; if it wrote the number itself
     * instead ([value], standing alone, and [literal]: only where the line can't mean any other number), that becomes
     * the slot. Anything else in braces is left as plain words.
     */
    fun fromModel(text: String, key: String, value: String, literal: Boolean = true): String {
        var out = text.replace(Regex("\\{$key\\}"), "{$key|$value}")
        if (literal && !has(out)) out = out.replaceFirst(Regex("(?<![\\d.])${Regex.escape(value)}(?![\\d.]|\\s*(?:%|percent|ms|minutes?|seconds?))"), "{$key|$value}")
        return plainBraces(out)
    }

    /** Braces that aren't a slot read as their words ({hr} and its kin stay). */
    fun plainBraces(text: String): String =
        text.replace(Regex("\\{([^{}|]*)\\}")) { m -> if (m.groupValues[1].takeWhile { it.isLetter() } in KEYS) m.value else m.groupValues[1] }

    /** The reading the screen shows now, by key. */
    fun live(key: String): Double? {
        val hub = com.pulsepointlabs.sarahmonitor.core.MonitorHub
        val heart = hub.heart.value
        val fresh = heart.updatedAtMs?.let { System.currentTimeMillis() - it < 5_000L } == true
        return when (key) {
            "hr" -> heart.heartRate?.takeIf { fresh }?.toDouble()
            "stress" -> hub.stress.value.score?.toDouble()
            "rmssd" -> heart.rmssdMs
            "load" -> heart.load.score?.toDouble()
            "breath" -> hub.response.value.breathsPerMin
            else -> null
        }
    }
}

/**
 * How a line with live numbers is cut up for her voice: the words between the numbers are made ahead (all at once, so
 * she starts no later than before) and each number is its own short clip, picked when she reaches it. Pure; unit-tested.
 */
object LivePlan {
    /** Her voice's raw audio: 24 kHz, 16-bit, mono. */
    const val RATE = 24_000

    /** What to have her voice say for a stretch of words: without the punctuation and spaces at its ends (those become pauses). */
    fun words(text: String): String = text.trim().trimStart(',', ';', ':', '.', '!', '?', '—', '-', ' ').trim()

    /** The pause at a join, from the punctuation either side of it: a sentence end, a clause, or straight on. */
    fun pauseMs(before: String, after: String): Int {
        val seam = before.takeLastWhile { !it.isLetterOrDigit() } + after.takeWhile { !it.isLetterOrDigit() }
        return when {
            seam.any { it in ".!?" } -> 330
            seam.any { it in ":;—" } -> 230
            seam.contains(',') -> 170
            else -> 45
        }
    }

    /** The clip for a number: with a full stop when it ends the sentence, so it falls like the end of one. */
    fun numberClip(value: String, after: String): String {
        val next = after.trimStart().firstOrNull()
        return if (next == null || next in ".!?") "$value." else value
    }

    /** Readings worth having ready for a slot: what it reads now and either side of it (stress words: all four). */
    fun candidates(slot: LiveSlots.Part.Live, now: Double?): List<String> {
        if (slot.key == "stresslevel") return listOf("calm", "mild", "elevated", "high").let { all ->
            now?.let { v -> LiveSlots.stressWord(v.toInt()).let { w -> listOf(w) + (all - w) } } ?: all
        }
        val v = now ?: return emptyList()
        val center = when {
            slot.op == '^' && slot.base != null -> v - slot.base
            slot.op == '_' && slot.base != null -> slot.base - v
            else -> v
        }
        val c = Math.round(center).toInt()
        // Nearest first: the one it reads now, then outward.
        return (0..SPREAD).flatMap { d -> if (d == 0) listOf(c) else listOf(c + d, c - d) }.filter { it >= if (slot.op != null) 1 else 0 }.map { it.toString() }
    }
    const val SPREAD = 5

    /** How many of a slot's readings (nearest first) are fetched right away rather than queued: now and ±3. */
    const val URGENT = 7

    /** A clip to have ready for a line: [line] pieces are words (the line cache), the rest numbers and stress words. */
    data class Fetch(val text: String, val urgent: Boolean, val line: Boolean)

    /** How one number went: whether its clip was ready, how long she waited for it, and how much audio was still queued. */
    data class NumberNote(val said: String, val ready: Boolean, val waitedMs: Long, val bufferedMs: Long, val clip: Boolean) {
        /** Silence he heard before it: the wait beyond what was still playing. */
        val gapMs: Long get() = (waitedMs - bufferedMs).coerceAtLeast(0L)
    }

    /** The voice log's account of a live line in her voice (0.67). Pure; unit-tested. */
    fun report(notes: List<NumberNote>): String {
        val gaps = notes.filter { it.gapMs >= 40 || !it.clip }
        val head = if (gaps.isEmpty()) "her voice, tight" else "her voice, DEAD AIR " + gaps.joinToString(", ") { if (!it.clip) "${it.said}: phone voice" else "${it.said}: ${it.gapMs} ms" }
        return head + " · numbers " + notes.joinToString(", ") { n -> n.said + if (n.ready) " ready" else " fetched in ${n.waitedMs} ms" }
    }

    /** Which lane a clip is fetched in: words straight out, likely readings a few at a time, spares after (0.67). */
    fun lane(f: Fetch): ClipQueue.Lane = when {
        f.line -> ClipQueue.Lane.Now
        f.urgent -> ClipQueue.Lane.Soon
        else -> ClipQueue.Lane.Spare
    }

    /** The text after slot [i], whose punctuation decides the clip's ending. */
    fun after(parts: List<LiveSlots.Part>, i: Int): String = (parts.getOrNull(i + 1) as? LiveSlots.Part.Text)?.text ?: ""

    /**
     * 0.65.1: everything a line needs, most needed first. The words and every slot's reading as it is now (and ±3) go
     * straight out together; the rest of the spread is queued, the slot she reaches first first. 0.65.0 queued a
     * slot's whole spread before the next slot's, so a stress word or an alert's second number sat behind eleven spare
     * clips and she stopped for about a second waiting for it.
     */
    fun prefetch(parts: List<LiveSlots.Part>, now: (String) -> Double?): List<Fetch> {
        val out = LinkedHashMap<String, Fetch>()
        parts.forEach { p -> if (p is LiveSlots.Part.Text) words(p.text).takeIf { it.isNotEmpty() }?.let { out.putIfAbsent("w|$it", Fetch(it, true, true)) } }
        val lists = parts.mapIndexedNotNull { i, p ->
            (p as? LiveSlots.Part.Live)?.let { s -> candidates(s, now(LiveSlots.source(s.key))).map { numberClip(it, after(parts, i)) } }
        }
        // Close readings for every slot, a rank at a time; then the far ones, the slot she reaches first first.
        for (rank in 0 until URGENT) lists.forEach { l -> l.getOrNull(rank)?.let { t -> out.putIfAbsent("n|$t", Fetch(t, true, false)) } }
        lists.forEach { l -> l.drop(URGENT).forEach { t -> out.putIfAbsent("n|$t", Fetch(t, false, false)) } }
        return out.values.toList()
    }

    /**
     * The pause written before each part that makes sound (null for parts that make none), from the punctuation at the
     * join. One pause per join, never two: playback writes exactly these.
     */
    fun pauses(parts: List<LiveSlots.Part>): List<Int?> {
        val text = StringBuilder()
        var wrote = false
        return parts.map { p ->
            when (p) {
                is LiveSlots.Part.Text -> {
                    val sounds = words(p.text).isNotEmpty()
                    val ms = if (!sounds) null else if (wrote) pauseMs(text.toString(), p.text) else 0
                    text.append(p.text)
                    if (sounds) wrote = true
                    ms
                }
                is LiveSlots.Part.Live -> {
                    val ms = if (wrote) pauseMs(text.toString(), "") else 0
                    text.append('0') // a reading is letters or digits: the join's punctuation is the same whatever it says
                    wrote = true
                    ms
                }
            }
        }
    }

    /** [pcm] without the near-silence her voice adds at each end, keeping a few ms so a word's start and tail aren't clipped. */
    fun trim(pcm: ShortArray, threshold: Int = 450, keepMs: Int = 25): ShortArray {
        val first = pcm.indexOfFirst { kotlin.math.abs(it.toInt()) > threshold }
        if (first < 0) return ShortArray(0)
        val last = pcm.indexOfLast { kotlin.math.abs(it.toInt()) > threshold }
        val keep = RATE * keepMs / 1000
        return pcm.copyOfRange((first - keep).coerceAtLeast(0), (last + keep + 1).coerceAtMost(pcm.size))
    }

    fun silence(ms: Int) = ShortArray(RATE * ms / 1000)
}
