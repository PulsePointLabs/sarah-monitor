package com.pulsepointlabs.sarahmonitor.response

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Head to toe (0.51): what Sarah has found on his body, region by region and over time, so there's a baseline for
 * every part of him and each later look is compared with it. Findings come from anatomical photos (each one circled
 * on the photo, numbered, with a short legend), from what he tells her in the chat or out loud, and from his own
 * marks. Sarah v1's head-to-toe and pelvic reviews were studied for what an exam covers (a whole-body exam and a
 * focused external pelvic and genital one, findings kept in their anatomical home, baseline kept apart from what's
 * active); none of its code or wording is used.
 *
 * Kept on the phone (anatomy_findings.json) and copied to the home base with his other records; since 0.62 the photos
 * go to the home base too, and a reinstalled phone gets both back.
 */
object AnatomyLog {
    enum class Scope(val label: String) { Body("Head to toe"), Pelvic("Pelvic & genital") }

    /** A part of him findings are filed under. [words]: how it's said, for matching what Sarah or he calls it. */
    data class Region(val key: String, val label: String, val scope: Scope, val words: List<String>)

    val REGIONS = listOf(
        Region("head_face", "Head & face", Scope.Body, listOf("head", "face", "scalp", "hair", "eye", "ear", "nose", "mouth", "lip", "jaw", "beard", "forehead", "cheek")),
        Region("neck", "Neck", Scope.Body, listOf("neck", "throat", "nape")),
        Region("shoulders_back", "Shoulders & back", Scope.Body, listOf("shoulder", "upper back", "lower back", "back", "spine", "scapula", "lumbar")),
        Region("chest", "Chest", Scope.Body, listOf("chest", "pectoral", "nipple", "sternum", "rib")),
        Region("abdomen", "Abdomen", Scope.Body, listOf("abdomen", "abdominal", "belly", "navel", "umbilic", "flank", "waist", "stomach")),
        Region("arms_hands", "Arms & hands", Scope.Body, listOf("arm", "elbow", "forearm", "wrist", "hand", "finger", "thumb", "nail")),
        Region("hips_buttocks", "Hips & buttocks", Scope.Body, listOf("hip", "buttock", "glute", "butt cheek")),
        Region("legs", "Thighs, knees & calves", Scope.Body, listOf("thigh", "knee", "calf", "calves", "shin", "leg")),
        Region("feet", "Ankles, feet & toes", Scope.Body, listOf("ankle", "foot", "feet", "toe", "heel", "arch", "sole", "edema")),
        Region("skin", "Skin (anywhere)", Scope.Body, listOf("skin", "rash", "mole", "scar", "bruise", "lesion", "freckle", "spot", "bump", "tattoo")),
        Region("posture", "Posture & build", Scope.Body, listOf("posture", "build", "habitus", "stance", "alignment", "symmetry")),
        Region("pubic_mound", "Pubic mound & lower abdomen", Scope.Pelvic, listOf("pubic", "mons", "suprapubic", "lower abdomen", "pubic hair")),
        Region("groin", "Groin & inguinal folds", Scope.Pelvic, listOf("groin", "inguinal", "hernia repair", "crease")),
        Region("penile_shaft", "Penis & shaft", Scope.Pelvic, listOf("penis", "penile", "shaft", "frenulum", "raphe", "vein")),
        Region("foreskin", "Foreskin", Scope.Pelvic, listOf("foreskin", "prepuce", "preputial")),
        Region("glans_meatus", "Glans & meatus", Scope.Pelvic, listOf("glans", "corona", "meatus", "urethral opening", "head of the penis")),
        Region("scrotum_testes", "Scrotum & testes", Scope.Pelvic, listOf("scrotum", "scrotal", "rugae", "testes", "testicle", "testis", "epididym", "balls")),
        Region("perineum", "Perineum", Scope.Pelvic, listOf("perineum", "perineal", "taint")),
        Region("anus_perianal", "Anus & perianal skin", Scope.Pelvic, listOf("anus", "anal", "perianal", "hemorrhoid", "sphincter")),
        Region("inner_thighs", "Inner thighs", Scope.Pelvic, listOf("inner thigh"))
    )

    fun region(key: String?) = REGIONS.firstOrNull { it.key == key }

    /**
     * The region a name or a phrase belongs to: an exact key, else the most specific word it mentions ("left inner
     * thigh" is the inner thighs, not the legs). Null when nothing fits. Pure; unit-tested.
     */
    fun regionFor(name: String?): Region? {
        val t = name?.trim()?.lowercase()?.replace('-', ' ')?.replace('_', ' ') ?: return null
        if (t.isEmpty()) return null
        REGIONS.firstOrNull { it.key.replace('_', ' ') == t }?.let { return it }
        // Whole words from their start ("arm" isn't in "warm", "ball" isn't "balloon"), the longest match winning.
        return REGIONS.flatMap { r -> r.words.filter { w -> Regex("(^|[^a-z])" + Regex.escape(w)).containsMatchIn(t) }.map { w -> r to w.length } }
            .maxByOrNull { it.second }?.first
    }

