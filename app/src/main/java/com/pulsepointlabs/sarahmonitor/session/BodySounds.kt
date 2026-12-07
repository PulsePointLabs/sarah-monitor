package com.pulsepointlabs.sarahmonitor.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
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
    val lastMoanDb: Int? = null,
    /** 0.51: voiced sounds set aside this session because they sounded like talking, the TV or an animal. */
    val setAsideSession: Int = 0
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
            put("voiced_sounds_set_aside_as_talk_or_tv", setAsideSession)
            put("mic", if (external) "plugged-in mic (close to him)" else "phone mic (hears the whole room, so moan counts are rough)")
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
 * - Moans and other voiced sounds without words: a pitched sound (80–400 Hz) held at least half a second while the
 *   offline recognizer hears no real words.
 *
 * 0.51: it used to count 600–800 "moans" a session, arriving every one to four seconds: the TV, his own talking
 * between recognized words, the dogs. A moan is now also smooth (its loudness doesn't pump at syllable rate), holds
 * its pitch, sits in a man's voice range (a whine or a child on TV is higher), and isn't surrounded by short
 * syllable-like bursts (chatter). Each is decided two seconds after it ends, so the chatter after it counts too.
 *
 * The session keeps a 10 s timeline and every moan; it's saved with the session's details when it ends.
 */
object BodySounds {
    const val RATE = 16_000
    private const val CHUNK_MS = 100
    private const val HISTORY = 400              // 40 s of 100 ms envelope points
    const val MIN_MOAN_MS = 500
    private const val MOAN_END_MS = 300
    /** How long after a voiced sound ends it's decided (so the chatter after it is heard too). */
    private const val DECIDE_AFTER_MS = 2_000L
    /** The window around a sound in which syllable-like bursts mean talking. */
    private const val CHATTER_WINDOW_MS = 6_000L
    /** Loudness wobble (dB, 20 ms frames) above which a voiced sound is speech, not a held moan. */
    const val MAX_WOBBLE_DB = 5.5
    /** Pitch hopping between 100 ms chunks (median relative change) above which it's speech or music. */
    const val MAX_PITCH_JUMP = 0.12

    private val _state = MutableStateFlow(BodySoundState())
    val state: StateFlow<BodySoundState> = _state

    private val env = ArrayDeque<Double>()       // breath envelope (dB), NaN where speech/voice covered it
    private var floor = -60.0
    private var voicedMs = 0
    private var unvoicedMs = 0
    private var moanPeak = -100.0
    private var runStart = 0L
    private val runFrames = ArrayList<Double>()  // 20 ms loudness frames of the voiced sound so far
    private val runLags = ArrayList<Int>()       // its pitch period, chunk by chunk
    private var lastWordsAt = 0L
    private var chunks = 0
    private val moans = ArrayDeque<Long>()
    /** Voiced sounds that sounded like talking (short syllables, wobbly, hopping pitch): when they ended. */
    private val speechy = ArrayDeque<Long>()
    /** Moan-like sounds waiting out [DECIDE_AFTER_MS]. */
    private val pending = ArrayDeque<Candidate>()
    private var sessionStart: Long? = null
    private val timeline = JSONArray()
    private val moanLog = JSONArray()
    private var binStart = 0L
    private var binMoans = 0
    private var binVoicedMs = 0

    private class Candidate(val start: Long, val end: Long, val ms: Int, val dbAbove: Int)

    /** Only sexual, masturbation, exploration and hybrid sessions (or one with sexual activity in it). Pure; unit-tested. */
    fun wanted(category: SessionCategory?, sexualActivity: Boolean): Boolean = category != null && (category.sexual || sexualActivity)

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
        runFrames.clear(); runLags.clear(); speechy.clear(); pending.clear()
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
        return JSONObject().put("v", 2).put("bin_s", 10).put("set_aside", _state.value.setAsideSession)
            .put("timeline", JSONArray(timeline.toString())).put("moans", JSONArray(moanLog.toString())).toString()
    }

    /**
     * One chunk of raw mic audio (before any gain). [wordsHeard]: the offline recognizer is hearing real words right
     * now (so voiced sound is speech, not a moan).
     */
    @Synchronized
    fun feed(pcm: ShortArray, n: Int, wordsHeard: Boolean, now: Long) {
        if (n <= 0) return
        if (wordsHeard) lastWordsAt = now
        val talking = now - lastWordsAt < 2_000L
        var sum = 0.0; var dsum = 0.0
        for (i in 0 until n) {
            val s = pcm[i] / 32768.0
            sum += s * s
            if (i > 0) { val d = (pcm[i] - pcm[i - 1]) / 32768.0; dsum += d * d }
        }
        val db = 10 * log10(sum / n + 1e-12)
        val hissDb = 10 * log10(dsum / n + 1e-12)
        floor = if (db < floor) db else floor * 0.998 + db * 0.002
        val lag = if (db > floor + 12) pitchLag(pcm, n) else null
        // Voiced in a man's range (80–400 Hz). Higher (a whine, a child, a bird) is still sound, just not him.
        val voiced = lag != null && lag >= RATE / 400
        if (voiced && !talking) {
            if (voicedMs == 0) runStart = now - CHUNK_MS
            voicedMs += CHUNK_MS; unvoicedMs = 0; moanPeak = maxOf(moanPeak, db)
            frames(pcm, n, runFrames); runLags += lag!!
        } else {
            unvoicedMs += CHUNK_MS
            if (unvoicedMs >= MOAN_END_MS && voicedMs > 0) {
                endRun(now, talking)
                voicedMs = 0; moanPeak = -100.0; runFrames.clear(); runLags.clear()
            }
        }
        if (voiced) binVoicedMs += CHUNK_MS
        decidePending(now)
        // Breathing: the hiss of air between words and voiced sounds.
        env.addLast(if (voiced || talking) Double.NaN else hissDb)
        while (env.size > HISTORY) env.removeFirst()
        while (moans.isNotEmpty() && now - moans.first() > 60_000L) moans.removeFirst()
        while (speechy.isNotEmpty() && now - speechy.first() > 3 * CHATTER_WINDOW_MS) speechy.removeFirst()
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

    /** A voiced sound just ended: a moan candidate (decided later) or a syllable of talk. */
    private fun endRun(now: Long, talking: Boolean) {
        val end = now - unvoicedMs
        val wobble = wobbleDb(runFrames)
        val jump = pitchJump(runLags)
        val moanLike = !talking && voicedMs >= MIN_MOAN_MS && wobble <= MAX_WOBBLE_DB && jump <= MAX_PITCH_JUMP
        if (moanLike) pending.addLast(Candidate(runStart, end, voicedMs, (moanPeak - floor).roundToInt()))
        else {
            speechy.addLast(end)
            if (voicedMs >= MIN_MOAN_MS) setAside()
        }
    }

    private fun decidePending(now: Long) {
        while (pending.isNotEmpty() && now - pending.first().end >= DECIDE_AFTER_MS) {
            val c = pending.removeFirst()
            val nearby = speechy.count { it >= c.start - CHATTER_WINDOW_MS && it <= c.end + DECIDE_AFTER_MS }
            if (isMoan(c.ms, c.dbAbove, nearby, _state.value.external)) endMoan(c.end, c.ms, c.dbAbove) else setAside()
        }
    }

    private fun setAside() { _state.value = _state.value.copy(setAsideSession = _state.value.setAsideSession + 1) }

    private fun endMoan(at: Long, ms: Int, dbAbove: Int) {
        moans.addLast(at); binMoans++
        val st = _state.value
        _state.value = st.copy(moansLastMin = moans.size, moansSession = st.moansSession + 1, lastMoanAt = at, lastMoanS = ms / 1000.0, lastMoanDb = dbAbove)
        if (moanLog.length() < 5_000) moanLog.put(JSONObject().put("t", at - ms).put("ms", ms).put("db", dbAbove))
    }

    private fun timelineTick(now: Long, rate: Double?, level: Int?) {
        if (binStart == 0L) binStart = now
        if (now - binStart < 10_000L) return
        if (timeline.length() < 20_000) timeline.put(JSONObject().put("t", binStart)
            .put("bpm", rate?.let { (it * 10).roundToInt() / 10.0 } ?: JSONObject.NULL)
            .put("level", level ?: JSONObject.NULL).put("moans", binMoans).put("voiced_ms", binVoicedMs))
        binStart = now; binMoans = 0; binVoicedMs = 0
    }

    /**
     * Whether a smooth, held, wordless voiced sound counts as a moan, given how many syllable-like bursts were
     * around it ([chatterNearby]) and which mic heard it. Pure; unit-tested.
     */
    fun isMoan(ms: Int, dbAbove: Int, chatterNearby: Int, external: Boolean): Boolean {
        if (ms < MIN_MOAN_MS) return false
        if (chatterNearby >= 2) return false                 // in the middle of talking (his, or the TV's)
        // The phone's own mic hears the whole room: only a clearly loud, longer sound is likely him.
        if (!external && (dbAbove < 18 || ms < 800)) return false
        return dbAbove >= 12
    }

    /** Spread (dB) of a voiced sound's 20 ms loudness, its ends trimmed: speech pumps, a moan holds. Pure. */
    fun wobbleDb(frames: List<Double>): Double {
        if (frames.size < 10) return 0.0
        val mid = frames.subList(5, frames.size - 5).ifEmpty { frames }
        val mean = mid.average()
        return sqrt(mid.sumOf { (it - mean) * (it - mean) } / mid.size)
    }

    /** Median relative change of the pitch period between chunks: speech and music hop, a moan glides. Pure. */
    fun pitchJump(lags: List<Int>): Double {
        if (lags.size < 3) return 0.0
        val d = lags.zipWithNext { a, b -> abs(b - a).toDouble() / a }.sorted()
        return d[d.size / 2]
    }

    private fun frames(pcm: ShortArray, n: Int, into: MutableList<Double>) {
        val size = RATE / 50
        var i = 0
        while (i + size <= n) {
            var s = 0.0
            for (k in i until i + size) { val v = pcm[k] / 32768.0; s += v * v }
            into += 10 * log10(s / size + 1e-12)
            i += size
        }
    }

    /** How strongly pitched (80–400 Hz) a chunk is: the best normalized autocorrelation, 0–1. Pure; unit-tested. */
    fun voicing(pcm: ShortArray, n: Int, rate: Int = RATE): Double {
        if (n < rate / 50) return 0.0
        val minLag = rate / 400; val maxLag = rate / 80
        var best = 0.0
        var lag = minLag
        while (lag <= maxLag && lag < n / 2) {
            val r = corr(pcm, n, lag)
            if (r > best) best = r
            lag++
        }
        return best
    }

    /**
     * The pitch period (samples) of a clearly voiced chunk, or null when it isn't (best correlation under 0.55). The
     * first strong peak wins, so a steady voice doesn't flip between its period and twice it, and a sound pitched
     * above 400 Hz shows up as a short lag (under rate/400) rather than hiding at a multiple. Pure; unit-tested.
     */
    fun pitchLag(pcm: ShortArray, n: Int, rate: Int = RATE): Int? {
        if (n < rate / 50) return null
        val lo = rate / 2000; val hi = minOf(rate / 80, n / 2 - 1)
        if (hi <= lo + 2) return null
        val r = DoubleArray(hi + 2) { if (it < lo - 1 || it < 1) 0.0 else corr(pcm, n, it) }
        val best = (lo..hi).maxOf { r[it] }
        if (best < 0.55) return null
        // A peak only counts once the correlation has dipped (short lags of a low voice are high but falling).
        var dipped = false
        for (lag in lo..hi) {
            if (r[lag] < best * 0.5) dipped = true
            if (dipped && r[lag] >= best * 0.9 && r[lag] >= r[lag - 1] && r[lag] >= r[lag + 1]) return lag
        }
        return null
    }

    private fun corr(pcm: ShortArray, n: Int, lag: Int): Double {
        var c = 0.0; var e1 = 0.0; var e2 = 0.0
        for (i in 0 until n - lag) { val a = pcm[i].toDouble(); val b = pcm[i + lag].toDouble(); c += a * b; e1 += a * a; e2 += b * b }
        return c / (sqrt(e1 * e2) + 1e-9)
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
