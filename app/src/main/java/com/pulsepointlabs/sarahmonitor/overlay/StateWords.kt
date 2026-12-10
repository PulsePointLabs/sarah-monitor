package com.pulsepointlabs.sarahmonitor.overlay

/**
 * A reading in a word, with its level on one scale shared by every overlay, so a word's color means the same thing
 * everywhere: [LOW] (slow, blue), 0 (fine, green), 1 (yellow), 2 (orange), 3 (red), or [NEUTRAL] (grey, not a level:
 * "Preview", "Calibrating").
 */
data class StateWord(val text: String, val level: Int) {
    companion object {
        const val LOW = -1
        const val NEUTRAL = 9
        /** Pink: he said he's aroused, so the reading is arousal, not strain. */
        const val AROUSED = 8
    }
}

/**
 * The state word on each overlay's name bar and pill. The word's color is the reading's level; the number's color
 * is its direction (rising, falling), so the two never argue. Pure; unit-tested.
 */
object StateWords {
    fun heartRate(bpm: Int?): StateWord? = when {
        bpm == null -> null
        bpm < 55 -> StateWord("Slow", StateWord.LOW)
        bpm < 100 -> StateWord("Normal", 0)
        bpm < 120 -> StateWord("Up", 1)
        bpm < 140 -> StateWord("High", 2)
        else -> StateWord("Very high", 3)
    }

    /** RMSSD in ms: low HRV is the strained end. */
    fun rmssd(ms: Double?): StateWord? = when {
        ms == null -> null
        ms < 15 -> StateWord("Very low", 3)
        ms < 25 -> StateWord("Low", 2)
        ms < 40 -> StateWord("Fair", 1)
        else -> StateWord("Good", 0)
    }

    /** Physiological load, 0–100 (the words the Load card uses). */
    fun load(score: Int?): StateWord? = when {
        score == null -> null
        score < 25 -> StateWord("Settled", 0)
        score < 50 -> StateWord("Mild", 1)
        score < 75 -> StateWord("Elevated", 2)
        else -> StateWord("High", 3)
    }

    /** Stress while he's said he's aroused: the same number, read as arousal. */
    fun stress(score: Int?, aroused: Boolean): StateWord? = if (aroused && score != null) StateWord("Aroused", StateWord.AROUSED) else stress(score)

    /** Stress, 0–100, on the stress estimator's own bands (25 / 50 / 70): its word and its color now agree. */
    fun stress(score: Int?): StateWord? = when {
        score == null -> null
        score < 25 -> StateWord("Calm", 0)
        score < 50 -> StateWord("Mild", 1)
        score < 70 -> StateWord("Elevated", 2)
        else -> StateWord("High", 3)
    }

    /** Blood pressure category (AHA bands, the same cutoffs as its color). */
    fun bloodPressure(systolic: Int?, diastolic: Int?): StateWord? = when {
        systolic == null || diastolic == null -> null
        systolic >= 180 || diastolic >= 120 -> StateWord("Crisis", 3)
        systolic >= 140 || diastolic >= 90 -> StateWord("Stage 2", 3)
        systolic >= 130 || diastolic >= 80 -> StateWord("Stage 1", 2)
        systolic >= 120 -> StateWord("Elevated", 1)
        else -> StateWord("Normal", 0)
    }

    /**
     * Pelvic pressure above rest, in the display unit (mmHg bands, like its trend colors). When the reading can't be
     * trusted the word says why instead: [quality] is the PressureQuality name.
     */
    fun pelvic(aboveRest: Double?, quality: String, usable: Boolean): StateWord? = when {
        !usable -> when (quality) {
            "Preview" -> StateWord("Preview", StateWord.NEUTRAL)
            "Calibrating" -> StateWord("Calibrating", StateWord.NEUTRAL)
            "Stabilizing" -> StateWord("Settling", StateWord.NEUTRAL)
            "Placement" -> StateWord("Placing", StateWord.NEUTRAL)
            "SuspectedDisplacement", "ReportedProblem" -> StateWord("Check sensor", 2)
            "BaselineShift" -> StateWord("Rest moved", 2)
            else -> null
        }
        aboveRest == null -> null
        aboveRest < 5 -> StateWord("Relaxed", 0)
        aboveRest < 15 -> StateWord("Light", 1)
        aboveRest < 30 -> StateWord("Firm", 2)
        else -> StateWord("Strong", 3)
    }

    /** The near-climax score, 0–100. */
    fun nearClimax(score: Int?): StateWord? = when {
        score == null -> null
        score < 35 -> StateWord("Far", 0)
        score < 55 -> StateWord("Nearing", 1)
        score < 75 -> StateWord("Close", 2)
        else -> StateWord("Very close", 3)
    }

    /** Breaths a minute. */
    fun breathing(perMin: Double?): StateWord? = when {
        perMin == null -> null
        perMin < 10 -> StateWord("Slow", StateWord.LOW)
        perMin < 20 -> StateWord("Normal", 0)
        perMin < 28 -> StateWord("Fast", 2)
        else -> StateWord("Very fast", 3)
    }

    /** EMG, % of the calibrated hold. */
    fun emg(pct: Double?): StateWord? = when {
        pct == null -> null
        pct < 15 -> StateWord("Relaxed", 0)
        pct < 40 -> StateWord("Light", 1)
        pct < 70 -> StateWord("Active", 2)
        else -> StateWord("Strong", 3)
    }

    /** "just now", "12m ago", "3h ago": when a reading was taken, short enough for one chip. */
    fun ago(minutes: Int?): String? = when {
        minutes == null -> null
        minutes < 1 -> "just now"
        minutes < 120 -> "${minutes}m ago"
        else -> "${minutes / 60}h ago"
    }

    /** Which way blood pressure went since the reading before: -1 (down 20+) … +1 (up 20+), for its color and arrows. */
    fun bpDirection(previousSystolic: Int?, lastSystolic: Int?): Double? =
        if (previousSystolic == null || lastSystolic == null) null else ((lastSystolic - previousSystolic) / 20.0).coerceIn(-1.0, 1.0)
}
