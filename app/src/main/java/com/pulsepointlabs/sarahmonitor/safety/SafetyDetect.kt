package com.pulsepointlabs.sarahmonitor.safety

import com.pulsepointlabs.sarahmonitor.core.Postures
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Safety watch (0.73): a hard fall, or a heart rhythm that can kill, while the chest strap is on and reading cleanly.
 *
 * The whole point is that it never cries wolf. Nothing here fires unless:
 *  - the strap reported skin contact on every packet around the event, and
 *  - the heart signal was clean just before it (beats the RR filter accepted, a real ECG amplitude), and
 *  - for the heart rules, the strap's own beat detector AND an independent read of the raw ECG agree, and
 *  - for a fall, the body is still on the strap afterward: contact holds and the heart keeps beating through it.
 * A strap dropped on the floor loses contact and its heartbeat, so it can't pass. Even then nothing is sent from
 * here: an event only starts Sarah's spoken check, which he answers or cancels before anyone is texted.
 *
 * Pure Kotlin, no Android: the phone runs it live and the home base replays his recordings through it (no false
 * alarms on real data is the bar). Inputs: the strap's heart-rate packets (about 1 a second, with RR intervals and
 * contact), raw ECG (130 Hz, microvolts) and raw accelerometer (25 Hz, milli-g, 2 g range).
 *
 * What it can't do, said plainly: one chest lead can't read QRS shape, so it can't tell VT from SVT, or catch a
 * short run of wide beats. A fast rhythm only counts when it's regular (an irregular one is usually the strap
 * counting T waves twice). It doesn't catch a slow slump to the floor (no hit). 0.76.7: a fall from lying or sitting
 * counts, and so does one where he moves afterward.
 */
enum class SafetyKind(val title: String, val spoken: String, val textLine: String) {
    Fall("Possible hard fall", "what looked like a hard fall", "possible hard fall"),
    NoBeat("No heartbeat on the strap", "no heartbeat on your strap", "no heartbeat detected on his chest strap (strap on, skin contact)"),
    Chaotic("Chaotic heart rhythm", "a chaotic heart rhythm with no clear beats", "chaotic heart rhythm with no clear beats (possible VF) on his chest strap"),
    VeryFast("Very fast heart rhythm", "a very fast heart rhythm while you're still", "sustained very fast heart rhythm while at rest"),
    VerySlow("Very slow heart rhythm", "a very slow heart rate", "sustained very slow heart rate");
}

data class SafetyEvent(
    val kind: SafetyKind,
    /** When it happened (the impact, or the start of the rhythm). */
    val atMs: Long,
    /** When the rule was satisfied (the end of its window). */
    val firedAtMs: Long,
    /** Heart rate around the event, from the strap (null when there were no beats). */
    val heartRate: Int?,
    /** Plain-English evidence, for the log and the review. */
    val evidence: String
)

