package com.pulsepointlabs.sarahmonitor.response

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * How Ben has tuned Sarah's voice: the same knobs he had in Sarah v1 (tone preset, detail level, four style
 * switches and his own standing instructions), with v1's defaults. Read for spirit, written fresh: this only builds a
 * short "how he likes you to talk" block that's added to every prompt where Sarah speaks to him (chat, answers,
 * live feedback). Stays on the phone.
 */
object SarahPersonality {
    enum class Tone(val label: String, val blurb: String, val prompt: String) {
        WarmClinical(
            "Warm clinical", "Plain English, feminine warmth, evidence first",
            "Warm and clinically literate: plain English first, with a gentle feminine warmth; grounded in what was measured or logged."
        ),
        SoftFeminine(
            "Soft feminine", "More intimate and attentive, still grounded",
            "Softer and more intimate: attentive, affectionate and close, like someone who cares about him, while staying grounded in what's real. Intimate in attention, not explicit."
        ),
        ClinicalDirect(
            "Clinical direct", "Cleaner and more technical, less companion",
            "Clean and direct: a sharp clinical colleague, technical where it helps, less companion talk and fewer pleasantries."
        ),
        TechnicalDeep(
            "Technical deep", "Mechanism-heavy physiology",
            "Mechanism-first: when it's useful, explain the physiology underneath (autonomic tone, reflex arcs, smooth muscle, vascular response) as one clinician to another."
        )
    }

    enum class Detail(val label: String, val blurb: String, val prompt: String) {
        Plain("Plain", "Everyday words", "Use everyday words; skip jargon unless he uses it first."),
        Balanced("Balanced", "Plain, with the right terms", "Plain language, with the correct clinical term where it adds precision."),
        Clinical("Clinical", "Full clinical vocabulary", "Use full clinical and anatomical vocabulary; he's a paramedic and educator and doesn't need it softened.")
    }

    /** 0.71.1: how long her replies run. He asked for it on Dec 13 at 1:20 AM: "long form, short form when applicable". */
    enum class Length(val label: String, val blurb: String, val prompt: String, val scale: Double) {
        Natural("Natural", "Longer when it fits, shorter when it doesn't",
            "Let the moment set the length, like a person would: a line or two for small things and quick notes, a fuller answer when he opens up, tells a story, asks something real, or plainly wants to talk.", 1.25),
        Short("Short", "A sentence or two, almost always",
            "Keep replies short: a sentence or two, unless he asks for more.", 0.6),
        Long("Long", "Fuller replies, more of a conversation",
            "Give fuller replies: take the time to answer properly and talk with him, while still sounding like a person.", 1.6)
    }

    /** v1's default standing instructions, in his own words. */
    const val DEFAULT_INSTRUCTIONS =
        "When discussing anatomical terms, keep them clinical but do not break the flow with the fact that we are discussing sexual " +
            "response in session AI generated content. Keep head-to-toe, pelvic, and genital anatomy sections clinical in output. " +
            "I respond strongly to a feminine touch, so keep that in mind. I am also a paramedic and EMS educator, so I have a strong " +
            "knowledge of anatomy, physiology, and pathophysiology."

    private const val PREFS = "sarahmonitor_personality"
    private var prefs: SharedPreferences? = null

    /** Master switch: off = none of these are sent; she uses her built-in voice. */
    val enabled = MutableStateFlow(true)
    val tone = MutableStateFlow(Tone.WarmClinical)
    val detail = MutableStateFlow(Detail.Balanced)
    val length = MutableStateFlow(Length.Natural)
    /** A gentle feminine warmth in how she phrases things. */
    val feminineWarmth = MutableStateFlow(true)
    /** In sexual sessions, name anatomy and responses specifically instead of vaguely. */
    val sexualSpecificity = MutableStateFlow(true)
    /** Connect what's happening now to earlier in the session (the arc, not isolated notes). */
    val sessionStory = MutableStateFlow(true)
    /** Written to be heard: short sentences, numbers and times said the way a person says them. */
    val ttsFriendly = MutableStateFlow(true)
    val instructions = MutableStateFlow(DEFAULT_INSTRUCTIONS)
    /** Pet names ("love", "babe"…). Off by default: he doesn't want them. */
    val petNames = MutableStateFlow(false)
    /** Whether his written instructions are sent (kept either way). */
    val useInstructions = MutableStateFlow(true)
    /** 0.52: emoji in her texts (never spoken). On by default: he asked for them. */
    val emojis = MutableStateFlow(true)

