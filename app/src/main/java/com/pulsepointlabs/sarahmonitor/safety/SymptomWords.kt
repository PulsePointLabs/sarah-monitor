package com.pulsepointlabs.sarahmonitor.safety

/**
 * What a safety alert may say about his recent conversations with Sarah: fixed clinical labels, nothing else.
 *
 * His words never leave the phone for an alert. Each thing he said in the hours before is checked against a short
 * list of symptoms; only the matching labels ("chest pain", "dizziness") and the time go out. No quotes, no
 * context, no session, no other topic: a line about anything personal or sexual contributes, at most, a symptom
 * label, and a line with no symptom contributes nothing at all. Negated mentions ("no chest pain") are dropped.
 *
 * Pure Kotlin; unit-tested (SymptomWordsTest), including that nothing but labels can come out.
 */
object SymptomWords {
    /** label to the phrases that mean it (lowercase, matched on word boundaries). */
    private val SYMPTOMS: List<Pair<String, Regex>> = listOf(
        "chest pain" to "chest (?:feels |is |was |feeling |getting |has been |keeps )?(?:really |so |very |kind of |a little )?(?:pain|pains|hurts?|hurting|pressure|tightness|tight|ache|aching|heaviness|heavy|squeezing|discomfort)|pain in (?:my|the) chest|(?:pressure|tightness|heaviness|squeezing) in (?:my|the) chest|angina",
        "pain in the arm, jaw or back" to "(?:left |right )?arm (?:pain|hurts?|aching|ache|numb)|jaw (?:pain|hurts?|ache|aching)|pain (?:in|down) (?:my|the) (?:left |right )?(?:arm|jaw)|(?:upper )?back pain between (?:my|the) shoulder",
        "shortness of breath" to "short(?:ness)? of breath|can'?t (?:catch my )?breathe?|can'?t catch my breath|trouble breathing|hard to breathe|struggling to breathe|out of breath|winded|breathless|gasping|air hunger",
        "palpitations" to "palpitations?|heart (?:is )?(?:racing|pounding|fluttering|flip ?flopping|skipping|skipped|jumping|irregular|beating (?:fast|hard|weird|funny))|racing heart|skipped beats?|fluttering in (?:my|the) chest",
        "dizziness or lightheadedness" to "dizzy|dizziness|light ?headed(?:ness)?|woozy|vertigo|room (?:is )?spinning|head (?:is )?spinning",
        "fainting or nearly fainting" to "faint(?:ed|ing)?|pass(?:ed)? out|passing out|black(?:ed)? out|blacking out|about to pass out|nearly passed out|syncope|near syncope|lost consciousness",
        "nausea or vomiting" to "nause(?:a|ous|ated)|queasy|sick to my stomach|throw(?:ing)? up|threw up|vomit(?:ed|ing)?|puk(?:e|ed|ing)|dry heav(?:e|ed|ing)",
        "cold sweat" to "cold sweats?|clammy|diaphore(?:sis|tic)|drenched in sweat|sweating buckets",
        "headache" to "headache|migraine|head (?:is )?(?:pounding|killing me)|worst headache",
        "weakness" to "(?:feel|feeling|felt|so|very|really) weak|weakness in my|(?:legs|arms?) (?:are |is |feel |feels )?(?:weak|like jelly)|no strength|can'?t (?:stand up|stand|lift my arm)|legs gave out|knees buckled",
        "numbness or tingling" to "numb(?:ness)?|tingl(?:e|ing|y)|pins and needles",
        "one-sided weakness or face droop" to "face (?:is )?droop(?:ing|y)?|droop(?:ing)? face|one side (?:is )?(?:weak|numb)|can'?t (?:move|feel) my (?:left|right) (?:arm|leg|side)",
        "confusion" to "confus(?:ed|ion)|disoriented|can'?t think straight|foggy headed|brain fog|don'?t know where i am",
        "trouble speaking" to "slurr(?:ed|ing)(?: my)?(?: words| speech)?|can'?t (?:get|find) (?:the |my )?words out|trouble (?:speaking|talking)",
        "vision changes" to "blurr(?:y|ed) vision|vision (?:is )?(?:blurry|blurred|dim|going|gone|fuzzy)|seeing (?:spots|stars|double)|double vision|tunnel vision|lost (?:my )?vision",
        "seizure" to "seiz(?:ure|ures|ing)|convuls(?:ion|ions|ing)",
        "fall or head injury" to "fell(?! asleep| for| in love| apart| behind| through)|hit my head|head injury|bumped my head|took a fall|knocked out",
        "abdominal pain" to "stomach (?:pain|hurts?|cramps?|ache)|belly (?:pain|hurts?)|abdominal pain|abdomen hurts?|stomach ache",
        "fever or chills" to "fever(?:ish)?|(?:having|have|got|getting) (?:the )?chills|chills and (?:fever|sweats?)|rigors|can'?t stop shivering",
        "low blood sugar" to "(?:blood )?sugar (?:is |was )?(?:low|dropping|crashing)|hypoglyc(?:emia|emic)|low sugar",
        "extreme tiredness" to "exhausted|extremely tired|wiped out|can'?t stay awake|so tired",
        "bleeding" to "bleed(?:ing)?|blood (?:won'?t stop|everywhere)|coughing (?:up )?blood|vomiting blood",
        "swelling" to "(?:legs|ankles|feet|face|throat|tongue|lips) (?:are |is )?(?:swelling|swelled|swollen)|swollen (?:legs|ankles|feet|face|throat|tongue|lips)",
        "cough" to "cough(?:ing)?",
    ).map { (label, pattern) -> label to Regex("(?<![a-z'])(?:$pattern)(?![a-z])") }

    private val NEGATION = Regex("(?:^|\\s)(?:no|not|never|without|don'?t|doesn'?t|didn'?t|isn'?t|wasn'?t|aren'?t|haven'?t|hasn'?t|deny|denies|denied|zero|none|nothing like|no longer|stopped)(?:\\s|$)")

    /** The symptom labels in one thing he said (empty when there's none). Only labels from the list above. */
    fun labels(text: String): List<String> {
        val t = " " + text.lowercase().replace('’', '\'').replace(Regex("[^a-z' ]"), " ").replace(Regex("\\s+"), " ").trim() + " "
        return SYMPTOMS.filter { (_, re) ->
            re.findAll(t).any { m ->
                // A negation within the three words before the mention cancels it ("no chest pain", "not dizzy").
                val before = t.substring(0, m.range.first).trim().split(' ').takeLast(3).joinToString(" ")
                !NEGATION.containsMatchIn(" $before ")
            }
        }.map { it.first }
    }

    /**
     * For an alert: from his lines (time, text) in the window, the times he mentioned symptoms and which. Lines
     * with none are left out entirely; the output holds labels only, never his text.
     */
    fun forAlert(lines: List<Pair<Long, String>>): List<Pair<Long, List<String>>> =
        lines.mapNotNull { (t, text) -> labels(text).takeIf { it.isNotEmpty() }?.let { t to it } }

    /** Every label an alert could ever show (for the test that nothing else can come out). */
    val allLabels: Set<String> get() = SYMPTOMS.map { it.first }.toSet()
}
