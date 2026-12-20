package com.pulsepointlabs.sarahmonitor.audio

import com.pulsepointlabs.sarahmonitor.core.PelvicPulse
import com.pulsepointlabs.sarahmonitor.session.FlagSeverity
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * One live alert: [spoken] is what Sarah says, [short] is for the screen. [still] (0.78.2): what must still be true of
 * the live reading when her turn comes, or it isn't said (a reading that already crossed back).
 */
data class LiveAlert(val kind: AlertKind, val severity: FlagSeverity, val spoken: String, val short: String, val atMs: Long, val still: Still? = null)

/**
 * 0.78.2: the condition an alert states, checked against the reading on screen ([key] as in [LiveSlots]) right before
 * she says it. A reading that's gone (strap off) doesn't cancel it. Pure; unit-tested.
 */
data class Still(val key: String, val min: Double? = null, val max: Double? = null) {
    fun holds(value: Double?): Boolean = value == null || ((min == null || value >= min) && (max == null || value <= max))
}

data class AlertLimits(val highHr: Int = 0, val lowHr: Int = 45, val longHoldS: Int = 10)

/**
 * Watches the live streams and raises [LiveAlert]s. The rules are the streaming versions of [com.pulsepointlabs.sarahmonitor.session.SessionFlags]
 * (same thresholds and persistence), with hysteresis so nothing flip-flops at a threshold and a per-alert cooldown
 * so it doesn't nag. Pure Kotlin; time comes from the samples.
 */
class LiveAlertEngine(private val limits: () -> AlertLimits = { AlertLimits() }) {
    private companion object {
        /** About five minutes of heart rate before "under your rest" means anything. */
        const val DROP_MIN_SAMPLES = 300
        const val HRV_DROP_MIN_MEDIAN = 15
        const val HRV_DROP_MIN_FALL = 8.0
    }
    private val hr = ArrayDeque<Pair<Long, Int>>()
    private val smooth = ArrayDeque<Pair<Long, Double>>()
    private val hrHistogram = IntArray(256)
    private var hrCount = 0
    private val rmssdHistogram = IntArray(401)
    private var rmssdCount = 0
    private val lastFired = mutableMapOf<AlertKind, Long>()
    private val latched = mutableSetOf<AlertKind>()
    private var highSince: Long? = null
    private var lowSince: Long? = null
    private var hrvLowSince: Long? = null
    private var loadSince: Long? = null
    private var noContactSince: Long? = null
    private var lastHrAt: Long? = null
    private val shift = SustainedHrChangeDetector()
    private val pulses = ArrayDeque<PelvicPulse>()
    private val pulsePeaks = mutableListOf<Double>()
    private var lastPulseCount = 0
    private var holdLatched = false
    private var burstChainStart: Long? = null

    @Synchronized
    fun reset() {
        hr.clear(); smooth.clear(); hrHistogram.fill(0); hrCount = 0; rmssdHistogram.fill(0); rmssdCount = 0
        lastFired.clear(); latched.clear()
        highSince = null; lowSince = null; hrvLowSince = null; loadSince = null; noContactSince = null; lastHrAt = null
        shift.reset(); pulses.clear(); pulsePeaks.clear(); lastPulseCount = 0; holdLatched = false; burstChainStart = null
    }

    private fun fire(out: MutableList<LiveAlert>, kind: AlertKind, t: Long, severity: FlagSeverity, spoken: String, short: String, still: Still? = null) {
        val previous = lastFired[kind]
        if (previous != null && t - previous < kind.cooldownMs) return
        lastFired[kind] = t
        out += LiveAlert(kind, severity, spoken, short, t, still)
    }

    private fun median(histogram: IntArray, count: Int): Int? {
        if (count == 0) return null
        var seen = 0
        histogram.forEachIndexed { value, n -> seen += n; if (seen * 2 >= count) return value }
        return null
    }

    private fun percentile(histogram: IntArray, count: Int, q: Double): Int? {
        if (count == 0) return null
        var seen = 0
        histogram.forEachIndexed { value, n -> seen += n; if (seen >= count * q) return value }
        return null
    }

