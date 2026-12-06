package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.Activity
import com.pulsepointlabs.sarahmonitor.core.BodyMotion
import com.pulsepointlabs.sarahmonitor.core.BreathRead
import com.pulsepointlabs.sarahmonitor.core.ChestBreath
import com.pulsepointlabs.sarahmonitor.core.EdrEstimator
import com.pulsepointlabs.sarahmonitor.core.MotionRead
import com.pulsepointlabs.sarahmonitor.core.Posture
import com.pulsepointlabs.sarahmonitor.core.PostureRest
import com.pulsepointlabs.sarahmonitor.core.StressEstimator
import com.pulsepointlabs.sarahmonitor.core.StressInputs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Synthetic 25 Hz strap signals only (never real recordings). */
class BodyMotionTest {
    private val rnd = java.util.Random(11)

    /**
     * [seconds] of 25 Hz strap data. [gravity]: the strap's reading at rest (his reads ~960 mg, not 1000).
     * [breathPerMin]/[breathMg]: the chest rocking the strap along [breathAxis]. [stepsPerMin]/[stepMg]: a walking
     * bounce. Small noise and a heartbeat tap (~6 mg) always, like the real strap.
     */
    private fun feed(
        b: BodyMotion, fromS: Int, seconds: Int, gravity: DoubleArray,
        breathPerMin: Double? = null, breathMg: Double = 20.0, breathAxis: Int = 2,
        stepsPerMin: Double? = null, stepMg: Double = 350.0, hr: Double = 90.0
    ): MotionRead? {
        var last: MotionRead? = null
        for (i in 0 until seconds * 25) {
            val ms = fromS * 1000L + i * 40L
            val t = ms / 1000.0
            val a = gravity.copyOf()
            breathPerMin?.let { a[breathAxis] += breathMg * sin(2 * PI * t * it / 60) }
            stepsPerMin?.let { a[0] += stepMg * sin(2 * PI * t * it / 60) }
            // Heartbeat: a short tap each beat.
            val ph = (t * hr / 60) % 1.0
            if (ph < 0.06) a[2] += 6.0
            for (k in 0..2) a[k] += rnd.nextGaussian() * 2.0
            last = b.add(ms, a[0].toInt(), a[1].toInt(), a[2].toInt()) ?: last
        }
        return last
    }

    private val upright = doubleArrayOf(-955.0, 5.0, 60.0)
    private val onBack = doubleArrayOf(-150.0, 0.0, 950.0)

    @Test
    fun standingLikeAStatueReadsStill() {
        val b = BodyMotion()
        val m = feed(b, 0, 30, upright, breathPerMin = 14.0)!!
        assertEquals(Activity.Still, m.activity)
        assertTrue("movement ${m.activityMg}", m.activityMg < Activity.STILL_MAX_MG)
        assertEquals(Posture.Upright, m.posture)
        // The old reading (| |a| − 1000 |) would have called this ~40 mg of motion.
        val old = abs(sqrt(upright.sumOf { it * it }) - 1000)
        assertTrue(old > 35)
    }

    @Test
    fun walkingReadsWalkingWithCadence() {
        val b = BodyMotion()
        val m = feed(b, 0, 20, upright, stepsPerMin = 108.0, stepMg = 160.0)!!
        assertEquals(Activity.Walking, m.activity)
        assertEquals(108.0, m.cadence!!, 8.0)
        assertTrue(m.activity.moving)
    }

    @Test
    fun postureFromTheStrapsUsualAxes() {
        fun posture(g: DoubleArray) = feed(BodyMotion(), 0, 6, g)!!
        assertEquals(Posture.Back, posture(onBack).posture)
        assertEquals(Posture.Right, posture(doubleArrayOf(-200.0, 930.0, -20.0)).posture)
        assertEquals(Posture.Left, posture(doubleArrayOf(-300.0, -900.0, 0.0)).posture)
        assertEquals(Posture.Front, posture(doubleArrayOf(-200.0, 300.0, -800.0)).posture)
        // Semi-Fowler's: trunk about 50° back from upright.
        val semi = posture(doubleArrayOf(-960 * cos(Math.toRadians(50.0)), 0.0, 960 * sin(Math.toRadians(50.0))))
        assertEquals(Posture.Reclined, semi.posture)
        assertEquals(50.0, semi.inclineDeg, 3.0)
    }

    @Test
    fun calibrationOverridesTheDefaults() {
        // A strap worn turned a quarter-turn: on the back reads +y, right side reads −z.
        val b = BodyMotion().apply { back = doubleArrayOf(0.0, 1000.0, 0.0); right = doubleArrayOf(0.0, 0.0, -1000.0) }
        assertEquals(Posture.Back, feed(b, 0, 6, doubleArrayOf(-100.0, 950.0, 0.0))!!.posture)
        b.reset()
        assertEquals(Posture.Right, feed(b, 0, 6, doubleArrayOf(-100.0, 0.0, -950.0))!!.posture)
    }

