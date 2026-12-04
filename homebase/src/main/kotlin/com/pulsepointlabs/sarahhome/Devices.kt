package com.pulsepointlabs.sarahhome

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom

/**
 * Paired phones. Pairing: the web page asks for a one-time code (10 minutes); the phone sends it back and gets its own
 * token. Only a hash of each token is kept, so the file alone can't be used to pretend to be the phone.
 */
class Devices(private val file: File) {
    data class Device(val id: String, val name: String, val tokenHash: String, val pairedAt: Long, var lastSeen: Long)

    private val list = mutableListOf<Device>()
    private var code: String? = null
    private var codeUntil = 0L
    private val rnd = SecureRandom()

    init {
        if (file.exists()) runCatching {
            val a = JSONArray(file.readText())
            (0 until a.length()).map { a.getJSONObject(it) }.forEach { o ->
                list += Device(o.getString("id"), o.getString("name"), o.getString("tokenHash"), o.getLong("pairedAt"), o.optLong("lastSeen"))
            }
        }
    }

    @Synchronized
    fun newCode(now: Long = System.currentTimeMillis()): Pair<String, Long> {
        val letters = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" // no 0/O or 1/I to misread
        val c = (1..8).map { letters[rnd.nextInt(letters.length)] }.joinToString("").let { it.take(4) + "-" + it.drop(4) }
        code = c; codeUntil = now + CODE_MS
        return c to codeUntil
    }

    /** The code from the page, once: a new device and its token, or null. */
    @Synchronized
    fun pair(given: String, name: String, now: Long = System.currentTimeMillis()): Pair<Device, String>? {
        val c = code ?: return null
        if (now > codeUntil || !given.trim().uppercase().replace(" ", "").equals(c, ignoreCase = true)) return null
        code = null
        val token = ByteArray(32).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val d = Device("d" + System.currentTimeMillis().toString(36), name.take(40).ifBlank { "Phone" }, Archive.sha256(token.toByteArray()), now, now)
        list.removeAll { it.name == d.name } // pairing the same phone again replaces it
        list += d
        save()
        return d to token
    }

    @Synchronized
    fun check(token: String?, now: Long = System.currentTimeMillis()): Device? {
        if (token.isNullOrBlank()) return null
        val h = Archive.sha256(token.toByteArray())
        val d = list.firstOrNull { it.tokenHash == h } ?: return null
        if (now - d.lastSeen > 60_000L) { d.lastSeen = now; save() }
        return d
    }

    @Synchronized fun all(): List<Device> = list.toList()

    @Synchronized fun remove(id: String): Boolean = list.removeAll { it.id == id }.also { if (it) save() }

    private fun save() {
        file.parentFile.mkdirs()
        file.writeText(JSONArray(list.map { JSONObject().put("id", it.id).put("name", it.name).put("tokenHash", it.tokenHash).put("pairedAt", it.pairedAt).put("lastSeen", it.lastSeen) }).toString(2))
    }

    companion object { const val CODE_MS = 10 * 60_000L }
}
