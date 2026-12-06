package com.pulsepointlabs.sarahmonitor.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * How loud a short sound is to the ear, so every heartbeat sound can be played at the same loudness (0.48.0).
 * Peak level says little: a long 880 Hz tone and a 60 ms tick with the same peak sound worlds apart. This weighs
 * the sound's spectrum the way hearing does (A-weighting: the ear is most sensitive around 1 to 4 kHz, much less to
 * low thumps) and counts its energy over 400 ms, the way the ear adds up a brief sound. Pure; unit-tested.
 */
object Loudness {
    private const val WINDOW_S = 0.4
    private const val HOP_S = 0.1

    /** Hearing-weighted level in dB (full scale = 0), the loudest 400 ms of [pcm]. */
    fun level(pcm: ShortArray, rate: Int): Double {
        val x = DoubleArray(pcm.size) { pcm[it] / 32768.0 }
        val win = (WINDOW_S * rate).toInt()
        val hop = (HOP_S * rate).toInt()
        var best = 0.0
        var start = 0
        do {
            val end = minOf(x.size, start + win)
            best = maxOf(best, weightedEnergy(x, start, end, rate))
            start += hop
        } while (start + win < x.size + hop && start < x.size)
        return 10 * log10((best / win).coerceAtLeast(1e-12))
    }

    /** Sum of A-weighted squared samples in [from, to) (Parseval over a zero-padded FFT). */
    private fun weightedEnergy(x: DoubleArray, from: Int, to: Int, rate: Int): Double {
        var n = 1
        while (n < to - from) n = n shl 1
        val re = DoubleArray(n); val im = DoubleArray(n)
        for (i in from until to) re[i - from] = x[i]
        fft(re, im)
        var e = 0.0
        for (k in 0 until n) {
            val f = (if (k <= n / 2) k else n - k).toDouble() * rate / n
            e += (re[k] * re[k] + im[k] * im[k]) * kWeight2(f)
        }
        return e / n
    }

    /**
     * K-weighting, squared (power gain): the hearing curve the LUFS loudness standard uses (what streaming services
     * level music with). A high-pass below about 38 Hz and a 4 dB lift above about 1.7 kHz, where the ear is keener.
     * Gentler on low thumps than A-weighting, which would call a heartbeat thump far quieter than it sounds.
     */
    fun kWeight2(f: Double): Double {
        if (f <= 0) return 0.0
        val s = (f / 1681.0).pow(2)
        val shelf = (1 + 10.0.pow(0.4) * s) / (1 + s)
        val h = (f / 38.0).pow(4)
        return shelf * h / (1 + h)
    }

    /** A-weighting as a linear gain (1 at 1 kHz). */
    fun aWeight(f: Double): Double {
        if (f <= 0) return 0.0
        val f2 = f * f
        val ra = 12194.0.pow(2) * f2 * f2 / ((f2 + 20.6 * 20.6) * sqrt((f2 + 107.7 * 107.7) * (f2 + 737.9 * 737.9)) * (f2 + 12194.0 * 12194.0))
        return ra * 10.0.pow(2.0 / 20)
    }

    /**
     * [pcm] brought to [targetDb]. Where that would clip, the peaks are rounded off smoothly (a soft limiter above
     * 70 % of full scale) instead of cut, so a quiet recording can be brought up without crackle. The limiter takes a
     * little level off, so the gain is corrected a few times until it lands within a fraction of a dB.
     */
    fun normalize(pcm: ShortArray, rate: Int, targetDb: Double): ShortArray {
        var gain = 10.0.pow((targetDb - level(pcm, rate)) / 20)
        var out = scaled(pcm, gain)
        repeat(4) {
            val miss = targetDb - level(out, rate)
            if (abs(miss) < 0.3) return out
            gain = (gain * 10.0.pow(miss / 20)).coerceAtMost(100.0)
            out = scaled(pcm, gain)
        }
        return out
    }

    private fun scaled(pcm: ShortArray, gain: Double): ShortArray {
        val knee = 0.7; val room = 0.98 - knee
        return ShortArray(pcm.size) { i ->
            val v = pcm[i] / 32768.0 * gain
            val m = abs(v)
            val out = if (m <= knee) v else Math.copySign(knee + room * tanh((m - knee) / room), v)
            (out * 32767).toInt().coerceIn(-32767, 32767).toShort()
        }
    }