    /** Heart data from one H10 packet. [ectopic] is true if any RR in it was classed premature/ectopic. */
    @Synchronized
    fun onHeart(t: Long, bpm: Int?, rmssd: Double?, load: Int?, contact: Boolean?, ectopic: Boolean): List<LiveAlert> {
        val out = mutableListOf<LiveAlert>()
        val lim = limits()
        // Contact: off for 10 s straight.
        if (contact == false) {
            val since = noContactSince ?: t.also { noContactSince = it }
            if (t - since >= 10_000L && AlertKind.SignalLost !in latched) {
                latched += AlertKind.SignalLost
                fire(out, AlertKind.SignalLost, t, FlagSeverity.Info, "Heart strap has lost skin contact.", "H10 contact lost")
            }
            // 0.53.1: off the chest, whatever heart rate the strap still sends isn't his. It never feeds the heart-rate
            // alerts ("climbed and held", surge, high), and the trend starts over once it's back on skin.
            clearTrend()
            return out
        } else {
            noContactSince = null
            if (bpm != null) latched -= AlertKind.SignalLost
        }
        if (bpm == null || bpm !in 25..250) return out
        // Back after a gap (strap off, out of range): the minute before the gap isn't compared with now.
        lastHrAt?.let { if (t - it > 20_000L) clearTrend() }
        lastHrAt = t
        hr.addLast(t to bpm)
        while (hr.isNotEmpty() && t - hr.first().first > 15_000L) hr.removeFirst()
        hrHistogram[bpm]++; hrCount++
        val s = hr.sumOf { it.second }.toDouble() / hr.size
        smooth.addLast(t to s)
        while (smooth.isNotEmpty() && t - smooth.first().first > 120_000L) smooth.removeFirst()
        val now = bpm
        val minuteAgo = smooth.firstOrNull { t - it.first <= 60_000L }?.second
        val change = minuteAgo?.let { (s - it).roundToInt() }
        // 0.65: spoken readings are live slots ({hr|142}): she says the heart rate on screen as she gets to it, and the
        // change from that same reading. The numbers here are what she says if the strap's gone by then.
        fun changeWords() = when {
            change == null || abs(change) < 5 -> ""
            change > 0 -> ", up {hr^${minuteAgo!!.roundToInt()}|$change} in the last minute"
            else -> ", down {hr_${minuteAgo!!.roundToInt()}|${-change}} in the last minute"
        }

        // High HR: limit is fixed, or "auto" = session median + 25 (at least 100), like the auto-flags.
        val med = median(hrHistogram, hrCount)
        val highLimit = if (lim.highHr > 0) lim.highHr else if (hrCount >= 30 && med != null) max(100, med + 25) else null
        if (highLimit != null) {
            if (s >= highLimit) {
                val since = highSince ?: t.also { highSince = it }
                if (t - since >= 30_000L && AlertKind.HighHr !in latched) {
                    latched += AlertKind.HighHr
                    fire(out, AlertKind.HighHr, t, if (now >= 150) FlagSeverity.High else FlagSeverity.Notable,
                        "Heart rate {hr|$now}${changeWords()}. Above $highLimit for 30 seconds.", "HR $now (> $highLimit)",
                        Still("hr", min = highLimit.toDouble()))
                }
            } else {
                highSince = null
                if (s < highLimit - 5) latched -= AlertKind.HighHr
            }
        }
        if (s < lim.lowHr) {
            val since = lowSince ?: t.also { lowSince = it }
            // 0.78.2: a fast drop just said already covers it (it said both, seconds apart).
            if (lastFired[AlertKind.HrDrop]?.let { t - it < 120_000L } == true) latched += AlertKind.LowHr
            if (t - since >= 30_000L && AlertKind.LowHr !in latched) {
                latched += AlertKind.LowHr
                fire(out, AlertKind.LowHr, t, if (now < 40) FlagSeverity.High else FlagSeverity.Notable,
                    if (lim.lowHr >= 60) "Heart rate's down to {hr|$now}, under your ${lim.lowHr} target." else "Heart rate is low, {hr|$now}, under ${lim.lowHr} for 30 seconds.",
                    "HR $now (< ${lim.lowHr})", Still("hr", max = lim.lowHr - 1.0))
            }
        } else {
            lowSince = null
            if (s > lim.lowHr + 5) latched -= AlertKind.LowHr
        }
        // Surge: 15 s average up 25+ from its lowest point in the previous minute.
        val lowest = smooth.filter { t - it.first <= 60_000L }.minByOrNull { it.second }
        if (lowest != null) {
            val rise = s - lowest.second
            if (rise >= 25 && AlertKind.HrSurge !in latched) {
                latched += AlertKind.HrSurge
                val secs = ((t - lowest.first) / 1000).coerceAtLeast(1)
                fire(out, AlertKind.HrSurge, t, if (rise >= 40) FlagSeverity.High else FlagSeverity.Notable,
                    "Heart rate surge: {hr|$now}, up {hr^${lowest.second.roundToInt()}|${rise.roundToInt()}} in $secs seconds.", "HR surge +${rise.roundToInt()}",
                    Still("hr", min = lowest.second + 15))
            } else if (rise < 10) latched -= AlertKind.HrSurge
        }
        // Fast drop under rest (0.50): a vagal response (a catheter at the sphincter or bladder neck, straining, a
        // bladder emptying) shows as heart rate falling 15+ within a minute to below the calm end of this session.
        // Settling after a climax or a surge comes back down to about rest, not under it.
        val highest = smooth.filter { t - it.first <= 60_000L }.maxByOrNull { it.second }
        val rest = if (hrCount >= DROP_MIN_SAMPLES) percentile(hrHistogram, hrCount, 0.15) else null
        if (highest != null && rest != null) {
            val fall = highest.second - s
            if (fall >= 15 && s <= rest - 5 && AlertKind.HrDrop !in latched) {
                latched += AlertKind.HrDrop
                val secs = ((t - highest.first) / 1000).coerceAtLeast(1)
                fire(out, AlertKind.HrDrop, t, if (now < 50 || fall >= 30) FlagSeverity.High else FlagSeverity.Notable,
                    "Heart rate fell fast: {hr|$now}, down {hr_${highest.second.roundToInt()}|${fall.roundToInt()}} in $secs seconds, under your rest.", "HR drop -${fall.roundToInt()}",
                    Still("hr", max = rest - 1.0))
            } else if (s >= rest) latched -= AlertKind.HrDrop
        }
        shift.add(t, bpm)?.let { c ->
            val up = c.direction == SustainedHrDirection.Increase
            fire(out, AlertKind.HrShift, t, FlagSeverity.Info,
                "Heart rate has ${if (up) "climbed" else "settled"} and held: {hr|${c.recentBpm.roundToInt()}} now, ${if (up) "up" else "down"} {hr${if (up) "^" else "_"}${c.baselineBpm.roundToInt()}|${abs(c.deltaBpm).roundToInt()}} from the last couple of minutes.",
                "HR ${if (up) "up" else "down"} ${abs(c.deltaBpm).roundToInt()} (held)",
                // 0.78.2: still held by her turn (a "held" climb that had already faded).
                if (up) Still("hr", min = c.baselineBpm + 8) else Still("hr", max = c.baselineBpm - 8))
        }
        // HRV drop: RMSSD at or below 60% of the session median for a minute.
        if (rmssd != null && rmssd.isFinite()) {
            rmssdHistogram[rmssd.roundToInt().coerceIn(0, 400)]++; rmssdCount++
            val rMed = median(rmssdHistogram, rmssdCount)
            // 0.71.1: a real drop, not noise at the floor. Dec 13 it fired 15 times for "4 against a median of 8":
            // a few milliseconds is beat-to-beat wobble down there. It now needs a median of 15 ms or more and a fall of
            // at least 8 ms as well as the 60%.
            if (rmssdCount >= 120 && rMed != null && rMed >= HRV_DROP_MIN_MEDIAN) {
                if (rmssd <= rMed * 0.6 && rMed - rmssd >= HRV_DROP_MIN_FALL) {
                    val since = hrvLowSince ?: t.also { hrvLowSince = it }
                    if (t - since >= 60_000L && AlertKind.HrvDrop !in latched) {
                        latched += AlertKind.HrvDrop
                        fire(out, AlertKind.HrvDrop, t, if (rmssd <= rMed * 0.4) FlagSeverity.High else FlagSeverity.Notable,
                            "HRV has dropped: RMSSD {rmssd|${rmssd.roundToInt()}}, against a session median of $rMed.", "RMSSD ${rmssd.roundToInt()} (median $rMed)",
                            Still("rmssd", max = rMed * 0.7))
                    }
                } else {
                    hrvLowSince = null
                    if (rmssd > rMed * 0.7) latched -= AlertKind.HrvDrop
                }
            }
        }
        // Load: 58+ for a minute; re-arms once it falls below 45 (as SarahVS's stress gate).
        if (load != null) {
            if (load >= 58) {
                val since = loadSince ?: t.also { loadSince = it }
                if (t - since >= 60_000L && AlertKind.HighLoad !in latched) {
                    latched += AlertKind.HighLoad
                    val high = load >= 82
                    fire(out, AlertKind.HighLoad, t, if (high) FlagSeverity.High else FlagSeverity.Notable,
                        if (high) "Load is high, {load|$load}." else "Load is elevated, {load|$load}, for a minute now.", "Load $load",
                        Still("load", min = 50.0))
                }
            } else {
                loadSince = null
                if (load < 45) latched -= AlertKind.HighLoad
            }
        }
        return out
    }