class SafetyDetector(
    /** Bedtime posture calibration (on back, right side), when set; the default strap axes otherwise. */
    var back: DoubleArray? = null,
    var right: DoubleArray? = null
) {
    // ---- inputs ---------------------------------------------------------------------------------------------

    private class Packet(val ms: Long, val bpm: Int, val contact: Boolean?, val rr: IntArray, val accepted: BooleanArray)
    private class Acc(val ms: Long, val x: Int, val y: Int, val z: Int) { val mag = sqrt(x.toDouble() * x + y.toDouble() * y + z.toDouble() * z) }

    private val packets = ArrayDeque<Packet>()
    private val acc = ArrayDeque<Acc>()
    private val ecgT = LongRing(ECG_KEEP)
    private val ecgV = IntRing(ECG_KEEP)
    private val qrs = QrsDetector()
    private val ecgBeats = ArrayDeque<Long>()

    private var pendingFall: FallCandidate? = null
    private var freeFallRun = 0
    private var lastFreeFallEnd: Long? = null
    private var lastFreeFallMs = 0L
    private val lastFired = HashMap<SafetyKind, Long>()
    private var lastAnyFired: Long? = null

    /** Every rule that came close and why it stood down, for tuning on real data (not shown to him). */
    val nearMisses = ArrayDeque<String>()

    /** A strap heart-rate packet. [accepted] is the app's RR filter verdict for each interval (same length as [rr]). */
    fun onHeart(ms: Long, bpm: Int, contact: Boolean?, rr: List<Int>, accepted: List<Boolean>): List<SafetyEvent> {
        packets.addLast(Packet(ms, bpm, contact, rr.toIntArray(), BooleanArray(rr.size) { accepted.getOrElse(it) { false } }))
        while (packets.isNotEmpty() && ms - packets.first().ms > KEEP_MS) packets.removeFirst()
        val out = mutableListOf<SafetyEvent>()
        noBeat(ms)?.let(out::add)
        chaotic(ms)?.let(out::add)
        veryFast(ms)?.let(out::add)
        verySlow(ms)?.let(out::add)
        fallCheck(ms)?.let(out::add)
        return out.filter(::allowed)
    }

    fun onEcg(ms: Long, microvolts: Int) {
        // A gap (lost frames, reconnect): the beat detector starts over rather than reading the jump as a beat.
        if (ecgT.size > 0 && ms - ecgT.last() > 1_000L) qrs.reset()
        if (ecgT.size > 0 && ms <= ecgT.last()) return
        ecgT.add(ms); ecgV.add(microvolts)
        qrs.add(ms, microvolts)?.let { ecgBeats.addLast(it) }
        while (ecgBeats.isNotEmpty() && ms - ecgBeats.first() > KEEP_MS) ecgBeats.removeFirst()
    }

    fun onAcc(ms: Long, x: Int, y: Int, z: Int): List<SafetyEvent> {
        if (acc.isNotEmpty() && ms <= acc.last().ms) return emptyList()
        val a = Acc(ms, x, y, z)
        acc.addLast(a)
        while (acc.isNotEmpty() && ms - acc.first().ms > ACC_KEEP_MS) acc.removeFirst()
        // Free fall: the strap weighing almost nothing for a run of samples (a drop, not a jolt).
        if (a.mag < FREE_FALL_MG) { freeFallRun++; if (freeFallRun >= FREE_FALL_SAMPLES) { lastFreeFallEnd = ms; lastFreeFallMs = freeFallRun * 40L } }
        else freeFallRun = 0
        if (pendingFall == null && a.mag >= IMPACT_MG) {
            val afterDrop = lastFreeFallEnd?.let { ms - it in 0..IMPACT_AFTER_DROP_MS } == true
            val slam = a.mag >= SLAM_MG
            if (afterDrop || slam) pendingFall = FallCandidate(ms, afterDrop, if (afterDrop) lastFreeFallMs else 0L, a.mag)
        }
        return emptyList()
    }

    // ---- fall ----------------------------------------------------------------------------------------------

    private class FallCandidate(val impactMs: Long, val dropped: Boolean, val dropMs: Long, val peakMg: Double)

    /**
     * Checked on each heart packet: a candidate impact is judged once the [FALL_OBSERVE_END_MS] after it have been seen
     * (45 s, so it can see whether he got back up).
     *
     * 0.76.7: a hard hit with the strap still on his chest is enough to ask. Dec 16, 1:32 PM: lying still on his
     * right side, then about 25 s of violent movement with a 2.85 g hit, then lying still again, heart beating and
     * strap on skin throughout. The 0.73 rule threw it out ("hard jolt while already reclined or lying") because it
     * only counted a fall that started upright, ended lying, and lay still afterward. That misses a fall out of bed
     * or off the couch, a fall from sitting, and a fall where he's hurt and moving. Sarah's spoken check is what
     * keeps a false alarm from texting anyone, so the detector no longer tries to be sure he fell.
     * It stands down only when: the strap came off (contact lost or no heart rate after: a dropped strap), he was
     * clearly busy before AND kept going after (a workout, sex, horseplay: hard movement both sides of the hit), or
     * half a minute later he's upright and moving about (on his feet: 542 h of his recordings had five such bumps).
     */
    private fun fallCheck(now: Long): SafetyEvent? {
        val c = pendingFall ?: return null
        if (now < c.impactMs + FALL_OBSERVE_END_MS) return null
        pendingFall = null
        fun miss(why: String): SafetyEvent? { nearMiss(c.impactMs, "fall", why); return null }
        // Before: 40 to 10 s ahead of the hit (a fall's own scramble starts seconds before the impact).
        val pre = acc.filter { it.ms in (c.impactMs - 40_000L)..(c.impactMs - 10_000L) }
        val post = acc.filter { it.ms in (c.impactMs + FALL_OBSERVE_START_MS)..(c.impactMs + FALL_OBSERVE_END_MS) }
        val settled = acc.filter { it.ms in (c.impactMs + FALL_SETTLED_FROM_MS)..(c.impactMs + FALL_OBSERVE_END_MS) }
        if (post.size < 300 || settled.size < 150) return miss("not enough motion data after it")
        // The strap stayed on him: skin contact on every packet from 10 s before to the end, and it kept reading a
        // heart rate. (Not the RR filter's verdict: it throws out most beats while he's thrashing, Dec 16 1:32 PM.)
        val around = packets.filter { it.ms in (c.impactMs - 10_000L)..(c.impactMs + FALL_OBSERVE_END_MS) }
        if (around.size < 30) return miss("heart packets missing around it")
        if (around.any { it.contact != true }) return miss("strap lost skin contact (dropped or pulled off)")
        val after = packets.filter { it.ms in (c.impactMs + 2_000L)..(c.impactMs + FALL_OBSERVE_END_MS) }
        if (after.count { it.bpm in 25..230 } < after.size * 0.8) return miss("no heart rate on the strap afterward (strap off)")
        val end = Postures.read(meanVec(settled), back, right)
        val endMoving = dynamicMg(settled)
        val busyBefore = if (pre.size >= 200) dynamicMg(pre) else 0.0
        val busyAfter = dynamicMg(post)
        if (busyBefore > FALL_CARRY_ON_MG && busyAfter > FALL_CARRY_ON_MG && endMoving > FALL_STILL_MAX_MG)
            return miss("busy before and kept going after (${busyBefore.toInt()} then ${busyAfter.toInt()} mg)")
        // Where he ended up, half a minute on: back on his feet and moving about is not someone who's down.
        if (end.inclineDeg < Postures.UPRIGHT_MAX_DEG && endMoving > FALL_STILL_MAX_MG)
            return miss("back upright and moving afterward (${end.inclineDeg.toInt()}°, ${endMoving.toInt()} mg)")
        val preRead = acc.filter { it.ms in (c.impactMs - 14_000L)..(c.impactMs - 10_000L) }.takeIf { it.size >= 25 }?.let { Postures.read(meanVec(it), back, right) }
        val hr = after.lastOrNull()?.bpm
        val how = if (c.dropped) "a ${c.dropMs} ms drop, then a hit" else "a hard hit"
        val from = preRead?.let { "${it.posture.label.lowercase()} (${it.inclineDeg.toInt()}°)" } ?: "unknown"
        val stillness = if (endMoving <= FALL_STILL_MAX_MG) "still" else "moving (${endMoving.toInt()} mg)"
        return SafetyEvent(SafetyKind.Fall, c.impactMs, now, hr,
            "$how (${"%.1f".format(c.peakMg / 1000)} g or more), from $from; 30 s later ${end.posture.label.lowercase()} (${end.inclineDeg.toInt()}°) and $stillness; strap on with a heart rate")
    }

    // ---- heart ---------------------------------------------------------------------------------------------

    /**
     * Asystole: for 8 s the strap reports no beats, the raw ECG goes flat (its spikes are gone) and the independent
     * detector finds nothing, while every packet says the strap is on skin and the signal was clean just before.
     */
    private fun noBeat(now: Long): SafetyEvent? {
        val start = now - NO_BEAT_MS
        val win = packets.filter { it.ms > start }
        if (win.size < 6 || win.any { it.contact != true }) return null
        if (win.any { it.rr.isNotEmpty() }) return null
        fun miss(why: String): SafetyEvent? { nearMiss(start, "no beat", why); return null }
        if (!ecgContinuous(start, now)) return miss("ECG had gaps")
        val ref = ecgSpikeSize(start - 30_000L, start - 1_000L) ?: return miss("no clean ECG before it")
        if (ref < MIN_GOOD_ECG_UV) return miss("ECG was weak before it (${ref.toInt()} µV)")
        if (!cleanBefore(start)) return miss("signal wasn't clean before it")
        if (clipped(start, now)) return miss("ECG pinned at its limit")
        val worst = maxSpikeIn(start, now)
        if (worst > ref * FLAT_FRACTION) return miss("ECG still shows spikes (${worst.toInt()} of ${ref.toInt()} µV)")
        if (ecgBeats.any { it > start }) return miss("the ECG read still found beats")
        return SafetyEvent(SafetyKind.NoBeat, start, now, null, "no beats for ${NO_BEAT_MS / 1000} s: the strap reported none, the ECG went flat (largest swing ${worst.toInt()} µV against ${ref.toInt()} before), strap on skin")
    }

    /**
     * VF-like: for 12 s the ECG is busy but has no organized beats (the strap reports none or nonsense, and the
     * independent read is wildly irregular), while he's lying still (so it isn't movement on the electrodes), the
     * strap is on skin, and there was a normal clean rhythm just before.
     */
    private fun chaotic(now: Long): SafetyEvent? {
        val start = now - CHAOS_MS
        val win = packets.filter { it.ms > start }
        if (win.size < 9 || win.any { it.contact != true }) return null
        val strapRr = win.flatMap { it.rr.toList() }
        val strapOrganized = organized(strapRr.map { it.toDouble() })
        if (strapOrganized) return null
        val beats = ecgBeats.filter { it > start }
        val ecgRr = beats.zipWithNext { a, b -> (b - a).toDouble() }
        val ecgOrganized = organized(ecgRr)
        if (ecgOrganized) return null
        // Must look busy (not flat: that's the no-beat rule) and must not be motion on the electrodes.
        val ref = ecgSpikeSize(start - 40_000L, start - 2_000L) ?: return null
        val busy = maxSpikeIn(start, now)
        if (busy <= ref * FLAT_FRACTION) return null
        fun miss(why: String): SafetyEvent? { nearMiss(start, "chaotic", why); return null }
        if (!ecgContinuous(start, now)) return miss("ECG had gaps")
        // Beats are sharp spikes over a quiet line; VF is a continuous wobble that spends most of its time away from
        // the middle (the "time out of band" defibrillators use). A rate change or a missed beat is still spikes.
        // In VF there's nothing for the strap to call a beat. Real data: a strap shifted while lying still swings the
        // ECG for seconds while the strap keeps counting good beats right through it.
        val goodBeats = win.sumOf { p -> p.accepted.count { it } }
        if (goodBeats > CHAOS_MAX_GOOD_BEATS) return miss("strap still counted $goodBeats good beats")
        if (clipped(start, now)) return miss("ECG pinned at its limit (electrodes moving, not the heart)")
        if (busy > ref * CHAOS_MAX_SWING_X) return miss("ECG swings far bigger than any heart signal (${busy.toInt()} µV)")
        val wobble = wobbleFraction(start, now, ref) ?: return miss("no ECG")
        if (wobble < VF_WOBBLE_MIN) return miss("ECG still made of sharp beats (${"%.2f".format(wobble)})")
        if (ref < MIN_GOOD_ECG_UV) return miss("ECG was weak before it")
        val still = acc.filter { it.ms > start }
        if (still.size < 200) return miss("no motion data")
        val moving = dynamicMg(still)
        if (moving > CHAOS_STILL_MAX_MG) return miss("moving (${moving.toInt()} mg): likely motion on the electrodes")
        if (!cleanBefore(start)) return miss("rhythm wasn't clean before it")
        return SafetyEvent(SafetyKind.Chaotic, start, now, null, "${CHAOS_MS / 1000} s of busy ECG with no organized beats (strap and ECG read both irregular), lying still, strap on skin, clean rhythm before")
    }

    /** Sustained, regular, very fast rhythm at rest: 30 s, both the strap and the ECG read agree, not exercise. */
    private fun veryFast(now: Long): SafetyEvent? {
        val start = now - FAST_MS
        val win = packets.filter { it.ms > start }
        if (win.size < 25) return null
        val rr = win.flatMap { it.rr.toList() }
        if (rr.size < 60) return null
        val strapHr = 60_000.0 / rr.average()
        if (strapHr < FAST_BPM) return null
        fun miss(why: String): SafetyEvent? { nearMiss(start, "very fast", why); return null }
        if (win.any { it.contact != true }) return miss("contact dropped")
        if (!regular(rr)) return miss("irregular (likely double-counted beats)")
        if (clipped(start, now)) return miss("ECG pinned at its limit (electrodes moving)")
        val ecgHr = ecgRate(start, now) ?: return miss("ECG read had no rate")
        if (abs(ecgHr - strapHr) / strapHr > 0.12) return miss("ECG read disagrees (${ecgHr.toInt()} vs ${strapHr.toInt()})")
        val motion = acc.filter { it.ms > start - 60_000L }
        if (motion.size < 500) return miss("no motion data")
        val moving = dynamicMg(motion)
        if (moving > REST_MAX_MG) return miss("moving (${moving.toInt()} mg): exertion")
        return SafetyEvent(SafetyKind.VeryFast, start, now, strapHr.toInt(), "${strapHr.toInt()} a minute for ${FAST_MS / 1000} s, regular, confirmed by the ECG read (${ecgHr.toInt()}), at rest, strap on skin")
    }

    /** Sustained very slow rate: 20 s under 30 a minute, a strong ECG, both reads agree (no missed beats). */
    private fun verySlow(now: Long): SafetyEvent? {
        val start = now - SLOW_MS
        val win = packets.filter { it.ms > start }
        if (win.size < 16) return null
        val rr = win.flatMap { it.rr.toList() }
        if (rr.size < 5) return null
        val strapHr = 60_000.0 / rr.average()
        if (strapHr >= SLOW_BPM) return null
        fun miss(why: String): SafetyEvent? { nearMiss(start, "very slow", why); return null }
        if (win.any { it.contact != true }) return miss("contact dropped")
        // Real data: moving, the electrodes rub, the strap reports garbage gaps (8.9 s, 3 s, 0.6 s) and the ECG pins.
        // A truly slow heart beats slowly and steadily: every interval long, steady from beat to beat.
        if (rr.any { it < SLOW_MIN_RR_MS }) return miss("short intervals mixed in (artifact)")
        if (cv(rr.map { it.toDouble() }) > SLOW_MAX_CV) return miss("intervals all over the place (artifact)")
        if (!ecgContinuous(start, now)) return miss("ECG had gaps")
        if (clipped(start, now)) return miss("ECG pinned at its limit (electrodes moving)")
        val motion = acc.filter { it.ms > start }
        if (motion.size < 300) return miss("no motion data")
        val moving = dynamicMg(motion)
        if (moving > REST_MAX_MG) return miss("moving (${moving.toInt()} mg): electrodes rubbing")
        val size = ecgSpikeSize(start, now) ?: return miss("no ECG")
        if (size < MIN_GOOD_ECG_UV) return miss("ECG weak (${size.toInt()} µV): beats may be missed")
        val ecgHr = ecgRate(start, now) ?: return miss("ECG read had no rate")
        if (abs(ecgHr - strapHr) / strapHr > 0.15) return miss("ECG read disagrees (${ecgHr.toInt()} vs ${strapHr.toInt()})")
        if (!cleanBefore(start)) return miss("signal wasn't clean before it")
        return SafetyEvent(SafetyKind.VerySlow, start, now, strapHr.toInt(), "${strapHr.toInt()} a minute for ${SLOW_MS / 1000} s, confirmed by the ECG read (${ecgHr.toInt()}), strong ECG, strap on skin")
    }

    // ---- shared checks -------------------------------------------------------------------------------------

    /** The 30 s before [at]: contact on every packet and most beats accepted by the RR filter. */
    private fun cleanBefore(at: Long): Boolean {
        val pre = packets.filter { it.ms in (at - 30_000L)..at }
        if (pre.size < 20 || pre.any { it.contact != true }) return false
        val n = pre.sumOf { it.rr.size }
        val ok = pre.sumOf { p -> p.accepted.count { it } }
        return n >= 15 && ok >= n * 0.75
    }

    private fun ecgContinuous(from: Long, to: Long): Boolean {
        var count = 0; var prev = from; var maxGap = 0L
        ecgT.forEachIn(from, to) { t -> maxGap = maxOf(maxGap, t - prev); prev = t; count++ }
        maxGap = maxOf(maxGap, to - prev)
        return maxGap <= 600L && count >= (to - from) * 130 / 1000 * 0.85
    }

    /** Typical QRS size: the median of the peak-to-peak swing in each 2 s slice (null without enough ECG). */
    private fun ecgSpikeSize(from: Long, to: Long): Double? {
        val slices = mutableListOf<Double>()
        var s = from
        while (s + 2_000L <= to) { swing(s, s + 2_000L)?.let(slices::add); s += 2_000L }
        if (slices.size < 3) return null
        return slices.sorted()[slices.size / 2]
    }

    /** The biggest 2 s swing in the window, so a single remaining beat anywhere counts. */
    private fun maxSpikeIn(from: Long, to: Long): Double {
        var best = 0.0; var s = from
        while (s < to) { swing(s, minOf(s + 2_000L, to))?.let { best = maxOf(best, it) }; s += 1_000L }
        return best
    }

    private fun swing(from: Long, to: Long): Double? {
        var lo = Int.MAX_VALUE; var hi = Int.MIN_VALUE; var n = 0
        ecgT.forEachIndexIn(from, to) { i -> val v = ecgV[i]; if (v < lo) lo = v; if (v > hi) hi = v; n++ }
        return if (n < 100) null else (hi - lo).toDouble()
    }

    /**
     * Over 2 s slices, how much of the time the ECG sits away from its baseline by more than 15% of his
     * usual QRS size [ref]. A beating heart: only the QRS itself (under a fifth of the time even at 200 a minute).
     * VF: most of the time. A quiet line between slow beats: almost never.
     */
    private fun wobbleFraction(from: Long, to: Long, ref: Double): Double? {
        val fr = mutableListOf<Double>()
        var s = from
        while (s + 2_000L <= to) {
            val vals = ArrayList<Int>(300)
            ecgT.forEachIndexIn(s, s + 2_000L) { i -> vals += ecgV[i] }
            if (vals.size >= 100) {
                val base = vals.sorted()[vals.size / 2]
                fr += vals.count { abs(it - base) > ref * 0.15 }.toDouble() / vals.size
            }
            s += 2_000L
        }
        if (fr.size < 3) return null
        // The second-lowest slice: it has to hold for (nearly) the whole window, not just half of it.
        return fr.sorted()[1]
    }

    /** Any sample at the strap's ECG limit: electrodes moving or lifting, never a heart. */
    private fun clipped(from: Long, to: Long): Boolean {
        var hit = false
        ecgT.forEachIndexIn(from, to) { i -> if (abs(ecgV[i]) >= ECG_CLIP_UV) hit = true }
        return hit
    }

    private fun ecgRate(from: Long, to: Long): Double? {
        val b = ecgBeats.filter { it in from..to }
        if (b.size < 4) return null
        return 60_000.0 * (b.size - 1) / (b.last() - b.first())
    }

    private fun nearMiss(at: Long, rule: String, why: String) {
        val line = "$at $rule: $why"
        if (nearMisses.lastOrNull()?.substringAfter(' ') == line.substringAfter(' ')) return
        nearMisses.addLast(line)
        while (nearMisses.size > 200) nearMisses.removeFirst()
    }

    /** One alert at a time: the same kind waits 5 minutes, any kind 60 s (a fall and its rhythm come as one). */
    private fun allowed(e: SafetyEvent): Boolean {
        val last = lastFired[e.kind]
        if (last != null && e.firedAtMs - last < SAME_KIND_GAP_MS) return false
        lastAnyFired?.let { if (e.firedAtMs - it < ANY_GAP_MS) return false }
        lastFired[e.kind] = e.firedAtMs; lastAnyFired = e.firedAtMs
        return true
    }

    fun reset() {
        packets.clear(); acc.clear(); ecgT.clear(); ecgV.clear(); qrs.reset(); ecgBeats.clear()
        pendingFall = null; freeFallRun = 0; lastFreeFallEnd = null
    }

    companion object {
        const val KEEP_MS = 90_000L
        const val ACC_KEEP_MS = 90_000L
        const val ECG_KEEP = 130 * 90

        // Fall (2 g accelerometer range: a hard landing reads at or past the ceiling).
        const val FREE_FALL_MG = 450.0
        const val FREE_FALL_SAMPLES = 4            // 160 ms at 25 Hz
        const val IMPACT_MG = 1_800.0
        const val SLAM_MG = 2_500.0                // two or more axes at the ceiling at once
        const val IMPACT_AFTER_DROP_MS = 1_000L
        const val SLAM_UPRIGHT_MAX_DEG = 35.0
        const val FALL_OBSERVE_START_MS = 3_000L
        const val FALL_OBSERVE_END_MS = 45_000L
        /** Where he ended up: the last 15 s of the 45 s after the hit. */
        const val FALL_SETTLED_FROM_MS = 30_000L
        const val FALL_LYING_MIN_DEG = 60.0
        const val FALL_TURN_MIN_DEG = 35.0
        const val FALL_STILL_MAX_MG = 60.0
        /** Hard, ongoing movement (vigorous effort is 200+ mg in his recordings): busy both sides of a hit = carrying on. */
        const val FALL_CARRY_ON_MG = 200.0

        // Heart.
        const val NO_BEAT_MS = 8_000L
        const val CHAOS_MS = 12_000L
        const val CHAOS_CV = 0.30
        const val CHAOS_STILL_MAX_MG = 25.0
        const val VF_WOBBLE_MIN = 0.35
        const val CHAOS_MAX_GOOD_BEATS = 2
        const val CHAOS_MAX_SWING_X = 3.0
        /** The H10's ECG tops out near ±19 mV; anything this big is the electrodes, not the heart. */
        const val ECG_CLIP_UV = 15_000
        const val SLOW_MIN_RR_MS = 1_400
        const val SLOW_MAX_CV = 0.20
        const val FLAT_FRACTION = 0.35
        const val MIN_GOOD_ECG_UV = 300.0
        const val FAST_MS = 30_000L
        const val FAST_BPM = 160.0
        const val REST_MAX_MG = 40.0
        const val SLOW_MS = 20_000L
        const val SLOW_BPM = 30.0

        const val SAME_KIND_GAP_MS = 5 * 60_000L
        const val ANY_GAP_MS = 60_000L

        private fun meanVec(a: List<Acc>): DoubleArray {
            var x = 0.0; var y = 0.0; var z = 0.0
            a.forEach { x += it.x; y += it.y; z += it.z }
            val n = a.size.coerceAtLeast(1)
            return doubleArrayOf(x / n, y / n, z / n)
        }

        /** Movement: mean distance of each sample from the window's mean vector, mg (gravity drops out). */
        private fun dynamicMg(s: List<Acc>): Double {
            val m = meanVec(s)
            return s.sumOf { sqrt((it.x - m[0]) * (it.x - m[0]) + (it.y - m[1]) * (it.y - m[1]) + (it.z - m[2]) * (it.z - m[2])) } / s.size.coerceAtLeast(1)
        }

        /**
         * Beats a heart could be making in an organized way: steady enough, and at a rate a ventricle can follow
         * (VF reads as a fast, shifting buzz, so a "rhythm" past 250 a minute isn't one).
         */
        fun organized(rr: List<Double>): Boolean = rr.size >= 4 && cv(rr) < CHAOS_CV && 60_000.0 / rr.average() in 20.0..250.0

        fun cv(v: List<Double>): Double {
            if (v.size < 2) return Double.POSITIVE_INFINITY
            val mean = v.average()
            val sd = sqrt(v.sumOf { (it - mean) * (it - mean) } / (v.size - 1))
            return sd / mean
        }

        /** Most successive intervals within 12% of each other (VT and SVT are regular; T-wave double counts alternate). */
        fun regular(rr: List<Int>): Boolean {
            val pairs = rr.zipWithNext()
            if (pairs.isEmpty()) return false
            val ok = pairs.count { (a, b) -> b.toDouble() / a in 0.88..1.12 }
            return ok >= pairs.size * 0.8
        }
    }
}

