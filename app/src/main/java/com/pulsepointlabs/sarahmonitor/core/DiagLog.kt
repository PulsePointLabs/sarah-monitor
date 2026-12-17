package com.pulsepointlabs.sarahmonitor.core

import android.content.Context
import java.io.File

/**
 * 0.70.6: one running record of what the app did and why, written so an AI can read it straight off. Every line is
 * `time | area | what | key=value ...`: her listening (wake, note ends, drops), her thinking (reply or why not), every
 * line she says (which way, how long, where it played, or why not), media pauses, the mic, alerts, stress check-ins,
 * the settings that change sound. Kept on the phone (the last [KEEP] lines) and copied to the home base
 * (logs/<phone>/sarah-diag.txt). "Copy problem report" (the ⋮ menu, and Settings → Home base) puts the last hour
 * plus a snapshot of the settings on the clipboard to paste to Claude.
 */
object DiagLog {
    private const val FILE = "diag_log.txt"
    private const val KEEP = 3_000
    private val buffer = ArrayDeque<String>()
    @Volatile private var app: Context? = null
    @Volatile private var loaded = false
    @Volatile private var lastPush = 0L
    @Volatile private var pushQueued = false

    fun init(c: Context) {
        app = c.applicationContext
        if (loaded) return
        loaded = true
        synchronized(buffer) {
            runCatching { File(c.applicationContext.filesDir, FILE).takeIf { it.exists() }?.readLines()?.takeLast(KEEP)?.forEach { buffer.addLast(it) } }
        }
        add("app", "started", "version" to version())
        com.pulsepointlabs.sarahmonitor.response.AppChanges.installed = version()?.let { "phone $it" }
    }

    /** One event. [fields]: name to value; nulls are left out. Never throws. */
    fun add(area: String, what: String, vararg fields: Pair<String, Any?>) {
        runCatching {
            val l = line(System.currentTimeMillis(), area, what, fields.toList())
            synchronized(buffer) {
                buffer.addLast(l)
                while (buffer.size > KEEP) buffer.removeFirst()
                pending.addLast(l)
            }
            // A crash is written before Android ends the process; everything else on the writer thread.
            if (what == "CRASH") writeNow() else writer.execute { writeNow() }
            val problem = what.contains("fail", true) || what.contains("drop", true) || what.contains("error", true) ||
                what.contains("not ", true) || what.contains("early", true) || what.contains("cut", true)
            push(urgent = problem)
        }
    }

