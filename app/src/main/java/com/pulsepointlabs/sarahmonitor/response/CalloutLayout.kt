package com.pulsepointlabs.sarahmonitor.response

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 0.63: where the callout bubbles go in Head to toe's full-screen focus view. Each circled finding gets a bubble with
 * an arrow to its ring; a bubble must not sit on any ring (that's the anatomy that matters) or on another bubble,
 * prefers the dark margin around the photo over the photo itself, and stays close to its ring. Greedy: the most
 * crowded rings choose first, from spots all around their ring and in the margins. Pure; unit-tested.
 */
object CalloutLayout {
    data class Ring(val x: Float, val y: Float, val rx: Float, val ry: Float)
    data class Box(val l: Float, val t: Float, val r: Float, val b: Float) {
        val w get() = r - l
        val h get() = b - t
        val cx get() = (l + r) / 2
        val cy get() = (t + b) / 2
        fun overlap(o: Box): Float = max(0f, min(r, o.r) - max(l, o.l)) * max(0f, min(b, o.b) - max(t, o.t))
    }

    /**
     * Top-left corners for bubbles of [sizes] (one per ring) in a [w] x [h] view where the photo fills [image].
     * [gap]: the clear space kept around rings and between bubbles.
     */
    fun layout(w: Float, h: Float, rings: List<Ring>, sizes: List<Pair<Float, Float>>, image: Box, gap: Float): List<Pair<Float, Float>> {
        val keepOut = rings.map { Box(it.x - it.rx - gap, it.y - it.ry - gap, it.x + it.rx + gap, it.y + it.ry + gap) }
        val placed = arrayOfNulls<Box>(rings.size)
        // Rings with the most neighbors close by choose first (they have the fewest good spots).
        val order = rings.indices.sortedByDescending { i -> rings.indices.count { j -> j != i && hypot(rings[i].x - rings[j].x, rings[i].y - rings[j].y) < 3 * max(rings[i].rx, rings[i].ry) + sizes[i].first } }
        val diag = hypot(w, h)
        for (i in order) {
            val ring = rings[i]
            val (bw, bh) = sizes[i]
            val cands = ArrayList<Box>()
            fun add(l: Float, t: Float) {
                val cl = l.coerceIn(gap, max(gap, w - bw - gap)); val ct = t.coerceIn(gap, max(gap, h - bh - gap))
                cands += Box(cl, ct, cl + bw, ct + bh)
            }
            val reach = max(ring.rx, ring.ry)
            for (k in 0 until 16) {
                val a = Math.toRadians(k * 22.5).toFloat()
                for (d in floatArrayOf(1.3f, 2.2f, 3.4f)) {
                    val cx = ring.x + cos(a) * (ring.rx + gap + d * reach * 0.5f + bw / 2)
                    val cy = ring.y + sin(a) * (ring.ry + gap + d * reach * 0.5f + bh / 2)
                    add(cx - bw / 2, cy - bh / 2)
                }
            }
            // The margins beside, above and below the photo, level with the ring.
            add(gap, ring.y - bh / 2); add(w - bw - gap, ring.y - bh / 2)
            add(ring.x - bw / 2, gap); add(ring.x - bw / 2, h - bh - gap)
            add(image.l - bw - gap, ring.y - bh / 2); add(image.r + gap, ring.y - bh / 2)
            var best: Box? = null; var bestScore = Float.MAX_VALUE
            for (c in cands) {
                val area = c.w * c.h
                var score = 0f
                keepOut.forEach { k -> score += 1000f * c.overlap(k) / area }
                placed.forEach { p -> if (p != null) score += 1000f * c.overlap(Box(p.l - gap, p.t - gap, p.r + gap, p.b + gap)) / area }
                score += 30f * c.overlap(image) / area
                val lead = hypot(c.cx - ring.x, c.cy - ring.y)
                score += 25f * lead / diag
                // An arrow that crosses another ring hides it.
                rings.forEachIndexed { j, o -> if (j != i && crosses(ring.x, ring.y, c.cx, c.cy, o)) score += 120f }
                if (score < bestScore) { bestScore = score; best = c }
            }
            placed[i] = best
        }
        return placed.map { it!!.l to it.t }
    }

    /** Whether the segment from (x0, y0) to (x1, y1) passes through ring [o]. */
    fun crosses(x0: Float, y0: Float, x1: Float, y1: Float, o: Ring): Boolean {
        val n = 24
        for (s in 1 until n) {
            val f = s.toFloat() / n
            val x = x0 + (x1 - x0) * f; val y = y0 + (y1 - y0) * f
            val dx = (x - o.x) / o.rx; val dy = (y - o.y) / o.ry
            if (dx * dx + dy * dy < 1f) return true
        }
        return false
    }

    /** Where an arrow from a bubble centered at (bx, by) meets ring [r]'s edge. */
    fun edgePoint(r: Ring, bx: Float, by: Float): Pair<Float, Float> {
        val dx = bx - r.x; val dy = by - r.y
        if (abs(dx) < 0.01f && abs(dy) < 0.01f) return r.x to r.y - r.ry
        val t = 1f / kotlin.math.sqrt((dx / r.rx) * (dx / r.rx) + (dy / r.ry) * (dy / r.ry))
        return (r.x + dx * t) to (r.y + dy * t)
    }

    /** Where the arrow leaves the bubble [b] heading for (x, y): the point on its edge facing the ring. */
    fun bubbleEdge(b: Box, x: Float, y: Float): Pair<Float, Float> = x.coerceIn(b.l, b.r) to y.coerceIn(b.t, b.b)
}
