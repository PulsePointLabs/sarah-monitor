package com.pulsepointlabs.sarahmonitor.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Blood pressure belongs to the session it was taken in: only readings since [sessionStartMs] count, and none when
 * nothing is recording (an old reading on the live card reads like a current one). Pure; unit-tested.
 */
fun List<BpEntry>.duringSession(sessionStartMs: Long?): List<BpEntry> =
    if (sessionStartMs == null) emptyList() else filter { it.timestampMs >= sessionStartMs }

data class BpEntry(
    val timestampMs: Long,
    val systolic: Int,
    val diastolic: Int,
    val pulse: Int?,
    val irregular: Boolean?,
    val source: String,
    /** Cuff site: arm, wrist, thigh, calf (null = not recorded). */
    val site: String? = null,
    /** Body position: supine, semi_fowler, lithotomy, sitting, standing; older readings may say reclined (null = not recorded). */
    val posture: String? = null
) {
    val meanArterial: Double get() = diastolic + (systolic - diastolic) / 3.0
    /** "Arm · sitting", or null when neither is known. */
    val positionLabel: String? get() = listOfNotNull(site?.let { BpPosition.siteLabel(it) }, posture?.let { BpPosition.postureLabel(it) }).joinToString(" · ").ifBlank { null }
}

/** Cuff site and body position for BP readings, plus the defaults applied to new cuff readings. */
object BpPosition {
    val sites = listOf("arm" to "Upper arm", "wrist" to "Wrist", "thigh" to "Thigh", "calf" to "Calf / ankle")
    /** The positions offered, most used first (exam table: supine, semi-Fowler's, lithotomy). */
    val postures = listOf("supine" to "Supine", "semi_fowler" to "Semi-Fowler's", "lithotomy" to "Lithotomy", "sitting" to "Sitting", "standing" to "Standing")
    private val older = listOf("reclined" to "Reclined")
    fun siteLabel(id: String) = sites.firstOrNull { it.first == id }?.second ?: id
    fun postureLabel(id: String) = (postures + older).firstOrNull { it.first == id }?.second ?: id

    /** Positions that fit a body exploration or sexual session (on the exam table). */
    private val onTheTable = setOf("supine", "semi_fowler", "lithotomy")

    /**
     * A body exploration or sexual session starts on the exam table: if the position for new readings is still
     * sitting or standing from before, it becomes semi-Fowler's. One picked during the session stays.
     */
    fun forSession(sexual: Boolean) {
        if (sexual && defaultPosture.value !in onTheTable) setPosture("semi_fowler")
    }

    /**
     * The position to record for a cuff reading, from what the chest strap saw (0.50): lying → supine (or lithotomy if
     * that's what he picked; the strap can't see his legs), trunk 30–65° back → semi-Fowler's (or lithotomy), upright →
     * sitting (or standing if picked; the strap can't tell those apart). No strap reading: [chosen]. Pure; unit-tested.
     */
    fun fromStrap(strap: Posture?, chosen: String): String = when {
        strap == null -> chosen
        strap.lying -> if (chosen == "supine" || chosen == "lithotomy") chosen else "supine"
        strap == Posture.Reclined -> if (chosen == "lithotomy") chosen else "semi_fowler"
        else -> if (chosen == "standing") chosen else "sitting"
    }

    /** Position for new readings; kept until changed. */
    fun setPosture(posture: String) {
        defaultPosture.value = posture
        prefs?.edit()?.putString("posture", posture)?.apply()
    }

    val defaultSite = MutableStateFlow("arm")
    val defaultPosture = MutableStateFlow("sitting")
    private var prefs: android.content.SharedPreferences? = null

    @Synchronized
    fun load(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("sarahmonitor_bp_position", Context.MODE_PRIVATE)
        prefs = p
        defaultSite.value = p.getString("site", "arm") ?: "arm"
        defaultPosture.value = p.getString("posture", "sitting") ?: "sitting"
    }

    fun setDefaults(site: String, posture: String) {
        defaultSite.value = site; defaultPosture.value = posture
        prefs?.edit()?.putString("site", site)?.putString("posture", posture)?.apply()
    }
}

data class GlucoseEntry(
    val timestampMs: Long,
    val mgDl: Double,
    val source: String,
    val note: String = ""
)

/** Small JSON-file store: readings survive restarts and every change is published at once. */
abstract class JsonListStore<T>(context: Context, fileName: String) {
    private val file = File(context.filesDir, fileName)
    private val _items = MutableStateFlow<List<T>>(emptyList())
    val items: StateFlow<List<T>> = _items

    init {
        _items.value = runCatching {
            if (!file.exists()) emptyList() else {
                val array = JSONArray(file.readText())
                (0 until array.length()).mapNotNull { runCatching { fromJson(array.getJSONObject(it)) }.getOrNull() }
            }
        }.getOrDefault(emptyList()).sortedBy(::timestampOf)
        // 0.76.4: readings stored before an update get worked out too.
        val done = runCatching { complete(_items.value) }.getOrDefault(_items.value)
        if (done != _items.value) { _items.value = done; save(done) }
    }

