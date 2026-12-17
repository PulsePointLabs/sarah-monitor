package com.pulsepointlabs.sarahmonitor.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * The safety watch on simulated strap data: it must fire on a real fall and a real dangerous rhythm, and stay quiet
 * on the look-alikes (a dropped strap, getting right back up, the strap missing beats, double counting, exercise).
 * Simulated signals only; the replay over real recordings is SafetyReplayCheck on the home base.
 */
class SafetyDetectorTest {
    private val upright = Triple(-1000, 0, 0)
    private val onBack = Triple(0, 0, 1000)

    /** A strap simulator: steps time in 1 ms ticks, emitting ECG at 130 Hz, motion at 25 Hz and a packet each second. */
    private class Sim(seed: Int = 1) {
        val d = SafetyDetector()
        val fired = mutableListOf<SafetyEvent>()
        val rnd = Random(seed)
        var t = 1_800_000_000_000L
        private var nextEcg = t; private var nextAcc = t; private var nextPacket = t + 1_000L
        private var nextBeat = t + 300L
        private val pendingRr = mutableListOf<Int>()
        private var lastBeat: Long? = null

        // What the body and strap are doing right now (changed by the scenarios).
        var beatEveryMs: () -> Int? = { 857 }          // null = no beat (asystole)
        var ecgShape: (Long) -> Double = { 0.0 }        // extra ECG content (VF buzz)
        var ecgNoise = 15.0
        var contact = true
        var strapReportsBeats = true
        var accel: (Long) -> Triple<Int, Int, Int> = { Triple(-1000, 0, 0) }
        var accNoise = 3.0

        fun run(ms: Long) {
            val end = t + ms
            while (t < end) {
                if (t >= nextBeat) {
                    val gap = beatEveryMs()
                    if (gap != null) {
                        lastBeat?.let { if (strapReportsBeats) pendingRr += (t - it).toInt() }
                        lastBeat = t
                        nextBeat = t + gap
                    } else { nextBeat = t + 50; lastBeat = null }
                }
                if (t >= nextEcg) {
                    val sinceBeat = lastBeat?.let { t - it } ?: Long.MAX_VALUE
                    // A QRS: a 1.2 mV spike about 50 ms wide.
                    val qrs = if (sinceBeat < 50) 1200.0 * sin(PI * sinceBeat / 50.0) else 0.0
                    d.onEcg(t, (qrs + ecgShape(t) + rnd.nextDouble(-ecgNoise, ecgNoise)).toInt())
                    nextEcg += 1000L / 130 + if (rnd.nextInt(10) < 7) 0 else 1   // ~130 Hz
                }
                if (t >= nextAcc) {
                    val (x, y, z) = accel(t)
                    fired += d.onAcc(t, x + jitter(), y + jitter(), z + jitter())
                    nextAcc += 40
                }
                if (t >= nextPacket) {
                    val rr = if (contact) pendingRr.toList() else emptyList()
                    pendingRr.clear()
                    val bpm = rr.lastOrNull()?.let { 60_000 / it } ?: 0
                    fired += d.onHeart(t, bpm, contact, rr, rr.map { true })
                    nextPacket += 1_000L
                }
                t++
            }
        }

        private fun jitter() = rnd.nextDouble(-accNoise, accNoise).toInt()

        /** Upright, still, normal clean rhythm. */
        fun baseline(ms: Long = 90_000L) { run(ms) }
    }

    /** Free fall for [dropMs], an impact at the 2 g ceiling, then whatever [after] says. */
    private fun Sim.fall(dropMs: Long = 320L, after: (Long) -> Triple<Int, Int, Int>) {
        val start = t
        accel = { now ->
            when (val dt = now - start) {
                in 0 until dropMs -> Triple(-80, 20, 30)
                in dropMs until dropMs + 80 -> Triple(-2000, 1900, 2000)
                else -> after(dt)
            }
        }
    }

