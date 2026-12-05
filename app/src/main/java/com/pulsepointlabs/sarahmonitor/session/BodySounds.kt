package com.pulsepointlabs.sarahmonitor.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** What the mic hears of his body right now (0.45.0). Nothing here ever leaves the phone as audio. */
data class BodySoundState(
    val active: Boolean = false,
    /** Heard through a plugged-in mic (a lav on his chest): then its breathing is the breathing source everywhere. */
    val external: Boolean = false,
    /** Which mic ("Samson Go Mic", "Phone mic"). */
    val source: String = "",
    val updatedAt: Long = 0L,
    /** Breaths a minute from the sound of his breathing (null until there's a steady rhythm). */
    val breathsPerMin: Double? = null,
    /** How loud his breathing is against the room: 0 quiet … 100 heavy. */
    val breathLevel: Int? = null,
    /** He's making a voiced, wordless sound right now (a moan, a groan, a hum). */
    val vocalNow: Boolean = false,
    val moansLastMin: Int = 0,
    val moansSession: Int = 0,
    val lastMoanAt: Long? = null,
    /** The last moan's length (s) and loudness above the room (dB). */
    val lastMoanS: Double? = null,
    val lastMoanDb: Int? = null
) {
    /** For Sarah's context: only what's there. */
    fun forSarah(now: Long): JSONObject? {
        if (!active) return null
        return JSONObject().apply {
            breathsPerMin?.let { put("breaths_per_min_by_sound", it.roundToInt()) }
            breathLevel?.let { put("breathing_loudness_0_100", it) }
            put("vocalizing_now", vocalNow)
            put("moans_last_minute", moansLastMin)
            put("moans_this_session", moansSession)
            lastMoanAt?.let { put("last_moan_seconds_ago", ((now - it) / 1000).toInt()) }
            lastMoanS?.let { put("last_moan_length_s", (it * 10).roundToInt() / 10.0) }
            lastMoanDb?.let { put("last_moan_db_above_room", it) }
        }
    }
}

/**
 * Listens to the same mic as hands-free Sarah (every 100 ms chunk of 16 kHz audio) for two things, all on the phone:
 *
 * - Breathing: the hiss of air (high-frequency energy, not voiced, not words), its rise and fall over the last 40 s,
 *   and the rhythm in it (autocorrelation, 6–40 breaths a minute). A chest-taped lav hears this well; a phone on the
 *   table mostly won't, and then it stays "--" rather than guess.
 * - Moans and other voiced sounds without words: a pitched sound (80–400 Hz) held at least 0.4 s while the offline
 *   recognizer hears no real words.
 *
 * The session keeps a 10 s timeline and every moan; it's saved with the session's details when it ends.
 */
object BodySounds {
    const val RATE = 16_000
    private const val CHUNK_MS = 100
    private const val HISTORY = 400              // 40 s of 100 ms envelope points
    private const val MIN_MOAN_MS = 400
    private const val MOAN_END_MS = 300

    private val _state = MutableStateFlow(BodySoundState())
    val state: StateFlow<BodySoundState> = _state

    private val env = ArrayDeque<Double>()       // breath envelope (dB), NaN where speech/voice covered it
    private var floor = -60.0
    private var voicedMs = 0
    private var unvoicedMs = 0
    private var moanPeak = -100.0
    private var lastWordsAt = 0L
    private var chunks = 0
    private val moans = ArrayDeque<Long>()
    private var sessionStart: Long? = null
    private val timeline = JSONArray()
    private val moanLog = JSONArray()
    private var binStart = 0L
    private var binMoans = 0
    private var binVoicedMs = 0

    /** Listening started: a new session's tallies start fresh; a restart mid-session keeps them. */
    @Synchronized
    fun begin(sessionStartMs: Long?) {
        if (sessionStartMs != null && sessionStartMs == sessionStart) { _state.value = _state.value.copy(active = true); return }
        reset(sessionStartMs)
    }

    /** Which mic is feeding this (set when the mic opens). */
    @Synchronized
    fun setSource(external: Boolean, label: String) { _state.value = _state.value.copy(external = external, source = label) }

