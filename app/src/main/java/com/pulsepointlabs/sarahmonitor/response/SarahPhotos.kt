package com.pulsepointlabs.sarahmonitor.response

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.pulsepointlabs.sarahmonitor.core.MonitorHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/**
 * Photos Ben sends Sarah (0.44.5; several at a time since 0.47.0): general ones or anatomical ones, from the camera or
 * the gallery, in any session or none. Each is kept on the phone and, since 0.62, copied to the home base (a reinstall
 * gets them back from there), and shown in their chat; when a session is recording it's marked there too. [SarahThread] sends them.
 */
object SarahPhotos {
    enum class Kind(val label: String, val key: String) { General("General", "general"), Anatomical("Anatomical", "anatomical") }

    fun dir(c: Context) = File(c.applicationContext.filesDir, "sarah_photos").apply { mkdirs() }

    /** A kept photo by its file name (as saved in the conversation). */
    fun file(c: Context, name: String) = File(dir(c), name)

    /**
     * Copies a picked or captured photo into app storage (longest side 1600 px, JPEG, upright). 0.63: the date it was
     * taken (from the photo's own EXIF, when it has one) and a fingerprint for spotting the same picture twice are
     * kept in [PhotoInfo].
     */
    suspend fun import(c: Context, uri: Uri): File? = withContext(Dispatchers.IO) {
        val bytes = runCatching { c.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull() ?: return@withContext null
        val bmp = decode(bytes, 1600) ?: return@withContext null
        val f = File(dir(c), "${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}.jpg")
        runCatching { f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) } }.getOrNull() ?: return@withContext null
        val exif = runCatching { android.media.ExifInterface(bytes.inputStream()) }.getOrNull()
        val taken = exif?.let {
            PhotoInfo.exifMillis(
                it.getAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL) ?: it.getAttribute(android.media.ExifInterface.TAG_DATETIME),
                it.getAttribute(android.media.ExifInterface.TAG_OFFSET_TIME_ORIGINAL), java.time.ZoneId.systemDefault()
            )
        }
        // 0.67: the original file's fingerprint too, so the very same photo picked again is caught exactly.
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        PhotoInfo.put(f.name, taken, if (taken != null) "photo" else null, PhotoInfo.dhash(bmp), sha)
        f
    }

    /** A smaller copy for display. */
    fun thumbnail(f: File, maxPx: Int): Bitmap? {
        if (!f.exists()) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, opts)
        var sample = 1
        while (maxOf(opts.outWidth, opts.outHeight) / (sample * 2) >= maxPx) sample *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun decode(bytes: ByteArray, maxPx: Int): Bitmap? = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        var sample = 1
        while (maxOf(opts.outWidth, opts.outHeight) / (sample * 2) >= maxPx) sample *= 2
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val scale = maxPx.toFloat() / maxOf(raw.width, raw.height)
        val sized = if (scale < 1f) Bitmap.createScaledBitmap(raw, (raw.width * scale).toInt(), (raw.height * scale).toInt(), true) else raw
        // Camera photos come rotated per their EXIF tag.
        val exif = runCatching { android.media.ExifInterface(bytes.inputStream()) }.getOrNull()
        val (deg, mirror) = exifTurn(exif?.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1) ?: 1)
        if (deg == 0f && !mirror) sized else Bitmap.createBitmap(sized, 0, 0, sized.width, sized.height,
            android.graphics.Matrix().apply { postRotate(deg); if (mirror) postScale(-1f, 1f) }, true)
    }.getOrNull()

    /**
     * 0.71.1 (audit finding 8): every EXIF orientation, mirrored ones too (2, 4, 5, 7 were left as they came, so a
     * mirrored selfie was filed flipped and its left and right swapped). Rotation, then a horizontal flip. Pure; unit-tested.
     */
    fun exifTurn(orientation: Int): Pair<Float, Boolean> = when (orientation) {
        2 -> 0f to true; 3 -> 180f to false; 4 -> 180f to true; 5 -> 90f to true
        6 -> 90f to false; 7 -> 270f to true; 8 -> 270f to false; else -> 0f to false
    }
}

/**
 * 0.63: what's known about each kept photo besides the picture: when it was taken ([taken], from its EXIF or set by
 * hand, so an older photo lands at its real place in the timeline and can be an earlier baseline) and a small
 * fingerprint ([hash]) that spots the same picture sent twice. Kept as photo_info.json and copied to the home base
 * with the other records.
 */