    @Test fun aRealFallFires() {
        val s = Sim()
        s.baseline()
        s.fall { onBack }
        s.run(50_000L)
        assertEquals(s.d.nearMisses.toString(), listOf(SafetyKind.Fall), s.fired.map { it.kind })
        assertTrue(s.fired.single().evidence.contains("drop"))
    }

    @Test fun aDroppedStrapIsIgnored() {
        val s = Sim()
        s.baseline()
        // The strap falls off: it drops, hits the floor and lies flat, with no skin contact and no heartbeat.
        s.fall { onBack }
        s.contact = false
        s.beatEveryMs = { null }
        s.run(60_000L)
        assertTrue(s.fired.isEmpty())
    }

    @Test fun gettingRightBackUpIsNotAnAlert() {
        val s = Sim()
        s.baseline()
        s.fall { dt -> if (dt < 2_500L) onBack else Triple(-1000 + (sin(dt / 80.0) * 150).toInt(), 0, 0) }
        s.run(50_000L)
        assertTrue(s.d.nearMisses.toString(), s.fired.isEmpty())
    }

    @Test fun hurtAndMovingOnTheFloorStillAsks() {
        // 0.76.7: down and moving (hurt, trying to get up) is exactly when he needs the check. Sarah's question is the
        // false-alarm guard: he answers "I'm okay" and nobody is texted.
        val s = Sim()
        s.baseline()
        s.fall { dt -> Triple((sin(dt / 60.0) * 250).toInt(), (sin(dt / 90.0) * 200).toInt(), 1000) }
        s.run(50_000L)
        assertEquals(s.d.nearMisses.toString(), listOf(SafetyKind.Fall), s.fired.map { it.kind })
    }

    @Test fun aHardHitFromLyingFires() {
        // Dec 16, 1:32 PM shape: lying still on his right side, a hard hit at the strap's ceiling with no free fall,
        // then lying on his right side again. The 0.73 rule threw this out ("already reclined or lying").
        val s = Sim()
        s.accel = { Triple(-280, 980, -150) }
        s.baseline()
        val start = s.t
        s.accel = { now -> val dt = now - start
            when { dt < 120 -> Triple(-2000, 1900, 2000); dt < 20_000 -> Triple(-870 + (sin(dt / 50.0) * 300).toInt(), 215, 0); else -> Triple(-350, 940, -220) } }
        s.run(50_000L)
        assertEquals(s.d.nearMisses.toString(), listOf(SafetyKind.Fall), s.fired.map { it.kind })
        assertTrue(s.fired.single().evidence, s.fired.single().evidence.contains("right side"))
    }

    @Test fun lyingBackHardOnABedFromSittingNeedsTheDrop() {
        // A jolt under the slam level, with no free fall first, is not a fall.
        val s = Sim()
        s.baseline()
        val start = s.t
        s.accel = { now -> val dt = now - start; if (dt < 120) Triple(-1400, 600, 900) else onBack }
        s.run(50_000L)
        assertTrue(s.fired.isEmpty())
    }

    @Test fun asystoleFires() {
        val s = Sim()
        s.accel = { onBack }
        s.baseline()
        s.beatEveryMs = { null }
        s.run(10_000L)
        assertEquals(s.d.nearMisses.toString(), listOf(SafetyKind.NoBeat), s.fired.map { it.kind })
    }

    @Test fun aFlatLineWithoutSkinContactIsIgnored() {
        val s = Sim()
        s.baseline()
        s.beatEveryMs = { null }
        s.contact = false
        s.run(15_000L)
        assertTrue(s.fired.isEmpty())
    }

    @Test fun theStrapMissingBeatsIsNotAsystoleWhenTheEcgStillShowsThem() {
        val s = Sim()
        s.baseline()
        s.strapReportsBeats = false
        s.run(15_000L)
        assertTrue(s.fired.isEmpty())
    }

    @Test fun aStrapJustPutOnDoesNotFire() {
        // No clean rhythm before: a fresh strap, still settling, never alarms on its first seconds.
        val s = Sim()
        s.beatEveryMs = { null }
        s.run(20_000L)
        assertTrue(s.fired.isEmpty())
    }

