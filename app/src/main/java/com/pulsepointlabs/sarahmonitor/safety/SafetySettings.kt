package com.pulsepointlabs.sarahmonitor.safety

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** The people who get a text, and how the safety watch behaves. Off until he turns it on and adds someone. */
object SafetySettings {
    data class Contact(val name: String, val phone: String)

    private var prefs: SharedPreferences? = null
    private val _enabled = MutableStateFlow(false)
    private val _contacts = MutableStateFlow<List<Contact>>(emptyList())
    private val _kinds = MutableStateFlow(SafetyKind.entries.toSet())
    private val _countdown = MutableStateFlow(DEFAULT_COUNTDOWN_S)
    private val _location = MutableStateFlow(true)
    private val _name = MutableStateFlow("Ben")
    val enabled: StateFlow<Boolean> = _enabled
    val contacts: StateFlow<List<Contact>> = _contacts
    val kinds: StateFlow<Set<SafetyKind>> = _kinds
    val countdownSec: StateFlow<Int> = _countdown
    val includeLocation: StateFlow<Boolean> = _location
    /** His name as it reads in the texts ("Ben's Sarah Monitor"). */
    val name: StateFlow<String> = _name

    fun load(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("sarahmonitor_safety", Context.MODE_PRIVATE)
        prefs = p
        _enabled.value = p.getBoolean("enabled", false)
        _contacts.value = runCatching {
            val a = JSONArray(p.getString("contacts", "[]"))
            (0 until a.length()).map { a.getJSONObject(it).let { o -> Contact(o.getString("name"), o.getString("phone")) } }
        }.getOrDefault(emptyList())
        _kinds.value = p.getStringSet("kinds", null)?.mapNotNull { n -> SafetyKind.entries.firstOrNull { it.name == n } }?.toSet() ?: SafetyKind.entries.toSet()
        _countdown.value = p.getInt("countdown", DEFAULT_COUNTDOWN_S).coerceIn(MIN_COUNTDOWN_S, MAX_COUNTDOWN_S)
        _location.value = p.getBoolean("location", true)
        _name.value = p.getString("name", "Ben")?.ifBlank { "Ben" } ?: "Ben"
    }

    fun setEnabled(on: Boolean) { _enabled.value = on; prefs?.edit()?.putBoolean("enabled", on)?.apply() }
    fun setCountdown(s: Int) { val v = s.coerceIn(MIN_COUNTDOWN_S, MAX_COUNTDOWN_S); _countdown.value = v; prefs?.edit()?.putInt("countdown", v)?.apply() }
    fun setLocation(on: Boolean) { _location.value = on; prefs?.edit()?.putBoolean("location", on)?.apply() }
    fun setName(n: String) { _name.value = n.trim().ifBlank { "Ben" }; prefs?.edit()?.putString("name", _name.value)?.apply() }
    fun setKind(k: SafetyKind, on: Boolean) {
        _kinds.value = if (on) _kinds.value + k else _kinds.value - k
        prefs?.edit()?.putStringSet("kinds", _kinds.value.map { it.name }.toSet())?.apply()
    }

    fun addContact(c: Contact) { if (_contacts.value.none { samePhone(it.phone, c.phone) }) saveContacts(_contacts.value + c) }
    fun removeContact(c: Contact) = saveContacts(_contacts.value - c)

    private fun saveContacts(list: List<Contact>) {
        _contacts.value = list
        prefs?.edit()?.putString("contacts", JSONArray(list.map { JSONObject().put("name", it.name).put("phone", it.phone) }).toString())?.apply()
    }

    /** Digits only (and a leading +), for comparing and sending. */
    fun cleanPhone(raw: String): String = raw.trim().let { s -> (if (s.startsWith("+")) "+" else "") + s.filter { it.isDigit() } }
    fun validPhone(raw: String): Boolean = cleanPhone(raw).count { it.isDigit() } in 7..15
    private fun samePhone(a: String, b: String) = cleanPhone(a).takeLast(10) == cleanPhone(b).takeLast(10)

    const val DEFAULT_COUNTDOWN_S = 45
    const val MIN_COUNTDOWN_S = 20
    const val MAX_COUNTDOWN_S = 120
}
