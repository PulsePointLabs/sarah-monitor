package com.pulsepointlabs.sarahmonitor.session

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Times inside a long spoken note (0.59). A play-by-play ("stand by… stream started… still going… done") used to be
 * saved as one note at the time he started talking, so when something happened inside it was lost. The phone's own
 * recognizer times every word; each sentence of the transcript gets the time its first words were said.
 *
 * Pure; unit-tested.
 */
object PlayByPlay {
    data class Word(val atMs: Long, val word: String)
    data class Line(val atMs: Long, val text: String)

    /** A note gets times only when it runs this long and has at least two sentences. */
    const val MIN_SPAN_MS = 8_000L

    private val SENTENCE = Regex("(?<=[.!?])\\s+")
    private fun norm(w: String) = w.lowercase().replace(Regex("[^a-z0-9']"), "")

    /**
     * 0.71: where a recogniser word sits in the audio: its time is either since the recogniser was made or since its
     * last reset ([resetAt]), depending on version. The reading that lands inside this note ([lo]..[hi]) wins; when
     * neither does, null (the word is dropped, never placed minutes away). Pure; unit-tested.
     */
    fun sampleIn(sample: Long, resetAt: Long, lo: Long, hi: Long): Long? = when {
        sample in lo..hi -> sample
        resetAt + sample in lo..hi -> resetAt + sample
        else -> null
    }

    /** Only the words heard inside the note's own time ([fromMs] to [toMs], with a little slack). Pure; unit-tested. */
    fun inWindow(words: List<Word>, fromMs: Long, toMs: Long): List<Word> =
        words.filter { it.atMs in (fromMs - 3_000L)..(toMs + 3_000L) }

    /** Sentences of [text] with the time each began, or empty when it isn't a play-by-play. */
    fun lines(text: String, words: List<Word>): List<Line> {
        val sentences = text.trim().split(SENTENCE).map { it.trim() }.filter { s -> s.any { it.isLetterOrDigit() } }
        if (sentences.size < 2 || words.size < 4) return emptyList()
        val heard = words.sortedBy { it.atMs }
        if (heard.last().atMs - heard.first().atMs < MIN_SPAN_MS) return emptyList()
        val keys = heard.map { norm(it.word) }
        val total = sentences.sumOf { it.length }.coerceAtLeast(1)
        var cursor = 0
        var chars = 0
        val out = mutableListOf<Line>()
        for (s in sentences) {
            val sw = s.split(Regex("\\s+")).map(::norm).filter { it.isNotEmpty() }
            // Where its first words were heard (the cloud and the phone hear slightly differently: two words in a
            // row, else one word of three or more letters, from where the last sentence was found).
            var hit = -1
            for (i in cursor until keys.size) {
                val two = sw.size >= 2 && i + 1 < keys.size && keys[i] == sw[0] && keys[i + 1] == sw[1]
                // 0.71: one word alone only counts close by: a "well" twenty words on stole a line's time.
                val one = sw.isNotEmpty() && sw[0].length >= 3 && keys[i] == sw[0] && i - cursor <= 6
                if (two || one) { hit = i; break }
                if (i - cursor > 25) break
            }
            val first = heard.first().atMs; val last = heard.last().atMs
            val prev = out.lastOrNull()?.atMs ?: first
            // 0.71: times only go forward. A first word found earlier than the line before it (the same word said
            // twice) is placed by how far through the note it is instead (lines came out of order).
            val found = if (hit >= 0 && heard[hit].atMs >= prev) heard[hit].atMs else null
            if (found != null) cursor = hit + 1
            val at = found ?: (first + (last - first) * chars / total).coerceIn(prev, maxOf(prev, last))
            out += Line(at, s)
            chars += s.length
        }
        return out
    }

    private val STAMP_LINE = Regex("^\\d{1,2}:\\d{2}:\\d{2} [AP]M  .*$")

    /** 0.70: his note as the chat shows it: the timed lines are for Sarah and the review, not the bubble. Pure; unit-tested. */
    fun shown(note: String): String {
        val lines = note.lines()
        if (lines.none { STAMP_LINE.matches(it) }) return note
        val head = lines.filterNot { STAMP_LINE.matches(it) }.joinToString("\n").trim()
        // The timed lines are every sentence he said; the tidied note above them can come up short (one dropped
        // "Sarah, we just discussed this…"). Show whichever kept more of his words, without the times.
        val said = lines.filter { STAMP_LINE.matches(it) }.joinToString(" ") { it.substringAfter("M  ").trim() }
        fun words(t: String) = t.split(Regex("\\s+")).count { it.isNotBlank() }
        return if (words(said) > words(head)) said else head
    }

    /** "9:41:07 PM  Stream started." one per line, to add under the note; null when it isn't a play-by-play. */
    fun stamps(text: String, words: List<Word>, zone: ZoneId = ZoneId.systemDefault()): String? {
        val l = lines(text, words).ifEmpty { return null }
        val f = DateTimeFormatter.ofPattern("h:mm:ss a", Locale.US)
        return l.joinToString("\n") { "${Instant.ofEpochMilli(it.atMs).atZone(zone).format(f)}  ${it.text}" }
    }
}