    @Test fun sustainedFastRegularRhythmAtRestFires() {
        val s = Sim()
        s.accel = { onBack }
        s.baseline()
        s.beatEveryMs = { 300 }
        s.run(35_000L)
        assertEquals(listOf(SafetyKind.VeryFast), s.fired.map { it.kind })
    }

    @Test fun aSlowerVtAt170AtRestFires() {
        // 0.76.7: VT often runs 150 to 200. The 0.73 floor of 180 missed a regular 170 at rest.
        val s = Sim()
        s.accel = { onBack }
        s.baseline()
        s.beatEveryMs = { 353 }
        s.run(35_000L)
        assertEquals(listOf(SafetyKind.VeryFast), s.fired.map { it.kind })
    }

    @Test fun fastWhileExercisingIsNot() {
        val s = Sim()
        s.accel = { now -> Triple(-1000 + (sin(now / 70.0) * 300).toInt(), (sin(now / 110.0) * 150).toInt(), 0) }
        s.baseline()
        s.beatEveryMs = { 300 }
        s.run(40_000L)
        assertTrue(s.fired.isEmpty())
    }

    @Test fun doubleCountedBeatsAreNotATachycardia() {
        // T waves counted as beats: intervals alternate short-long.
        val s = Sim()
        s.accel = { onBack }
        s.baseline()
        var flip = false
        s.beatEveryMs = { flip = !flip; if (flip) 290 else 380 }
        s.run(40_000L)
        assertTrue(s.fired.none { it.kind == SafetyKind.VeryFast })
    }

    @Test fun sustainedVerySlowRateFires() {
        val s = Sim()
        s.accel = { onBack }
        s.baseline()
        s.beatEveryMs = { 2_400 }
        s.run(25_000L)
        assertEquals(listOf(SafetyKind.VerySlow), s.fired.map { it.kind })
    }

    @Test fun chaoticRhythmWhileStillFires() {
        val s = Sim(seed = 7)
        s.accel = { onBack }
        s.baseline()
        // VF: no QRS, a shifting 4 to 7 per second buzz of changing size; the strap can't call beats.
        s.beatEveryMs = { null }
        var phase = 0.0; var last = s.t
        s.ecgShape = { now ->
            val f = 5.5 + 1.5 * sin(now / 900.0)
            phase += 2 * PI * f * (now - last) / 1000.0; last = now
            (600 + 400 * sin(now / 1300.0)) * sin(phase)
        }
        s.run(15_000L)
        assertEquals(listOf(SafetyKind.Chaotic), s.fired.map { it.kind })
    }

    @Test fun electrodeNoiseWhileMovingIsNotVf() {
        val s = Sim(seed = 3)
        s.baseline()
        s.strapReportsBeats = false
        s.ecgNoise = 900.0
        s.accel = { now -> Triple(-1000 + (sin(now / 50.0) * 120).toInt(), (sin(now / 85.0) * 90).toInt(), 0) }
        s.run(20_000L)
        assertTrue(s.fired.isEmpty())
    }

    @Test fun normalRhythmForAnHourNeverFires() {
        val s = Sim(seed = 11)
        // Ordinary variation, posture changes and moving around, ectopic beats now and then.
        var n = 0
        s.beatEveryMs = { n++; if (n % 97 == 0) 480 else 760 + Random(n).nextInt(-90, 90) }
        val start = s.t
        s.accel = { now ->
            val minute = ((now - start) / 60_000L).toInt()
            when (minute % 4) { 0 -> Triple(-1000, 0, 0); 1 -> Triple(-700, 0, 700); 2 -> onBack; else -> Triple(-1000 + (sin(now / 70.0) * 200).toInt(), 0, 0) }
        }
        s.run(60 * 60_000L)
        assertTrue(s.fired.map { it.kind }.toString(), s.fired.isEmpty())
    }

    @Test fun oneAlertAtATime() {
        val s = Sim()
        s.accel = { onBack }
        s.baseline()
        s.beatEveryMs = { null }
        s.run(60_000L)
        assertEquals(1, s.fired.size)
    }
}