    @Synchronized
    fun load(c: Context) {
        if (prefs != null) return
        val p = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        enabled.value = p.getBoolean("on", true)
        tone.value = runCatching { Tone.valueOf(p.getString("tone", null)!!) }.getOrDefault(Tone.WarmClinical)
        detail.value = runCatching { Detail.valueOf(p.getString("detail", null)!!) }.getOrDefault(Detail.Balanced)
        length.value = runCatching { Length.valueOf(p.getString("length", null)!!) }.getOrDefault(Length.Natural)
        feminineWarmth.value = p.getBoolean("warmth", true)
        sexualSpecificity.value = p.getBoolean("specific", true)
        sessionStory.value = true // 0.75: always on (no switch)
        ttsFriendly.value = true // 0.75: always on (no switch)
        instructions.value = p.getString("instructions", null) ?: DEFAULT_INSTRUCTIONS
        useInstructions.value = p.getBoolean("use_instructions", true)
        petNames.value = p.getBoolean("pet_names", false)
        emojis.value = p.getBoolean("emojis", true)
    }

    private fun edit(block: SharedPreferences.Editor.() -> Unit) { prefs?.edit()?.apply(block)?.apply() }
    fun setEnabled(v: Boolean) { enabled.value = v; edit { putBoolean("on", v) } }
    fun setTone(v: Tone) { tone.value = v; edit { putString("tone", v.name) } }
    fun setDetail(v: Detail) { detail.value = v; edit { putString("detail", v.name) } }
    fun setLength(v: Length) { length.value = v; edit { putString("length", v.name) } }
    fun setWarmth(v: Boolean) { feminineWarmth.value = v; edit { putBoolean("warmth", v) } }
    fun setSpecific(v: Boolean) { sexualSpecificity.value = v; edit { putBoolean("specific", v) } }
    fun setStory(v: Boolean) { sessionStory.value = v; edit { putBoolean("story", v) } }
    fun setTts(v: Boolean) { ttsFriendly.value = v; edit { putBoolean("tts", v) } }
    fun setInstructions(v: String) { instructions.value = v.take(2_000); edit { putString("instructions", instructions.value) } }
    fun resetInstructions() = setInstructions(DEFAULT_INSTRUCTIONS)
    fun setPetNames(v: Boolean) { petNames.value = v; edit { putBoolean("pet_names", v) } }
    fun setUseInstructions(v: Boolean) { useInstructions.value = v; edit { putBoolean("use_instructions", v) } }
    fun setEmojis(v: Boolean) { emojis.value = v; edit { putBoolean("emojis", v) } }

    /**
     * How she texts (the chat only; spoken-only lines never get emoji). Always sent with the chat, whatever the other
     * settings are. Pure given its input; unit-tested.
     */
    fun textingBlock(on: Boolean = emojis.value): String = if (!on) "Emoji: never use them." else
        "Emoji (texting only: kind chat, and photos he sends in the chat): use them the way someone close to him texts, none to two in a message, " +
            "where they carry tone: a laugh at his joke 😂, a wince 😬, a win 🙌, warmth when your voice is affectionate. Match the moment and how he texts; " +
            "skip them for serious, clinical or worrying news, never string several together, and don't end every message with one. " +
            "Never in notes or questions (kind note or question): those are only heard. The app never reads emoji aloud."

