package com.pulsepointlabs.sarahmonitor.core

import kotlin.math.max
import kotlin.math.sqrt

/** One trace point: time, raw pressure, pressure above rest (null until a rest level exists) and its quality. */
data class PelvicPoint(
    val timestampMs: Long,
    val pressureKpa: Double,
    val aboveRestKpa: Double?,
    val gapBefore: Boolean,
    val quality: PressureQuality = PressureQuality.Valid
)

/** A completed contraction: rise above the hold threshold and back down. */
data class PelvicPulse(val onsetMs: Long, val endMs: Long, val peakKpa: Double) {
    val durationS: Double get() = (endMs - onsetMs) / 1000.0
}

enum class RestSource { None, Auto, Captured }

/**
 * Where the sensor is, read from the pressure alone (0.59). Room pressure = out of the body or not inflated; a rise
 * from there = being placed / inflated; steady for a few seconds = seated (rest set by itself).
 */
enum class Seat(val label: String) { Unknown("Waiting for pressure"), Out("Not in or not inflated"), Settling("Settling"), Seated("Seated") }

/** Five seconds of pressure, for Sarah and the trend: peak and mean above rest, and whether it could be analyzed. */
data class PelvicBin(val startMs: Long, val maxAboveKpa: Double?, val meanAboveKpa: Double?, val usable: Boolean, val seat: Seat)

enum class CaptureKind { Rest, Reference }

data class CaptureStatus(val kind: CaptureKind, val remainingS: Double, val message: String)

/** Something that changed the meaning of the pressure signal, timestamped for the recording. */
data class PelvicEvent(val timestampMs: Long, val kind: String, val detail: String)

data class PelvicSnapshot(
    val pressureKpa: Double? = null,
    val aboveRestKpa: Double? = null,
    val restKpa: Double? = null,
    val restSource: RestSource = RestSource.None,
    val referenceKpa: Double? = null,
    val percentOfReference: Double? = null,
    val thresholdKpa: Double = PelvicProcessor.MIN_THRESHOLD_KPA,
    val holding: Boolean = false,
    val holdSeconds: Double? = null,
    val lastPulse: PelvicPulse? = null,
    val pulseCount: Int = 0,
    val pulsesLastMinute: Int = 0,
    val average30s: Double? = null,
    val max30s: Double? = null,
    val sessionMax: Double? = null,
    val longestHoldS: Double? = null,
    /** +1 rising, -1 falling, 0 steady: last 30 s average vs the 30 s before. */
    val trend: Int = 0,
    val capture: CaptureStatus? = null,
    val message: String? = null,
    val trace: List<PelvicPoint> = emptyList(),
    /** Quality of the latest sample (what the recording stores with it). */
    val quality: PressureQuality = PressureQuality.Preview,
    /** The user switched pressure logging on (contractions and statistics count only then). */
    val logging: Boolean = false,
    /** The current hold has lasted longer than a contraction can: sustained elevation, origin unknown. */
    val sustained: Boolean = false,
    /** Where the sensor is (only tracked with automatic seating on). */
    val seat: Seat = Seat.Unknown,
    /** Tone (slow part, kPa above rest) and contractions in the last minute, from [LivePelvicSignal] (pulses on held tone count). */
    val toneKpa: Double? = null,
    val livePulses: Int = 0,
    /** The expulsion pattern is showing. */
    val expelling: Boolean = false,
    /**
     * 0.64: a reference learned from his own squeezes since the rest was set (no 5 s capture needed): the typical
     * peak of his stronger contractions. Null until there are [PelvicProcessor.AUTO_REF_MIN] of them. The Kegel
     * trainer uses it when no reference was captured by hand.
     */
    val autoReferenceKpa: Double? = null,
    /**
     * 0.64: how far the resting level has crept up above the set rest (0 when it hasn't). Contractions are measured
     * from here, so a slow creep isn't read as one endless squeeze; the number on the card stays above the set rest.
     */
    val restingFloorKpa: Double = 0.0,
    /**
     * 0.78.1: the one pelvic number every screen shows (card, overlay, Kegel): pressure above his current resting
     * level ([restingFloorKpa] off the set rest, following drift both ways). Null when there's no rest yet.
     */
    val levelKpa: Double? = null
) {
    /** The reference to score against: one captured by hand wins, else the one learned from his squeezes. */
    val bestReferenceKpa: Double? get() = referenceKpa ?: autoReferenceKpa
    /** Above-rest pressure only when it may be analyzed (null while previewing, calibrating or faulted). */
    val usableAboveRestKpa: Double? get() = aboveRestKpa?.takeIf { quality.usable }
    /** [levelKpa] only when it may be analyzed: what the card and overlay show. */
    val usableLevelKpa: Double? get() = levelKpa?.takeIf { quality.usable }
}