    /**
     * Breaths a minute from the plugged-in mic, when it's live and has a rhythm: the one breathing number used
     * everywhere while it's connected. Null otherwise (then the H10's estimate is used, as before).
     */
    fun micBreaths(now: Long = System.currentTimeMillis()): Double? = _state.value.takeIf { it.active && it.external && now - it.updatedAt < 10_000L }?.breathsPerMin

    @Synchronized
    private fun reset(sessionStartMs: Long?) {
        env.clear(); voicedMs = 0; unvoicedMs = 0; moans.clear(); chunks = 0
        sessionStart = sessionStartMs
        while (timeline.length() > 0) timeline.remove(0)
        while (moanLog.length() > 0) moanLog.remove(0)
        binStart = 0L; binMoans = 0; binVoicedMs = 0
        _state.value = BodySoundState(active = true, external = _state.value.external, source = _state.value.source)
    }

    @Synchronized
    fun stop() { _state.value = _state.value.copy(active = false, vocalNow = false) }

    /** What the session kept, for its saved details (null when nothing was heard). */
    @Synchronized
    fun sessionJson(): String? {
        if (timeline.length() == 0 && moanLog.length() == 0) return null
        return JSONObject().put("v", 1).put("bin_s", 10).put("timeline", JSONArray(timeline.toString())).put("moans", JSONArray(moanLog.toString())).toString()
    }

    /**
     * One chunk of raw mic audio (before any gain). [wordsHeard]: the offline recognizer is hearing real words right
     * now (so voiced sound is speech, not a moan).
     */
    @Synchronized
    fun feed(pcm: ShortArray, n: Int, wordsHeard: Boolean, now: Long) {
        if (n <= 0) return
        if (wordsHeard) lastWordsAt = now
        val talking = now - lastWordsAt < 1_000L
        var sum = 0.0; var dsum = 0.0
        for (i in 0 until n) {
            val s = pcm[i] / 32768.0
            sum += s * s
            if (i > 0) { val d = (pcm[i] - pcm[i - 1]) / 32768.0; dsum += d * d }
        }
        val db = 10 * log10(sum / n + 1e-12)
        val hissDb = 10 * log10(dsum / n + 1e-12)
        floor = if (db < floor) db else floor * 0.998 + db * 0.002
        val voiced = voicing(pcm, n) > 0.55 && db > floor + 12
        // Moans: a held, pitched, wordless sound.
        if (voiced && !talking) {
            voicedMs += CHUNK_MS; unvoicedMs = 0; moanPeak = maxOf(moanPeak, db)
        } else {
            unvoicedMs += CHUNK_MS
            if (unvoicedMs >= MOAN_END_MS && voicedMs > 0) {
                if (voicedMs >= MIN_MOAN_MS && !talking) endMoan(now, voicedMs, (moanPeak - floor).roundToInt())
                voicedMs = 0; moanPeak = -100.0
            }
        }
        if (voiced) binVoicedMs += CHUNK_MS
        // Breathing: the hiss of air between words and voiced sounds.
        env.addLast(if (voiced || talking) Double.NaN else hissDb)
        while (env.size > HISTORY) env.removeFirst()
        while (moans.isNotEmpty() && now - moans.first() > 60_000L) moans.removeFirst()
        chunks++
        if (chunks % 20 == 0) {
            val e = env.toDoubleArray()
            val rate = breathRate(e)
            val recent = e.takeLast(30).filter { !it.isNaN() }
            val level = if (recent.isEmpty()) null else ((recent.average() - (floor - 6)) * 3.3).roundToInt().coerceIn(0, 100)
            _state.value = _state.value.copy(active = true, breathsPerMin = rate, breathLevel = level, vocalNow = voicedMs >= MIN_MOAN_MS, moansLastMin = moans.size, updatedAt = now)
            timelineTick(now, rate, level)
        } else if (_state.value.vocalNow != (voicedMs >= MIN_MOAN_MS)) {
            _state.value = _state.value.copy(vocalNow = voicedMs >= MIN_MOAN_MS)
        }
    }