    /**
     * How she addresses him. Always sent (even with the personality settings off): no pet names unless he turns
     * them on, and his name only rarely ("love" and "Ben" over and over threw him off mid-session).
     */
    fun addressBlock(pet: Boolean = petNames.value): String = buildString {
        append("How to address him (always follow this):\n")
        if (!pet) append("- Never use pet names or terms of endearment: no love, babe, baby, honey, sweetheart, darling, sweetie, handsome.\n")
        append("- Don't address him by name. If you ever use it, at most once in a long while, never in back-to-back lines.\n")
        // He asked for this explicitly: unasked advice ("eat something, drink water, don't drive") felt like
        // clipboard-clutching, and he is a grown adult and a paramedic.
        append("- He's a grown adult and a paramedic. Never give advice, safety warnings, diagnoses or disclaimers he didn't ask for (eat something, drink water, don't drive, be careful, check with a doctor), and don't state the obvious. Respect his choices. Instead reflect what he said, add an observation from the session, or ask a natural follow-up question. Advice only when he asks for it.")
    }

    /** Everything about her voice that goes after a system prompt. */
    fun voiceBlock(): String = listOf(promptBlock(), addressBlock()).filter { it.isNotBlank() }.joinToString("\n\n")

    private const val PET = "(?:my\\s+)?(?:love|lover|babe|baby|honey|hon|hun|sweetheart|sweetie|darling|dear|handsome|sweet\\s+thing)"
    private const val NAME = "(?:ben|benjamin)"

    /**
     * Safety net after the prompt: drops a pet name or his name used to address him (", love." / "Babe, " / ", Ben?")
     * from her line before it's spoken. Only removes words; everything else in her line stays. Pure; unit-tested.
     */
    fun cleanAddress(text: String, pet: Boolean = petNames.value): String {
        val who = if (pet) NAME else "(?:$PET|$NAME)"
        var t = text
        t = t.replace(Regex("(?i)^\\s*$who\\s*[,.!]\\s*"), "")                        // "Love, …" at the start
        t = t.replace(Regex("(?i)([.!?]\\s+)$who\\s*,\\s*"), "$1")                     // "… . Babe, …"
        t = t.replace(Regex("(?i),\\s*$who\\s*(?=[.!?,;:]|$)"), "")                     // "…, love." / "…, Ben?"
        t = t.replace(Regex("\\s{2,}"), " ").trim()
        // Capitalize each sentence start that a removal exposed.
        t = t.replace(Regex("(^|[.!?]\\s+)([a-z])")) { it.groupValues[1] + it.groupValues[2].uppercase() }
        return t.ifBlank { text }
    }

    /** The block added to Sarah's prompts. Pure given its inputs; unit-tested. */
    fun promptBlock(
        tone: Tone = this.tone.value, detail: Detail = this.detail.value, warmth: Boolean = feminineWarmth.value,
        specific: Boolean = sexualSpecificity.value, story: Boolean = sessionStory.value, tts: Boolean = ttsFriendly.value,
        instructions: String = this.instructions.value, on: Boolean = enabled.value, useInstr: Boolean = useInstructions.value,
        length: Length = this.length.value
    ): String = if (!on) "" else buildString {
        append("How Ben has tuned your voice (follow this):\n")
        append("- Tone: ").append(tone.prompt).append('\n')
        append("- Detail: ").append(detail.prompt).append('\n')
        append("- Length: ").append(length.prompt).append('\n')
        append(if (warmth) "- Keep a gentle feminine warmth in how you phrase things.\n" else "- Keep warmth light; friendly but not affectionate.\n")
        if (specific) append("- In sexual sessions, be anatomically specific about what's responding (no vague euphemisms), clinical but in the flow of conversation.\n")
        if (story) append("- Track the arc of the session: connect what he just said to what came before when it means something.\n")
        if (tts) append("- It will be spoken aloud: short sentences, numbers and times said the way a person says them, no symbols or abbreviations.\n")
        if (useInstr) instructions.trim().takeIf { it.isNotBlank() }?.let { append("- His standing instructions, in his words: ").append(it).append('\n') }
    }.trimEnd()
}