/**
 * Turns raw CIVET pressure into "pressure above rest" plus hold/pulse detection, with a measurement-quality state
 * on every sample.
 *
 * Workflow: connect and watch the live pressure while positioning (Preview). Capture a relaxed rest (or let auto
 * rest settle), then switch logging on. Only then do contractions, holds and pressure statistics count. Calibration
 * and preview samples are still recorded raw, labeled with their quality, and never feed the analysis.
 *
 * Rest comes from a 5 s relaxed capture when the user takes one, otherwise from a rolling low percentile of the
 * last 30 s ("auto rest"), which follows slow drift but is not as trustworthy as a captured rest. A reference
 * capture (a comfortable 5 s hold) lets the card show "% of reference". Readings are mechanical pressure relative
 * to the sensor's zero and seating, not calibrated muscle force; the rest level is not "zero anatomical pressure".
 *
 * While logging, [PressureIntegrity] watches for a suspected displacement (pressure far below rest) or a shifted
 * rest. Either one stops analysis until the user recaptures rest or resumes: a fault is never recalibrated away
 * silently. A signal gap (reconnect) waits [STABILIZE_MS] before trusting pressure again, without touching the rest.
 */
class PelvicProcessor {
    private val trace = ArrayDeque<PelvicPoint>()
    private val pulses = ArrayDeque<PelvicPulse>()
    private val integrity = PressureIntegrity()
    private val events = mutableListOf<PelvicEvent>()
    private var capturedRest: Double? = null
    private var restNoise: Double? = null
    private var reference: Double? = null
    private var capture: CaptureKind? = null
    private var captureStartMs = 0L
    private val captureValues = mutableListOf<Double>()
    private var message: String? = null
    private var holdOnsetMs: Long? = null
    private var holdPeak = 0.0
    private var belowSinceMs: Long? = null
    private var pulseCount = 0
    private var sessionMax: Double? = null
    private var longestHold: Double? = null
    private var lastTimestamp: Long? = null
    private var logging = false
    private var fault: PressureQuality? = null
    private var stabilizeUntilMs: Long? = null
    /** Auto rest only looks at samples from here on (moved forward when the user resumes after a fault). */
    private var autoRestFromMs = Long.MIN_VALUE
    /** Since when pressure has been back in the plausible range after a suspected displacement. */
    private var recoveredSince: Long? = null
    /** Rest was re-based this session (samples after it are stored as [PressureQuality.Rebased]). */
    private var rebased = false

    /**
     * 0.59: the sensor's seating is read from the pressure, so he doesn't have to press anything. Room pressure means
     * out or deflated (never analyzed, never an alarm); a steady level after inflating sets rest and starts logging.
     * Off by default so the manual workflow (and its tests) stays exactly as it was; the app switches it on.
     */
    var autoSeat = false
    private var seat = Seat.Unknown
    private var ambientSince: Long? = null
    private val settle = ArrayDeque<Pair<Long, Double>>()
    /** Since when a steady level well above rest has held (air added: re-seat). */
    private var highSteadySince: Long? = null
    private val bins = ArrayDeque<PelvicBin>()
    private val binValues = mutableListOf<Double>()
    private var binUsable = 0
    private var binCount = 0
    private var binStart: Long? = null
    private val history = ArrayDeque<PelvicPulse>()
    /** 0.64: when the current rest was set; the auto reference only learns from squeezes after it. */
    private var restSetAtMs = Long.MIN_VALUE
    /** 0.64: the resting level contractions are measured from (follows a creep upward; see [RestingFloor]). */
    private val floor = RestingFloor()
    private var floorEventAt = Long.MIN_VALUE
    private var floorWasUp = false

    @Synchronized
    fun reset() {
        trace.clear(); pulses.clear(); capture = null; captureValues.clear(); integrity.reset()
        holdOnsetMs = null; belowSinceMs = null; holdPeak = 0.0
        pulseCount = 0; sessionMax = null; longestHold = null; lastTimestamp = null; message = null
        logging = false; fault = null; stabilizeUntilMs = null; autoRestFromMs = Long.MIN_VALUE; recoveredSince = null; rebased = false
        seat = Seat.Unknown; ambientSince = null; settle.clear(); highSteadySince = null
        bins.clear(); binValues.clear(); binUsable = 0; binCount = 0; binStart = null; history.clear()
        restSetAtMs = Long.MIN_VALUE
        floor.reset(); floorEventAt = Long.MIN_VALUE; floorWasUp = false
    }

    /** The last [HISTORY_MS] in five-second bins plus the contractions in it (what Sarah reads). */
    @Synchronized
    fun history(): Pair<List<PelvicBin>, List<PelvicPulse>> = bins.toList() to history.toList()

