package com.pulsepointlabs.sarahmonitor.audio

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.File

/**
 * 0.66.1: one line for each live-number line she says (how fast she started, any dead air at a number) and each time
 * her voice couldn't be used the normal way: what was being said, what she fell back to,
 * OpenAI's reason, how long it tried, and the connection at the time (Wi-Fi or cellular, whether it actually reaches the
 * internet, its speed). Kept on the phone (the last 300) and copied to the home base's logs as sarah-voice.txt, so a
 * "she used the phone's voice in the store" can be read back instead of guessed at.
 */
object VoiceLog {
    private const val FILE = "voice_log.txt"
    private const val KEEP = 300

    fun text(c: Context): String = File(c.applicationContext.filesDir, FILE).takeIf { it.exists() }?.readText().orEmpty()

    @Synchronized
    fun add(c: Context, what: String, outcome: String, reason: String?, tookMs: Long?, tookLabel: String = "tried") {
        val app = c.applicationContext
        val f = File(app.filesDir, FILE)
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull()
        val l = line(System.currentTimeMillis(), version, what, outcome, reason, tookMs, network(app), tookLabel = tookLabel)
        runCatching { f.writeText(((if (f.exists()) f.readLines() else emptyList()) + l).takeLast(KEEP).joinToString("\n") + "\n") }
        com.pulsepointlabs.sarahmonitor.home.HomeBase.pushVoiceLog()
    }

    /** The connection right now, in words. */
    fun network(c: Context): String = runCatching {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "no connection"
        describe(
            wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            cellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
            vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
            validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            downKbps = caps.linkDownstreamBandwidthKbps
        )
    }.getOrDefault("unknown")

    /** Pure; unit-tested. */
    fun describe(wifi: Boolean, cellular: Boolean, vpn: Boolean, validated: Boolean, downKbps: Int): String = buildString {
        append(when { wifi -> "Wi-Fi"; cellular -> "cellular"; else -> "other" })
        if (vpn) append(" + VPN")
        append(if (validated) ", internet OK" else ", NO INTERNET (sign-in page or dead Wi-Fi?)")
        if (downKbps > 0) append(", ~").append(if (downKbps >= 1000) "${downKbps / 1000} Mbps" else "$downKbps kbps")
    }

    /** One line. Pure; unit-tested. */
    fun line(at: Long, version: String?, what: String, outcome: String, reason: String?, tookMs: Long?, network: String, zone: java.time.ZoneId = java.time.ZoneId.systemDefault(), tookLabel: String = "tried"): String {
        val time = java.time.Instant.ofEpochMilli(at).atZone(zone).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", java.util.Locale.US))
        val took = tookMs?.let { " · $tookLabel %.1f s".format(java.util.Locale.US, it / 1000.0) } ?: ""
        val why = reason?.let { " · why: ${it.removePrefix("Sarah's voice: ").take(160)}" } ?: ""
        return "$time · app ${version ?: "?"} · $what · $outcome$why$took · $network"
    }
}