    /** 0.76.4: what can be worked out for stored readings from the others (body: the scale's own math). */
    protected open fun complete(items: List<T>): List<T> = items

    protected abstract fun toJson(item: T): JSONObject
    protected abstract fun fromJson(json: JSONObject): T
    protected abstract fun timestampOf(item: T): Long
    protected abstract fun sameReading(a: T, b: T): Boolean

    /** 0.76.2: a stored reading given what a second copy of it knows (body: the scale's full measurements). */
    protected open fun fill(old: T, new: T): T = old

    /**
     * 0.76.2: fills in what stored readings are missing from copies of the same readings; adds nothing new (so a
     * reading he deleted on the phone doesn't come back from the home base). Returns how many changed.
     */
    @Synchronized
    fun fillFrom(incoming: List<T>): Int {
        var changed = 0
        val next = _items.value.map { old ->
            val match = incoming.firstOrNull { sameReading(old, it) } ?: return@map old
            fill(old, match).also { if (it != old) changed++ }
        }
        val done = runCatching { complete(next) }.getOrDefault(next)
        if (changed > 0 || done != next) { _items.value = done; save(done) }
        return changed
    }
    fun fillFromJson(a: JSONArray): Int = fillFrom((0 until a.length()).mapNotNull { runCatching { fromJson(a.getJSONObject(it)) }.getOrNull() })

    /** Adds readings that are not already stored; returns how many were new. */
    @Synchronized
    fun addAll(newItems: List<T>): Int {
        fillFrom(newItems)
        val current = _items.value
        val fresh = newItems.filter { candidate -> current.none { sameReading(it, candidate) } }
            .distinctBy { timestampOf(it) }
        if (fresh.isEmpty()) return 0
        val sorted = (current + fresh).sortedBy(::timestampOf).takeLast(MAX_ITEMS)
        val next = runCatching { complete(sorted) }.getOrDefault(sorted)
        _items.value = next
        save(next)
        return fresh.size
    }

    /** 0.62: readings the home base kept (after a reinstall), added where they're missing. */
    fun mergeJson(a: JSONArray): Int = addAll((0 until a.length()).mapNotNull { runCatching { fromJson(a.getJSONObject(it)) }.getOrNull() })

    @Synchronized
    fun remove(item: T) {
        val next = _items.value.filterNot { sameReading(it, item) }
        _items.value = next
        save(next)
    }

    private fun save(items: List<T>) {
        runCatching {
            val array = JSONArray()
            items.forEach { array.put(toJson(it)) }
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(array.toString())
            tmp.renameTo(file)
        }
    }

    companion object {
        private const val MAX_ITEMS = 5_000
    }
}

class BpStore(context: Context) : JsonListStore<BpEntry>(context, "bp_readings.json") {
    override fun toJson(item: BpEntry) = JSONObject()
        .put("t", item.timestampMs).put("sys", item.systolic).put("dia", item.diastolic)
        .put("pulse", item.pulse ?: JSONObject.NULL).put("irregular", item.irregular ?: JSONObject.NULL).put("source", item.source)
        .put("site", item.site ?: JSONObject.NULL).put("posture", item.posture ?: JSONObject.NULL)

    override fun fromJson(json: JSONObject) = BpEntry(
        timestampMs = json.getLong("t"),
        systolic = json.getInt("sys"),
        diastolic = json.getInt("dia"),
        pulse = if (json.isNull("pulse")) null else json.getInt("pulse"),
        irregular = if (json.isNull("irregular")) null else json.getBoolean("irregular"),
        source = json.optString("source", ""),
        site = if (json.isNull("site")) null else json.optString("site").ifBlank { null },
        posture = if (json.isNull("posture")) null else json.optString("posture").ifBlank { null }
    )

    override fun timestampOf(item: BpEntry) = item.timestampMs

    /** Sets where the cuff was and how you were positioned for one reading. */
    fun setPosition(entry: BpEntry, site: String?, posture: String?) {
        remove(entry)
        addAll(listOf(entry.copy(site = site, posture = posture)))
    }

    // The cuff re-sends stored readings; treat the same values within a minute as the same reading.
    override fun sameReading(a: BpEntry, b: BpEntry) =
        a.systolic == b.systolic && a.diastolic == b.diastolic && kotlin.math.abs(a.timestampMs - b.timestampMs) < 60_000L
}

class GlucoseStore(context: Context) : JsonListStore<GlucoseEntry>(context, "glucose_readings.json") {
    override fun toJson(item: GlucoseEntry) = JSONObject()
        .put("t", item.timestampMs).put("mgdl", item.mgDl).put("source", item.source).put("note", item.note)

    override fun fromJson(json: JSONObject) = GlucoseEntry(
        timestampMs = json.getLong("t"),
        mgDl = json.getDouble("mgdl"),
        source = json.optString("source", ""),
        note = json.optString("note", "")
    )

    override fun timestampOf(item: GlucoseEntry) = item.timestampMs

    override fun sameReading(a: GlucoseEntry, b: GlucoseEntry) =
        kotlin.math.abs(a.mgDl - b.mgDl) < 0.05 && kotlin.math.abs(a.timestampMs - b.timestampMs) < 60_000L
}
