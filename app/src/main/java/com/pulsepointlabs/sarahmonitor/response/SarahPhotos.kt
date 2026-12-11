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

    /** Copies a picked or captured photo into app storage (longest side 1600 px, JPEG, upright). */
    suspend fun import(c: Context, uri: Uri): File? = withContext(Dispatchers.IO) {
        val bmp = decode(c, uri, 1600) ?: return@withContext null
        val f = File(dir(c), "${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}.jpg")
        runCatching { f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) } }.getOrNull() ?: return@withContext null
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

    private fun decode(c: Context, uri: Uri, maxPx: Int): Bitmap? = runCatching {
        val bytes = c.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        var sample = 1
        while (maxOf(opts.outWidth, opts.outHeight) / (sample * 2) >= maxPx) sample *= 2
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val scale = maxPx.toFloat() / maxOf(raw.width, raw.height)
        val sized = if (scale < 1f) Bitmap.createScaledBitmap(raw, (raw.width * scale).toInt(), (raw.height * scale).toInt(), true) else raw
        // Camera photos come rotated per their EXIF tag.
        val exif = runCatching { android.media.ExifInterface(bytes.inputStream()) }.getOrNull()
        val deg = when (exif?.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) { 6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f }
        if (deg == 0f) sized else Bitmap.createBitmap(sized, 0, 0, sized.width, sized.height, android.graphics.Matrix().apply { postRotate(deg) }, true)
    }.getOrNull()
}