    /** Clears session statistics (counts, maxima) but keeps rest, reference and the logging state. */
    @Synchronized
    fun resetStats() {
        pulses.clear(); pulseCount = 0; sessionMax = null; longestHold = null
    }

    @Synchronized
    fun startCapture(kind: CaptureKind, nowMs: Long): String? {
        if (kind == CaptureKind.Reference && capturedRest == null) return if (autoSeat) "Put the sensor in and inflate it first; rest sets itself." else "Capture rest first, fully relaxed."
        capture = kind
        captureStartMs = nowMs
        captureValues.clear()
        abortHold()
        message = null
        event(nowMs, "capture_start", if (kind == CaptureKind.Rest) "rest capture started" else "reference capture started")
        return null
    }

    @Synchronized
    fun clearCalibration() {
        capturedRest = null; restNoise = null; reference = null; message = null
        integrity.reset()
        lastTimestamp?.let { event(it, "rest_auto", "switched to auto rest") }
    }

    /** Switches pressure logging on. Needs a rest level (captured, or auto rest once it has settled). */
    @Synchronized
    fun startLogging(nowMs: Long): String? {
        if (capture != null) return "Wait for the capture to finish."
        val rest = currentRest(nowMs, trace.lastOrNull()?.pressureKpa)
            ?: return "No rest level yet. Relax and capture rest (or wait a few seconds for auto rest)."
        val wasFault = fault
        logging = true
        fault = null
        stabilizeUntilMs = null
        integrity.reset()
        resetStats()
        abortHold()
        message = "Logging pressure. Rest ${com.pulsepointlabs.sarahmonitor.core.Pressure.withUnit(rest)} (${if (capturedRest != null) "captured" else "auto"})."
        event(nowMs, "logging_on", "rest ${com.pulsepointlabs.sarahmonitor.core.Pressure.record(rest)} ${if (capturedRest != null) "captured" else "auto"}" + (wasFault?.let { "; cleared ${it.label}" } ?: ""))
        return null
    }

    @Synchronized
    fun stopLogging(nowMs: Long) {
        if (!logging) return
        logging = false
        fault = null
        abortHold()
        message = "Pressure logging paused (preview only)."
        event(nowMs, "logging_off", "logging switched off")
    }

    /**
     * The user checked the sensor and wants analysis back with the current rest (a false alarm, or re-seated at
     * the same level). Auto rest starts fresh so the faulty stretch can't drag it down.
     */
    @Synchronized
    fun resume(nowMs: Long): String? {
        val was = fault ?: return null
        fault = null
        integrity.reset()
        if (capturedRest == null) autoRestFromMs = nowMs
        stabilizeUntilMs = nowMs + STABILIZE_MS
        message = "Resumed. Checking the signal for ${STABILIZE_MS / 1000} s."
        event(nowMs, "resumed", "user resumed after ${was.label}")
        return null
    }

    /** The user reported a sensor problem (slipped, re-seated, re-inflated): analysis stops until they recalibrate or resume. */
    @Synchronized
    fun reportProblem(nowMs: Long, note: String) {
        event(nowMs, "reported_problem", note.ifBlank { "sensor problem reported" })
        if (!logging) return
        fault = PressureQuality.ReportedProblem
        abortHold()
        message = "Sensor problem noted. Re-seat, then capture rest or tap Resume."
    }

    /** Events since the last call (for the recording). */
    @Synchronized
    fun drainEvents(): List<PelvicEvent> = events.toList().also { events.clear() }

    /** Everything needed to describe the calibration at a moment (session start). */
    @Synchronized
    fun describeState(): String =
        "seat ${if (autoSeat) seat.name else "manual"}; quality ${quality(lastTimestamp ?: 0L, currentRestOrNull()).name}; logging ${if (logging) "on" else "off"}; " +
            "rest ${currentRestOrNull()?.let { "%.2f".format(it) } ?: "none"} (${if (capturedRest != null) "captured" else "auto"})" +
            (restNoise?.let { "; rest noise ±${"%.2f".format(it)}" } ?: "") + (reference?.let { "; reference ${"%.2f".format(it)}" } ?: "")

