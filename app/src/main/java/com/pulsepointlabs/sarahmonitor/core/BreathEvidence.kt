package com.pulsepointlabs.sarahmonitor.core

import kotlin.math.abs
import kotlin.math.max

/**
 * 0.66: when fast breathing is real enough for Sarah to talk about it. The H10's breathing rate is an estimate (the chest
 * wall while still, the ECG's swing, the heart rhythm) and any one of them can wander, so one measure reading 19 a
 * minute isn't evidence of anything. Fast breathing counts only when two independent measures (chest wall, ECG-derived,
 * a chest mic) both read [FAST] or more and agree within [AGREE], for most of the last [SUSTAIN_MS], while he isn't
 * moving. Otherwise she doesn't coach his breathing or blame it. Pure; unit-tested.
 */
object BreathEvidence {
    /** Breaths a minute that counts as fast for an adult at rest. */
    const val FAST = 20.0
    /** Two measures agree when they're within this share of each other. */
    const val AGREE = 0.15
    /** How long it has to hold. */
    const val SUSTAIN_MS = 120_000L
    /** Share of that time the measures have to agree on fast. */
    const val SHARE = 0.8

    /** This moment: at least two of the independent measures read fast and agree with each other. */
    fun fastAgreeing(chest: Double?, ecg: Double?, mic: Double?): Boolean {
        val rates = listOfNotNull(chest, ecg, mic).filter { it in 4.0..42.0 }
        for (i in rates.indices) for (j in i + 1 until rates.size) {
            val a = rates[i]; val b = rates[j]
            if (a >= FAST && b >= FAST && abs(a - b) <= AGREE * max(a, b)) return true
        }
        return false
    }

    /** Fast breathing held: [update] once a reading (about a second apart); true once it's confirmed. */
    class Tracker {
        private val log = ArrayDeque<Pair<Long, Boolean>>()
        var confirmed = false
            private set

        fun reset() { log.clear(); confirmed = false }

        fun update(t: Long, agreeingFast: Boolean, moving: Boolean): Boolean {
            if (log.isNotEmpty() && t < log.last().first) log.clear()
            log.addLast(t to (agreeingFast && !moving))
            while (log.isNotEmpty() && t - log.first().first > SUSTAIN_MS) log.removeFirst()
            val spans = t - log.first().first >= SUSTAIN_MS * 9 / 10
            confirmed = !moving && spans && log.count { it.second } >= log.size * SHARE
            return confirmed
        }
    }
}