    /** How a finding stands against what was known before. */
    enum class Status(val key: String, val label: String) {
        Baseline("baseline", "Baseline"), Unchanged("unchanged", "Unchanged"), Changed("changed", "Changed"),
        New("new", "New"), Resolved("resolved", "Resolved");
        companion object { fun of(k: String?) = entries.firstOrNull { it.key == k?.trim()?.lowercase() } }
    }

    /** A place on a photo, all 0–1 of the picture's width and height (radius: of the shorter side). */
    data class Pin(val photo: String, val x: Float, val y: Float, val r: Float)

    /**
     * One finding. [label] a few words ("Scrotal rugae, even"); [detail] a sentence or two; [concern] worth watching
     * or getting looked at; [n] its number on the photo; [source] "photo", "chat" or "mark".
     */
    data class Finding(
        val id: String, val t: Long, val region: String, val label: String, val detail: String,
        val status: Status, val concern: Boolean = false, val source: String = "photo", val pin: Pin? = null, val n: Int? = null,
        val removed: Long? = null
    )

    private val _findings = MutableStateFlow<List<Finding>>(emptyList())
    val findings: StateFlow<List<Finding>> = _findings
    private var file: java.io.File? = null
    const val FILE = "anatomy_findings.json"

    @Synchronized
    fun load(c: Context) {
        if (file != null) return
        val f = java.io.File(c.applicationContext.filesDir, FILE)
        file = f
        _findings.value = runCatching { fromJson(JSONArray(f.readText())) }.getOrDefault(emptyList())
    }

    fun live(): List<Finding> = _findings.value.filter { it.removed == null }

    /** The findings circled on one photo, in number order. */
    fun onPhoto(name: String): List<Finding> = live().filter { it.pin?.photo == name }.sortedBy { it.n ?: 99 }

    @Synchronized
    fun add(list: List<Finding>) {
        if (list.isEmpty()) return
        _findings.value = _findings.value + list
        save()
    }

    /** 0.62: findings the home base kept (after a reinstall), added where this phone doesn't have their id. */
    @Synchronized
    fun mergeFromHome(a: JSONArray): Int {
        val have = _findings.value.map { it.id }.toHashSet()
        val add = fromJson(a).filter { it.id !in have }
        if (add.isEmpty()) return 0
        _findings.value = (_findings.value + add).sortedBy { it.t }
        save()
        return add.size
    }

    /** Takes a finding out (it stays in the file, marked). */
    @Synchronized
    fun remove(id: String) {
        _findings.value = _findings.value.map { if (it.id == id) it.copy(removed = System.currentTimeMillis()) else it }
        save()
    }

    @Synchronized
    fun restore(id: String) {
        _findings.value = _findings.value.map { if (it.id == id) it.copy(removed = null) else it }
        save()
    }

    /** Files a finding under another region (he knows better). */
    @Synchronized
    fun move(id: String, region: String) {
        if (region(region) == null) return
        _findings.value = _findings.value.map { if (it.id == id) it.copy(region = region) else it }
        save()
    }

    /** Where one region stands: its first finding (the baseline), its latest, how many, and whether any is a concern. */
    data class Summary(val region: Region, val baseline: Finding?, val latest: Finding?, val count: Int, val concern: Boolean, val photos: List<String>)

    /** Every region of a scope, with what's on file. Pure; unit-tested. */
    fun summaries(all: List<Finding>, scope: Scope): List<Summary> = REGIONS.filter { it.scope == scope }.map { r ->
        val mine = all.filter { it.region == r.key && it.removed == null }.sortedBy { it.t }
        val since = mine.lastOrNull { it.status == Status.Resolved }?.t ?: 0L
        Summary(
            r, mine.firstOrNull { it.status == Status.Baseline } ?: mine.firstOrNull(), mine.lastOrNull(), mine.size,
            mine.any { it.concern && it.t >= since && it.status != Status.Resolved }, mine.mapNotNull { it.pin?.photo }.distinct()
        )
    }

