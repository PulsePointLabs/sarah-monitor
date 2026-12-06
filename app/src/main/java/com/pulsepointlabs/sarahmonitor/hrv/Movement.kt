package com.pulsepointlabs.sarahmonitor.hrv

import kotlin.math.abs
import kotlin.math.sqrt

data class MovementSampleMetrics(
    val vectorMagnitudeMilliG: Double,
    val dynamicMagnitudeMilliG: Double,
    val movementClass: String
)

/**
 * Per-sample movement with gravity taken out (0.49): each axis high-passed at 1 Hz, then the 3-D size. The old
 * |acceleration| − 1000 mg read 40+ mg standing still, because the H10 doesn't read exactly 1 g at rest.
 */
class MovementTracker(private val rateHz: Double = 25.0) {
    private val f = Array(3) { com.pulsepointlabs.sarahmonitor.core.Biquad.highPass(1.0, rateHz) }
    private var lastT = Long.MIN_VALUE
    private var warm = 0

    /** Movement for this sample, mg (0 while the filter settles after a start or a gap). */
    fun add(t: Long, x: Int, y: Int, z: Int): Double {
        val a = doubleArrayOf(x.toDouble(), y.toDouble(), z.toDouble())
        if (lastT == Long.MIN_VALUE || t - lastT > 1_000L || t < lastT) {
            for (k in 0..2) { f[k].reset(); f[k].prime(a[k], highPass = true) }
            warm = 0
        }
        lastT = t
        var m2 = 0.0
        for (k in 0..2) { val h = f[k].step(a[k]); m2 += h * h }
        return if (warm < rateHz.toInt()) { warm++; 0.0 } else sqrt(m2)
    }
}

/** Movement classes for the old per-sample reading (kept for old recordings' labels). */
object MovementAnalyzer {
    const val LOW_MOTION_DYNAMIC_MG = 90.0
    const val MILD_MOTION_DYNAMIC_MG = 180.0
    const val MODERATE_MOTION_DYNAMIC_MG = 360.0

    fun classify(xMilliG: Int, yMilliG: Int, zMilliG: Int): MovementSampleMetrics {
        val vector = sqrt(
            xMilliG.toDouble() * xMilliG.toDouble() +
                yMilliG.toDouble() * yMilliG.toDouble() +
                zMilliG.toDouble() * zMilliG.toDouble()
        )
        val dynamic = abs(vector - 1000.0)
        val klass = when {
            dynamic < LOW_MOTION_DYNAMIC_MG -> "low_motion"
            dynamic < MILD_MOTION_DYNAMIC_MG -> "mild_motion"
            dynamic < MODERATE_MOTION_DYNAMIC_MG -> "moderate_motion"
            else -> "high_motion"
        }
        return MovementSampleMetrics(vector, dynamic, klass)
    }

    fun displayLabel(movementClass: String?): String = when (movementClass) {
        "low_motion" -> "Still"
        "mild_motion" -> "Mild motion"
        "moderate_motion" -> "Active"
        "high_motion" -> "Heavy motion"
        else -> "Unavailable"
    }
}
