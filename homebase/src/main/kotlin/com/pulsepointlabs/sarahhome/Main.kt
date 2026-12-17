package com.pulsepointlabs.sarahhome

import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Starts the home base. Arguments: --data <folder> (default %USERPROFILE%\SarahHome, or SARAH_HOME_DIR) and
 * --port <n> (default 8459). The installer runs it at sign-in with --data F:\SarahHome.
 */
fun main(args: Array<String>) {
    fun arg(name: String) = args.toList().zipWithNext().firstOrNull { it.first == name }?.second
    val root = File(arg("--data") ?: System.getenv("SARAH_HOME_DIR") ?: File(System.getProperty("user.home"), "SarahHome").path)
    val port = arg("--port")?.toIntOrNull() ?: 8459
    root.mkdirs()
    val version = object {}.javaClass.getResourceAsStream("/version.txt")?.use { it.readBytes().toString(Charsets.UTF_8).trim() } ?: "dev"
    AppChanges.installed = "home base $version"
    val logFile = File(root, "logs/homebase.log").apply { parentFile.mkdirs() }
    val log: (String) -> Unit = { msg ->
        val line = "${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))} $msg"
        println(line)
        runCatching { if (logFile.length() > 5_000_000L) logFile.renameTo(File(logFile.parentFile, "homebase.old.log")); logFile.appendText(line + "\n") }
    }
    val archive = Archive(root)
    // 0.73: safety alert pages, on their own listener (Tailscale Funnel puts only that one on the internet).
    val alerts = Alerts(File(root, "alerts"), Live(archive.configDir), log)
    val server = Server(archive, Devices(File(archive.configDir, "devices.json")), Brain(archive, File(archive.configDir, "anthropic.key")), version, log, alerts)
    server.start(port)
    runCatching { alerts.startPublic(arg("--alert-port")?.toIntOrNull() ?: Alerts.LOCAL_PORT) }
        .onSuccess { log("safety alert pages on 127.0.0.1:${Alerts.LOCAL_PORT} (alert links only)") }
        .onFailure { log("safety alert pages couldn't start: ${it.message?.take(120)}") }
    Thread { while (true) { runCatching { alerts.sweep() }; Thread.sleep(3_600_000L) } }.apply { isDaemon = true }.start()
    log("Sarah home base $version on 127.0.0.1:$port, data in ${root.absolutePath}, ${archive.ids().size} sessions")
    // Sessions worked out by an older version are worked out again in the background with today's methods.
    Thread {
        archive.ids().forEach { id ->
            val folder = archive.folder(id) ?: return@forEach
            val have = archive.readJson(id, "report.json")?.optString("analysisVersion")
            if (have != version) runCatching { Analysis.run(folder, version) }.onFailure { log("re-analysis failed for $id: ${it.message?.take(120)}") }
        }
    }.apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
}
