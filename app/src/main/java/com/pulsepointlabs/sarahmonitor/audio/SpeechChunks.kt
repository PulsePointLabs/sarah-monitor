package com.pulsepointlabs.sarahmonitor.audio

/**
 * 0.76.5: a long reply in pieces at sentence ends. OpenAI's voice takes at most 4096 characters a request, and one
 * long clip takes long to make before she can start; pieces let her start on the first while the next is made.
 * Pure; unit-tested.
 */
object SpeechChunks {
    const val FIRST = 400
    const val REST = 1_500

    fun split(text: String, first: Int = FIRST, rest: Int = REST): List<String> {
        val t = text.trim()
        if (t.length <= first) return listOf(t)
        // Sentences, keeping their ending punctuation; a sentence too long on its own is cut at a comma or space.
        val sentences = Regex("(?<=[.!?…])\\s+").split(t).filter { it.isNotBlank() }.flatMap { s -> hardWrap(s.trim(), rest) }
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        for (s in sentences) {
            val cap = if (out.isEmpty()) first else rest
            if (cur.isNotEmpty() && cur.length + 1 + s.length > cap) { out += cur.toString(); cur.clear() }
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(s)
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }

    private fun hardWrap(s: String, max: Int): List<String> {
        if (s.length <= max) return listOf(s)
        val out = mutableListOf<String>()
        var rest = s
        while (rest.length > max) {
            val cut = rest.lastIndexOf(", ", max).takeIf { it > max / 2 }?.plus(1) ?: rest.lastIndexOf(' ', max).takeIf { it > max / 2 } ?: max
            out += rest.substring(0, cut).trim(); rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }
}
