package com.pulsepointlabs.sarahmonitor.session

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.pulsepointlabs.sarahmonitor.core.ClaudeText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Hands-free settings: say "Sarah, …" during a recording to log an event without touching anything. */
object HandsFreeSettings {
    private var prefs: SharedPreferences? = null
    val enabled = MutableStateFlow(false)
    /** Sarah says back what she logged ("Logged: resistance, 3 out of 10"). */
    val sayBack = MutableStateFlow(true)
    /** Listen through a Bluetooth headset's mic. Off by default: it switches the headset to call-quality audio. */
    val headsetMic = MutableStateFlow(false)
    /** Sarah answers in her own words (and remembers) instead of a plain "Logged: …". */
    val talk = MutableStateFlow(true)
    /** Show the pop-up after each logged event (what was filed and her reply). Everything is stored either way. */
    val popups = MutableStateFlow(true)
    /**
     * Always listening (0.45.0): during a recording she takes what he says as a note without "Sarah". The phone decides
     * first (real words, close-mic loudness, she isn't talking); moans, breathing and room sound never reach her.
     */
    val alwaysListen = MutableStateFlow(false)
    /**
     * Listens for "Sarah" when nothing is recording too (0.46.0), like a smart speaker: settings by voice, questions,
     * talk. Only her name wakes her then; always-listening notes stay a recording-only thing.
     */
    val anytime = MutableStateFlow(true)

    @Synchronized
    fun load(c: Context) {
        if (prefs != null) return
        val p = c.applicationContext.getSharedPreferences("sarahmonitor_handsfree", Context.MODE_PRIVATE)
        prefs = p
        enabled.value = p.getBoolean("enabled", false)
        sayBack.value = p.getBoolean("say_back", true)
        headsetMic.value = p.getBoolean("headset_mic", false)
        talk.value = p.getBoolean("talk", true)
        popups.value = p.getBoolean("popups", true)
        alwaysListen.value = p.getBoolean("always", false)
        anytime.value = p.getBoolean("anytime", true)
    }
    fun setAnytime(v: Boolean) { anytime.value = v; prefs?.edit()?.putBoolean("anytime", v)?.apply() }
    fun setAlwaysListen(v: Boolean) { alwaysListen.value = v; prefs?.edit()?.putBoolean("always", v)?.apply() }
    fun setPopups(v: Boolean) { popups.value = v; prefs?.edit()?.putBoolean("popups", v)?.apply() }
    fun setTalk(v: Boolean) { talk.value = v; prefs?.edit()?.putBoolean("talk", v)?.apply() }
    fun setEnabled(v: Boolean) { enabled.value = v; prefs?.edit()?.putBoolean("enabled", v)?.apply() }
    fun setSayBack(v: Boolean) { sayBack.value = v; prefs?.edit()?.putBoolean("say_back", v)?.apply() }
    fun setHeadsetMic(v: Boolean) { headsetMic.value = v; prefs?.edit()?.putBoolean("headset_mic", v)?.apply() }
}

/** What a spoken note turned into. [bucket] is the kind of observation (sensation, procedure step, …). */
data class SpokenEvent(
    val types: Set<String>,
    val gearId: String?,
    val note: String,
    val bucket: String,
    val intensity: Int? = null,
    val site: String? = null,
    val confirm: String,
    val parsedBy: String,
    /** Numbers he gave: mL in, depth, scores, erection. */
    val measures: Measures = Measures(),
    /** He asked Sarah something (she answers out loud; the question is kept as an event). */
    val question: Boolean = false,
    /** What she answered. */
    val answer: String? = null
)

/** Pure parsing for hands-free commands (unit-tested). */
object VoiceCommand {
    private val WAKE = Regex("^(?:(?:ok|okay|hey|hi|so|and)\\s+)?(sarah|sara|sera|sarrah|serah)\\b[\\s,.:!?-]*", RegexOption.IGNORE_CASE)

    /** The command after the wake word; "" when the wake word was said on its own; null when it wasn't said. */
    fun afterWake(utterance: String): String? {
        val t = utterance.trim()
        val m = WAKE.find(t) ?: return null
        return t.substring(m.range.last + 1).trim().trimEnd('.').trim()
    }

    /** A first word that's her name misspelled ("Zahra,", "Sera."): an s/z word of 3–7 letters, then a pause mark. */
    private val NAME_LIKE = Regex("^\\W*[sz][\\p{L}']{2,6}[,.:!?]\\s*", RegexOption.IGNORE_CASE)

    /**
     * The command text: from the cloud transcript when there is one (dropping the wake word, or her name as it was
     * misspelled), otherwise from the offline transcript. Null when what the cloud heard wasn't said to Sarah at all
     * (no name in it and the phone's own recogniser didn't hear "Sarah" either: a false wake on noise, the TV, or
     * the transcriber reading back its word list). Nothing is filed then. Pure; unit-tested.
     */
    fun commandFrom(cloud: String?, offline: String): String? {
        if (cloud != null) {
            afterWake(cloud)?.let { return it }
            NAME_LIKE.find(cloud)?.let { return cloud.substring(it.range.last + 1).trim().trimEnd('.').trim() }
            return if (afterWake(offline) != null || LocalEars.startsWithWake(offline)) cloud.trim().trimEnd('.').trim() else null
        }
        return afterWake(offline) ?: offline.trim()
    }

    val BUCKETS = listOf("procedure_step", "sensation", "arousal_change", "near_climax", "climax", "physiological_change", "body_finding", "comfort", "substance_use", "mood", "activity", "general")