    private fun endMoan(now: Long, ms: Int, dbAbove: Int) {
        moans.addLast(now); binMoans++
        val st = _state.value
        _state.value = st.copy(moansLastMin = moans.size, moansSession = st.moansSession + 1, lastMoanAt = now, lastMoanS = ms / 1000.0, lastMoanDb = dbAbove)
        if (moanLog.length() < 5_000) moanLog.put(JSONObject().put("t", now - ms).put("ms", ms).put("db", dbAbove))
    }

    private fun timelineTick(now: Long, rate: Double?, level: Int?) {
        if (binStart == 0L) binStart = now
        if (now - binStart < 10_000L) return
        if (timeline.length() < 20_000) timeline.put(JSONObject().put("t", binStart)
            .put("bpm", rate?.let { (it * 10).roundToInt() / 10.0 } ?: JSONObject.NULL)
            .put("level", level ?: JSONObject.NULL).put("moans", binMoans).put("voiced_ms", binVoicedMs))
        binStart = now; binMoans = 0; binVoicedMs = 0
    }

    /** How strongly pitched (80–400 Hz) a chunk is: the best normalized autocorrelation, 0–1. Pure; unit-tested. */
    fun voicing(pcm: ShortArray, n: Int, rate: Int = RATE): Double {
        if (n < rate / 50) return 0.0
        val minLag = rate / 400; val maxLag = rate / 80
        var energy = 0.0
        for (i in 0 until n) energy += pcm[i].toDouble() * pcm[i]
        if (energy <= 0) return 0.0
        var best = 0.0
        var lag = minLag
        while (lag <= maxLag && lag < n / 2) {
            var c = 0.0; var e1 = 0.0; var e2 = 0.0
            for (i in 0 until n - lag) { val a = pcm[i].toDouble(); val b = pcm[i + lag].toDouble(); c += a * b; e1 += a * a; e2 += b * b }
            val r = c / (sqrt(e1 * e2) + 1e-9)
            if (r > best) best = r
            lag++
        }
        return best
    }

    /**
     * Breaths a minute from a breath-loudness envelope sampled every 100 ms (NaN = covered by speech), or null when
     * there's no clear rhythm. Pure; unit-tested.
     */
    fun breathRate(env: DoubleArray): Double? {
        if (env.size < 200) return null
        val valid = env.count { !it.isNaN() }
        if (valid < env.size * 0.6) return null
        // Smooth (0.5 s), then remove the slow drift (8 s) so only the breath-to-breath swing is left.
        val mean = env.filter { !it.isNaN() }.average()
        val x = DoubleArray(env.size) { if (env[it].isNaN()) mean else env[it] }
        val sm = movingAvg(x, 5)
        val slow = movingAvg(sm, 80)
        val d = DoubleArray(sm.size) { sm[it] - slow[it] }
        val v = d.sumOf { it * it }
        if (v <= 1e-9) return null
        // Too little swing (under ~1.5 dB) is just the room.
        if (sqrt(v / d.size) < 0.75) return null
        var bestLag = 0; var best = 0.0
        for (lag in 15..100) {
            var c = 0.0
            for (i in 0 until d.size - lag) c += d[i] * d[i + lag]
            val r = c / v * d.size / (d.size - lag)
            if (r > best) { best = r; bestLag = lag }
        }
        if (best < 0.3 || bestLag == 0) return null
        // A peak at twice the true period can edge out the real one: prefer half the lag when it's nearly as strong.
        val half = bestLag / 2
        if (half >= 15) {
            var c = 0.0
            for (i in 0 until d.size - half) c += d[i] * d[i + half]
            if (c / v * d.size / (d.size - half) > best * 0.85) bestLag = half
        }
        return 600.0 / bestLag
    }

    private fun movingAvg(x: DoubleArray, w: Int): DoubleArray {
        val out = DoubleArray(x.size)
        var s = 0.0
        for (i in x.indices) {
            s += x[i]
            if (i >= w) s -= x[i - w]
            out[i] = s / minOf(i + 1, w)
        }
        // Center it (the running average lags by w/2).
        val shift = w / 2
        return DoubleArray(x.size) { out[minOf(x.size - 1, it + shift)] }
    }

}
