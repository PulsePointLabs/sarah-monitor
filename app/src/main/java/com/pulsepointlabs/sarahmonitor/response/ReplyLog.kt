package com.pulsepointlabs.sarahmonitor.response

import android.content.Context
import java.io.File

/**
 * 0.63.4: one line for every spoken note Sarah was asked to answer: whether she did, how long it took and through
 * what (the PC or the phone), or why not. Kept on the phone (the last 300) and copied to the home base's logs, so a
 * night where she went quiet can be read back instead of guessed at.
 */
object ReplyLog {
    private const val FILE = "reply_log.txt"
    private const val KEEP = 300
    private var file: File? = null

    fun load(c: Context) { file = File(c.applicationContext.filesDir, FILE) }

    /** The text so far (for the home base). */
    fun text(): String = file?.takeIf { it.exists() }?.readText().orEmpty()

    @Synchronized
    fun add(at: Long, what: String, replied: Boolean, version: String?) {
        val f = file ?: return
        val line = line(at, what, replied, version, SarahChat.lastTiming, SarahChat.problem, com.pulsepointlabs.sarahmonitor.home.HomeBase.lastBrain.value)
        val lines = (if (f.exists()) f.readLines() else emptyList()) + line
        runCatching { f.writeText(lines.takeLast(KEEP).joinToString("\n") + "\n") }
        com.pulsepointlabs.sarahmonitor.home.HomeBase.pushReplyLog()
    }

    /** One line. Pure; unit-tested. */
    fun line(at: Long, what: String, replied: Boolean, version: String?, timing: String?, problem: String?, brain: String?, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
        val time = java.time.Instant.ofEpochMilli(at).atZone(zone).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", java.util.Locale.US))
        val result = if (replied) "replied · ${timing ?: brain ?: "?"}" else "NO REPLY · ${SarahChat.noReplyReason(problem) ?: "chose to stay quiet"} · raw: ${problem?.take(140) ?: "-"} · brain: ${brain ?: "-"}"
        return "$time · app ${version ?: "?"} · $what · $result"
    }
}
