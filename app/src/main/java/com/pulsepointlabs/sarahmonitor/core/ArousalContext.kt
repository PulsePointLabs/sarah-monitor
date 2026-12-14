package com.pulsepointlabs.sarahmonitor.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether he has told Sarah, in his own words, that he's aroused right now (watching adult content, turned on,
 * stroking...), outside or inside a recording. While it holds, a tight HRV and a raised heart rate are arousal, not
 * stress: the stress coaching stays quiet, the stress readings say "Aroused" in pink, and Sarah's replies know it.
 *
 * It starts at his latest such words and lasts [HOLD_MS] from them; each new mention restarts it. He ends it by saying
 * so ("stopped watching", "turned it off", "done", "came") or by saying he's doing something else now (0.64). Talk
 * about the label itself ("stress says aroused") doesn't start it. A plan ("I'll masturbate later") doesn't start it, nor
 * does a negation ("not watching porn"). Pure apart from the [active] flow; unit-tested.
 */
object ArousalContext {
    /** 0.64: 30 minutes (was 45) from his latest words about it; with nothing newer it goes back to plain stress. */
    const val HOLD_MS = 30 * 60_000L

    /** Arousal right now. Bare "masturbate" is a plan; the -ing form is now. */
    private val ON = Regex(
        "\\b(porn\\w*|adult (?:content|videos?|clips?|material|site)|x-?rated|nsfw|onlyfans|sex (?:video|scene|tape)s?|" +
            "masturbating|jerking(?: off)?|stroking|edging|horny|turned on|aroused|getting hard|hard[- ]?on|" +
            "(?:have|got|getting) an erection|erection (?:is )?(?:building|forming|coming)|making out|foreplay|having sex)\\b",
        RegexOption.IGNORE_CASE
    )
    private val OFF = Regex(
        "\\b(?:stopped|stop|done|finished|turned (?:it |that )?off|closed|switched off|no longer|not anymore|put (?:it |that )?away|enough)\\b" +
            "[^.!?]{0,30}\\b(?:porn\\w*|videos?|watching|masturbating|content|clips?|stroking|edging|it)\\b|" +
            "\\bturned (?:it|that|the (?:video|porn|tv|screen)) off\\b|\\bclosed (?:it|the (?:video|tab|site))\\b|" +
            "\\b(?:i )?(?:just )?(?:came|ejaculated|climaxed|finished off)\\b|\\b(?:soft|limp) (?:now|again)\\b",
        RegexOption.IGNORE_CASE
    )
    /**
     * 0.64: talking about the app's word isn't being aroused ("stress says aroused", "watching my arousal be
     * considered stress"). A match right after one of these is ignored.
     */
    private val META = Regex("\\b(?:it says|it said|shows?|showing|showed|reads|considered|labell?ed|calls?|called|flagged|marked|stress|overlay|app|card)\\b[\\w\\s']{0,12}$", RegexOption.IGNORE_CASE)
    /**
     * 0.64: he says he's doing something else now ("I'm organizing the cottage", "back to work"): that's the new
     * context, so it ends, unless the same sentence still says he's aroused.
     */
    private val MOVED_ON = Regex(
        "\\b(?:i'?m|i am|now|back to)\\s+(?:now\\s+|just\\s+|back\\s+|going\\s+to\\s+)?(?:organiz|clean|cook|eat|work|driv|walk|shower|study|nap|sleep|go(?:ing)? to bed|" +
            "do(?:ing)? (?:chores|laundry|dishes)|chores|laundry|dishes|teach|grad|cod|program|errand|shop)\\w*",
        RegexOption.IGNORE_CASE
    )
    /**
     * 0.71.1: a story from his past isn't now. "We were on the swing set one day... exploring our bodies, masturbating"
     * (Dec 14, 12:06 AM, about his first girlfriend) turned the stress card to Aroused for half an hour.
     */
    private val PAST = Regex(
        "\\b(?:we were|i was|she was|he was|they were|we used to|i used to|used to|years ago|back then|as a kid|when i was|when we were|" +
            "the first time|first girlfriend|first lover|i remember|i'?ll never forget|never forget|growing up|in high school|in college|had been|we did|we played)\\b",
        RegexOption.IGNORE_CASE
    )
    private val NEGATION = Regex("\\b(?:not|never|no|isn'?t|aren'?t|wasn'?t|don'?t|didn'?t|won'?t|without)\\b[\\w\\s']{0,14}$", RegexOption.IGNORE_CASE)

    /** What one sentence of his says: true = aroused now, false = it ended, null = neither. */
    fun read(text: String): Boolean? {
        var verdict: Boolean? = null
        text.split(Regex("(?<=[.!?])\\s+")).forEach { s ->
            if (OFF.containsMatchIn(s)) { verdict = false; return@forEach }
            val m = ON.findAll(s).firstOrNull { val before = s.substring(0, it.range.first); !NEGATION.containsMatchIn(before) && !META.containsMatchIn(before) && !PAST.containsMatchIn(before) }
            if (m != null) verdict = true
            else if (MOVED_ON.containsMatchIn(s)) verdict = false
        }
        return verdict
    }

    /** The words that started it and when, or null when it isn't in force at [now]. [words] are his, oldest first. */
    data class State(val sinceMs: Long, val words: String)
    fun state(words: List<Pair<Long, String>>, now: Long): State? {
        var on: State? = null
        words.sortedBy { it.first }.forEach { (t, text) ->
            if (t > now) return@forEach
            when (read(text)) {
                true -> on = State(t, text.take(200))
                false -> on = null
                null -> Unit
            }
        }
        return on?.takeIf { now - it.sinceMs <= HOLD_MS }
    }

    private val _active = MutableStateFlow<State?>(null)
    val active: StateFlow<State?> = _active.asStateFlow()

    /** His own recent words: chat lines and spoken or typed notes. */
    private fun hisWords(now: Long): List<Pair<Long, String>> {
        val chat = runCatching { com.pulsepointlabs.sarahmonitor.response.SarahMemory.recent(40) }.getOrDefault(emptyList())
            .filter { it.who != "sarah" && now - it.t <= HOLD_MS }.map { it.t to it.text }
        val notes = runCatching { MonitorHub.sessionEvents() }.getOrDefault(emptyList())
            .filter { it.note.isNotBlank() && now - it.timestampMs <= HOLD_MS }.map { it.timestampMs to it.note }
        return chat + notes
    }

    /** Re-read on every heart update (cheap: a few dozen short strings). */
    fun refresh(now: Long = System.currentTimeMillis()): State? {
        val s = state(hisWords(now), now)
        if (s != _active.value) _active.value = s
        return s
    }

    /** For Sarah's prompts. */
    fun forSarah(now: Long = System.currentTimeMillis()): org.json.JSONObject? = _active.value?.let {
        org.json.JSONObject().put("he_said", it.words).put("minutes_ago", ((now - it.sinceMs) / 6_000L) / 10.0)
            .put("meaning", "He told you he's aroused right now. A raised heart rate and a tight HRV are arousal, not stress. Don't coach him to relax or ask what's worrying him.")
    }
}
