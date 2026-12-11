package com.pulsepointlabs.sarahmonitor.response

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import com.pulsepointlabs.sarahmonitor.core.ClaudeText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.ByteArrayOutputStream

/**
 * 0.63: where Sarah's circles go. Her first circles were often well off the structure they named. Two things fix
 * most of that, with no service beyond her own:
 *
 *  1. She sees each photo with a faint ruler grid in its own pixels, and answers with a box in those pixels (models
 *     place boxes against visible coordinates far better than they guess fractions).
 *  2. A second, close look: each box is cut out with room around it, enlarged, gridded again, and she tightens the
 *     box on the crop (or says the structure isn't in it, and the first box stays). The crop's box maps back.
 *
 * "Redo circles" runs the same two looks on a photo already on file, for the findings already on it.
 */
object PhotoPlacement {
    /** A photo as sent: the gridded JPEG and the size of the picture its pixels count. */
    class Prepared(val jpeg: ByteArray, val w: Int, val h: Int)

    /** Photos as Sarah sees them for placing circles: longest side [maxPx], each with its ruler grid. */
    suspend fun prepare(c: Context, names: List<String>, maxPx: Int = 1568): List<Prepared> = withContext(Dispatchers.IO) {
        names.mapNotNull { n -> SarahPhotos.thumbnail(SarahPhotos.file(c, n), maxPx)?.let { b -> fit(b, maxPx).let { s -> Prepared(jpeg(gridded(s)), s.width, s.height) } } }
    }