    @Synchronized
    fun ingest(timestampMs: Long, pressureKpa: Double): PelvicSnapshot {
        val previous = lastTimestamp
        val backwards = previous?.let { timestampMs < it } ?: false
        val gapMs = previous?.let { timestampMs - it } ?: 0L
        val gap = backwards || gapMs > GAP_MS
        lastTimestamp = timestampMs
        // The phone clock was corrected backwards: start the trace afresh rather than draw time out of order.
        if (backwards) trace.clear()
        if (gap) abortHold()
        if (logging && fault == null && (backwards || gapMs >= RECONNECT_GAP_MS)) {
            stabilizeUntilMs = timestampMs + STABILIZE_MS
            event(timestampMs, "signal_gap", if (backwards) "clock went backwards" else "no pressure for ${"%.1f".format(gapMs / 1000.0)} s; stabilizing")
        }
        handleCapture(timestampMs, pressureKpa, gap)
        if (autoSeat) seatStep(timestampMs, pressureKpa)

        val rest = currentRest(timestampMs, pressureKpa)
        val above = rest?.let { pressureKpa - it }
        // Out or settling: the integrity checks would call a planned removal a displacement.
        // A fall to room pressure is the sensor coming out (quiet), not a displacement alarm, from the first sample.
        val placing = autoSeat && (seat != Seat.Seated || pressureKpa < AMBIENT_KPA)
        val issue = if (placing) { integrity.reset(); null } else integrity.update(timestampMs, pressureKpa, above, rest, restNoise, capturedRest != null)
        val stabilizing = stabilizeUntilMs?.let { timestampMs < it } == true
        if (!stabilizing && stabilizeUntilMs != null) {
            stabilizeUntilMs = null
            event(timestampMs, "stable", "signal trusted again")
        }
        if (issue == PressureIntegrity.Issue.BaselineShift && logging && fault == null && capture == null && !stabilizing) {
            // The resting floor slid and stayed down: the rest follows it and analysis carries on (0.38). Before, this
            // stopped all pressure analysis until he recaptured rest, which threw away the last builds and the climax.
            val f = integrity.floor
            if (f != null && capturedRest != null) {
                capturedRest = capturedRest!! + f
                rebased = true
                floor.reset()
                integrity.reset()
                event(timestampMs, "rest_rebased", "rest moved ${com.pulsepointlabs.sarahmonitor.core.Pressure.record(f)} to ${com.pulsepointlabs.sarahmonitor.core.Pressure.record(capturedRest!!)}")
            }
        } else if (issue != null && logging && fault == null && capture == null && !stabilizing) raise(timestampMs, issue, pressureKpa, above, rest)
        // A suspected displacement clears itself once the signal is back where a seated sensor reads.
        if (fault == PressureQuality.SuspectedDisplacement && above != null) {
            if (above > -PressureIntegrity.shiftThreshold(restNoise)) {
                val since = recoveredSince ?: timestampMs.also { recoveredSince = it }
                if (timestampMs - since >= PressureIntegrity.RECOVER_MS) {
                    fault = null; recoveredSince = null; integrity.reset()
                    stabilizeUntilMs = timestampMs + 2_000L
                    message = "Signal back to normal. Logging."
                    event(timestampMs, "auto_resumed", "pressure back in range for ${PressureIntegrity.RECOVER_MS / 1000} s")
                }
            } else recoveredSince = null
        }

        val quality = quality(timestampMs, rest)
        bin(timestampMs, above, quality)
        trace.addLast(PelvicPoint(timestampMs, pressureKpa, above, gap, quality))
        while (trace.isNotEmpty() && timestampMs - trace.first().timestampMs > TRACE_MS) trace.removeFirst()

        val threshold = threshold()
        if (above != null && quality.usable) {
            // 0.64: measured from the resting floor, not the set rest. Before, a creep of a few mmHg above the rest
            // held "holding" on for minutes (8 in a row on Dec 10): no contraction counted for the response read,
            // alerts, Sarah or the review until he recaptured rest. Only an upward creep moves it, and only once it
            // has held for most of a minute, so a squeeze or a hold never pulls it along.
            val f = floor.add(timestampMs, above, threshold)
            floorEvent(timestampMs, f)
            detect(timestampMs, above - f, threshold)
            sessionMax = max(sessionMax ?: above, above)
        } else abortHold()
        while (pulses.isNotEmpty() && timestampMs - pulses.first().endMs > 60_000L) pulses.removeFirst()
        return snapshot(timestampMs, pressureKpa, above, rest, threshold, quality)
    }

    private fun quality(t: Long, rest: Double?): PressureQuality = when {
        capture != null -> PressureQuality.Calibrating
        autoSeat && (seat == Seat.Out || seat == Seat.Settling) -> PressureQuality.Placement
        fault != null -> fault!!
        !logging -> PressureQuality.Preview
        rest == null || stabilizeUntilMs?.let { t < it } == true -> PressureQuality.Stabilizing
        rebased -> PressureQuality.Rebased
        else -> PressureQuality.Valid
    }

