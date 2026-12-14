package com.pulsepointlabs.sarahhome

import org.json.JSONArray
import org.json.JSONObject

/**
 * 0.71, the home base's copy of the phone's SessionKind: what a session involved and whether any of it was sexual (a
 * straight cath or a Foley alone is a procedure, never a sexual session), and made-up sample sessions kept out of
 * Sarah's view of his history. Pure; unit-tested.
 */
object SessionKindPc {
    private val LABELS = mapOf(
        "Masturbation" to "Masturbation", "PartnerSex" to "Sex with a partner", "Foley" to "Foley catheter",
        "StraightCath" to "Straight catheter", "Sounding" to "Sounding", "Enema" to "Enema",
        "AnalToy" to "Anal / prostate toy", "Estim" to "E-stim"
    )
    private val SEXUAL = setOf("Masturbation", "PartnerSex")

    /** A made-up sample: marked so in its details (0.71.1), or an older sample by its "(synthetic)" title. */
    fun synthetic(s: JSONObject): Boolean = details(s)?.optBoolean("sample") == true || s.optString("title").trim().endsWith("(synthetic)")

    private fun details(s: JSONObject): JSONObject? = when (val d = s.opt("details")) { is JSONObject -> d; is String -> runCatching { JSONObject(d) }.getOrNull(); else -> null }

    /** The activities he picked for the session (names), from its details JSON. */
    fun activities(s: JSONObject): List<String> {
        val d = s.opt("details")
        val obj = when (d) { is JSONObject -> d; is String -> runCatching { JSONObject(d) }.getOrNull(); else -> null } ?: return emptyList()
        val a = obj.optJSONArray("activities") ?: return emptyList()
        return (0 until a.length()).map { a.optString(it) }.filter { it in LABELS }
    }

    fun describe(o: JSONObject, s: JSONObject): JSONObject {
        val acts = activities(s)
        val category = s.optString("category")
        if (acts.isNotEmpty()) o.put("involves", JSONArray(acts.map { LABELS.getValue(it) }))
        if (category.isNotBlank() && category != "General" && category != "Kegel") {
            val sexual = if (acts.isNotEmpty()) acts.any { it in SEXUAL } else category in setOf("Masturbation", "Sexual", "Hybrid")
            o.put("sexual_activity", sexual)
        }
        return o
    }
}
