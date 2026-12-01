package com.pulsepointlabs.sarahmonitor.vitals

/**
 * Where a body-composition number sits, in plain words (like the scale apps): Low / Standard / Acceptable / High /
 * Excellent. General adult ranges by sex (and age for metabolic age), for orientation, not a diagnosis. Pure; unit-tested.
 */
enum class BodyBand(val label: String) { Low("Low"), Standard("Standard"), Acceptable("Acceptable"), High("High"), VeryHigh("Very high"), Excellent("Excellent") }

object BodyStatus {
    fun bmi(v: Double): BodyBand = when {
        v < 18.5 -> BodyBand.Low
        v < 25.0 -> BodyBand.Standard
        v < 30.0 -> BodyBand.High
        else -> BodyBand.VeryHigh
    }

    fun bodyFat(pct: Double, male: Boolean): BodyBand = if (male) when {
        pct < 8 -> BodyBand.Low
        pct < 20 -> BodyBand.Standard
        pct < 25 -> BodyBand.Acceptable
        else -> BodyBand.High
    } else when {
        pct < 21 -> BodyBand.Low
        pct < 33 -> BodyBand.Standard
        pct < 39 -> BodyBand.Acceptable
        else -> BodyBand.High
    }

    fun visceral(v: Int): BodyBand = when {
        v <= 9 -> BodyBand.Standard
        v <= 14 -> BodyBand.High
        else -> BodyBand.VeryHigh
    }

    fun water(pct: Double, male: Boolean): BodyBand {
        val (lo, hi) = if (male) 50.0 to 65.0 else 45.0 to 60.0
        return when { pct < lo -> BodyBand.Low; pct <= hi -> BodyBand.Standard; else -> BodyBand.High }
    }

    fun skeletalMuscle(pct: Double, male: Boolean): BodyBand {
        val (lo, hi) = if (male) 44.0 to 56.0 else 37.0 to 48.0
        return when { pct < lo -> BodyBand.Low; pct <= hi -> BodyBand.Standard; else -> BodyBand.Excellent }
    }

    fun protein(pct: Double): BodyBand = when {
        pct < 16 -> BodyBand.Low
        pct < 18 -> BodyBand.Standard
        else -> BodyBand.Excellent
    }

    fun subcutaneous(pct: Double, male: Boolean): BodyBand {
        val (lo, hi) = if (male) 8.6 to 16.7 else 18.5 to 26.7
        return when { pct < lo -> BodyBand.Low; pct <= hi -> BodyBand.Standard; else -> BodyBand.High }
    }

    /** Metabolic age against his real age: at or under it is excellent, within five years standard. */
    fun metabolicAge(metabolic: Int, age: Int?): BodyBand? = age?.let { when {
        metabolic <= it -> BodyBand.Excellent
        metabolic <= it + 5 -> BodyBand.Standard
        else -> BodyBand.High
    } }

    /** BMI from weight and height when the scale didn't send one. */
    fun bmiFrom(weightKg: Double, heightCm: Double?): Double? = heightCm?.takeIf { it > 50 }?.let { weightKg / ((it / 100) * (it / 100)) }
}