    /**
     * 0.75.2: a named extra beat (PVC, PAC, couplet, run, bigeminy). Single beats keep the alert's cooldown; couplets,
     * runs and patterns always come through.
     */
    @Synchronized
    fun onEctopy(e: com.pulsepointlabs.sarahmonitor.hrv.EctopyDetector.Event): List<LiveAlert> {
        val out = mutableListOf<LiveAlert>()

        val severity = when (e.pattern) {
            com.pulsepointlabs.sarahmonitor.hrv.EctopyDetector.Pattern.Run -> FlagSeverity.High
            com.pulsepointlabs.sarahmonitor.hrv.EctopyDetector.Pattern.Couplet, com.pulsepointlabs.sarahmonitor.hrv.EctopyDetector.Pattern.Bigeminy, com.pulsepointlabs.sarahmonitor.hrv.EctopyDetector.Pattern.Trigeminy -> FlagSeverity.Notable
            com.pulsepointlabs.sarahmonitor.hrv.EctopyDetector.Pattern.Single -> FlagSeverity.Info
        }
        if (e.pattern != com.pulsepointlabs.sarahmonitor.hrv.EctopyDetector.Pattern.Single) lastFired.remove(AlertKind.IrregularBeat)
        fire(out, AlertKind.IrregularBeat, e.t, severity, e.spoken(), e.short())
        return out
    }

