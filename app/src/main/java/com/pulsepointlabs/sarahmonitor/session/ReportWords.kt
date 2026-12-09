package com.pulsepointlabs.sarahmonitor.session

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/**
 * How the report writes times. Ben's rule: minutes and seconds, never "83 s" or "245 seconds", on screen and out loud.
 * Pure; unit-tested.
 */
object ReportWords {
    /** On screen: "45 s", "1 min 23 s", "12 min", "1 h 4 min". With [tenths], under 10 s: "5.3 s". */
    fun dur(ms: Long, tenths: Boolean = false): String {
        val a = abs(ms)
        if (tenths && a < 9_950L) return "%.1f s".format(Locale.US, a / 1000.0)
        val s = (a + 500L) / 1000L
        return when {
            s < 60 -> "$s s"
            s < 3600 -> { val m = s / 60; val r = s % 60; if (r == 0L) "$m min" else "$m min $r s" }
            else -> { val h = s / 3600; val m = (s % 3600) / 60; if (m == 0L) "$h h" else "$h h $m min" }
        }
    }

    fun durS(seconds: Double, tenths: Boolean = false): String = dur((seconds * 1000).toLong(), tenths)

    private fun unit(n: Long, one: String) = "$n $one" + if (n == 1L) "" else "s"

    /** Read aloud: "45 seconds", "1 minute and 23 seconds", "12 minutes", "1 hour and 4 minutes", "5.3 seconds". */
    fun spoken(ms: Long, tenths: Boolean = false): String {
        val a = abs(ms)
        if (tenths && a < 9_950L) return "%.1f seconds".format(Locale.US, a / 1000.0).replace(".0 seconds", " seconds").let { if (it == "1 seconds") "1 second" else it }
        val s = (a + 500L) / 1000L
        return when {
            s < 60 -> unit(s, "second")
            s < 3600 -> { val m = s / 60; val r = s % 60; if (r == 0L) unit(m, "minute") else unit(m, "minute") + " and " + unit(r, "second") }
            else -> { val h = s / 3600; val m = (s % 3600) / 60; if (m == 0L) unit(h, "hour") else unit(h, "hour") + " and " + unit(m, "minute") }
        }
    }

    private val CLOCK = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val CLOCK_S = DateTimeFormatter.ofPattern("h:mm:ss a", Locale.US)
    private val DAY = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US)

    /** "3:08 PM". */
    fun clock(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String = Instant.ofEpochMilli(ms).atZone(zone).format(CLOCK)
    /** "3:08:15 PM". */
    fun clockS(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String = Instant.ofEpochMilli(ms).atZone(zone).format(CLOCK_S)
    /** "Sunday, December 7". */
    fun day(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String = Instant.ofEpochMilli(ms).atZone(zone).format(DAY)

    /** Into the session, on screen: "12:05 in". */
    fun into(ms: Long): String = SessionAnalysis.elapsed(ms) + " in"

    // "83 s", "245 seconds", "83s", "12.5 sec": a plain count of seconds Sarah (or anyone) wrote.
    private val SECONDS = Regex("\\b(\\d+(?:\\.\\d+)?)\\s?(?:s|sec|secs|seconds?)\\b(?![a-z])")

    /**
     * Text made to be read aloud: any count of seconds of a minute or more becomes minutes and seconds, short ones
     * are spelled out, units are said in full, and symbols become words. Pure; unit-tested.
     */
    fun forSpeech(text: String): String {
        var t = text
        t = SECONDS.replace(t) { m ->
            val v = m.groupValues[1].toDouble()
            spoken((v * 1000).toLong(), tenths = v < 10 && m.groupValues[1].contains('.'))
        }
        t = t.replace(Regex("(\\d+(?:\\.\\d+)?)\\s?ms\\b")) { it.groupValues[1] + " milliseconds" }
            .replace(Regex("\\bbpm\\b"), "beats per minute")
            .replace(Regex("\\bmmHg\\b"), "millimeters of mercury")
            .replace(Regex("\\bkPa\\b"), "kilopascals")
            .replace(Regex("\\bmg/dL\\b"), "milligrams per deciliter")
            .replace(Regex("(\\d+)\\s?/\\s?10\\b")) { it.groupValues[1] + " out of 10" }
            .replace(Regex("(\\d+)\\s?/\\s?min\\b")) { it.groupValues[1] + " a minute" }
            .replace(Regex("(\\d+(?:\\.\\d+)?)\\s?%")) { it.groupValues[1] + " percent" }
            .replace(Regex("\\bRMSSD\\b"), "R M S S D")
            .replace(Regex("\\bHRV\\b"), "H R V")
            .replace(Regex("\\bEHS\\b"), "erection hardness score")
            .replace("→", " to ").replace("–", " to ").replace("—", ", ").replace("~", "about ").replace("±", "plus or minus ")
            .replace("≈", "about ").replace("×", " times ").replace("&", " and ")
            .replace(Regex("[*_#`>|]"), "")
            .replace(Regex("\\+(\\d)"), "plus $1")
            .replace(Regex("[ \\t]{2,}"), " ")
        return t.trim()
    }
}