    /** Formats one line. Pure; unit-tested. */
    fun line(t: Long, area: String, what: String, fields: List<Pair<String, Any?>>, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
        val time = java.time.Instant.ofEpochMilli(t).atZone(zone).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US))
        val kv = fields.filter { it.second != null }.joinToString(" ") { (k, v) ->
            val s = v.toString().replace('\n', ' ').replace('|', '/').let { if (it.length > 160) it.take(157) + "..." else it }
            if (s.contains(' ')) "$k=\"${s.replace("\"", "'")}\"" else "$k=$s"
        }
        return listOf(time, area, what, kv).filter { it.isNotEmpty() }.joinToString(" | ")
    }

    fun text(): String = synchronized(buffer) { buffer.joinToString("\n") }

    /** Lines from the last [minutes]. */
    fun recent(minutes: Int, now: Long = System.currentTimeMillis()): List<String> {
        val from = java.time.Instant.ofEpochMilli(now - minutes * 60_000L).atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", java.util.Locale.US))
        return synchronized(buffer) { buffer.filter { it.take(19) >= from } }
    }

    /**
     * 0.76.6: one line appended per event, off the caller's thread. Before this every event rewrote the whole file
     * (3,000 lines, about 300 KB) on whatever thread logged it: the heart-strap thread, while holding the safety
     * detector's lock, once a second through a run of near-misses (Dec 16, 16:06). The file is cut back to the last
     * [KEEP] lines only when it reaches twice that.
     */
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "diag-log").apply { isDaemon = true } }
    @Volatile private var fileLines = -1
    /** Lines in the buffer not yet in the file (guarded by [buffer]). */
    private val pending = ArrayDeque<String>()

    @Synchronized
    private fun writeNow() {
        val c = app ?: return
        runCatching {
            val f = File(c.filesDir, FILE)
            if (fileLines < 0) fileLines = if (f.exists()) f.useLines { it.count() } else 0
            val (lines, whole) = synchronized(buffer) {
                val l = pending.toList(); pending.clear()
                l to if (fileLines + l.size >= KEEP * 2) buffer.toList() else null
            }
            if (whole != null) {
                f.writeText(whole.joinToString("\n") + "\n")
                fileLines = whole.size
            } else if (lines.isNotEmpty()) {
                f.appendText(lines.joinToString("\n") + "\n")
                fileLines += lines.size
            }
        }
    }

    /** Waits for lines already handed to the writer (tests). */
    fun flush() { runCatching { writer.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS) } }

    /** Copies the log to the home base: right away for a problem, else at most every 30 s. */
    private fun push(urgent: Boolean) {
        val now = System.currentTimeMillis()
        if (!urgent && now - lastPush < 30_000L) {
            if (!pushQueued) {
                pushQueued = true
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ pushQueued = false; lastPush = System.currentTimeMillis(); com.pulsepointlabs.sarahmonitor.home.HomeBase.pushDiagLog() }, 30_000L)
            }
            return
        }
        lastPush = now
        com.pulsepointlabs.sarahmonitor.home.HomeBase.pushDiagLog()
    }

    private fun version(): String? = app?.let { a -> runCatching { a.packageManager.getPackageInfo(a.packageName, 0).versionName }.getOrNull() }

    /** The report to paste to Claude: what's set, then the last hour of events, then her voice log. */
    fun report(c: Context, minutes: Int = 60): String {
        val a = c.applicationContext
        val s = StringBuilder()
        s.appendLine("=== Sarah Monitor problem report (for Claude) ===")
        s.appendLine("app ${version()} · Android ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.MODEL} · ${java.time.ZonedDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z", java.util.Locale.US))}")
        s.appendLine("--- settings now ---")
        settings(a).forEach { (k, v) -> s.appendLine("$k: $v") }
        s.appendLine("--- events, last $minutes min (time | area | what | details) ---")
        recent(minutes).forEach { s.appendLine(it) }
        s.appendLine("--- her voice log, last 30 ---")
        com.pulsepointlabs.sarahmonitor.audio.VoiceLog.text(a).lines().filter { it.isNotBlank() }.takeLast(30).forEach { s.appendLine(it) }
        s.appendLine("=== end ===")
        return s.toString()
    }

    /** What decides whether she's heard, in words. */
    fun settings(c: Context): List<Pair<String, String>> = runCatching {
        val A = com.pulsepointlabs.sarahmonitor.audio.AudioSettings
        val H = com.pulsepointlabs.sarahmonitor.session.HandsFreeSettings
        listOf(
            "playing through" to com.pulsepointlabs.sarahmonitor.audio.VoiceLog.output(c),
            "network" to com.pulsepointlabs.sarahmonitor.audio.VoiceLog.network(c),
            "her voice" to A.voiceEngine.value.label + ", volume " + (A.voiceVolume.value * 100).toInt() + "%, over other audio: " + A.voiceOverOthers.value.label,
            "OpenAI key (her voice)" to if (com.pulsepointlabs.sarahmonitor.session.VoiceSettings.apiKey(c).isNotBlank()) "saved" else "MISSING",
            "home base" to if (com.pulsepointlabs.sarahmonitor.home.HomeBase.paired) "paired" else "not paired",
            "hands-free" to "on=${H.enabled.value} talk=${H.talk.value} always=${H.alwaysListen.value}",
            "mic" to com.pulsepointlabs.sarahmonitor.session.MicRoute.choice.value.label + " · " + com.pulsepointlabs.sarahmonitor.session.MicRoute.describe(c),
            "alerts" to "on=${A.alertsEnabled.value} only while recording=${A.alertsOnlyRecording.value} volume=${(A.alertVolume.value * 100).toInt()}%",
            "heartbeat beep" to "on=${A.beepEnabled.value} only while recording=${A.beepOnlyRecording.value}",
            "stress voice" to "announce=${StressVoiceSettings.announce.value} coaching=${StressVoiceSettings.relax.value}",
            "call or voice chat now" to (com.pulsepointlabs.sarahmonitor.audio.OtherAudio.busy.value ?: "none"),
            "recording" to (runCatching { MonitorHub.session.value != null }.getOrDefault(false)).toString(),
            "safety watch" to "on=${com.pulsepointlabs.sarahmonitor.safety.SafetySettings.enabled.value} people=${com.pulsepointlabs.sarahmonitor.safety.SafetySettings.contacts.value.size} watching=${com.pulsepointlabs.sarahmonitor.safety.SafetyWatch.watchingNow()} " +
                com.pulsepointlabs.sarahmonitor.safety.SafetyNeeds.line(com.pulsepointlabs.sarahmonitor.safety.SafetyNeeds.state(c))
        )
    }.getOrDefault(listOf("settings" to "couldn't read"))
}
