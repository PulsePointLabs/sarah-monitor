package com.pulsepointlabs.sarahmonitor.session

/**
 * 0.52: the words his speech-to-text should hear right: names, places and terms from his world (his car's name, his
 * friends, a movie he brings up). Sarah files them in her notebook when he corrects a mishearing or uses a name that
 * matters, and names in her facts count too. Sent to the transcriber as keywords (live) and in its prompt (whole
 * recording), so "Howard Hughes" stops coming out "Power Geese".
 */
object SpeechVocab {
    /** Most words sent at once (each is short; the transcribers take a modest list). */
    const val MAX = 80

    @Volatile var words: List<String> = emptyList()
        private set

    fun set(list: List<String>) { words = clean(list) }

    /** De-duplicated (case-insensitive), trimmed, short phrases only, newest kept when over [MAX]. Pure; unit-tested. */
    fun clean(list: List<String>): List<String> {
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        for (w in list.asReversed()) {
            val t = w.trim().trim('.', ',', ';', ':', '"', '\'').replace(Regex("\\s+"), " ")
            if (t.length < 2 || t.length > 40 || t.split(' ').size > 4) continue
            if (seen.add(t.lowercase())) out += t
            if (out.size >= MAX) break
        }
        return out.asReversed()
    }

    /** The sentence added to a transcription prompt, or "" when there are none. */
    fun promptLine(list: List<String> = words): String =
        if (list.isEmpty()) "" else " Names and words he uses: " + list.joinToString(", ") + "."

    private val NOT_NAMES = setOf(
        "i", "i'm", "i've", "i'll", "i'd", "he", "she", "his", "her", "him", "the", "a", "an", "and", "but", "or", "on", "in", "at", "of", "to",
        "it", "its", "it's", "that", "this", "when", "with", "for", "as", "so", "if", "not", "no", "yes", "ok", "okay",
        "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
        "january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december",
        "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "sept", "oct", "nov", "dec", "am", "pm", "us", "usa"
    )

    /**
     * Proper names in her facts ("His car is an old Ford Ranger he calls Bessie, and Sam, an EMT…" → Ford, Ranger,
     * Bessie, Sam, EMT): capitalized words that don't start a sentence, and short all-caps terms. Pure; unit-tested.
     */
    fun namesIn(fact: String): List<String> {
        val out = ArrayList<String>()
        val tokens = Regex("[A-Za-z][A-Za-z'\\-]*|[.!?;:]").findAll(fact).map { it.value }.toList()
        var sentenceStart = true
        for (tok in tokens) {
            if (tok in setOf(".", "!", "?", ";", ":")) { sentenceStart = true; continue }
            val bare = tok.removeSuffix("'s").removeSuffix("’s").trim('-', '\'')
            val acronym = bare.length in 2..6 && bare.all { it.isUpperCase() || it == '-' } && bare.any { it.isLetter() }
            val capital = bare.length >= 2 && bare[0].isUpperCase() && bare.drop(1).any { it.isLowerCase() }
            if ((acronym || (capital && !sentenceStart)) && bare.lowercase() !in NOT_NAMES) out += bare
            sentenceStart = false
        }
        return out.distinct()
    }
}