    private fun raise(t: Long, issue: PressureIntegrity.Issue, pressure: Double, above: Double?, rest: Double?) {
        fault = when (issue) {
            PressureIntegrity.Issue.Displacement -> PressureQuality.SuspectedDisplacement
            PressureIntegrity.Issue.BaselineShift -> PressureQuality.BaselineShift
        }
        abortHold()
        message = when (issue) {
            PressureIntegrity.Issue.Displacement -> "Possible CIVET sensor displacement. Check the probe, then capture rest or tap Resume."
            PressureIntegrity.Issue.BaselineShift -> "Rest level shifted. Check the sensor, then capture a new rest or tap Resume."
        }
        event(t, if (issue == PressureIntegrity.Issue.Displacement) "suspected_displacement" else "baseline_shift",
            "pressure ${com.pulsepointlabs.sarahmonitor.core.Pressure.record(pressure)}, ${above?.let { com.pulsepointlabs.sarahmonitor.core.Pressure.record(it) } ?: "?"} vs rest ${rest?.let { com.pulsepointlabs.sarahmonitor.core.Pressure.record(it) } ?: "?"}")
    }

    private fun event(t: Long, kind: String, detail: String) {
        events += PelvicEvent(t, kind, detail)
        if (events.size > 200) events.removeAt(0)
    }

    private fun abortHold() {
        holdOnsetMs = null
        belowSinceMs = null
    }

    private fun handleCapture(timestampMs: Long, pressureKpa: Double, gap: Boolean) {
        val kind = capture ?: return
        if (gap) {
            capture = null
            message = "Signal interrupted. Repeat the ${if (kind == CaptureKind.Rest) "rest" else "hold"}."
            event(timestampMs, "capture_failed", "signal interrupted")
            return
        }
        captureValues += pressureKpa
        if (timestampMs - captureStartMs < CAPTURE_MS) return
        capture = null
        val values = captureValues.toList()
        if (values.size < MIN_CAPTURE_SAMPLES) {
            message = "Too few samples (${values.size}). Repeat."
            event(timestampMs, "capture_failed", "too few samples (${values.size})")
            return
        }
        // 0.64: a twitch or a cough inside the five seconds no longer fails the capture: the top and bottom tenth
        // are left out, and the limit is a little looser (he found it finicky).
        val trimmed = values.sorted().let { v -> val k = v.size / 10; v.subList(k, v.size - k) }
        val mean = trimmed.average()
        val sd = sqrt(trimmed.sumOf { (it - mean) * (it - mean) } / trimmed.size)
        when (kind) {
            CaptureKind.Rest -> {
                if (sd > CAPTURE_NOISE_KPA) {
                    message = "Rest wasn't steady (±${com.pulsepointlabs.sarahmonitor.core.Pressure.withUnit(sd)}). Relax and repeat."
                    event(timestampMs, "capture_failed", "rest not steady ±${com.pulsepointlabs.sarahmonitor.core.Pressure.record(sd)}")
                } else {
                    capturedRest = mean
                    restNoise = sd
                    rebased = false
                    reference = null
                    restSetAtMs = timestampMs
                    floor.reset()
                    integrity.reset()
                    val cleared = fault
                    // Recapturing rest is the user recalibrating: a fault ends here, under their control.
                    fault = null
                    stabilizeUntilMs = null
                    message = "Rest set at ${com.pulsepointlabs.sarahmonitor.core.Pressure.withUnit(mean)}." +
                        if (logging) " Logging." else " Tap Start logging when ready."
                    event(timestampMs, "rest_captured", "rest ${com.pulsepointlabs.sarahmonitor.core.Pressure.record(mean)} ±${com.pulsepointlabs.sarahmonitor.core.Pressure.record(sd)}" + (cleared?.let { "; cleared ${it.label}" } ?: ""))
                    resetStats()
                }
            }
            CaptureKind.Reference -> {
                val rest = capturedRest ?: return
                val ref = percentile(values, 0.95) - rest
                val minimum = max(0.1, (restNoise ?: 0.05) * 6)
                message = if (ref < minimum) {
                    event(timestampMs, "capture_failed", "reference too small")
                    "Hold was too small or noisy. Repeat a steady 5 s hold."
                } else {
                    reference = ref
                    event(timestampMs, "reference_captured", "reference ${com.pulsepointlabs.sarahmonitor.core.Pressure.record(ref)} above rest")
                    "Reference set: ${com.pulsepointlabs.sarahmonitor.core.Pressure.withUnit(ref)} above rest = 100%."
                }
            }
        }
    }

    private fun currentRestOrNull(): Double? = lastTimestamp?.let { currentRest(it, trace.lastOrNull()?.pressureKpa) }

    private fun currentRest(timestampMs: Long, pressureKpa: Double?): Double? {
        capturedRest?.let { return it }
        val recent = trace.filter { it.timestampMs >= autoRestFromMs && timestampMs - it.timestampMs <= AUTO_REST_WINDOW_MS }.map { it.pressureKpa } +
            listOfNotNull(pressureKpa)
        if (recent.size < AUTO_REST_MIN_SAMPLES) return null
        return percentile(recent, 0.2)
    }