    @Test
    fun chestWallGivesTheBreathingRate() {
        val b = BodyMotion()
        feed(b, 0, 45, onBack, breathPerMin = 15.0, breathMg = 15.0, breathAxis = 0)
        val br = b.breath!!
        assertTrue(br.usable)
        assertFalse(br.holding)
        assertEquals(15.0, br.perMin!!, 1.0)
    }

    @Test
    fun aHeldBreathIsAHoldNotARate() {
        val b = BodyMotion()
        feed(b, 0, 40, onBack, breathPerMin = 16.0, breathMg = 15.0, breathAxis = 0)
        assertNotNull(b.breath?.perMin)
        feed(b, 40, 14, onBack)  // holding: the chest stops rocking
        val br = b.breath!!
        assertTrue(br.holding)
        assertNull(br.perMin)
        // The ECG read still "finds" 24 a minute: the still chest wins.
        val best = EdrEstimator.best(BreathRead(24.0, false, "ecg"), br, 22.0)!!
        assertTrue(best.holding)
        assertNull(best.perMin)
        assertEquals("chest", best.source)
    }

    @Test
    fun settlingDownAfterMovingIsNotAHold() {
        val b = BodyMotion()
        feed(b, 0, 30, upright, stepsPerMin = 100.0)
        feed(b, 30, 14, upright)
        assertFalse(b.breath?.holding ?: false)
    }

    @Test
    fun whileMovingTheEcgRateIsUsed() {
        val b = BodyMotion()
        feed(b, 0, 40, upright, stepsPerMin = 110.0, breathPerMin = 20.0)
        val chest = b.breath!!
        assertFalse(chest.usable)
        val best = EdrEstimator.best(BreathRead(19.0, false, "ecg"), chest, 18.0)!!
        assertEquals("ecg", best.source)
        assertEquals(19.0, best.perMin!!, 0.01)
    }

    @Test
    fun shallowBreathingIsFlaggedAgainstHisUsual() {
        val b = BodyMotion()
        // Ten minutes of his usual breathing lying down, then much shallower.
        feed(b, 0, 600, onBack, breathPerMin = 14.0, breathMg = 20.0, breathAxis = 0)
        assertEquals(100.0, b.breath!!.depthPct!!.toDouble(), 15.0)
        feed(b, 600, 60, onBack, breathPerMin = 20.0, breathMg = 7.0, breathAxis = 0)
        assertTrue("depth ${b.breath!!.depthPct}", b.breath!!.shallow)
    }

    @Test
    fun movementIsNotCountedAsStress() {
        fun score(motion: Double, activity: Activity) = StressEstimator.estimate(StressInputs(
            hr = 91, rmssd = 20.0, restingHr = 90.0, restingRmssd = 22.0, breathsPerMin = 14.0, motionMg = motion,
            pelvicKpa = null, emgPct = null, activity = activity, posture = Posture.Upright
        ))
        val still = score(8.0, Activity.Still)
        val light = score(30.0, Activity.Light)
        assertEquals(still.score, light.score)
        assertNull(still.components.first { it.key == "activity" }.score)
        assertEquals("Still · Upright", still.components.first { it.key == "activity" }.detail)
        assertFalse(still.moving)
        assertTrue(score(120.0, Activity.Walking).moving)
    }

    @Test
    fun restIsLearnedPerPosture() {
        val rest = PostureRest()
        fun minutes(fromMin: Int, count: Int, posture: Posture, hr: Int, rmssd: Double, sleeping: Boolean = false) {
            val since = fromMin * 60_000L - 5 * 60_000L
            for (s in 0 until count * 60) {
                val t = fromMin * 60_000L + s * 1000L
                rest.add(t, hr, rmssd, MotionRead(5.0, Activity.Still, null, posture, 0.0, doubleArrayOf(0.0, 0.0, 0.0), since, t), sleeping)
            }
        }
        minutes(10, 40, Posture.Upright, 90, 20.0)
        minutes(100, 40, Posture.Back, 72, 35.0)
        // Sleep doesn't count toward lying-down rest.
        minutes(200, 40, Posture.Right, 62, 30.0, sleeping = true)
        assertEquals(90.0, rest.rest(Posture.Upright)!!.hr, 0.1)
        assertEquals(72.0, rest.rest(Posture.Right)!!.hr, 0.1)
        assertEquals(35.0, rest.rest(Posture.Back)!!.rmssd, 0.1)
        assertNull(rest.rest(Posture.Reclined))
    }
}