    /** The short-term heart-rate history the change alerts compare against. */
    private fun clearTrend() {
        hr.clear(); smooth.clear(); shift.reset(); highSince = null; lowSince = null
    }

    /** Call every few seconds: catches HR data stopping altogether. */
    @Synchronized
    fun tick(t: Long, h10Connected: Boolean): List<LiveAlert> {
        val out = mutableListOf<LiveAlert>()
        val last = lastHrAt ?: return out
        if (h10Connected && t - last >= 10_000L && AlertKind.SignalLost !in latched) {
            latched += AlertKind.SignalLost
            fire(out, AlertKind.SignalLost, t, FlagSeverity.Info, "No heart data for 10 seconds.", "No HR data")
        }
        return out
    }

    /** A sensor dropped its connection (after having been connected). */
    @Synchronized
    fun onDisconnected(t: Long, sensor: String): List<LiveAlert> {
        val out = mutableListOf<LiveAlert>()
        fire(out, AlertKind.SignalLost, t, FlagSeverity.Notable, "$sensor disconnected.", "$sensor disconnected")
        return out
    }

    @Synchronized
    fun onPelvic(t: Long, holding: Boolean, holdSeconds: Double?, pulseCount: Int, lastPulse: PelvicPulse?): List<LiveAlert> {
        val out = mutableListOf<LiveAlert>()
        val lim = limits()
        if (holding && (holdSeconds ?: 0.0) >= lim.longHoldS && !holdLatched) {
            holdLatched = true
            fire(out, AlertKind.LongHold, t, FlagSeverity.Notable, "Holding ${lim.longHoldS} seconds.", "Hold ${lim.longHoldS} s")
        }
        if (!holding) holdLatched = false
        if (pulseCount < lastPulseCount) { lastPulseCount = 0; pulses.clear() }
        if (pulseCount > lastPulseCount && lastPulse != null) {
            lastPulseCount = pulseCount
            val typical = pulsePeaks.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
            if (typical != null && pulsePeaks.size >= 5 && lastPulse.peakKpa >= max(3.0, typical * 2)) {
                fire(out, AlertKind.StrongContraction, t, FlagSeverity.Notable,
                    "Strong contraction, ${com.pulsepointlabs.sarahmonitor.core.Pressure.spoken(lastPulse.peakKpa)}.", "Strong ${com.pulsepointlabs.sarahmonitor.core.Pressure.withUnit(lastPulse.peakKpa)}")
            }
            pulsePeaks += lastPulse.peakKpa
            pulses.addLast(lastPulse)
            while (pulses.size > 20) pulses.removeFirst()
            // Burst: trailing chain of short contractions, each starting within 3 s of the previous.
            var chain = 1
            val list = pulses.toList()
            for (i in list.size - 1 downTo 1) {
                if (list[i].onsetMs - list[i - 1].onsetMs <= 3_000L && list[i].durationS < 4.0 && list[i - 1].durationS < 4.0) chain++ else break
            }
            val chainStart = list[list.size - chain].onsetMs
            if (chain >= 4 && burstChainStart != chainStart) {
                burstChainStart = chainStart
                val group = list.takeLast(chain)
                val spacing = (group.last().onsetMs - group.first().onsetMs) / 1000.0 / (chain - 1)
                fire(out, AlertKind.ContractionBurst, t, FlagSeverity.Notable,
                    "Contraction burst: $chain in a row, about ${"%.1f".format(spacing)} seconds apart.", "Burst ×$chain")
            }
        }
        return out
    }