    private fun threshold(): Double = max(MIN_THRESHOLD_KPA, (restNoise ?: 0.0) * 5)

    private fun detect(timestampMs: Long, above: Double, threshold: Double) {
        val onset = holdOnsetMs
        if (onset == null) {
            if (above >= threshold) {
                holdOnsetMs = timestampMs
                holdPeak = above
                belowSinceMs = null
            }
            return
        }
        holdPeak = max(holdPeak, above)
        if (above < threshold * 0.5) {
            val since = belowSinceMs ?: timestampMs.also { belowSinceMs = it }
            if (timestampMs - since >= RELEASE_MS) {
                val pulse = PelvicPulse(onset, since, holdPeak)
                // Longer than a contraction can last: sustained elevation (posture, tone or drift), not a pulse.
                if (pulse.durationS >= MIN_PULSE_S && pulse.durationS <= MAX_CONTRACTION_S) {
                    pulses.addLast(pulse)
                    history.addLast(pulse)
                    while (history.isNotEmpty() && pulse.endMs - history.first().endMs > HISTORY_MS) history.removeFirst()
                    pulseCount++
                    longestHold = max(longestHold ?: pulse.durationS, pulse.durationS)
                }
                holdOnsetMs = null
                belowSinceMs = null
            }
        } else {
            belowSinceMs = null
        }
    }

    private fun snapshot(nowMs: Long, pressure: Double, above: Double?, rest: Double?, threshold: Double, quality: PressureQuality): PelvicSnapshot {
        // Statistics only from samples that may be analyzed.
        val recent = trace.filter { nowMs - it.timestampMs <= 30_000L && it.quality.usable }.mapNotNull { it.aboveRestKpa }
        val previous = trace.filter { nowMs - it.timestampMs in 30_001L..60_000L && it.quality.usable }.mapNotNull { it.aboveRestKpa }
        val avg = recent.takeIf { it.isNotEmpty() }?.average()
        val prevAvg = previous.takeIf { it.size >= 50 }?.average()
        val trend = when {
            avg == null || prevAvg == null || recent.size < 50 -> 0
            avg - prevAvg > 0.1 -> 1
            avg - prevAvg < -0.1 -> -1
            else -> 0
        }
        val onset = holdOnsetMs
        val holdS = onset?.let { (nowMs - it) / 1000.0 }
        val captureStatus = capture?.let { kind ->
            val remaining = ((CAPTURE_MS - (nowMs - captureStartMs)) / 1000.0).coerceAtLeast(0.0)
            CaptureStatus(kind, remaining, if (kind == CaptureKind.Rest) "Relax completely…" else "Hold a comfortable squeeze…")
        }
        return PelvicSnapshot(
            pressureKpa = pressure,
            aboveRestKpa = above,
            restKpa = rest,
            restSource = when {
                capturedRest != null -> RestSource.Captured
                rest != null -> RestSource.Auto
                else -> RestSource.None
            },
            referenceKpa = reference,
            percentOfReference = if (above != null && reference != null) above / reference!! * 100.0 else null,
            thresholdKpa = threshold,
            holding = onset != null,
            holdSeconds = holdS,
            lastPulse = pulses.lastOrNull(),
            pulseCount = pulseCount,
            pulsesLastMinute = pulses.size,
            average30s = avg,
            max30s = recent.maxOrNull(),
            sessionMax = sessionMax,
            longestHoldS = longestHold,
            trend = trend,
            capture = captureStatus,
            message = message,
            trace = trace.toList(),
            quality = quality,
            logging = logging,
            sustained = holdS != null && holdS > MAX_CONTRACTION_S,
            seat = seat,
            autoReferenceKpa = autoReference(nowMs, threshold),
            restingFloorKpa = floor.kpa,
            levelKpa = above?.let { it - floor.kpa }
        )
    }

    /**
     * 0.64 auto reference: the median of the stronger half of his contractions in the last [AUTO_REF_WINDOW_MS]
     * since the rest was set (rises of [MIN_PULSE_S]–[MAX_CONTRACTION_S], at least twice the hold threshold). A few
     * deliberate squeezes are enough; it follows him as he tires or gets stronger. Pure on the stored pulses.
     */
    private fun autoReference(nowMs: Long, threshold: Double): Double? =
        autoReferenceOf(history.filter { it.onsetMs >= restSetAtMs && nowMs - it.endMs <= AUTO_REF_WINDOW_MS }.map { it.peakKpa }, threshold)