/**
 * A small QRS detector for the raw ECG (independent of the strap's own): slope energy over 80 ms against an adaptive
 * threshold, a 200 ms refractory period (rates up to 300 a minute). Its job is a second opinion on whether beats are
 * there and how fast, not a diagnosis.
 */
class QrsDetector {
    private var prev1 = 0; private var prev2 = 0; private var n = 0
    private val win = DoubleArray(10); private var wi = 0; private var wsum = 0.0
    private var peakLevel = 0.0; private var noiseLevel = 0.0
    private var lastBeat: Long? = null
    private var rising = false; private var bestVal = 0.0; private var bestMs = 0L

    fun add(ms: Long, uv: Int): Long? {
        val slope = (uv - prev2).toDouble()
        prev2 = prev1; prev1 = uv; n++
        if (n < 3) return null
        val e = slope * slope
        wsum += e - win[wi]; win[wi] = e; wi = (wi + 1) % win.size
        val energy = wsum / win.size
        if (n < 130) { peakLevel = maxOf(peakLevel, energy); noiseLevel = peakLevel * 0.1; return null }   // 1 s to learn
        val threshold = noiseLevel + 0.3 * (peakLevel - noiseLevel)
        var beat: Long? = null
        if (energy > threshold && lastBeat.let { it == null || ms - it > 200L }) {
            if (!rising || energy > bestVal) { bestVal = energy; bestMs = ms }
            rising = true
        } else if (rising) {
            rising = false
            beat = bestMs; lastBeat = bestMs
            peakLevel = 0.875 * peakLevel + 0.125 * bestVal
        } else {
            noiseLevel = 0.995 * noiseLevel + 0.005 * energy
        }
        // A beat-less stretch lowers the bar slowly, so a weaker heart still shows up (but flat stays flat).
        peakLevel *= 0.9995
        return beat
    }