    /**
     * What Sarah needs to compare a new photo or note against: for each region with findings, the baseline and the
     * last few, with dates. Kept short (it's sent with every anatomical photo).
     */
    fun forSarah(now: Long): JSONObject {
        val all = live()
        val zone = java.time.ZoneId.systemDefault()
        val day = java.time.format.DateTimeFormatter.ofPattern("MMM d, yyyy", java.util.Locale.US)
        fun j(f: Finding) = JSONObject().put("when", java.time.Instant.ofEpochMilli(f.t).atZone(zone).format(day)).put("finding", f.label)
            .put("detail", f.detail.take(200)).put("status", f.status.key).apply { if (f.concern) put("concern", true) }
        return JSONObject().apply {
            REGIONS.forEach { r ->
                val mine = all.filter { it.region == r.key }.sortedBy { it.t }
                if (mine.isEmpty()) return@forEach
                val base = mine.filter { it.status == Status.Baseline }.take(4)
                val recent = mine.filter { it !in base }.takeLast(5)
                put(r.key, JSONObject().put("label", r.label).put("baseline", JSONArray(base.map(::j))).put("recent", JSONArray(recent.map(::j))))
            }
            if (length() == 0) put("note", "Nothing on file yet: whatever you find now is his baseline.")
        }
    }

    /** The regions Sarah may file under, for her instructions. */
    fun regionKeys(): String = REGIONS.joinToString(", ") { "${it.key} (${it.label})" }

    /**
     * Findings from her answer about photos: [raw] is her "findings" list, [photos] the file names in the order she saw
     * them (her "photo" is 1-based). Coordinates outside the picture are dropped (the finding is kept, unpinned).
     * Unknown regions are matched by their words, else filed under skin. Pure; unit-tested.
     */
    fun parse(raw: JSONArray?, photos: List<String>, now: Long, source: String = "photo"): List<Finding> {
        if (raw == null) return emptyList()
        var seq = 0
        return (0 until raw.length()).mapNotNull { i ->
            val o = raw.optJSONObject(i) ?: return@mapNotNull null
            val label = o.optString("label").trim().take(60).ifBlank { return@mapNotNull null }
            val region = (region(o.optString("region").trim()) ?: regionFor(o.optString("region")) ?: regionFor(label) ?: region("skin")!!).key
            val photoIdx = o.optInt("photo", if (photos.size == 1) 1 else 0) - 1
            val pin = photos.getOrNull(photoIdx)?.let { name ->
                val x = o.optDouble("x", Double.NaN); val y = o.optDouble("y", Double.NaN); val r = o.optDouble("r", 0.08)
                if (x.isFinite() && y.isFinite() && x in 0.0..1.0 && y in 0.0..1.0) Pin(name, x.toFloat(), y.toFloat(), r.coerceIn(0.03, 0.3).toFloat()) else null
            }
            Finding(
                id = java.lang.Long.toString(now, 36) + "-" + (seq++), t = now, region = region, label = label,
                detail = o.optString("detail").trim().take(400), status = Status.of(o.optString("status")) ?: Status.New,
                concern = o.optBoolean("concern", false), source = source, pin = pin,
                n = if (pin != null) o.optInt("n", 0).takeIf { it > 0 } else null
            )
        }.let { list ->
            // Numbers on a photo run 1, 2, 3 even when hers didn't.
            val byPhoto = list.filter { it.pin != null }.groupBy { it.pin!!.photo }
            list.map { f -> f.pin?.let { p -> f.copy(n = byPhoto[p.photo]!!.indexOf(f) + 1) } ?: f }
        }
    }

    private fun save() {
        val f = file ?: return
        runCatching {
            val tmp = java.io.File(f.parentFile, f.name + ".tmp")
            tmp.writeText(toJson(_findings.value).toString())
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    fun toJson(list: List<Finding>) = JSONArray(list.map { f ->
        JSONObject().put("id", f.id).put("t", f.t).put("region", f.region).put("label", f.label).put("detail", f.detail)
            .put("status", f.status.key).put("concern", f.concern).put("source", f.source).apply {
                f.pin?.let { p -> put("photo", p.photo).put("x", p.x.toDouble()).put("y", p.y.toDouble()).put("r", p.r.toDouble()) }
                f.n?.let { put("n", it) }
                f.removed?.let { put("removed", it) }
            }
    })

    fun fromJson(a: JSONArray): List<Finding> = (0 until a.length()).mapNotNull { i ->
        val o = a.optJSONObject(i) ?: return@mapNotNull null
        val pin = o.optString("photo").takeIf { it.isNotBlank() }?.let { Pin(it, o.optDouble("x").toFloat(), o.optDouble("y").toFloat(), o.optDouble("r", 0.08).toFloat()) }
        Finding(
            o.optString("id"), o.optLong("t"), o.optString("region"), o.optString("label"), o.optString("detail"),
            Status.of(o.optString("status")) ?: Status.New, o.optBoolean("concern"), o.optString("source", "photo"), pin,
            o.optInt("n", 0).takeIf { it > 0 }, o.optLong("removed", 0L).takeIf { it > 0 }
        )
    }

    /** What she's told about findings (photo replies and the NOTEBOOK "finding" entries from chat). */
    val RULES = """Head to toe: you keep a catalog of his body, region by region, so each part of him has a baseline and later looks are compared with it. anatomy_on_file holds what's been found so far. Regions you file under: ${regionKeys()}."""
}
