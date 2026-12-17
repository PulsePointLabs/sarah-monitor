package com.pulsepointlabs.sarahmonitor.core

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build

/**
 * 0.76.6: why the app last stopped, in his own logs. Dec 16 he reported crashes when updating on DeX, the phone locking
 * until a forced restart, and frequent force-stops, but the problem log showed no crash at all: the app's own crash
 * catcher only sees Java exceptions, not Android ending the process (not responding, out of memory, killed in the
 * background, force-stopped, native crash). Android keeps that record itself; on every start the new ones go into the
 * problem log as `app | ended | reason=...`, and a "not responding" or native-crash trace goes to the home base
 * (logs/<phone>/exit-<time>-<reason>.txt) so the cause can be read rather than guessed.
 */
object ExitReasons {
    private const val PREFS = "sarahmonitor_exit_reasons"
    private const val SEEN = "seen_until"

    data class Exit(val at: Long, val reason: String, val description: String?, val importance: String, val pssKb: Long, val rssKb: Long, val status: Int, val traceable: Boolean)

    /** Logs every exit Android recorded since the last start. Returns them (oldest first). Never throws. */
    fun record(c: Context): List<Exit> = runCatching {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        val am = c.getSystemService(ActivityManager::class.java) ?: return emptyList()
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seen = p.getLong(SEEN, 0L)
        val infos = am.getHistoricalProcessExitReasons(c.packageName, 0, 0)
            .filter { it.processName == c.packageName }
        val fresh = newSince(infos.map { it.timestamp }, seen)
        val out = infos.filter { it.timestamp in fresh }.sortedBy { it.timestamp }.map { i ->
            val e = Exit(i.timestamp, reasonWord(i.reason), i.description, importanceWord(i.importance), i.pss, i.rss, i.status,
                i.reason == ApplicationExitInfo.REASON_ANR || i.reason == ApplicationExitInfo.REASON_CRASH_NATIVE)
            DiagLog.add("app", "ended", *fields(e).toTypedArray())
            if (e.traceable) runCatching {
                i.traceInputStream?.use { s ->
                    val text = s.readBytes().toString(Charsets.UTF_8)
                    com.pulsepointlabs.sarahmonitor.home.HomeBase.pushExitTrace("exit-${e.at}-${e.reason.replace(' ', '-')}.txt", header(e) + text)
                }
            }
            e
        }
        infos.maxOfOrNull { it.timestamp }?.let { if (it > seen) p.edit().putLong(SEEN, it).apply() }
        out
    }.getOrDefault(emptyList())

    /** Which recorded exits haven't been logged yet. Pure; unit-tested. */
    fun newSince(times: List<Long>, seenUntil: Long): Set<Long> = times.filter { it > seenUntil }.toSet()

    fun fields(e: Exit): List<Pair<String, Any?>> = listOf(
        "reason" to e.reason,
        "at" to java.time.Instant.ofEpochMilli(e.at).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().withNano(0).toString().replace('T', ' '),
        "was" to e.importance,
        "detail" to e.description?.takeIf { it.isNotBlank() },
        "memoryMB" to (e.pssKb / 1024).takeIf { it > 0 },
        "status" to e.status.takeIf { it != 0 },
        "trace" to (if (e.traceable) "sent to home base" else null)
    )

    private fun header(e: Exit) = "Sarah Monitor ended: " + fields(e).filter { it.second != null }.joinToString(" ") { "${it.first}=${it.second}" } + "\n\n"

    /** Plain words for Android's exit reason codes. Pure; unit-tested. */
    fun reasonWord(code: Int): String = when (code) {
        1 -> "exited itself"          // REASON_EXIT_SELF
        2 -> "killed by signal"       // REASON_SIGNALED
        3 -> "low memory"             // REASON_LOW_MEMORY
        4 -> "crash"                  // REASON_CRASH (Java)
        5 -> "native crash"           // REASON_CRASH_NATIVE
        6 -> "not responding"         // REASON_ANR
        7 -> "failed to start"        // REASON_INITIALIZATION_FAILURE
        8 -> "permission change"      // REASON_PERMISSION_CHANGE
        9 -> "too much battery or CPU" // REASON_EXCESSIVE_RESOURCE_USAGE
        10 -> "stopped by user"       // REASON_USER_REQUESTED (force stop, swipe-kill on some phones)
        11 -> "user stopped"          // REASON_USER_STOPPED
        12 -> "dependency died"       // REASON_DEPENDENCY_DIED
        13 -> "other"                 // REASON_OTHER
        14 -> "frozen"                // REASON_FREEZER
        15 -> "package state change"  // REASON_PACKAGE_STATE_CHANGE
        16 -> "updated"               // REASON_PACKAGE_UPDATED
        else -> "unknown ($code)"
    }

    private fun importanceWord(i: Int): String = when {
        i <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "on screen"
        i <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE -> "background service"
        i <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE -> "visible"
        i <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE -> "service"
        i <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED -> "cached"
        else -> "gone"
    }
}