object PhotoInfo {
    data class Info(val name: String, val taken: Long? = null, val src: String? = null, val hash: Long? = null, val sha: String? = null,
        /** 0.69: true = sent from Head to toe (anatomy); false = he took it out of Head to toe; null = from before 0.69. */
        val atlas: Boolean? = null,
        /** 0.79.1: when Sarah last went over it for Head to toe (null = never), so one with nothing to file reads as reviewed. */
        val reviewed: Long? = null)

    const val FILE = "photo_info.json"
    private val _all = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Info>>(emptyMap())
    val all: kotlinx.coroutines.flow.StateFlow<Map<String, Info>> = _all
    private var file: File? = null

    @Synchronized
    fun load(c: Context) {
        if (file != null) return
        val f = File(c.applicationContext.filesDir, FILE)
        file = f
        _all.value = runCatching { fromJson(org.json.JSONArray(f.readText())) }.getOrDefault(emptyMap())
    }

    /** When a photo was taken, if known (null: it's dated by when it was sent). */
    fun taken(name: String): Long? = _all.value[name]?.taken

    @Synchronized
    fun put(name: String, taken: Long?, src: String?, hash: Long?, sha: String? = null) {
        val old = _all.value[name]
        _all.value = _all.value + (name to Info(name, taken ?: old?.taken, src ?: old?.src, hash ?: old?.hash, sha ?: old?.sha, old?.atlas, old?.reviewed))
        save()
    }

    /** 0.69: these photos were sent from Head to toe ([on]), or he took them out of it. */
    @Synchronized
    fun setAtlas(names: Collection<String>, on: Boolean) {
        if (names.isEmpty()) return
        _all.value = _all.value + names.associateWith { n -> (_all.value[n] ?: Info(n)).copy(atlas = on) }
        save()
    }

    /** 0.79.1: Sarah went over these for Head to toe at [at] (filed findings or found nothing worth filing). */
    @Synchronized
    fun markReviewed(names: Collection<String>, at: Long = System.currentTimeMillis()) {
        if (names.isEmpty()) return
        _all.value = _all.value + names.associateWith { n -> (_all.value[n] ?: Info(n)).copy(reviewed = at) }
        save()
    }

    /**
     * 0.67: the kept photo [name] is an exact copy of (the same file picked again), else null. The earliest copy wins,
     * so it's the one that stays.
     */
    fun duplicateOf(name: String): String? {
        val me = _all.value[name] ?: return null
        return _all.value.values.filter { it.name != name && it.name < name && exactCopy(me, it) }.minByOrNull { it.name }?.name
    }

    /**
     * The same photo, not just a similar one: the same original file (byte for byte), or the same moment on the camera's
     * own clock with the same picture. Two shots of a series a second apart are different photos and both stay.
     * Pure; unit-tested.
     */
    fun exactCopy(a: Info, b: Info): Boolean {
        if (a.sha != null && a.sha == b.sha) return true
        return a.src == "photo" && b.src == "photo" && a.taken != null && a.taken == b.taken &&
            a.hash != null && b.hash != null && same(a.hash, b.hash)
    }

    /** Groups of exact copies among [names], each group the earliest first. Pure; unit-tested. */
    fun copies(names: List<String>, info: Map<String, Info>): List<List<String>> {
        val groups = mutableListOf<MutableList<String>>()
        for (n in names.sorted()) {
            val i = info[n]
            val g = if (i == null) null else groups.firstOrNull { gr -> info[gr.first()]?.let { exactCopy(i, it) } == true }
            if (g != null) g += n else groups += mutableListOf(n)
        }
        return groups
    }

    /** Fingerprints for kept photos that don't have one yet (from before 0.63). */
    fun backfill(c: Context) {
        val names = SarahPhotos.dir(c).list()?.filter { it.endsWith(".jpg") && _all.value[it]?.hash == null }.orEmpty()
        names.forEach { n -> SarahPhotos.thumbnail(SarahPhotos.file(c, n), 256)?.let { b -> put(n, null, null, dhash(b)) } }
    }

    /** He set the date himself. */
    @Synchronized
    fun setTaken(name: String, taken: Long) {
        val old = _all.value[name] ?: Info(name)
        _all.value = _all.value + (name to old.copy(taken = taken, src = "you"))
        save()
    }

    @Synchronized
    fun forget(name: String) { if (_all.value.containsKey(name)) { _all.value = _all.value - name; save() } }

    /** A kept photo [name] looks just like (the same picture sent before), else null. */
    fun lookalike(name: String): String? {
        val h = _all.value[name]?.hash ?: return null
        return _all.value.values.filter { it.name != name && it.hash != null && same(h, it.hash) }.minByOrNull { it.name }?.name
    }