    /**
     * Seating from pressure alone. Room pressure for [OUT_MS] = out or deflated. A rise from there = placing; once it
     * holds steady for [SETTLE_MS] the rest is that level and logging starts. Air added while seated (a steady level
     * [REINFLATE_KPA] above rest for [REINFLATE_MS]) re-seats the same way. Pure on its inputs; unit-tested.
     */
    private fun seatStep(t: Long, kpa: Double) {
        if (kpa < AMBIENT_KPA) {
            val since = ambientSince ?: t.also { ambientSince = it }
            if (seat != Seat.Out && (seat == Seat.Unknown || t - since >= OUT_MS)) {
                val was = seat
                seat = Seat.Out
                settle.clear(); highSteadySince = null
                abortHold()
                if (was == Seat.Seated || was == Seat.Settling) {
                    fault = null
                    message = "Sensor out or deflated. It starts again by itself once it's back in and inflated."
                    event(t, "sensor_out", "pressure at room level (${Pressure.record(kpa)})")
                } else message = "Sensor reads room pressure: put it in and inflate it."
            }
            return
        }
        ambientSince = null
        // A little above room level before it counts as going in, so it doesn't flicker at the edge.
        if (seat == Seat.Out && kpa < AMBIENT_KPA * 1.5) return
        if (seat == Seat.Out || seat == Seat.Unknown) {
            seat = Seat.Settling
            settle.clear()
            message = "Sensor going in. Hold still a few seconds once it's inflated."
            event(t, "sensor_placing", "pressure rose to ${Pressure.record(kpa)}")
        }
        settle.addLast(t to kpa)
        while (settle.isNotEmpty() && t - settle.first().first > SETTLE_MS) settle.removeFirst()
        val span = settle.last().first - settle.first().first
        val values = settle.map { it.second }
        val mean = values.average()
        val sd = sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size)
        val steady = span >= SETTLE_MS - 200 && values.size >= MIN_CAPTURE_SAMPLES && sd <= MAX_REST_NOISE_KPA
        when (seat) {
            // Steady but low: it's in, not inflated yet (going in uninflated reads 5-15 mmHg).
            Seat.Settling -> if (steady && capture == null) {
                if (mean >= MIN_SEATED_KPA) seated(t, mean, sd, "seated") else message = "Sensor's in. Inflate it, then hold still a few seconds."
            }
            Seat.Seated -> {
                val rest = capturedRest
                val high = rest != null && mean - rest >= REINFLATE_KPA && sd <= MAX_REST_NOISE_KPA && span >= SETTLE_MS - 200
                highSteadySince = if (high) highSteadySince ?: t else null
                if (highSteadySince != null && t - highSteadySince!! >= REINFLATE_MS) seated(t, mean, sd, "re-inflated")
            }
            else -> Unit
        }
    }

    /** Notes in the recording when the resting level starts and stops creeping (at most once a minute). */
    private fun floorEvent(t: Long, f: Double) {
        val up = f > 0.0
        if (up == floorWasUp || t - floorEventAt < 60_000L) return
        floorWasUp = up; floorEventAt = t
        event(t, if (up) "rest_creep" else "rest_creep_end", if (up) "resting level ${Pressure.record(f)} above rest; contractions measured from it" else "resting level back at rest")
    }

    private fun seated(t: Long, mean: Double, sd: Double, why: String) {
        seat = Seat.Seated
        floor.reset()
        capturedRest = mean
        restNoise = sd
        restSetAtMs = t
        rebased = false
        fault = null
        stabilizeUntilMs = null
        highSteadySince = null
        integrity.reset()
        abortHold()
        logging = true
        message = "Sensor ${if (why == "seated") "seated" else "re-inflated"}. Rest ${Pressure.withUnit(mean)}. Logging."
        event(t, "rest_auto", "$why: rest ${Pressure.record(mean)} ±${Pressure.record(sd)}; logging on")
    }

    private fun bin(t: Long, above: Double?, quality: PressureQuality) {
        val start = binStart ?: t.also { binStart = it }
        if (t - start >= BIN_MS) {
            val usable = binCount > 0 && binUsable * 2 >= binCount
            bins.addLast(PelvicBin(start, binValues.maxOrNull(), binValues.takeIf { it.isNotEmpty() }?.average(), usable, seat))
            while (bins.isNotEmpty() && t - bins.first().startMs > HISTORY_MS) bins.removeFirst()
            binValues.clear(); binUsable = 0; binCount = 0; binStart = t
        }
        binCount++
        if (quality.usable && above != null) { binUsable++; binValues += above }
    }

    companion object {
        const val MIN_THRESHOLD_KPA = 0.3
        /** Below this the sensor reads room pressure: out of the body or not inflated (the CIVET reads about 0 in air). */
        const val AMBIENT_KPA = 0.8
        /** Room pressure this long = out (a brief dip, like a push or a cough, isn't). */
        const val OUT_MS = 1_500L
        /** An inflated sensor rests well above this (about 30 mmHg); lower and steady = in but not inflated. */
        const val MIN_SEATED_KPA = 4.0
        /** Steady this long after inflating sets the rest by itself. */
        const val SETTLE_MS = 5_000L
        /** Air added while seated: a steady level this far above rest for [REINFLATE_MS] re-seats (no squeeze is held that still for half a minute). */
        const val REINFLATE_KPA = 8.0
        const val REINFLATE_MS = 30_000L
        const val BIN_MS = 5_000L
        const val HISTORY_MS = 20 * 60_000L
        const val GAP_MS = 1_000L
        /** A gap this long (link stall or reconnect) makes the signal re-stabilize before it counts again. */
        const val RECONNECT_GAP_MS = 3_000L
        const val STABILIZE_MS = 5_000L
        const val TRACE_MS = 120_000L
        const val CAPTURE_MS = 5_000L
        const val MIN_CAPTURE_SAMPLES = 25
        const val MAX_REST_NOISE_KPA = 0.25
        /** A hand-captured rest may wobble this much (after trimming); the automatic seating keeps [MAX_REST_NOISE_KPA]. */
        const val CAPTURE_NOISE_KPA = 0.35
        const val AUTO_REST_WINDOW_MS = 30_000L
        const val AUTO_REST_MIN_SAMPLES = 20
        const val RELEASE_MS = 200L
        const val MIN_PULSE_S = 0.2
        /**
         * Longest rise still called a contraction. Voluntary pelvic-floor holds are seconds to tens of seconds;
         * anything longer is reported as sustained elevation (origin unknown). Exploratory boundary.
         */
        const val MAX_CONTRACTION_S = 30.0

        /** 0.64 auto reference: squeezes this many, in the last ten minutes. */
        const val AUTO_REF_MIN = 3
        const val AUTO_REF_WINDOW_MS = 10 * 60_000L

        /** The median of the stronger half of these contraction peaks (each at least twice [threshold]). Pure; tested. */
        fun autoReferenceOf(peaks: List<Double>, threshold: Double): Double? {
            val strong = peaks.filter { it >= threshold * 2 }.sortedDescending()
            if (strong.size < AUTO_REF_MIN) return null
            val top = strong.take(maxOf(AUTO_REF_MIN, (strong.size + 1) / 2))
            return percentile(top, 0.5)
        }

        fun percentile(values: List<Double>, p: Double): Double {
            val sorted = values.sorted()
            if (sorted.isEmpty()) return Double.NaN
            val index = (p * (sorted.size - 1)).coerceIn(0.0, (sorted.size - 1).toDouble())
            val lo = index.toInt()
            val hi = kotlin.math.min(lo + 1, sorted.size - 1)
            return sorted[lo] + (sorted[hi] - sorted[lo]) * (index - lo)
        }
    }
}

