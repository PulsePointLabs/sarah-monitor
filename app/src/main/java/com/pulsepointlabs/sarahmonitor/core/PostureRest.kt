package com.pulsepointlabs.sarahmonitor.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * His own rest in each posture (0.49): heart rate and RMSSD from still minutes, kept separately for upright,
 * reclined and lying down. Heart rate and HRV shift a lot with posture (on real recordings, still and upright ran
 * well over 10 bpm above still and lying), so the stress estimate compares a minute with rest in the same posture once there's enough
 * of it (30 still minutes), instead of one all-postures rest.
 *
 * A minute counts when he's been in that posture at least [SETTLE_MS] (heart rate settles after standing up or lying
 * down), stayed still or nearly (Still / Light), and isn't in sleep mode (sleep has its own, lower, numbers). Rest
 * is the calm end of those minutes: 25th percentile heart rate, 60th percentile RMSSD. Pure apart from JSON;
 * unit-tested.
 */
class PostureRest {
    data class Rest(val hr: Double, val rmssd: Double, val minutes: Int)

    private val minutes = Array(3) { ArrayDeque<DoubleArray>() }   // (hr, rmssd) per still minute
    private var curGroup = -1
    private var curMinute = -1L
    private val hrs = ArrayList<Double>()
    private val rms = ArrayList<Double>()

    @Synchronized
    fun add(t: Long, hr: Int?, rmssd: Double?, m: MotionRead?, sleeping: Boolean) {
        val group = m?.let { group(it.posture) }
        val ok = m != null && !sleeping && m.activity <= Activity.Light && t - m.postureSinceMs >= SETTLE_MS && hr != null && rmssd != null
        val minute = t / 60_000L
        if (!ok || group != curGroup || minute != curMinute) {
            close()
            curGroup = if (ok) group!! else -1; curMinute = minute
        }
        if (ok) { hrs += hr!!.toDouble(); rms += rmssd!! }
    }

    private fun close() {
        if (curGroup >= 0 && hrs.size >= 40) {
            val q = minutes[curGroup]
            q.addLast(doubleArrayOf(hrs.sorted()[hrs.size / 2], rms.sorted()[rms.size / 2]))
            while (q.size > MAX_MINUTES) q.removeFirst()
        }
        hrs.clear(); rms.clear()
    }

    /** Rest for [posture], or null until there are [MIN_MINUTES] still minutes in it. */
    @Synchronized
    fun rest(posture: Posture?): Rest? {
        val q = minutes[group(posture ?: return null)]
        if (q.size < MIN_MINUTES) return null
        val h = q.map { it[0] }.sorted(); val r = q.map { it[1] }.sorted()
        return Rest(h[(h.size * 0.25).toInt()], r[(r.size * 0.6).toInt().coerceAtMost(r.size - 1)], q.size)
    }

    @Synchronized
    fun toJson(): String = JSONObject().apply {
        minutes.forEachIndexed { g, q -> put("g$g", JSONArray().apply { q.forEach { put(JSONArray().put(it[0]).put(it[1])) } }) }
    }.toString()

    @Synchronized
    fun load(json: String?) {
        if (json.isNullOrBlank()) return
        runCatching {
            val o = JSONObject(json)
            for (g in 0..2) {
                val a = o.optJSONArray("g$g") ?: continue
                minutes[g].clear()
                for (i in 0 until a.length()) { val e = a.getJSONArray(i); minutes[g].addLast(doubleArrayOf(e.getDouble(0), e.getDouble(1))) }
            }
        }
    }

    companion object {
        const val SETTLE_MS = 2 * 60_000L
        const val MIN_MINUTES = 30
        /** About two weeks of still minutes in each posture at his usual pace. */
        const val MAX_MINUTES = 3_000
        fun group(p: Posture): Int = when { p.lying -> 2; p == Posture.Reclined -> 1; else -> 0 }
    }
}