    /**
     * Two fingerprints of the same picture (a resave or a slightly different crop still matches). A nearly blank
     * fingerprint (a flat, featureless picture) has too little in it to compare, so it never matches. Pure; unit-tested.
     */
    fun same(a: Long, b: Long) = detailed(a) && detailed(b) && java.lang.Long.bitCount(a xor b) <= 6

    private fun detailed(h: Long) = java.lang.Long.bitCount(h) in 8..56

    /** 0.62-style merge: what the home base kept, added where this phone doesn't have it. */
    @Synchronized
    fun mergeFromHome(a: org.json.JSONArray): Int {
        val add = fromJson(a).filterKeys { it !in _all.value }
        if (add.isEmpty()) return 0
        _all.value = _all.value + add
        save()
        return add.size
    }

    /**
     * EXIF "2025:11:23 14:05:09" (and its offset, "-05:00", when the camera wrote one) as epoch millis; null when it
     * can't be read or is clearly wrong (before 2000 or in the future). Pure; unit-tested.
     */
    fun exifMillis(dt: String?, offset: String?, zone: java.time.ZoneId, now: Long = System.currentTimeMillis()): Long? = runCatching {
        val d = dt?.trim()?.takeIf { it.length >= 19 } ?: return null
        val local = java.time.LocalDateTime.parse(d.take(19), java.time.format.DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss"))
        val ms = (offset?.trim()?.takeIf { Regex("[+-]\\d{2}:\\d{2}").matches(it) }?.let { local.atOffset(java.time.ZoneOffset.of(it)).toInstant() }
            ?: local.atZone(zone).toInstant()).toEpochMilli()
        ms.takeIf { it in 946_684_800_000L..(now + 86_400_000L) }
    }.getOrNull()

    /**
     * A date picked on the calendar ([pickedUtc]: that day's midnight UTC, as the picker gives it) at the same time of
     * day [old] had (noon when there's no old time). Pure; unit-tested.
     */
    fun onDay(old: Long?, pickedUtc: Long, zone: java.time.ZoneId): Long {
        val day = java.time.Instant.ofEpochMilli(pickedUtc).atZone(java.time.ZoneOffset.UTC).toLocalDate()
        val time = old?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalTime() } ?: java.time.LocalTime.NOON
        return day.atTime(time).atZone(zone).toInstant().toEpochMilli()
    }

    /** A 64-bit difference hash of a picture: 9 x 8 gray, each bit "brighter than its right neighbor". */
    fun dhash(b: Bitmap): Long {
        val s = Bitmap.createScaledBitmap(b, 9, 8, true)
        val gray = IntArray(72) { i -> s.getPixel(i % 9, i / 9).let { p -> ((p shr 16 and 255) * 299 + (p shr 8 and 255) * 587 + (p and 255) * 114) / 1000 } }
        return dhashOf(gray)
    }

    /** The hash from 9 x 8 gray values, row by row. Pure; unit-tested. */
    fun dhashOf(gray: IntArray): Long {
        var h = 0L
        for (y in 0 until 8) for (x in 0 until 8) { h = h shl 1; if (gray[y * 9 + x] > gray[y * 9 + x + 1]) h = h or 1L }
        return h
    }

    private fun save() {
        val f = file ?: return
        runCatching {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(toJson(_all.value.values).toString())
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    fun toJson(list: Collection<Info>) = org.json.JSONArray(list.sortedBy { it.name }.map { i ->
        org.json.JSONObject().put("id", i.name).apply { i.taken?.let { put("t", it) }; i.src?.let { put("src", it) }; i.hash?.let { put("h", java.lang.Long.toHexString(it)) }; i.sha?.let { put("sha", it) }; i.atlas?.let { put("atlas", it) }; i.reviewed?.let { put("rev", it) } }
    })

    fun fromJson(a: org.json.JSONArray): Map<String, Info> = (0 until a.length()).mapNotNull { i ->
        val o = a.optJSONObject(i) ?: return@mapNotNull null
        val n = o.optString("id").ifBlank { return@mapNotNull null }
        n to Info(n, o.optLong("t", 0L).takeIf { it > 0 }, o.optString("src").ifBlank { null },
            o.optString("h").takeIf { it.isNotBlank() }?.let { runCatching { java.lang.Long.parseUnsignedLong(it, 16) }.getOrNull() },
            o.optString("sha").ifBlank { null },
            if (o.has("atlas")) o.optBoolean("atlas") else null,
            o.optLong("rev", 0L).takeIf { it > 0 })
    }.toMap()
}