    fun reset() { prev1 = 0; prev2 = 0; n = 0; win.fill(0.0); wi = 0; wsum = 0.0; peakLevel = 0.0; noiseLevel = 0.0; lastBeat = null; rising = false }
}

/** Fixed-size rings for the raw ECG (no boxing: 130 samples a second). Times are increasing. */
internal class LongRing(private val cap: Int) {
    private val a = LongArray(cap); private var head = 0; var size = 0; private set
    fun add(v: Long) { a[(head + size) % cap] = v; if (size < cap) size++ else head = (head + 1) % cap }
    fun last(): Long = a[(head + size - 1) % cap]
    operator fun get(i: Int): Long = a[(head + i) % cap]
    fun clear() { head = 0; size = 0 }
    /** Visits indexes with time in (from, to]. */
    inline fun forEachIndexIn(from: Long, to: Long, f: (Int) -> Unit) {
        var lo = 0; var hi = size
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (get(mid) <= from) lo = mid + 1 else hi = mid }
        var i = lo
        while (i < size && get(i) <= to) { f(i); i++ }
    }
    inline fun forEachIn(from: Long, to: Long, f: (Long) -> Unit) = forEachIndexIn(from, to) { f(get(it)) }
}

internal class IntRing(private val cap: Int) {
    private val a = IntArray(cap); private var head = 0; private var size = 0
    fun add(v: Int) { a[(head + size) % cap] = v; if (size < cap) size++ else head = (head + 1) % cap }
    operator fun get(i: Int): Int = a[(head + i) % cap]
    fun clear() { head = 0; size = 0 }
}