    private fun fit(b: Bitmap, maxPx: Int): Bitmap {
        val k = maxPx.toFloat() / maxOf(b.width, b.height)
        return if (k < 1f) Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true) else b
    }

    private fun jpeg(b: Bitmap): ByteArray = ByteArrayOutputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 88, it); it.toByteArray() }

    /** Grid spacing in pixels for a picture this size: about ten lines across its longer side, on round numbers. Pure; unit-tested. */
    fun step(w: Int, h: Int): Int {
        val raw = maxOf(w, h) / 10.0
        return listOf(10, 20, 25, 40, 50, 80, 100, 125, 150, 160, 200, 250, 300, 400, 500).minByOrNull { kotlin.math.abs(it - raw) } ?: 100
    }

    /** A copy with faint lines every [step] pixels and their pixel numbers along the top and left edges. */
    fun gridded(src: Bitmap): Bitmap {
        val b = src.copy(Bitmap.Config.ARGB_8888, true)
        val cv = Canvas(b)
        val st = step(b.width, b.height)
        val dark = Paint().apply { color = 0x66000000; strokeWidth = 3f }
        val light = Paint().apply { color = 0x88FFFFFF.toInt(); strokeWidth = 1f }
        val size = (minOf(b.width, b.height) / 42f).coerceIn(11f, 22f)
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textSize = size; isFakeBoldText = true }
        val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC000000.toInt(); textSize = size; style = Paint.Style.STROKE; strokeWidth = size / 4f; isFakeBoldText = true }
        var x = st
        while (x < b.width) { cv.drawLine(x.toFloat(), 0f, x.toFloat(), b.height.toFloat(), dark); cv.drawLine(x.toFloat(), 0f, x.toFloat(), b.height.toFloat(), light); x += st }
        var y = st
        while (y < b.height) { cv.drawLine(0f, y.toFloat(), b.width.toFloat(), y.toFloat(), dark); cv.drawLine(0f, y.toFloat(), b.width.toFloat(), y.toFloat(), light); y += st }
        x = st
        while (x < b.width) { cv.drawText("$x", x + 3f, size + 2f, halo); cv.drawText("$x", x + 3f, size + 2f, label); x += st }
        y = st
        while (y < b.height) { cv.drawText("$y", 3f, y - 4f, halo); cv.drawText("$y", 3f, y - 4f, label); y += st }
        return b
    }

    /** What she's told about the grid, for one picture. */
    fun gridNote(i: Int, p: Prepared) = "Picture $i is ${p.w} x ${p.h} pixels, with a faint ruler grid every ${step(p.w, p.h)} pixels (the numbers along the top and left sides are pixel positions)."

    /**
     * The area to cut out for a close look at [box] (x0, y0, x1, y1 in a w x h picture): the box with room around it
     * (about 2.4 times its size, at least 30% of the shorter side), kept inside the picture. Pure; unit-tested.
     */
    fun cropFor(box: DoubleArray, w: Int, h: Int): IntArray {
        val cx = (box[0] + box[2]) / 2; val cy = (box[1] + box[3]) / 2
        val side = maxOf(box[2] - box[0], box[3] - box[1]) * 2.4
        val s = side.coerceAtLeast(minOf(w, h) * 0.30).coerceAtMost(minOf(w, h).toDouble())
        val x0 = (cx - s / 2).coerceIn(0.0, w - s); val y0 = (cy - s / 2).coerceIn(0.0, h - s)
        return intArrayOf(x0.toInt(), y0.toInt(), (x0 + s).toInt().coerceAtMost(w), (y0 + s).toInt().coerceAtMost(h))
    }

    /**
     * A box she drew on an enlarged crop ([cw] x [ch] pixels as she saw it) back in the whole picture's pixels. Null
     * when it's unusable or its center falls outside the crop. Pure; unit-tested.
     */
    fun fromCrop(b: JSONArray?, crop: IntArray, cw: Int, ch: Int): DoubleArray? {
        if (b == null || b.length() != 4) return null
        val v = DoubleArray(4) { b.optDouble(it, Double.NaN) }
        if (v.any { !it.isFinite() }) return null
        val kx = (crop[2] - crop[0]).toDouble() / cw; val ky = (crop[3] - crop[1]).toDouble() / ch
        val x0 = minOf(v[0], v[2]); val x1 = maxOf(v[0], v[2]); val y0 = minOf(v[1], v[3]); val y1 = maxOf(v[1], v[3])
        val mx = (x0 + x1) / 2; val my = (y0 + y1) / 2
        if (mx < 0 || my < 0 || mx > cw || my > ch || x1 - x0 < 2 || y1 - y0 < 2) return null
        return doubleArrayOf(crop[0] + x0.coerceAtLeast(0.0) * kx, crop[1] + y0.coerceAtLeast(0.0) * ky, crop[0] + x1.coerceAtMost(cw.toDouble()) * kx, crop[1] + y1.coerceAtMost(ch.toDouble()) * ky)
    }

    private const val SYSTEM = """You are a careful clinical photographer's assistant placing boxes on photos for a personal health record. You place each box tightly around the exact structure named, using the ruler grid's pixel numbers to read positions. You never guess: if the structure isn't visible, you say so. Reply with JSON only, no code fences."""

    /**
     * The close look: tightens the pins of [findings] (all on photo [name]). Returns them with better pins where she
     * found the structure on the crop; unchanged otherwise. Never throws.
     */
    suspend fun refine(c: Context, name: String, findings: List<AnatomyLog.Finding>, model: String): List<AnatomyLog.Finding> = runCatching {
        val pinned = findings.filter { it.pin?.photo == name }.take(8)
        if (pinned.isEmpty()) return findings
        val full = withContext(Dispatchers.IO) { SarahPhotos.thumbnail(SarahPhotos.file(c, name), 1600)?.let { fit(it, 1600) } } ?: return findings
        val crops = pinned.map { f -> cropFor(AnatomyLog.pinBox(f.pin!!, full.width, full.height), full.width, full.height) }
        val images = withContext(Dispatchers.IO) {
            crops.map { r ->
                val cut = Bitmap.createBitmap(full, r[0], r[1], (r[2] - r[0]).coerceAtLeast(1), (r[3] - r[1]).coerceAtLeast(1))
                val big = Bitmap.createScaledBitmap(cut, 768, (768.0 * cut.height / cut.width).toInt().coerceAtLeast(1), true)
                big to jpeg(gridded(big))
            }
        }
        val text = buildString {
            append("Each picture is an enlarged close-up cut from one photo, with its own ruler grid in its own pixels. For each, find the structure named and give a tight box around it in that close-up's pixels.\n")
            pinned.forEachIndexed { i, f -> append("Close-up ${i + 1} (${images[i].first.width} x ${images[i].first.height}): ${f.label}. ${f.detail}\n") }
            append("""Answer: {"boxes": [{"i": close-up number, "box": [x0, y0, x1, y1] or null if that structure is not in the close-up}]}""")
        }
        val out = ClaudeText.askWithImages(SYSTEM, text, images.map { it.second }, model, maxTokens = 900L, timeoutSec = 120L) ?: return findings
        val boxes = SarahChat.parseAnyJson(out)?.optJSONArray("boxes") ?: return findings
        val better = HashMap<String, AnatomyLog.Pin>()
        for (k in 0 until boxes.length()) {
            val o = boxes.optJSONObject(k) ?: continue
            val i = o.optInt("i", 0) - 1
            val f = pinned.getOrNull(i) ?: continue
            val img = images[i].first
            val box = fromCrop(o.optJSONArray("box"), crops[i], img.width, img.height) ?: continue
            AnatomyLog.boxPin(name, JSONArray(box.toList()), full.width to full.height)?.let { better[f.id] = it }
        }
        findings.map { f -> better[f.id]?.let { f.copy(pin = it) } ?: f }
    }.getOrDefault(findings)

    /**
     * "Redo circles": finds every finding on photo [name] afresh (first look on the whole gridded photo, then the
     * close look) and saves the new places. Returns how many moved, or null with [problem] set.
     */
    var problem: String? = null
        private set

    suspend fun redo(c: Context, name: String, model: String): Int? {
        val on = AnatomyLog.onPhoto(name)
        if (on.isEmpty()) { problem = "nothing circled on this photo"; return null }
        val p = prepare(c, listOf(name)).firstOrNull() ?: run { problem = "the photo couldn't be opened"; return null }
        val text = buildString {
            append(gridNote(1, p)).append("\nFind each of these structures on the photo and give a tight box around each in its pixels.\n")
            on.forEachIndexed { i, f -> append("${i + 1}. ${f.label}. ${f.detail}\n") }
            append("""Answer: {"boxes": [{"i": number from the list, "box": [x0, y0, x1, y1] or null if it isn't visible}]}""")
        }
        val out = ClaudeText.askWithImages(SYSTEM, text, listOf(p.jpeg), model, maxTokens = 900L, timeoutSec = 120L)
            ?: run { problem = ClaudeText.lastProblem ?: "no answer"; return null }
        val boxes = SarahChat.parseAnyJson(out)?.optJSONArray("boxes") ?: run { problem = "her answer couldn't be read"; return null }
        val first = on.map { f ->
            val o = (0 until boxes.length()).mapNotNull { boxes.optJSONObject(it) }.firstOrNull { it.optInt("i") - 1 == on.indexOf(f) }
            AnatomyLog.boxPin(name, o?.optJSONArray("box"), p.w to p.h)?.let { f.copy(pin = it.copy(photo = name)) } ?: f
        }
        val done = refine(c, name, first, model)
        var moved = 0
        done.forEach { f -> val was = on.first { it.id == f.id }.pin; if (f.pin != was) { moved++; AnatomyLog.edit(f.id) { it.copy(pin = f.pin) } } }
        problem = null
        return moved
    }

    /** JPEG bytes of a photo as Sarah sees it for a write-up (no grid), longest side [maxPx]. */
    suspend fun plain(c: Context, name: String, maxPx: Int = 1568): ByteArray? = withContext(Dispatchers.IO) {
        SarahPhotos.thumbnail(SarahPhotos.file(c, name), maxPx)?.let { jpeg(fit(it, maxPx)) }
    }

    /** The finding's spot cut out with room around it, for a close-up in the write-up. */
    suspend fun closeUp(c: Context, f: AnatomyLog.Finding): ByteArray? = withContext(Dispatchers.IO) {
        val p = f.pin ?: return@withContext null
        val full = SarahPhotos.thumbnail(SarahPhotos.file(c, p.photo), 1600)?.let { fit(it, 1600) } ?: return@withContext null
        val r = cropFor(AnatomyLog.pinBox(p, full.width, full.height), full.width, full.height)
        val cut = Bitmap.createBitmap(full, r[0], r[1], (r[2] - r[0]).coerceAtLeast(1), (r[3] - r[1]).coerceAtLeast(1))
        jpeg(Bitmap.createScaledBitmap(cut, 900, (900.0 * cut.height / cut.width).toInt().coerceAtLeast(1), true))
    }

    /** Sizes of the pictures as prepared, for reading her boxes. */
    fun sizes(list: List<Prepared>) = list.map { it.w to it.h }
}