    @Synchronized
    fun onBp(t: Long, systolic: Int, diastolic: Int, where: String? = null): List<LiveAlert> {
        val out = mutableListOf<LiveAlert>()
        if (systolic < 90) {
            fire(out, AlertKind.LowBp, t, if (systolic < 80) FlagSeverity.High else FlagSeverity.Notable,
                "Blood pressure is low, $systolic over $diastolic${where?.let { ", $it" } ?: ""}.", "BP $systolic/$diastolic")
        }
        if (systolic >= 140 || diastolic >= 90) {
            val severe = systolic >= 180 || diastolic >= 120
            fire(out, AlertKind.HighBp, t, if (severe) FlagSeverity.High else FlagSeverity.Notable,
                "Blood pressure $systolic over $diastolic${if (severe) ", very high" else ""}${where?.let { ", $it" } ?: ""}.", "BP $systolic/$diastolic")
        }
        return out
    }

    @Synchronized
    fun onGlucose(t: Long, mgDl: Double): List<LiveAlert> {
        val out = mutableListOf<LiveAlert>()
        val v = mgDl.roundToInt()
        when {
            mgDl < 70 -> fire(out, AlertKind.Glucose, t, if (mgDl < 54) FlagSeverity.High else FlagSeverity.Notable, "Glucose is low, $v.", "Glucose $v")
            mgDl > 180 -> fire(out, AlertKind.Glucose, t, if (mgDl > 250) FlagSeverity.High else FlagSeverity.Notable, "Glucose is high, $v.", "Glucose $v")
        }
        return out
    }
}

enum class SustainedHrDirection { Increase, Decrease }

data class SustainedHrChange(val direction: SustainedHrDirection, val baselineBpm: Double, val recentBpm: Double, val deltaBpm: Double)

/** SarahVS's detector: a change held across the last 45 s versus the 2 minutes before, not a single packet. */
class SustainedHrChangeDetector(
    private val deltaThresholdBpm: Double = 12.0,
    private val rearmThresholdBpm: Double = 5.0,
    private val baselineWindowMs: Long = 120_000L,
    private val recentWindowMs: Long = 45_000L,
    private val minimumBaselineSpanMs: Long = 60_000L,
    private val minimumRecentSpanMs: Long = 30_000L
) {
    private data class Sample(val timestampMs: Long, val bpm: Int)

    private val samples = ArrayDeque<Sample>()
    private var lastTimestampMs = Long.MIN_VALUE
    private var latchedDirection: SustainedHrDirection? = null

    fun add(timestampMs: Long, bpm: Int): SustainedHrChange? {
        if (timestampMs <= lastTimestampMs || bpm !in 25..250) return null
        lastTimestampMs = timestampMs
        samples.addLast(Sample(timestampMs, bpm))
        val cutoff = timestampMs - 5 * 60_000L
        while (samples.firstOrNull()?.timestampMs?.let { it < cutoff } == true) samples.removeFirst()
        val recentStart = timestampMs - recentWindowMs
        val baselineStart = recentStart - baselineWindowMs
        val baseline = samples.filter { it.timestampMs in baselineStart until recentStart }
        val recent = samples.filter { it.timestampMs >= recentStart }
        if (!hasSpan(baseline, minimumBaselineSpanMs) || !hasSpan(recent, minimumRecentSpanMs)) return null
        val baselineAverage = baseline.map { it.bpm }.average()
        val recentAverage = recent.map { it.bpm }.average()
        val delta = recentAverage - baselineAverage
        if (abs(delta) <= rearmThresholdBpm) latchedDirection = null
        val direction = when {
            delta >= deltaThresholdBpm -> SustainedHrDirection.Increase
            delta <= -deltaThresholdBpm -> SustainedHrDirection.Decrease
            else -> return null
        }
        if (latchedDirection == direction) return null
        val supporting = recent.count {
            if (direction == SustainedHrDirection.Increase) it.bpm >= baselineAverage + deltaThresholdBpm / 2
            else it.bpm <= baselineAverage - deltaThresholdBpm / 2
        }.toDouble() / recent.size
        if (supporting < 0.8) return null
        latchedDirection = direction
        return SustainedHrChange(direction, baselineAverage, recentAverage, delta)
    }

    fun reset() { samples.clear(); lastTimestampMs = Long.MIN_VALUE; latchedDirection = null }

    private fun hasSpan(values: List<Sample>, minimumSpanMs: Long): Boolean =
        values.size >= 2 && values.last().timestampMs - values.first().timestampMs >= minimumSpanMs
}
