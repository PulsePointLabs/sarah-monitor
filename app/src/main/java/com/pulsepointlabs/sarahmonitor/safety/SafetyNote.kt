package com.pulsepointlabs.sarahmonitor.safety

/**
 * 0.75: Sarah's note on the live alert page: what he told her about symptoms and his health around the time of the
 * alert, written for whoever is helping him (a friend, a medic, an ER). Three locks keep anything else off it:
 *
 *  1. Only sentences that talk about a symptom or his health are even considered ([candidates]).
 *  2. Any sentence that touches sex, his body play, sessions, gear, people in his life, work or money is dropped
 *     before anything is sent anywhere ([blocked]).
 *  3. What Claude writes is checked the same way; one blocked word and the whole note is thrown out ([accept]),
 *     and the page shows the plain symptom labels instead. The home base runs the same check before it serves it.
 *
 * Pure Kotlin (no Android), shared with the home base and unit-tested.
 */
object SafetyNote {
    /** Health and symptom words: a sentence needs one of these to be considered at all. */
    private val HEALTH = Regex(
        "\\b(pain|painful|hurts?|hurting|ache|aches|aching|sore|chest|tight(ness)?|pressure in|breath(e|ing|less)?|short of breath|winded|" +
            "heart|palpitat\\w*|racing|pounding|flutter\\w*|skipp\\w*|irregular|dizz\\w*|lighthead\\w*|light-head\\w*|faint\\w*|passed out|black(ed)? out|" +
            "syncop\\w*|vertigo|spinning|nause\\w*|vomit\\w*|threw up|throwing up|sick|headache|migraine|confus\\w*|numb\\w*|tingl\\w*|weak(ness)?|" +
            "tired|exhaust\\w*|fatigue\\w*|sweat\\w*|clammy|chills?|fever\\w*|cough\\w*|wheez\\w*|vision|blurr\\w*|slurr\\w*|seizure\\w*|" +
            "fell|fall(en)?|tripped|hit my head|bleed\\w*|blood|bruis\\w*|swell\\w*|swollen|cramp\\w*|anxi\\w*|panic\\w*|" +
            "medication|meds?|pills?|dose|dosed|took (my|a|an|two|\\d)|insulin|sugar|glucose|diabet\\w*|blood pressure|bp|hypertens\\w*|" +
            "asthma|inhaler|copd|afib|a-fib|arrhythm\\w*|stroke symptoms|having a stroke|had a stroke|mini.?stroke|tia|" +
            "dehydrat\\w*|drank|drinking|alcohol|ate|eaten|haven't eaten|not eaten|hungry|thirsty|slept|sleep(ing)?|insomnia|" +
            "doctor|er\\b|hospital|cardiolog\\w*|ekg|ecg|symptom\\w*|feel(ing)? (bad|awful|off|weird|sick|terrible|wrong|faint|weak)|unwell)\\b",
        RegexOption.IGNORE_CASE
    )

    /**
     * Anything sexual, about his body play or sessions, his gear, the people in his life, his work or money. A
     * sentence with one of these is never used, however medical it sounds, and a note that contains one is thrown out.
     */
    private val BLOCK = Regex(
        "\\b(sex\\w*|orgasm\\w*|climax\\w*|cum\\w*|came|coming|ejacul\\w*|semen|sperm|precum|penis|cock\\w*|dick\\w*|erect\\w*|hard-?on|boner|" +
            "arous\\w*|horny|turned on|turn me on|masturbat\\w*|jerk\\w*|jack(ing)? off|stroking|stroked|strokes|edg(e|ed|es|ing)|" +
            "prostat\\w*|anal|anus|ass|butt|rectal|rectum|plug\\w*|toy\\w*|dildo\\w*|vibrat\\w*|lube\\w*|foley|catheter\\w*|urethra\\w*|sound(s|ing)?|" +
            "enema\\w*|kegel\\w*|pelvic|perine\\w*|scrot\\w*|testic\\w*|balls|nuts|glans|foreskin|genital\\w*|nipple\\w*|naked|nude\\w*|porn\\w*|" +
            "video\\w*|watching|onlyfans|performer|shoot(ing)?|filming|content|kink\\w*|fetish\\w*|bdsm|e-?stim|howl|civet|moan\\w*|pleasure\\w*|" +
            "session\\w*|partner\\w*|girlfriend|boyfriend|wife|husband|date|dating|hookup|mom|mother|dad|father|brother|sister|son|daughter|kids?|" +
            "family|friend\\w*|ex|divorce\\w*|relationship\\w*|lover|job|work(ing)?|boss|money|paid|pay|bills?|rent|debt|lawyer|sue|police|arrest\\w*|" +
            "gay|straight|bi|queer|sexuality|photo\\w*|pic\\w*|selfie\\w*|camera)\\b",
        RegexOption.IGNORE_CASE
    )

    private val SENTENCE = Regex("(?<=[.!?])\\s+|\\n+")

    /** True when [text] touches anything that must never reach the alert page. */
    fun blocked(text: String): Boolean = BLOCK.containsMatchIn(text)

    /** True when [text] talks about a symptom or his health. */
    fun health(text: String): Boolean = HEALTH.containsMatchIn(text)

    /**
     * From what he said (time, text), the sentences that are about a symptom or his health and nothing blocked,
     * newest last, at most [max]. Nothing else is ever handed on.
     */
    fun candidates(lines: List<Pair<Long, String>>, max: Int = 30): List<Pair<Long, String>> =
        lines.flatMap { (t, text) -> text.split(SENTENCE).map { t to it.trim() } }
            .filter { (_, s) -> s.length in 3..400 && health(s) && !blocked(s) }
            .takeLast(max)

    /** What Claude is told. Plain and strict: symptoms and health only, or NONE. */
    const val SYSTEM =
        "You write a short note for someone responding to a medical alert (a friend, a paramedic, an ER provider). " +
            "You get things the patient said to his health assistant in the hours before the alert, with clock times. " +
            "Write only what bears on his symptoms and his health: pain, breathing, heart sensations, dizziness or fainting, " +
            "falls or injuries, nausea, weakness, confusion, medications or doses he mentioned, food, fluids, alcohol, sleep. " +
            "Leave out anything sexual, anything about his body other than symptoms, any people, places, work, money or " +
            "personal life, even if it appears. Do not guess, diagnose or add advice. Write 2 to 5 short plain sentences in " +
            "the third person, past tense, with the clock times, like a handoff report. If nothing qualifies, reply exactly NONE."

    /** The user turn: the screened sentences with their clock times. */
    fun prompt(name: String, kind: String, clock: (Long) -> String, picked: List<Pair<Long, String>>): String =
        "Alert: $kind. Patient: $name.\nWhat he said (screened to health topics):\n" +
            picked.joinToString("\n") { (t, s) -> "${clock(t)}: $s" }

    /** Claude's note, or null when it said NONE, came back empty or long, or contains anything blocked. */
    fun accept(note: String?): String? {
        val n = note?.trim()?.removeSurrounding("\"")?.trim() ?: return null
        if (n.isBlank() || n.equals("NONE", ignoreCase = true) || n.startsWith("NONE", ignoreCase = true)) return null
        if (n.length > 900 || blocked(n)) return null
        return n
    }
}
