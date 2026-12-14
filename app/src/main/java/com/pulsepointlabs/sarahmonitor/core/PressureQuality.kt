package com.pulsepointlabs.sarahmonitor.core

// 0.71.1: its own file so the home base compiles the very same rule (audit finding 2).
/**
 * Measurement quality of one CIVET sample. Stored with every sample (by name) from 0.25.0; older recordings have
 * none and are treated as [Unknown] unless the review's replay finds a problem.
 *
 * [usable]: the sample may feed contraction detection, pressure statistics and the arousal engine.
 */
enum class PressureQuality(val label: String, val usable: Boolean, val fault: Boolean = false) {
    /** Connected and showing pressure, but logging hasn't been switched on (positioning, settling, calibrating). */
    Preview("Preview, not logging", false),
    /** A rest or reference capture is running. */
    Calibrating("Calibrating", false),
    /** Back after a signal gap (reconnect); waiting a few seconds before trusting it again. */
    Stabilizing("Stabilizing", false),
    Valid("Logging", true),
    /** Pressure fell well below the relaxed rest: the sensor may have slipped or deflated. */
    SuspectedDisplacement("Possible sensor displacement", false, true),
    /**
     * The resting floor moved well below the captured rest and stayed there. Recorded by 0.25–0.37 as a fault that
     * stopped analysis; from 0.38 the rest follows it instead ([Rebased]) and old recordings are re-based in review.
     */
    BaselineShift("Rest level shifted", false, true),
    /** Rest followed a slow shift of the resting floor (logging continued; above-rest is against the new rest). */
    Rebased("Logging (rest re-based)", true),
    /** The user said the sensor had a problem (slipped, re-seated, re-inflated). */
    ReportedProblem("Sensor problem reported", false, true),
    /** The sensor was being put in or taken out, as planned (review only): not analysed, and not a problem either. */
    Placement("Sensor being placed", false),
    /** Recorded before quality states existed (0.24 and earlier). */
    Unknown("Quality unknown (older recording)", true);

    companion object {
        fun of(name: String?): PressureQuality? = entries.firstOrNull { it.name == name }
    }
}
