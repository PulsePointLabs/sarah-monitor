package com.pulsepointlabs.sarahmonitor.response

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 0.68: when each photo was taken, said to Sarah for every photo, with the clock time and how long before he sent it.
 * Before this she only heard a date for photos more than a day and a half old, so a photo taken an hour before a
 * shower read to her as "now". Pure; unit-tested.
 */
object PhotoTimes {
    private val day = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.US)
    private val clock = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val short = DateTimeFormatter.ofPattern("MMM d", Locale.US)

    /** "1 hour 46 minutes", "12 minutes", "3 days". */
    fun span(ms: Long): String {
        val m = (ms / 60_000L).coerceAtLeast(0L)
        fun u(n: Long, w: String) = "$n $w${if (n == 1L) "" else "s"}"
        return when {
            m < 60 -> u(m, "minute")
            m < 48 * 60 -> if (m % 60 == 0L) u(m / 60, "hour") else u(m / 60, "hour") + " " + u(m % 60, "minute")
            else -> u(m / (24 * 60), "day")
        }
    }

    /** One line per picture for her: when it was taken and how long before he sent it, or that it's unknown. */
    fun lines(names: List<String>, info: (String) -> PhotoInfo.Info?, sentAt: Long, zone: ZoneId = ZoneId.systemDefault()): List<String> =
        names.mapIndexed { i, n -> line(i + 1, info(n), sentAt, zone) }

    fun line(k: Int, i: PhotoInfo.Info?, sentAt: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val t = i?.taken ?: return "Picture $k: the file has no capture time, so when it was taken is unknown. Don't assume it shows him as he is right now."
        val at = Instant.ofEpochMilli(t).atZone(zone)
        // A date he set by hand is a day, not a moment.
        if (i.src == "you") return "Picture $k was taken on ${at.format(day)} (the date he set; no clock time)."
        val gap = sentAt - t
        val ago = when {
            gap < 2 * 60_000L -> "just before he sent it"
            else -> "${span(gap)} before he sent it"
        }
        return "Picture $k was taken ${at.format(day)} at ${at.format(clock)} (the photo's own capture time), $ago."
    }

    /**
     * A short note for a photo line in the conversation ("taken 4:52–4:58 PM Dec 11, 1 hour 40 minutes before
     * sending"), so a later text about those photos knows too. Null when no photo has a capture time. Never has "]".
     */
    fun summary(names: List<String>, info: (String) -> PhotoInfo.Info?, sentAt: Long, zone: ZoneId = ZoneId.systemDefault()): String? {
        val known = names.mapNotNull { n -> info(n)?.takeIf { it.taken != null && it.src != "you" }?.taken }
        val set = names.mapNotNull { n -> info(n)?.takeIf { it.taken != null && it.src == "you" }?.taken }
        if (known.isEmpty() && set.isEmpty()) return null
        val unknown = names.size - known.size - set.size
        val parts = mutableListOf<String>()
        if (known.isNotEmpty()) {
            val a = Instant.ofEpochMilli(known.min()).atZone(zone); val b = Instant.ofEpochMilli(known.max()).atZone(zone)
            val time = if (a.format(clock) == b.format(clock)) a.format(clock) else "${a.format(clock)}–${b.format(clock)}"
            val days = if (a.toLocalDate() == b.toLocalDate()) a.format(short) else "${a.format(short)}–${b.format(short)}"
            val gap = sentAt - known.max()
            parts += "taken $time $days, " + if (gap < 2 * 60_000L) "just before sending" else "${span(gap)} before sending"
        }
        if (set.isNotEmpty()) parts += "dated ${Instant.ofEpochMilli(set.min()).atZone(zone).format(short)} by hand"
        if (unknown > 0) parts += "$unknown with no capture time"
        return parts.joinToString("; ")
    }
}