/**
 * 0.64: the resting level contractions are measured from: the 10th percentile of the last [WINDOW_MS] of usable
 * pressure above rest, recomputed twice a second, once there is a full minute of it (so a hold early on can never become the floor). It only ever sits above the
 * rest (a slide down re-bases the rest itself, [PressureIntegrity]) and stays 0 inside half the hold threshold, so
 * a steady session measures exactly as before. Shared by the live detector and the review. Checked on the Dec 7 and
 * Dec 10 recordings: the creep that held "holding" on for minutes is gone; real surges of tone still read as
 * sustained elevation.
 */
class RestingFloor {
    private val win = ArrayDeque<Pair<Long, Double>>()
    private var at = Long.MIN_VALUE
    var kpa = 0.0
        private set

    fun reset() { win.clear(); at = Long.MIN_VALUE; kpa = 0.0 }

    fun add(t: Long, aboveKpa: Double, thresholdKpa: Double): Double {
        win.addLast(t to aboveKpa)
        while (win.isNotEmpty() && t - win.first().first > WINDOW_MS) win.removeFirst()
        if ((at == Long.MIN_VALUE || t - at >= 500L) && win.last().first - win.first().first >= MIN_SPAN_MS) {
            at = t
            val f = PelvicProcessor.percentile(win.map { it.second }, 0.1)
            // 0.78.1: follows a slow slide down as well as a creep up (he saw the overlay sit below zero). Replayed on
            // the Dec 7, 9 and 17 recordings: time reading below zero fell by half to two thirds, squeeze peaks
            // unchanged. Inside half the hold threshold either way it stays 0, so a steady session reads as before.
            kpa = if (kotlin.math.abs(f) < thresholdKpa * 0.5) 0.0 else f
        }
        return kpa
    }

    companion object {
        const val WINDOW_MS = 60_000L
        const val MIN_SPAN_MS = 59_000L
    }
}