    /** 16-bit mono PCM from a WAV file's bytes (the first channel if there are more), and its sample rate. */
    fun readWav(bytes: ByteArray): Pair<ShortArray, Int>? {
        fun le32(o: Int) = (bytes[o].toInt() and 0xff) or ((bytes[o + 1].toInt() and 0xff) shl 8) or ((bytes[o + 2].toInt() and 0xff) shl 16) or ((bytes[o + 3].toInt() and 0xff) shl 24)
        fun le16(o: Int) = (bytes[o].toInt() and 0xff) or ((bytes[o + 1].toInt() and 0xff) shl 8)
        if (bytes.size < 44 || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF") return null
        var o = 12
        var channels = 1; var rate = 44_100; var bits = 16
        while (o + 8 <= bytes.size) {
            val id = String(bytes, o, 4, Charsets.US_ASCII); val size = le32(o + 4)
            if (id == "fmt ") { channels = le16(o + 10); rate = le32(o + 12); bits = le16(o + 22) }
            if (id == "data") {
                if (bits != 16) return null
                val frames = minOf(size, bytes.size - o - 8) / (2 * channels)
                return ShortArray(frames) { i -> le16(o + 8 + i * 2 * channels).toShort() } to rate
            }
            o += 8 + size + (size and 1)
        }
        return null
    }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val ar = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val ai = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k + len / 2] = re[i + k] - ar; im[i + k + len / 2] = im[i + k] - ai
                    re[i + k] += ar; im[i + k] += ai
                    val ncr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }
}

/**
 * One loudness for every sound of a kind (0.48.0), and volume sliders that move in even steps to the ear.
 *
 * Every heartbeat sound is leveled to [BEATS_DB] and every alert tone and listening cue to [ALERTS_DB] (a little
 * louder, so alerts cut through), so switching sounds never changes how loud they are. The sliders store a position
 * (0 to 1, what Settings and Sarah's "50 percent" mean); [gain] turns that into playback volume over a 50 dB range,
 * so the low end has as much room as the top instead of everything usable sitting under 5 %. Pure; unit-tested.
 */
object SoundLevels {
    const val BEATS_DB = -20.0
    const val ALERTS_DB = -15.0
    private const val RANGE_DB = 50.0

    /** Playback volume (SoundPool's 0 to 1) for a slider position. */
    fun gain(position: Float): Float = if (position <= 0.005f) 0f else 10.0.pow((position - 1.0) * RANGE_DB / 20).toFloat()

    /** The slider position that plays at [gain]. */
    fun position(gain: Float): Float = if (gain <= 0f) 0f else (1 + 20 * log10(gain.toDouble()) / RANGE_DB).toFloat().coerceIn(0.02f, 1f)

    /**
     * Where an old (linear, before leveling) volume setting lands now, so the sound he had picked plays exactly as
     * loud as before: [oldVolume] on a sound measured at [oldLevelDb], now leveled to [targetDb].
     */
    fun migrated(oldVolume: Float, oldLevelDb: Double, targetDb: Double): Float =
        position((oldVolume * 10.0.pow((oldLevelDb - targetDb) / 20)).toFloat().coerceAtMost(1f))
}

/** Each beat sound and alert tone as it was made (before leveling): its recording, or synthesized here. */
object SoundSource {
    fun beat(c: android.content.Context, s: BeatSound): Pair<ShortArray, Int>? =
        s.rawRes?.let { raw(c, it) } ?: BeatSynth.render(s)?.let { it to BeatSynth.SAMPLE_RATE }

    fun tone(c: android.content.Context, t: AlertTone): Pair<ShortArray, Int>? =
        t.rawRes?.let { raw(c, it) } ?: BeatSynth.render(t)?.let { it to BeatSynth.SAMPLE_RATE }

    private fun raw(c: android.content.Context, res: Int) = runCatching { Loudness.readWav(c.resources.openRawResource(res).use { it.readBytes() }) }.getOrNull()
}