    private val NUMBER_WORDS = mapOf("zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10)

    /** "3 out of 10", "three out of ten", "7/10". */
    fun intensity(text: String): Int? {
        val m = Regex("\\b(\\d{1,2}|zero|one|two|three|four|five|six|seven|eight|nine|ten)\\s*(?:out of|/|of)\\s*(?:10|ten)\\b", RegexOption.IGNORE_CASE).find(text) ?: return null
        val v = m.groupValues[1].lowercase()
        return (v.toIntOrNull() ?: NUMBER_WORDS[v])?.takeIf { it in 0..10 }
    }

    // Plain keyword reading, used without an Anthropic key (or if Claude can't be reached).
    private val RULES: List<Pair<Regex, Pair<String, String>>> = listOf(
        // The pressure sensor itself (not a session device): "the probe slipped out", "re-seating the sensor".
        Regex("\\b(probe|sensor|civet)\\b.{0,40}\\b(slip(?:ped|ping|s)?|fell|fall(?:ing|s)?|came|com(?:e|ing) out|moved|dislodg|deflat|re-?seat|re-?inflat|pop(?:ped)?)|\\b(slip(?:ped)?|re-?seat(?:ed|ing)?|re-?inflat(?:ed|ing)?)\\b.{0,30}\\b(probe|sensor|civet)\\b") to ("sensor_issue" to "general"),
        // 0.58, like Sarah v1's video-sync tagging: what he's doing to himself is stimulation (with the erection or
        // finding alongside when he names one), and settling in on the table is a position change, not a symptom.
        Regex("\\b(strok(?:e|es|ing|ed)|jerk(?:ing)? off|masturbat\\w*|(?:with|using) (?:my |the )?(?:fingers?|fingertips|hand|palm|sleeve|vibrator|toy|wand)|sleeve|vibrat\\w*|fleshlight|wand|frenulum|corona|along the shaft|mid-?shaft|firmer touch|lighter touch)") to ("stimulation" to "stimulation"),
        Regex("\\b(erection (?:is )?(?:beginning|starting|building|developing|forming|coming|returning|full|partial)|(?:full|partial|half|firm|moderate|strong|weak|good|decent|solid) erection|(?:mostly|fully|partially|half|semi|getting|becoming|become|get) erect\\b|getting hard|semi-?hard|half[- ]hard|rock hard|fully hard|boner|chub|ehs ?[1-4])") to ("erection" to "body_finding"),
        Regex("\\bpreseminal") to ("finding" to "body_finding"),
        Regex("\\b(recovering|coming down|afterglow|post-?orgasm|after (?:the )?(?:orgasm|climax))") to ("resolution" to "resolution"),
        Regex("\\b(position(?:ing|ed)? (?:myself|me)|reposition(?:ing|ed)?|(?:on|onto|off) the (?:exam )?table|lithotomy|semi-?fowler|supine|lying (?:back|down)|lay(?:ing)? back|sitting up|sat up|propped|pillow|getting comfortable|for comfort|footrests?|stirrups?)") to ("position" to "activity"),
        // 0.59: voiding, wherever it happens ("stream started… final few dribbles… finished").
        Regex("\\b(urinat\\w*|peeing|pee\\b|void(?:ing|ed)?\\b|(?:the )?stream (?:start|stop|end|began|begun|slow)\\w*|dribbl\\w*|hesitan\\w*|empty(?:ing)? (?:my|the) bladder)") to ("void" to "activity"),
        // What he took, how he feels, what he's doing (the all-day log).
        Regex("\\b(indica|sativa|weed|cannabis|marijuana|thc|edible|gumm(?:y|ies)|beers?|wine|liquor|whiske?y|bourbon|vodka|drunk|buzzed|tipsy|coffee|caffeine|espresso|energy drink|cold brew|nicotine|vape|vaping|zyns?|cigarettes?|medication|meds)\\b") to ("substance" to "substance_use"),
        Regex("\\b(relax(?:ed|ing)?|calm|anxious|anxiety|stressed|irritable|tired|exhausted|wired|overstimulated|jittery|focused|foggy|content|happy|sad|down|chill|mellow|intoxicated|stoned|high|sleepy|restless)\\b") to ("state" to "mood"),
        Regex("\\b(chores?|walking|working|cooking|eating|shower(?:ing)?|laundry|dishes|vacuum|going to bed|watching|gaming|driving|resum(?:e|ing)|getting ready)\\b") to ("activity" to "activity"),
        // Word endings matter: "prepped" is a prep step, "the lab is prepared" isn't.
        Regex("\\b(lube\\b|lubric|prep(?:ping|ped|aring|are|s)?\\b|clean(?:ing|ed)?\\b|betadine|swab)") to ("prep" to "procedure_step"),
        Regex("\\b(resistance|resisting|tight(?:ness)?|stuck|hitch|snag(?:ging)?|catch(?:ing)?)") to ("resistance" to "procedure_step"),
        Regex("\\b(through the (?:sphincter|bulb|prostate)|past the (?:sphincter|bulb|prostate)|at the (?:sphincter|bladder neck)|bladder neck|fossa|reached the|made it to the)") to ("landmark" to "procedure_step"),
        Regex("\\b(up to an? \\w+|size up|next size|moving to an? \\w+|going up a size)") to ("size_up" to "procedure_step"),
        Regex("\\bcramp(?:s|ing)?\\b") to ("cramp" to "sensation"),
        Regex("\\b(pausing|taking a (?:break|pause)|paused|stopping for a (?:sec|second|minute))\\b") to ("pause" to "activity"),
        Regex("\\b(fully (?:in|inserted|seated)|all the way in|in the bladder|seated)") to ("seated" to "procedure_step"),
        Regex("\\b(insert(?:ing|ed|ion)?|advanc(?:e|ing|ed)|going in)") to ("insert" to "procedure_step"),
        Regex("\\bballoon") to ("balloon" to "procedure_step"),
        Regex("\\b(urine|flashback|drainage|draining)") to ("urine" to "procedure_step"),
        Regex("\\b(instil+(?:ing|ed|ation)?|filling|fluid (?:going|flowing))") to ("instill" to "procedure_step"),
        Regex("\\b(retain(?:ing)?|retention|holding it)") to ("hold" to "procedure_step"),
        Regex("\\burge") to ("urge" to "sensation"),
        Regex("\\b(release|expel(?:ling)?|evacuat)") to ("release" to "procedure_step"),
        Regex("\\b(remov(?:e|ing|ed|al)|withdraw(?:ing|n)?|pull(?:ing)? (?:it )?out)") to ("remove" to "procedure_step"),
        Regex("\\b(reposition|adjust(?:ing|ed)?)") to ("adjust" to "procedure_step"),
        Regex("\\b(e-?stim|howl|channel [ab])") to ("estim_change" to "procedure_step"),
        Regex("\\b(pinch|pain|burn(?:ing)?|sting(?:ing)?|hurt|discomfort|sore)") to ("discomfort" to "sensation"),
        // Easing off after getting close is a near-climax build (he doesn't edge; he may still say the word).
        Regex("\\b(edg(?:e|ing)|backing off|backed off|easing off|eased off)") to ("near" to "near_climax"),
        Regex("\\b(close to|near(?:ly)?|almost) (?:orgasm|climax|cumming|coming)|\\bpoint of no return") to ("near" to "near_climax"),
        Regex("\\b(orgasm(?:ing)?|cum|cumming|climax(?:ing)?)") to ("orgasm" to "climax"),
        Regex("\\bejaculat") to ("ejaculation" to "climax"),
        Regex("\\b(softer|soft|losing (?:my )?erection|flaccid|harder|firmer|erection|swollen|flush(?:ed|ing)?|scrot|testicle|retract)") to ("finding" to "body_finding"),
        Regex("\\b(arous(?:al|ed)|turned on|building|plateau)") to ("arousal" to "arousal_change"),
        Regex("\\b(tingl|warm(?:th)?|pressure|fullness|sensitiv|feels?)") to ("sensation" to "sensation"),
        Regex("\\b(heart (?:is )?racing|breathing|sweat|shak(?:y|ing)|dizzy|lightheaded)") to ("symptom" to "physiological_change")
    )

    private val SENSOR_WORDS = Regex("\\b(probe|sensor|civet|balloon)\\b")

    // ---- Climax words: only a climax when he says it IS happening or just happened. ----
    private val CLIMAX_TYPES = setOf("orgasm", "ejaculation")
    private val CLIMAX_WORD = Regex("\\b(orgasm\\w*|cum|cumm?ing|climax\\w*|ejaculat\\w*)\\b")
    /** Words that make a climax word "not happening": near it, about to, not yet, backing off. */
    private val QUALIFIER = Regex("\\b(near|nearly|almost|close|closer|about to|getting there|not|don't|dont|didn't|didnt|never|no|without|edge|edging|backing off|backed off|verge|brink|approaching|pre|want to|wanna|trying not to)\\b")
    private val AFTER_QUALIFIER = Regex("^\\W*(?:\\w+\\W+)?(yet|soon)\\b")
    /** Talking about climaxes in general ("I have near-climax episodes"): a note, not an event. */
    private val ABOUT = Regex("\\b(climaxes|orgasms|episodes|in general)\\b")
    private val EXPLICIT = Regex(
        "\\b(?:i'?m|i am)\\s+(?:cumming|coming|climaxing|orgasming|ejaculating)\\b" +
            "|\\b(?:cumming|coming|climaxing|orgasming|ejaculating|orgasm|climax)\\s+(?:right\\s+)?now\\b" +
            "|\\bi\\s+(?:just\\s+)?(?:came|climaxed|orgasmed|ejaculated)\\b" +
            "|\\bi\\s+(?:just\\s+)?(?:had|reached|hit)\\s+(?:an?\\s+|my\\s+)?(?:orgasm|climax)\\b" +
            "|\\b(?:having|having an|having a)\\s+(?:an?\\s+)?(?:orgasm|climax)\\b" +
            "|^\\W*(?:ejaculating|cumming|climaxing|orgasming|orgasm|climax)\\W*$"
    )
    private val ERECTION = Regex("\\b(erect\\w*|hard|harder|firm|firmer|soft|softer|softening|flaccid|boner|chub)\\b")
    private val NEAR_PHRASE = Regex("\\b(close to|near(?:ly)?|almost) (?:orgasm|climax|cumm?ing|coming|cum)|\\bnear[- ]climax|\\bpoint of no return|\\bgetting (?:really |so )?close|\\bi'?m (?:so |really )?close\\b|\\bedg(?:e|ing)\\b|\\bback(?:ing|ed) off")

    private val AFTER_THE_FACT = Regex("\\bi\\s+(?:just\\s+)?(?:came|climaxed|orgasmed|ejaculated|reached|had)\\b|\\bi've\\s+(?:come|cum|climaxed)|\\bthat was (?:a |my |an )?(?:big |strong |huge )?(?:orgasm|climax)")

    private val BARE = mapOf("zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10)

    /** A bare 0–10 answer ("a four", "about seven", "6"). Pure. */
    fun bareNumber(command: String): Int? {
        val w = command.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }
        return w.firstNotNullOfOrNull { it.toIntOrNull()?.takeIf { n -> n in 0..10 } ?: BARE[it] }
    }

    /** He's saying a climax already happened ("I reached orgasm", "I just came"): offer the wrap-up. Pure. */
    fun afterTheFact(command: String): Boolean = AFTER_THE_FACT.containsMatchIn(command.lowercase().replace('’', '\''))

    /** He plainly says a climax is happening or just happened ("I'm cumming", "orgasm now", "I came"). Pure; unit-tested. */
    fun explicitClimax(command: String): Boolean {
        val c = command.lowercase().replace('’', '\'')
        // A plain phrase, not one qualified just before it ("getting close to orgasm now" isn't "orgasm now").
        return EXPLICIT.findAll(c).any { m -> !QUALIFIER.containsMatchIn(c.substring(maxOf(0, m.range.first - 32), m.range.first)) } &&
            !Regex("\\b(?:not|don't|dont|never|almost|nearly)\\s+(?:\\w+\\s+)?(?:cumming|coming|climaxing)").containsMatchIn(c)
    }

    private fun qualified(c: String, at: IntRange): Boolean =
        QUALIFIER.containsMatchIn(c.substring(maxOf(0, at.first - 32), at.first)) || AFTER_QUALIFIER.containsMatchIn(c.substring(at.last + 1))

    /**
     * The climax rules, applied to both the keyword reading and Claude's: orgasm / ejaculation only when he says it IS
     * happening or just happened. "Near climax", "close to orgasm", "almost cumming", "not cumming yet", "backing off"
     * are near, never a climax; talking about climaxes in general is a note; erection words aren't "near climax".
     * (Before 0.36 "near climax" logged an orgasm and wrecked the session.) Pure; unit-tested.
     */
    fun guardClimax(command: String, types: Set<String>, allowed: Set<String>): Set<String> {
        val c = preseminal(command.lowercase().replace('’', '\''))
        val explicit = explicitClimax(c)
        val words = CLIMAX_WORD.findAll(c).toList()
        val plain = words.any { !qualified(c, it.range) }
        var t = types
        if (!explicit && ABOUT.containsMatchIn(c)) {
            t = t - CLIMAX_TYPES - "near"
        } else if (!explicit && !plain && t.any { it in CLIMAX_TYPES }) {
            t = t - CLIMAX_TYPES
            if (words.isNotEmpty() && "near" in allowed) t = t + "near"
        }
        if ("near" in t && words.isEmpty() && ERECTION.containsMatchIn(c) && !NEAR_PHRASE.containsMatchIn(c)) {
            t = t - "near"
            if ("finding" in allowed) t = t + "finding"
        }
        return t.ifEmpty { setOf("event") }
    }

    private val DEVICE_WORDS = mapOf(
        GearType.Foley to Regex("\\b(foley|catheter|cath)\\b"), GearType.Sound to Regex("\\bsound(?:ing)?\\b"),
        GearType.Enema to Regex("\\b(enema|nozzle|bag)\\b"), GearType.Estim to Regex("\\b(e-?stim|howl|pads?)\\b"),
        GearType.Sleeve to Regex("\\b(sleeve|stroker)\\b"), GearType.AnalToy to Regex("\\b(plug|dilator|dildo|prostate)\\b"),
        GearType.Lubricant to Regex("\\b(lube|lubricant)\\b"), GearType.Vibrator to Regex("\\b(vibrator|wand)\\b")
    )

    // 0.58 (checked on his real notes): "pre-ejaculate at the meatus" is a body finding, not a climax or near climax.
    private val PRE_EJACULATE = Regex("\\bpre-?\\s?(?:ejaculat\\w*|cum|seminal)|\\bprecum\\b")
    private fun preseminal(lower: String) = lower.replace(PRE_EJACULATE, "preseminal fluid")
    // "I have not started masturbating", "not touching yet": no stimulation in that sentence.
    private val STIM_NOT = Regex("\\b(?:not|haven't|have not|hasn't|didn't|no|before)\\b[^.,;!?]{0,25}\\b(?:start\\w*|strok\\w*|masturbat\\w*|touch\\w*|stimulat\\w*)")

    fun parseLocal(command: String, allowed: Set<String>, gear: List<GearItem>): SpokenEvent {
        val lower = preseminal(command.lowercase().replace('’', '\''))
        val sentences = lower.split(Regex("(?<=[.!?;])\\s+"))
        val hits = RULES.filter { (r, t) ->
            if (t.first == "stimulation") sentences.any { it.isNotBlank() && r.containsMatchIn(it) && !STIM_NOT.containsMatchIn(it) } else r.containsMatchIn(lower)
        }.map { it.second }.filter { it.first in allowed }
        // Nothing matched: a plain Event. (Falling back to the first offered type filed everything in a sexual
        // session as a Symptom.)
        val types = SensorPlacement.fix(guardClimax(command, hits.map { it.first }.distinct().take(3).toSet().ifEmpty { setOf("event") }, allowed), command, allowed)
        val bucket = hits.firstOrNull { (t, _) -> t in types }?.second ?: "general"
        // The CIVET probe/sensor is the measuring instrument, not a session device: when he talks about it (or a
        // balloon without naming the catheter), don't fall back to the only device listed (that filed CIVET notes
        // under the Foley).
        val aboutSensor = SENSOR_WORDS.containsMatchIn(lower) || "sensor_issue" in types || SensorPlacement.TYPE in types
        val device = gear.firstOrNull { g -> DEVICE_WORDS[g.type]?.containsMatchIn(lower) == true }
            ?: gear.singleOrNull { it.type !in setOf(GearType.Lubricant) }.takeIf { bucket == "procedure_step" && !aboutSensor }
        val note = tidy(command)
        val level = intensity(command)
        val what = MarkerTypes.label(types).lowercase()
        val m = ProcedureLog.parseLocal(command)
        return SpokenEvent(types, device?.id, note, bucket, level, null, "Logged: $what" + (m.spoken().takeIf { it.isNotBlank() }?.let { ", $it" } ?: level?.let { ", $it out of 10" } ?: "") + ".", "keywords",
            m, ProcedureLog.isQuestion(command))
    }

    // "End the session", "you can conclude the session", "stop recording", "wrap up the session now please", "we're
    // done, end it". Short and direct only, and never when negated ("don't end the session yet").
    private val END_VERB = "(?:end|stop|finish|conclude|close|wrap(?: it)? up|close out)"
    private val END_SESSION = listOf(
        Regex("\\b$END_VERB\\s+(?:out\\s+|up\\s+)?(?:the|this|my|our)?\\s*(?:session|recording)\\b"),
        Regex("\\b(?:session|recording)\\s+(?:is\\s+)?(?:over|done|finished|ended)\\b"),
        Regex("\\bwe(?:'re| are)\\s+(?:all\\s+)?done\\b.{0,20}\\b(?:end|stop|conclude|wrap)"),
        // "End it" / "wrap it up" on their own — but not a bare "stop" (that's just "be quiet").
        Regex("^(?:you can\\s+)?(?:end|conclude|finish|wrap) (?:it|things)(?: up)?(?: now)?(?: please)?$")
    )
    private val NEGATED = Regex("\\b(?:don't|do not|dont|not|never|yet|later|before|until|almost|about to|going to|gonna|when)\\b")

    private val NEVER_MIND = Regex("^(?:okay |ok )?(?:stop|stop talking|be quiet|quiet|shush|hush|never ?mind|cancel|nothing|that's all|forget it)(?: please)?$")

    private val UNDO = Regex("^(?:okay |ok |no |oops )?(?:undo|scratch|delete|remove|erase|take back|cancel|strike)(?: that| it| this| the last (?:one|note|mark|event|thing))(?: one)?(?: please)?$|^undo(?: please)?$|^(?:that was|that's) wrong(?:,? (?:undo|scratch) (?:that|it))?$")

    /** "Sarah, undo" / "scratch that" / "delete that": removes the last mark. Pure; unit-tested. */
    fun undoes(command: String): Boolean =
        UNDO.matches(command.lowercase().replace(Regex("[^a-z' ]"), " ").replace(Regex("\\s+"), " ").trim())

    /** "Sarah, stop" / "never mind": she's already gone quiet; nothing to log. */
    fun dismisses(command: String): Boolean =
        NEVER_MIND.matches(command.lowercase().replace(Regex("[^a-z' ]"), " ").replace(Regex("\\s+"), " ").trim())

    /** True when the whole note is an instruction to end the recording. Pure; unit-tested. */
    fun endsSession(command: String): Boolean {
        val c = command.lowercase().replace(Regex("[^a-z' ]"), " ").replace(Regex("\\s+"), " ").trim()
            .removePrefix("okay ").removePrefix("ok ").removePrefix("please ").trim()
        if (c.isBlank() || c.split(' ').size > 12 || NEGATED.containsMatchIn(c)) return false
        return END_SESSION.any { it.containsMatchIn(c) }
    }

    /** His words exactly as heard: only the first letter capitalized and a closing full stop added. Never rewritten. */
    fun verbatim(command: String): String =
        command.trim().replaceFirstChar { it.uppercase() }.let { if (it.isEmpty() || it.last() in ".!?…") it else "$it." }

    private val FILLER = Regex("(?i),?\\s*(?<![\\w'])(?:um+|uh+|uhm+|erm+|er|ah+|hmm+|mm+)(?![\\w'])[,.]?\\s*")
    private val CUT_WORD = Regex("(?<![\\w'])[A-Za-z']{1,8}-\\s+(?=[A-Za-z])")       // "I- I'm", "hold- holding"
    private val REPEAT = Regex("(?i)\\b([a-z']+)(?:[,.]?\\s+\\1\\b)+")              // "the the", "I, I"

    /**
     * Dictation-style clean-up without Claude: drops "um/uh", cut-off words and stammered repeats. Only ever removes
     * words; his raw words are saved separately. Pure; unit-tested.
     */
    fun tidy(command: String): String {
        val t = command.replace(CUT_WORD, "").replace(FILLER, " ").replace(REPEAT, "$1")
            .replace(Regex("\\s+([,.!?])"), "$1").replace(Regex("^[,.\\s]+"), "").replace(Regex("\\s+"), " ").trim()
        return verbatim(t.ifBlank { command })
    }

    private fun words(s: String) = s.lowercase().split(Regex("[^a-z0-9']+")).filter { it.isNotBlank() }
    private val NUMBER_WORD = Regex("^(?:\\d+(?:\\.\\d+)?|zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred|half|quarter)$")

    /**
     * Claude's cleaned-up version of the note, accepted only if it just removed stumbles: every word it kept is one he
     * said (in order), and it didn't gut the note. Anything reworded falls back to [tidy]. Pure; unit-tested.
     */
    fun acceptClean(clean: String?, command: String): String? {
        val c = clean?.trim()?.takeIf { it.isNotBlank() && it != "null" } ?: return null
        val kept = words(c)
        val said = words(command)
        if (kept.isEmpty() || kept.size > said.size || kept.size * 2 < said.size) return null
        var i = 0
        for (w in kept) {
            val at = (i until said.size).firstOrNull { said[it] == w }
            if (at != null) i = at + 1 else if (!NUMBER_WORD.matches(w)) return null    // "two" ↔ "2" is fine
        }
        return verbatim(c)
    }

    /** Prompt for Claude: map a spoken note to this session's event types and devices. */
    fun claudePrompt(allowed: List<MarkerTypes.Type>, gear: List<GearItem>, sessionType: String? = null): String = """
You categorize a short spoken note from a paramedic logging his own body during a physiology session.
This session is: ${sessionType ?: "not stated"}. Pick types that fit this kind of session. In a masturbation, sexual or exploration session, notes about stimulation, a sleeve or toy, pleasure, arousal, sensations, getting close or climax use those sexual types (stimulation, arousal, sensation, near, orgasm, finding…), never Symptom. Symptom is only for an unpleasant physical complaint (headache, nausea, dizziness, palpitations, pain that isn't part of the activity). If nothing fits, use event. His raw words are saved separately; you classify them and give a clean written copy.
Allowed event types (id: label — what it means):
${allowed.joinToString("\n") { "- ${it.id}: ${it.label}" + (it.hint.takeIf { h -> h.isNotBlank() }?.let { h -> " — $h" } ?: "") }}
Climax rules (these matter most): use orgasm or ejaculation ONLY when he says a climax IS happening right now or just happened ("I'm cumming", "orgasm now", "I came"). Near, close, almost, about to, getting there, not yet, backing off, easing off = near, never orgasm. His near-climax builds are involuntary (they ease off on their own); never call them edging. Talking about climaxes or near-climaxes in general ("I have near-climax episodes") is a note, not a climax or near event. Erection words ("near full erection", "getting hard") are about the erection (finding), not near climax.
Choosing types: read the whole note for what he means, not single words. Pick the one type that best fits; add a second (at most three) only when the note clearly covers two different things, for example what he is doing and how he feels ("getting ready to resume chores, feeling fairly relaxed" = activity + state). Never use recovery for simply feeling relaxed or calm. Tag every part of the note, the way his earlier Sarah's video review did: "erection starting to build, stroking gently along the shaft with my fingertips" = stimulation + erection; "positioning myself on the table to get comfortable" = position (never symptom); "stream started, still urinating, final few dribbles" = void (voiding), never a plain event; "switching to the sleeve, feeling warm at the base" = stimulation + sensation. Substance use (cannabis such as indica or sativa, alcohol such as beer, caffeine, nicotine, a medication) is substance, including how strongly he feels it ("feeling pretty buzzed from the beer", "overstimulated from the caffeine" = substance + state); note what it is in "measures".
Devices in use (id: label): ${gear.joinToString("; ") { "${it.id}: ${it.label}" }.ifBlank { "none" }}.
The CIVET rectal pressure probe/sensor is the measuring instrument, not one of these devices: if he is talking about the probe, the sensor or a balloon without naming the catheter, set "device" to null. Putting the sensor in, seating or inflating it, and deflating or taking it out as planned is "sensor_placement" ("inserting the sensor", "sensor fully inserted and inflated", "removing the sensor"): routine, never a problem. Use "sensor_issue" (if allowed) ONLY when something went wrong: it slipped, moved, fell or came out by itself, lost air, or had to be re-seated or re-inflated. Notes about lube, prep or the sensor are getting ready, not stimulation: give them no "stim_method" or "activity" stroking.
Buckets: ${BUCKETS.joinToString(", ")}.
Procedure notes (enema, catheter, sounding, anal devices) often carry numbers: amount instilled, estimated depth of the tip or device, and 0-10 scores for urge to defecate or void, discomfort (pinch, pop, cramp, burning), arousal and fullness, plus erection state. Pull each number he actually said into "measures"; never guess one. Volume: "total_ml" when he states how much is in altogether, "added_ml" when he states an amount added on top of what was already in (use the running tally he gives you, if any, to tell which). "out_ml" when he states an amount that came OUT (he voided or peed, drained the catheter or bag, the enema's return, what he expelled): output is never instilled, so never put it in total_ml or added_ml. What he drinks (beer, coffee, water, a shake) is never instilled: a drink's ounces go in substance_detail, never in total_ml or added_ml. He is American and talks in inches, fluid ounces, quarts, pints, cups and cc: convert to mL (1 oz = 29.57 mL, 1 quart = 946 mL, 1 cc = 1 mL) and cm (1 in = 2.54 cm) for the measures fields only. The running tally gives both.
He may also be asking Sarah a question ("how long have I been holding?", "is that normal?", "what was my heart rate when it popped?"): set "question" true only when he wants an answer from her.
Reply with JSON only: {"types":[1-3 ids from the allowed list],"device":id or null,"bucket":one bucket,"intensity":0-10 or null (only if he gave a number or a clear severity),"site":anatomical site or null,"measures":{"total_ml":n,"added_ml":n,"out_ml":n,"depth_cm":n,"urge_0_10":n,"discomfort_0_10":n,"arousal_0_10":n,"fullness_0_10":n,"erection":"none|building|partial|full|softening","erection_ehs":1-4 on the Erection Hardness Score (1 larger but not hard, 2 hard but not hard enough to penetrate, 3 hard enough but not fully, 4 fully hard; "flaccid" = 1, "getting hard" = 3, "rock hard" = 4),"sensation":a sensation in his words,"stim_site":where stimulation is (glans, frenulum, shaft, prostate…),"stim_method":hand|silicone sleeve|vibrator|prostate toy|e-stim (pattern),"activity":stroking|pause|lube|toy|screen change|position change,"landmark":meatus|fossa navicularis|penile urethra|bulbar urethra|external sphincter|prostatic urethra|bladder neck|bladder (ONLY for a catheter or sound going into the urethra, when he names or plainly means one: "the bulb" = bulbar urethra, "the sphincter" while catheterizing = external sphincter, "urine's back" = bladder. Never in a masturbation session without a catheter or sound: there "the tip" and "the shaft" are where he is stimulating (stim_site), and the anal sphincter around the sensor or a toy is not a landmark),"resistance_0_10":n,"hegar_mm":Hegar size number ("up to a fourteen" = 14),"cramp_site":where a cramp is ("low on the left" = left lower quadrant),"substance":"cannabis|alcohol|caffeine|nicotine|medication|other","substance_detail":what and how much in a few of his words (e.g. "indica vape, two hits", "second beer", "16 oz cold brew"),"effect_0_10":how strongly he feels it, only if he gave a number } with only the keys he gave (or {}),"question":true or false,"clean":his note as a good dictation app would write it: remove fillers (um, uh, like, you know), stammered repeats, false starts and self-corrections he abandoned, then punctuate. Only delete words: never add, swap, reword or fix his words (not even a misheard one), never summarize,"confirm":a spoken confirmation of at most 12 words that repeats any numbers he gave, in the units he said them (ounces, inches, cc; never converted to metric), so he can catch a mishearing, no names}.
""".trimIndent()

    fun parseClaude(json: String, command: String, allowed: Set<String>, gear: List<GearItem>): SpokenEvent? = runCatching {
        val o = JSONObject(json.substring(json.indexOf('{'), json.lastIndexOf('}') + 1))
        val claimed = (0 until (o.optJSONArray("types")?.length() ?: 0)).map { o.getJSONArray("types").getString(it) }.filter { it in allowed }.toSet()
        if (claimed.isEmpty()) return null
        // Claude has filed "I'm not edging, I have near-climax episodes" as a climax: the same rules hold here.
        // And putting the sensor in or out is placement, never a sensor problem (Claude filed "inserting the sensor"
        // as one when that was the only sensor type).
        val types = SensorPlacement.fix(guardClimax(command, claimed, allowed), command, allowed)
        val device = o.optString("device").takeIf { id -> gear.any { it.id == id } }
        SpokenEvent(
            types, device, (acceptClean(o.optString("clean"), command) ?: tidy(command)).ifBlank { return null },
            (o.optString("bucket").takeIf { it in BUCKETS } ?: "general").let { b -> if (b == "climax" && types.none { it in CLIMAX_TYPES }) (if ("near" in types) "near_climax" else "general") else b },
            o.optInt("intensity", -1).takeIf { !o.isNull("intensity") && it in 0..10 },
            o.optString("site").takeIf { it.isNotBlank() && it != "null" },
            o.optString("confirm").trim().ifBlank { "Logged." }.replace(Regex("(?i)\\bsarah\\b"), "").trim(),
            "claude",
            ProcedureLog.dropDrinks(command, Measures.fromJson(o.optJSONObject("measures")).orElse(ProcedureLog.parseLocal(command))),
            o.optBoolean("question", false)
        )
    }.getOrNull()
}

data class HandsFreeStatus(val listening: Boolean = false, val message: String = "Off", val lastLogged: String? = null)

/**
 * Hands-free event logging. The phone listens on its own (offline) for "Sarah"; only the phrase that follows is
 * sent to OpenAI for an accurate, punctuated transcript, and Claude sorts it into the session's event types and
 * devices (keyword rules without a key). The event is timed to when you started speaking. Without a network the
 * offline transcript is used, so nothing is lost. Never logs anything that wasn't addressed to Sarah.
 */
class HandsFree(
    private val context: Context,
    private val scope: CoroutineScope,
    /** [heardBy] = "cloud" (OpenAI transcript) or "offline" (the phone's own). */
    private val mark: (atMs: Long, event: SpokenEvent, raw: String, heardBy: String) -> Unit,
    /** true = "listening" tone, false = "logged" tone. */
    private val cue: (Boolean) -> Unit,
    /** Says it right away (it's her answer to you, so it doesn't wait behind anything). */
    private val speak: suspend (String) -> String?,
    private val allowedTypes: () -> List<MarkerTypes.Type>,
    private val gear: () -> List<GearItem>,
    /** She heard "Sarah": stop talking (media is paused here). */
    private val hush: (why: String) -> Unit = {},
    /** Undo the last mark; what was undone, or null. */
    private val undo: () -> String? = { null },
    /** Sarah may ask one follow-up now (not Minimal mode, not during a build or climax). */
    private val followUpAllowed: () -> Boolean = { false },
    /** What the session involves (activity names), for which follow-ups make sense. */
    private val activities: () -> Set<String> = { emptySet() },
    /** "Sarah, end the session." */
    private val endSession: () -> Unit = {},
    /** Her spoken answer to a question he asked, from the whole session so far (null = couldn't answer). */
    private val answer: suspend (String) -> String? = { null },
    /** The running procedure tally (JSON), so "another 250" can be told from "750 in". */
    private val tally: () -> String = { "{}" },
    /** Her own reply to a note he just logged (talk mode): (his words, how it was filed, numbers he gave). */
    private val chat: suspend (String, String, String?) -> String? = { _, _, _ -> null },
    /** She changed a setting he asked for (what changed), or put it back (undo). */
    private val settingsChanged: (String) -> Unit = {}
) {
    private val _status = MutableStateFlow(HandsFreeStatus())
    val status: StateFlow<HandsFreeStatus> = _status
    private var paused = false
    private var wanted = false
    private var preparing: Job? = null
    private var restart: Job? = null
    /** Lets media go again if a note somehow never finishes. */
    private var holdWatchdog: Job? = null
    /** 0.73: the safety check asked if he's okay: for [ms], whatever he says is heard as the answer. */
    fun listenForSafety(ms: Long) = ears.listenForAnswer(ms)

    private val ears = LocalEars(
        context, scope,
        // 0.71: each note keeps its own words (a shared "last note's words" could be swapped for the next note's
        // before this one was handled), and only the words heard inside this note's own time (its start to now, as it ends) count.
        onPhrase = { pcm, at, offline, ambient, words -> phrase(pcm, at, offline, ambient, PlayByPlay.inWindow(words, at, System.currentTimeMillis())) },
        onWake = { heard ->
            // One clear signal the moment she hears her name: she goes quiet, music/video pauses, listening tone.
            hush("she heard her name: \"" + heard.trim().take(40) + "\"")
            com.pulsepointlabs.sarahmonitor.audio.MediaHold.acquire(HOLD)
            holdWatchdog?.cancel()
            holdWatchdog = scope.launch { delay(150_000L); com.pulsepointlabs.sarahmonitor.audio.MediaHold.release(HOLD) }
            cue(true)
            _status.value = _status.value.copy(message = "Listening… take your time")
        },
        onNothing = {
            cue(false)
            letGo()
            _status.value = _status.value.copy(message = idleMessage())
        },
        onProblem = { msg ->
            _status.value = _status.value.copy(listening = false, message = "Reconnecting… ($msg)")
            restart?.cancel()
            restart = scope.launch { delay(3_000L); sync(wanted) }
        },
        nameOnlyAllowed = { !handling && runCatching { !com.pulsepointlabs.sarahmonitor.core.MonitorHub.audio.speaking.value }.getOrDefault(true) },
        answerAllowed = { runCatching { com.pulsepointlabs.sarahmonitor.core.MonitorHub.audio.quietFor(1_500L) }.getOrDefault(true) },
        // Notes without her name only while recording; between sessions only "Sarah, …" wakes her.
        ambient = { HandsFreeSettings.alwaysListen.value && recordingNow },
        onResume = { carryOn() },
        onPart = { pcm, at -> part(pcm, at) },
        onCancel = { reason, quiet -> scope.launch { dropped(reason, quiet) } }
    )

    /**
     * 0.70.1: stop listening right now (the pill or the Sarah button tapped while she listens): whatever she was
     * taking down is dropped, and if she hadn't answered or filed it yet, that's dropped too. Media carries on.
     */
    fun stopListening(reason: String = "you tapped stop") {
        ears.cancelNote(reason)
        val dropRun = synchronized(commitLock) {
            if (handling && !committed) { noteGen++; noteJob?.cancel(); noteJob = null; handling = false; true } else false
        }
        if (dropRun || ListenState.state.value.phase == ListenState.Phase.Listening) scope.launch { dropped(reason, false) }
    }

    private fun dropped(reason: String, quiet: Boolean) {
        com.pulsepointlabs.sarahmonitor.core.DiagLog.add("listen", "stopped", "why" to reason, "noName" to quiet)
        if (quiet) return
        cue(false)
        letGo()
        ListenState.off()
        _status.value = _status.value.copy(message = "Stopped listening (${reason}). " + idleMessage())
        runCatching { com.pulsepointlabs.sarahmonitor.audio.VoiceLog.add(context, "listening stopped", "dropped", reason, null) }
    }

    // ---- 0.60: long notes in pieces ----
    /** Transcripts of a long note's earlier pieces, keyed by the note's start time, started while he keeps talking. */
    private val parts = java.util.concurrent.ConcurrentHashMap<Long, MutableList<kotlinx.coroutines.Deferred<String?>>>()

    private fun part(pcm: ShortArray, at: Long) {
        // Pieces of notes that never finished (the mic stopped) don't pile up.
        parts.keys.filter { it < at - 3_600_000L }.forEach { parts.remove(it) }
        val job = scope.async(kotlinx.coroutines.Dispatchers.IO) { cloudText(pcm) }
        parts.getOrPut(at) { java.util.Collections.synchronizedList(mutableListOf()) }.add(job)
        _status.value = _status.value.copy(message = "Still listening… (long note, writing as you go)")
    }

    /**
     * The cloud transcript of one clip, or null (no key, no network, or the phone short on memory: the offline words
     * are used then, so a note is never lost to a crash).
     */
    private suspend fun cloudText(pcm: ShortArray): String? {
        val key = VoiceSettings.apiKey(context)
        if (key.isBlank() || pcm.isEmpty()) return null
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val wav = com.pulsepointlabs.sarahmonitor.audio.BeatSynth.wav(LocalEars.normalized(pcm), LocalEars.RATE)
                runCatching { WhisperTranscriber.transcribe(wav, key, "phrase.wav", "audio/wav", "gpt-4o-transcribe", readTimeoutMs = 90_000) }
                    .recoverCatching { WhisperTranscriber.transcribe(wav, key, "phrase.wav", "audio/wav", "whisper-1", readTimeoutMs = 90_000) }
                    .getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            } catch (e: OutOfMemoryError) { null }
        }
    }

    // ---- He only paused: the note isn't final until she acts on it ----
    private val commitLock = Any()
    /** Which note is being handled; bumped when he carries on with it, so the abandoned run can't act. */
    @Volatile private var noteGen = 0
    /** She's already spoken, filed or changed something for the current note: too late to take it back. */
    private var committed = false
    private var noteJob: Job? = null
    private class NoteRun(val gen: Int) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
        companion object Key : kotlin.coroutines.CoroutineContext.Key<NoteRun>
    }

    /**
     * Called (from the mic thread) when he keeps talking after a note ended. Until she has said or done anything with
     * it, she drops this run and keeps listening: the whole thing is transcribed and answered once he's really done.
     */
    private fun carryOn(): Boolean = synchronized(commitLock) {
        if (!handling || committed) return false
        com.pulsepointlabs.sarahmonitor.core.DiagLog.add("listen", "he carried on", "after" to "note had ended")
        if (runCatching { com.pulsepointlabs.sarahmonitor.core.MonitorHub.audio.speaking.value }.getOrDefault(false)) return false
        noteGen++
        noteJob?.cancel(); noteJob = null
        handling = false
        if (!quietCue) {
            com.pulsepointlabs.sarahmonitor.audio.MediaHold.acquire(HOLD)
            holdWatchdog?.cancel()
            holdWatchdog = scope.launch { delay(150_000L); com.pulsepointlabs.sarahmonitor.audio.MediaHold.release(HOLD) }
        }
        _status.value = _status.value.copy(message = "Still listening… take your time")
        true
    }

    /** The point of no return for this note (right before she speaks, files it or changes a setting). */
    private suspend fun commit() {
        val gen = kotlin.coroutines.coroutineContext[NoteRun]?.gen ?: return
        synchronized(commitLock) {
            if (gen != noteGen) throw kotlinx.coroutines.CancellationException("he kept talking")
            committed = true
        }
    }

    /** A recording is running (she may also be listening between recordings, for her name only). */
    @Volatile private var recordingNow = false

    /** What the status line says between notes. */
    private fun idleMessage() = if (HandsFreeSettings.alwaysListen.value && recordingNow) "Listening (always on)" else "Listening for \"Sarah…\""

    /** A note he made without her name: no listening tones around it (it would chime at every sentence). */
    @Volatile private var quietCue = false
    private fun endCue() { if (!quietCue) cue(false) }

    /** A note is being transcribed, filed or answered. */
    @Volatile private var handling = false

    // ---- Sarah's follow-up questions: one at a time, at most one a minute, answered without her name ----
    private var lastFollowUpAt = 0L
    @Volatile private var pending: Pair<String, Long>? = null

    /**
     * Sarah asks one short question and listens 10 s for the answer (no "Sarah" needed). [kind] is what the answer
     * fills in: "resistance", "urge" or "landmark". Skipped when not allowed or asked within the last minute.
     */
    fun askFollowUp(kind: String, question: String) {
        val now = System.currentTimeMillis()
        if (!ears.active || handling || now - lastFollowUpAt < FOLLOW_UP_GAP_MS || !followUpAllowed()) return
        lastFollowUpAt = now
        scope.launch {
            say(question)
            pending = kind to System.currentTimeMillis()
            ears.listenForAnswer(10_000L)
        }
    }

    /** After a note: a resistance with no number, or one she can't place during a catheter/sound. */
    private fun followUpFor(e: SpokenEvent) {
        val acts = activities()
        if ("resistance" in e.types && e.measures.resistance == null && e.intensity == null) askFollowUp("resistance", "How strong, zero to ten?")
        else if ("resistance" in e.types && e.measures.landmark == null && acts.any { it in setOf("Foley", "StraightCath", "Sounding") })
            askFollowUp("landmark", "Where, about? The bulb, the sphincter?")
    }

    /** Start/stop to match: enabled, recording, not paused for dictation, mic allowed, model ready. */
    @Synchronized
    fun sync(recording: Boolean) {
        recordingNow = recording
        wanted = HandsFreeSettings.enabled.value && (recording || HandsFreeSettings.anytime.value)
        // Already listening between recordings when this one starts: the breath and moan tallies start fresh with it.
        if (ears.active) _status.value = _status.value.copy(message = if (handling) _status.value.message else idleMessage())
        val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        when {
            com.pulsepointlabs.sarahmonitor.audio.OtherAudio.busy.value?.let { wanted && !paused } == true ->
                stop("Paused: ${com.pulsepointlabs.sarahmonitor.audio.OtherAudio.busy.value}")
            !wanted || paused -> stop(if (!HandsFreeSettings.enabled.value) "Off" else if (paused) "Paused while you dictate" else "On · listens when you record")
            !mic -> stop("Needs microphone permission")
            ears.active || preparing?.isActive == true -> Unit
            else -> prepareAndStart()
        }
    }

    /** Re-open the mic (after changing which mic to use). */
    @Synchronized
    fun restart() { val w = wanted; stop("Switching microphone…"); sync(w) }

    /** Dictation in the Mark event panel needs the mic: step aside while it runs. */
    @Synchronized
    fun pause(on: Boolean, recording: Boolean) { paused = on; sync(recording) }

    private fun prepareAndStart() {
        preparing = scope.launch {
            try {
                if (!VoskModel.ready(context)) {
                    _status.value = _status.value.copy(listening = false, message = "Getting Sarah's offline ears (one time, 40 MB)…")
                    VoskModel.ensure(context) { p -> _status.value = _status.value.copy(message = "Getting Sarah's offline ears… $p%") }
                }
                val model = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { VoskModel.load(context) }
                synchronized(this@HandsFree) {
                    if (!wanted || paused) return@launch
                    ears.start(model)
                }
                _status.value = _status.value.copy(listening = true, message = idleMessage())
            } catch (e: Exception) {
                _status.value = _status.value.copy(listening = false, message = "Couldn't get the offline ears: ${e.message ?: "network"}. Retrying…")
                restart?.cancel()
                restart = scope.launch { delay(30_000L); sync(wanted) }
            }
        }
    }

    private fun stop(message: String) {
        restart?.cancel()
        preparing?.cancel(); preparing = null
        ears.stop()
        letGo()
        _status.value = HandsFreeStatus(false, message, _status.value.lastLogged)
    }

    /** Media carries on (whatever was playing before "Sarah"). */
    private fun letGo() {
        holdWatchdog?.cancel(); holdWatchdog = null
        com.pulsepointlabs.sarahmonitor.audio.MediaHold.release(HOLD)
    }

    /**
     * A phrase that began with "Sarah": media resumes right away (she's done listening), then this clip is
     * transcribed, sorted and logged. Her spoken reply pauses or ducks media again only while she says it.
     */
    private fun phrase(pcm: ShortArray, at: Long, offline: String, ambient: Boolean, words: List<PlayByPlay.Word> = emptyList()) {
        _status.value = _status.value.copy(message = "Writing it down…")
        // 0.53: the pill says "got it", then shows she's working on it.
        if (!ambient) scope.launch { delay(ListenState.HEARD_MS); ListenState.working() }
        // 0.70.1: media stays paused until she's answered or filed it (the run's finally lets go). Letting a video play
        // the moment he paused put its voices in the mic, which read as him carrying on: a pause/play train wreck.
        val gen = synchronized(commitLock) { committed = false; ++noteGen }
        handling = true
        quietCue = ambient
        noteJob = scope.launch(NoteRun(gen)) {
            try { transcribeAndHandle(pcm, at, offline, ambient, words) } finally {
                // A run he carried on from (superseded) leaves the new note's state alone.
                if (gen == noteGen) { handling = false; quietCue = false; letGo(); ListenState.done(); parts.remove(at) }
            }
        }
    }

    private suspend fun transcribeAndHandle(pcm: ShortArray, at: Long, offline: String, ambient: Boolean = false, words: List<PlayByPlay.Word> = emptyList()) {
        com.pulsepointlabs.sarahmonitor.core.DiagLog.add("sarah", "note handed over", "seconds" to pcm.size / 16_000, "offlineWords" to offline.take(80), "noName" to ambient)
        run {
            // 0.60: a long note's earlier pieces were transcribed while he talked; this is the last piece. If any piece
            // came back empty the whole note uses the phone's offline words, so nothing in the middle goes missing.
            val earlier = parts[at]?.toList().orEmpty()
            val last = if (pcm.isNotEmpty()) cloudText(pcm) else null
            val heard = if (earlier.isEmpty()) last else {
                val texts = earlier.map { it.await() }
                if (texts.any { it == null } || (pcm.isNotEmpty() && last == null && VoiceSettings.apiKey(context).isNotBlank())) null
                else (texts.filterNotNull() + listOfNotNull(last)).joinToString(" ").trim().ifEmpty { null }
            }
            // The cloud transcript is better; the offline one keeps it working without a network.
            val text = heard ?: offline
            // 0.73: the safety check is asking "are you okay?": his answer goes there first, wake word or not.
            if (com.pulsepointlabs.sarahmonitor.safety.SafetyAlarm.heard(text, at)) { endCue(); ListenState.off(); _status.value = _status.value.copy(message = idleMessage()); return }
            // Answering Sarah's question: the whole thing is the answer (no wake word to strip).
            val answering = pending?.takeIf { System.currentTimeMillis() - it.second < 30_000L }
            // Always listening: what he said is the note even without her name.
            val command = if (answering != null) text.trim().trimEnd('.') else VoiceCommand.commandFrom(heard, offline)
                ?: if (ambient) text.trim().trimEnd('.').ifBlank { null } else null
            if (answering != null && !command.isNullOrBlank() && answer(answering.first, command, at, text, if (heard != null) "cloud" else "offline")) return
            pending = null
            // Blank, or not said to her (a false wake): nothing is filed and she says nothing.
            com.pulsepointlabs.sarahmonitor.core.DiagLog.add("sarah", "heard", "by" to (if (heard != null) "cloud" else "offline"), "text" to text.take(100), "command" to command?.take(60))
            if (command.isNullOrBlank()) { endCue(); ListenState.off(); _status.value = _status.value.copy(message = idleMessage()); return }
            handle(command, at, text, if (heard != null) "cloud" else "offline", words)
        }
    }

    /** His answer to Sarah's follow-up, filed with what it answers. False if it doesn't read as an answer. */
    private suspend fun answer(kind: String, command: String, at: Long, raw: String, heardBy: String): Boolean {
        pending = null
        val m = ProcedureLog.parseLocal(command)
        val n = VoiceCommand.bareNumber(command)
        val event = when (kind) {
            "resistance" -> (m.resistance ?: n)?.let { v -> SpokenEvent(setOf("resistance"), null, "Resistance $v/10 (answering Sarah).", "procedure_step", v, null, "$v.", "answer", m.copy(resistance = v)) }
            "urge" -> (m.urge ?: n)?.let { v -> SpokenEvent(setOf("urge"), null, "Urge $v/10 (answering Sarah).", "sensation", v, null, "Urge $v.", "answer", m.copy(urge = v)) }
            "landmark" -> m.landmark?.let { l -> SpokenEvent(setOf("landmark"), null, "At the $l (answering Sarah).", "procedure_step", null, l, "The $l.", "answer", m) }
            else -> null
        } ?: return false
        commit()
        mark(at, event, raw, heardBy)
        endCue()
        say(event.confirm)
        _status.value = _status.value.copy(message = idleMessage(), lastLogged = PlayByPlay.shown(event.note))
        return true
    }

    private suspend fun handle(command: String, at: Long, raw: String, heardBy: String, noteWords: List<PlayByPlay.Word> = emptyList()) {
        // 0.59: a play-by-play keeps when each part was said ("stream started" at its own second), under the note.
        val times = PlayByPlay.stamps(raw, noteWords)
        fun timed(e: SpokenEvent) = if (times == null) e else e.copy(note = e.note.trimEnd() + "\n" + times)
        if (VoiceCommand.endsSession(command)) {
            commit()
            endCue()
            if (!recordingNow) { say("Nothing's recording right now."); _status.value = _status.value.copy(message = idleMessage()); return }
            say("Okay. Ending the session.")
            _status.value = _status.value.copy(message = "Session ended by voice", lastLogged = VoiceCommand.verbatim(command))
            endSession()
            return
        }
        if (VoiceCommand.undoes(command)) {
            commit()
            endCue()
            // Right after a settings change, "undo" puts the settings back.
            com.pulsepointlabs.sarahmonitor.core.SarahControls.undoRecent(context)?.let { back ->
                // In the chat as well, like everything said to her.
                com.pulsepointlabs.sarahmonitor.response.SarahMemory.add("ben", VoiceCommand.tidy(command), "Setting", at, via = "voice")
                com.pulsepointlabs.sarahmonitor.response.SarahMemory.add("sarah", "Put it back. $back.")
                say("Put it back. $back.")
                settingsChanged("Put back: $back")
                _status.value = _status.value.copy(message = idleMessage(), lastLogged = "Put back: $back")
                return
            }
            val what = undo()
            say(if (what != null) "Removed." else "Nothing to undo.")
            _status.value = _status.value.copy(message = idleMessage(), lastLogged = if (what != null) "Undone: $what" else _status.value.lastLogged)
            return
        }
        if (VoiceCommand.dismisses(command)) {
            commit()
            endCue()
            _status.value = _status.value.copy(message = idleMessage())
            return
        }
        // "Hide the overlays", "louder", "mute the alerts": a settings change, not a note.
        val setting = com.pulsepointlabs.sarahmonitor.core.SarahControls.handle(context, command, beforeApply = { commit() })
        if (setting != null) {
            val o = setting
            commit()
            _status.value = _status.value.copy(message = idleMessage(), lastLogged = if (o.changed) "Set: ${o.summary}" else o.summary)
            if (o.changed) settingsChanged(o.summary)
            if (o.restartMic) scope.launch { delay(400L); restart() }
            // 0.78.2: a setting inside a longer note: changed, said, and the rest goes on as usual
            // (her reply, or the note filed) instead of stopping at "Stress announcements on."
            if (!com.pulsepointlabs.sarahmonitor.core.SarahControls.moreThanASetting(command)) {
                endCue()
                com.pulsepointlabs.sarahmonitor.response.SarahMemory.add("ben", VoiceCommand.tidy(command), "Setting", at, via = "voice")
                com.pulsepointlabs.sarahmonitor.response.SarahMemory.add("sarah", o.say)
                say(o.say)
                return
            }
            com.pulsepointlabs.sarahmonitor.response.SarahMemory.add("sarah", o.say)
            scope.launch { say(o.say) }
        } else {
            // Anything else logged from here on is what "undo" means.
            com.pulsepointlabs.sarahmonitor.core.SarahControls.forgetUndo()
        }
        // Between recordings there's no session to file a note in: she just talks with him (and remembers it).
        if (!recordingNow) {
            commit()
            endCue()
            _status.value = _status.value.copy(message = "Thinking…")
            val said = VoiceCommand.tidy(command)
            com.pulsepointlabs.sarahmonitor.response.SarahMemory.add("ben", said, "Said", at, via = "voice")
            thinking()
            val reply = if (ProcedureLog.isQuestion(command)) answer(command) else chat(command, "", null)
            if (reply != null) voiceComing() else noAnswer()
            say(reply ?: noReply(false) ?: "Sorry, I couldn't work that out just now.")
            reply?.let { com.pulsepointlabs.sarahmonitor.response.SarahMemory.add("sarah", it) } ?: failed(at)
            logReply(at, "said (no recording)", reply != null)
            _status.value = _status.value.copy(message = idleMessage(), lastLogged = said)
            return
        }
        val allowed = allowedTypes()
        val ids = allowed.map { it.id }.toSet()
        val g = gear()
        val sessionType = com.pulsepointlabs.sarahmonitor.core.MonitorHub.currentCategory()?.label
        // Filing the note (quick model) runs alongside her reply instead of before it, so she starts thinking the
        // moment the words are in. The note is saved once both are done.
        val sorting = scope.async {
            ClaudeText.ask(VoiceCommand.claudePrompt(allowed, g, sessionType), "Running tally so far: ${tally()}\nHis note: $command", maxTokens = 500)
                ?.let { VoiceCommand.parseClaude(it, command, ids, g) }
                ?: VoiceCommand.parseLocal(command, ids, g)
        }
        try {
        // A question, plainly worded as one ("how long have I been holding?"): answer it right away.
        if (ProcedureLog.isQuestion(command)) {
            endCue()
            _status.value = _status.value.copy(message = "Thinking about your question…")
            thinking()
            val reply = answer(command)
            if (reply != null) voiceComing() else noAnswer()
            commit()
            say(reply ?: noReply(true) ?: "Sorry, I couldn't work that out just now.")
            val sorted = sorting.await()
            mark(at, timed(sorted.copy(types = (sorted.types - "event") + "question", question = true, answer = reply)), raw, heardBy)
            if (reply == null) failed(at)
            logReply(at, "question", reply != null)
            _status.value = _status.value.copy(message = idleMessage(), lastLogged = sorted.note)
            return
        }
        if (HandsFreeSettings.talk.value) {
            // Talk mode: she answers like herself, repeating any numbers (read on the phone, so she needn't wait).
            _status.value = _status.value.copy(message = "Writing it down…")
            thinking()
            val reply = chat(if (times == null) command else "$command\n[When he said each part:\n$times]", "", ProcedureLog.parseLocal(command).spoken().ifBlank { null })
            commit()
            endCue()
            if (reply != null) { voiceComing(); say(reply) } else noAnswer()
            val sorted = sorting.await()
            if (reply == null) say(noReply(true) ?: sorted.confirm)
            mark(at, timed(sorted.copy(answer = reply)), raw, heardBy)
            if (reply == null) failed(at)
            logReply(at, "note (talk mode)", reply != null)
            _status.value = _status.value.copy(message = idleMessage(), lastLogged = sorted.note)
            return
        } else {
            val sorted = sorting.await()
            commit()
            mark(at, timed(sorted), raw, heardBy)
            endCue()
            if (HandsFreeSettings.sayBack.value) say(sorted.confirm)
            // Talk mode off: she logs it and doesn't answer (on the record, so a quiet night isn't a mystery).
            com.pulsepointlabs.sarahmonitor.response.ReplyLog.add(at, "note (talk mode off: logged only${if (HandsFreeSettings.sayBack.value) ", said the confirmation" else ", silent"})", false, version())
            _status.value = _status.value.copy(message = idleMessage(), lastLogged = sorted.note)
            followUpFor(sorted)
        }
        } catch (e: kotlinx.coroutines.CancellationException) {
            // He carried on: the filing call for the half-note isn't needed.
            sorting.cancel(); throw e
        }
    }

    private fun logReply(at: Long, what: String, replied: Boolean) = com.pulsepointlabs.sarahmonitor.response.ReplyLog.add(at, what, replied, version())

    private fun version(): String? = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()

    /** 0.63.2: why she couldn't answer (out of credit, no connection...), said plainly instead of a bare "Logged.". */
    private fun noReply(logged: Boolean): String? = com.pulsepointlabs.sarahmonitor.response.SarahChat.noReplySpoken(com.pulsepointlabs.sarahmonitor.response.SarahChat.problem, logged)

    /** The chat marks his spoken line as unanswered, with the reason and Retry, like a typed one. */
    private fun failed(at: Long) = com.pulsepointlabs.sarahmonitor.response.SarahThread.markFailed(at, com.pulsepointlabs.sarahmonitor.response.SarahChat.problem)

    /** 0.53: everything she says about a note: the listening pill is done the moment she starts talking. */
    private suspend fun say(text: String) {
        com.pulsepointlabs.sarahmonitor.core.DiagLog.add("sarah", "about to speak", "text" to text.take(70))
        ListenState.done()
        // 0.70.3: a line she couldn't say shows on the pill in plain words (it used to just not happen).
        speak(text)?.let { why -> ListenState.step("Couldn't say it: " + why.removePrefix("cut off: "), problem = true) }
    }

    /** 0.70.3: the pill's "what's happening" line while she works out her answer. */
    private fun thinking() = com.pulsepointlabs.sarahmonitor.core.DiagLog.add("sarah", "thinking", "homeBase" to com.pulsepointlabs.sarahmonitor.home.HomeBase.paired).let { ListenState.step(if (com.pulsepointlabs.sarahmonitor.home.HomeBase.paired) "Sarah's thinking (home base)…" else "Sarah's thinking…") }
    private fun voiceComing() = ListenState.step("Getting her voice ready…")
    private fun noAnswer() = com.pulsepointlabs.sarahmonitor.core.DiagLog.add("sarah", "no answer", "why" to com.pulsepointlabs.sarahmonitor.response.SarahChat.problem).let { ListenState.step("No answer: " + (com.pulsepointlabs.sarahmonitor.response.SarahChat.noReplyReason(com.pulsepointlabs.sarahmonitor.response.SarahChat.problem) ?: "she chose to stay quiet"), problem = true) }

    private companion object {
        const val HOLD = "hands-free"
        /** At most one follow-up question a minute. */
        const val FOLLOW_UP_GAP_MS = 60_000L
    }
}
