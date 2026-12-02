package com.pulsepointlabs.sarahmonitor.ui

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The wide-screen board (DeX, tablets) as tiles, like a tiling window manager: the board is split into a row or a
 * column of pieces, each piece is a card or is split again. Shares, not positions, so the cards always cover the
 * whole board exactly: no gaps, nothing below the screen, nothing overlapping, whatever is moved or resized.
 * A card whose sensor isn't in use stays in the tree but isn't shown; its neighbors share its space until it's back.
 */
sealed class Tile {
    data class Card(val type: CardType) : Tile()
    /** [across]: pieces side by side (a row); otherwise stacked (a column). [sizes]: each piece's share. */
    data class Split(val across: Boolean, val kids: List<Tile>, val sizes: List<Float>) : Tile()
}

enum class Side { Left, Right, Top, Bottom, Center }

/** A rectangle in board pixels. */
data class Area(val l: Float, val t: Float, val r: Float, val b: Float) {
    val w: Float get() = r - l
    val h: Float get() = b - t
    fun contains(x: Float, y: Float) = x >= l && x < r && y >= t && y < b
    fun grow(d: Float) = Area(l - d, t - d, r + d, b + d)
}

/** The line between two neighboring pieces of the split at [path]: [a] and [b] are their indices there. */
data class Divider(val path: List<Int>, val a: Int, val b: Int, val across: Boolean, val area: Area)

/** Where a dragged card goes: beside [target] on [side] (into its middle swaps them); a null target is the board's edge. */
data class DropZone(val target: CardType?, val side: Side)

object BoardTree {
    /** Card minimums ([CardType.minW] / [CardType.minH]) are in 24ths of the board's width and 16ths of its height. */
    const val COLS = 24
    const val ROWS = 16

    fun types(t: Tile?): List<CardType> = when (t) {
        null -> emptyList()
        is Tile.Card -> listOf(t.type)
        is Tile.Split -> t.kids.flatMap { types(it) }
    }

    private fun visible(t: Tile, shown: (CardType) -> Boolean): Boolean = when (t) {
        is Tile.Card -> shown(t.type)
        is Tile.Split -> t.kids.any { visible(it, shown) }
    }

    /** The pieces of [s] that show, with each one's area inside [box]. */
    private fun pieces(s: Tile.Split, box: Area, gap: Float, shown: (CardType) -> Boolean): List<Pair<Int, Area>> {
        val vis = s.kids.indices.filter { visible(s.kids[it], shown) }
        if (vis.isEmpty()) return emptyList()
        val total = vis.sumOf { s.sizes[it].toDouble() }.toFloat().takeIf { it > 0f } ?: vis.size.toFloat()
        val along = if (s.across) box.w else box.h
        val room = along - gap * (vis.size - 1)
        var pos = if (s.across) box.l else box.t
        return vis.mapIndexed { n, i ->
            val share = if (total > 0f) s.sizes[i] / total else 1f / vis.size
            val end = if (n == vis.lastIndex) (if (s.across) box.r else box.b) else pos + room * share
            val a = if (s.across) Area(pos, box.t, end, box.b) else Area(box.l, pos, box.r, end)
            pos = end + gap
            i to a
        }
    }

    /** Every shown card's area on a [w] x [h] board, [gap] pixels apart. They tile the board exactly. */
    fun layout(t: Tile?, w: Float, h: Float, gap: Float, shown: (CardType) -> Boolean = { true }): Map<CardType, Area> {
        val out = LinkedHashMap<CardType, Area>()
        fun place(x: Tile, box: Area) {
            when (x) {
                is Tile.Card -> if (shown(x.type)) out[x.type] = box
                is Tile.Split -> pieces(x, box, gap, shown).forEach { (i, a) -> place(x.kids[i], a) }
            }
        }
        if (t != null) place(t, Area(0f, 0f, w, h))
        return out
    }

    /** The lines between shown pieces, each with its [gap]-wide area. */
    fun dividers(t: Tile?, w: Float, h: Float, gap: Float, shown: (CardType) -> Boolean = { true }): List<Divider> {
        val out = mutableListOf<Divider>()
        fun walk(x: Tile, box: Area, path: List<Int>) {
            if (x !is Tile.Split) return
            val p = pieces(x, box, gap, shown)
            p.zipWithNext { (i, a), (j, b) ->
                out += Divider(path, i, j, x.across, if (x.across) Area(a.r, box.t, b.l, box.b) else Area(box.l, a.b, box.r, b.t))
            }
            p.forEach { (i, a) -> walk(x.kids[i], a, path + i) }
        }
        if (t != null) walk(t, Area(0f, 0f, w, h), emptyList())
        return out
    }

    /** The least a piece can be along a row ([across]) or a column, in pixels. */
    private fun minLen(t: Tile, across: Boolean, w: Float, h: Float, gap: Float, shown: (CardType) -> Boolean): Float = when (t) {
        is Tile.Card -> if (across) (w + gap) / COLS * t.type.minW - gap else (h + gap) / ROWS * t.type.minH - gap
        is Tile.Split -> {
            val m = t.kids.filter { visible(it, shown) }.map { minLen(it, across, w, h, gap, shown) }
            if (m.isEmpty()) 0f else if (t.across == across) m.sum() + gap * (m.size - 1) else m.max()
        }
    }

    /**
     * Gives every shown card at least its minimum size where it can, taking the room from the pieces next to it that
     * have some to spare. Where a row or column can't hold all its cards' minimums, they share it in proportion to
     * those minimums (as close as it gets). Never fails. Pure; unit-tested.
     */
    fun fit(t: Tile?, w: Float, h: Float, gap: Float, shown: (CardType) -> Boolean = { true }): Tile? {
        if (t == null) return null
        fun go(x: Tile, box: Area): Tile = when (x) {
            is Tile.Card -> x
            is Tile.Split -> {
                val vis = x.kids.indices.filter { visible(x.kids[it], shown) }
                if (vis.isEmpty()) x else {
                    val along = if (x.across) box.w else box.h
                    val room = (along - gap * (vis.size - 1)).coerceAtLeast(1f)
                    val mins = vis.map { minLen(x.kids[it], x.across, w, h, gap, shown).coerceAtLeast(1f) }
                    val total = vis.sumOf { x.sizes[it].toDouble() }.toFloat().takeIf { it > 0f } ?: 1f
                    val lens: MutableList<Float>
                    if (mins.sum() > room) {
                        lens = mins.map { room * it / mins.sum() }.toMutableList()
                    } else {
                        lens = vis.map { room * x.sizes[it] / total }.toMutableList()
                        val locked = BooleanArray(vis.size)
                        repeat(vis.size) {
                            val short = lens.indices.filter { lens[it] < mins[it] - 0.01f }
                            if (short.isEmpty()) return@repeat
                            val need = short.sumOf { (mins[it] - lens[it]).toDouble() }.toFloat()
                            short.forEach { lens[it] = mins[it]; locked[it] = true }
                            val donors = lens.indices.filter { !locked[it] && lens[it] > mins[it] }
                            val spare = donors.sumOf { (lens[it] - mins[it]).toDouble() }.toFloat()
                            if (spare <= 0f) return@repeat
                            val take = minOf(need, spare)
                            donors.forEach { lens[it] -= take * (lens[it] - mins[it]) / spare }
                        }
                    }
                    val sizes = x.sizes.toMutableList()
                    vis.forEachIndexed { n, i -> sizes[i] = lens[n] / room * total }
                    val resized = x.copy(sizes = sizes)
                    val kids = x.kids.toMutableList()
                    pieces(resized, box, gap, shown).forEach { (i, a) -> kids[i] = go(x.kids[i], a) }
                    resized.copy(kids = kids)
                }
            }
        }
        return go(t, Area(0f, 0f, w, h))
    }

    /** How far (pixels, added up) the shown cards fall short of their minimum sizes. 0 when every card fits. */
    fun shortfall(t: Tile?, w: Float, h: Float, gap: Float, shown: (CardType) -> Boolean = { true }): Float =
        layout(t, w, h, gap, shown).entries.sumOf { (c, a) ->
            val mw = (w + gap) / COLS * c.minW - gap; val mh = (h + gap) / ROWS * c.minH - gap
            (maxOf(0f, mw - a.w) + maxOf(0f, mh - a.h)).toDouble()
        }.toFloat()

    /** [fit], or null when even then some card is below its minimum. Pure; unit-tested. */
    fun fitMins(t: Tile?, w: Float, h: Float, gap: Float, shown: (CardType) -> Boolean = { true }): Tile? =
        fit(t, w, h, gap, shown)?.takeIf { shortfall(it, w, h, gap, shown) < 1f }

    /**
     * [next] fitted, unless that leaves the cards more squeezed than [before] already was (then null). A board that
     * was already tight (an old layout, a small window) can still be rearranged; a change just can't make it worse.
     */
    private fun notWorse(before: Tile?, next: Tile?, w: Float, h: Float, gap: Float, shown: (CardType) -> Boolean): Tile? {
        val f = fit(next, w, h, gap, shown) ?: return null
        val was = shortfall(fit(before, w, h, gap, shown), w, h, gap, shown)
        return f.takeIf { shortfall(it, w, h, gap, shown) <= was + 1f }
    }

    /** Tidies the tree: no empty or one-piece splits, and a row inside a row (or column in a column) is merged. */
    fun normalize(t: Tile?): Tile? = when (t) {
        null -> null
        is Tile.Card -> t
        is Tile.Split -> {
            val kids = mutableListOf<Tile>(); val sizes = mutableListOf<Float>()
            t.kids.forEachIndexed { i, k ->
                val n = normalize(k) ?: return@forEachIndexed
                val s = t.sizes.getOrElse(i) { 1f }.coerceAtLeast(0.0001f)
                if (n is Tile.Split && n.across == t.across) {
                    val sum = n.sizes.sum().takeIf { it > 0f } ?: 1f
                    n.kids.forEachIndexed { j, kk -> kids += kk; sizes += s * n.sizes[j] / sum }
                } else { kids += n; sizes += s }
            }
            when (kids.size) { 0 -> null; 1 -> kids[0]; else -> Tile.Split(t.across, kids, sizes) }
        }
    }

    /** The tree without [type]; its neighbors share its space. */
    fun remove(t: Tile?, type: CardType): Tile? = normalize(strip(t, type))

    private fun strip(t: Tile?, type: CardType): Tile? = when (t) {
        null -> null
        is Tile.Card -> if (t.type == type) null else t
        is Tile.Split -> {
            val keep = t.kids.indices.mapNotNull { i -> strip(t.kids[i], type)?.let { it to t.sizes[i] } }
            if (keep.isEmpty()) null else Tile.Split(t.across, keep.map { it.first }, keep.map { it.second })
        }
    }

    private fun swap(t: Tile, a: CardType, b: CardType): Tile = when (t) {
        is Tile.Card -> when (t.type) { a -> Tile.Card(b); b -> Tile.Card(a); else -> t }
        is Tile.Split -> t.copy(kids = t.kids.map { swap(it, a, b) })
    }

    private fun Side.across() = this == Side.Left || this == Side.Right
    private fun Side.first() = this == Side.Left || this == Side.Top

    /**
     * Puts [moving] beside [target]. If the target is in a row and the card goes to its left or right (or in a column,
     * above or below), the card joins that row as an equal, sized like its new neighbors (a wide timeline dropped into
     * a row of squares becomes a square). Otherwise the target is split in half.
     */
    private fun beside(t: Tile, target: CardType, moving: CardType, side: Side, shown: (CardType) -> Boolean): Tile = when (t) {
        is Tile.Card -> if (t.type != target) t else Tile.Split(
            side.across(), if (side.first()) listOf(Tile.Card(moving), t) else listOf(t, Tile.Card(moving)), listOf(1f, 1f)
        )
        is Tile.Split -> {
            val idx = t.kids.indexOfFirst { it is Tile.Card && it.type == target }
            if (idx >= 0 && t.across == side.across()) {
                val vis = t.kids.indices.filter { visible(t.kids[it], shown) }
                val share = (vis.map { t.sizes[it] }.average().toFloat()).takeIf { it > 0f } ?: t.sizes[idx]
                val at = if (side.first()) idx else idx + 1
                Tile.Split(t.across, t.kids.toMutableList().apply { add(at, Tile.Card(moving)) }, t.sizes.toMutableList().apply { add(at, share) })
            } else t.copy(kids = t.kids.map { beside(it, target, moving, side, shown) })
        }
    }

    /** A new full-height column (or full-width row) at the board's edge, [fraction] of the board. */
    private fun atEdge(t: Tile?, moving: CardType, side: Side, fraction: Float, shown: (CardType) -> Boolean): Tile {
        val card = Tile.Card(moving)
        if (t == null) return card
        val f = fraction.coerceIn(0.15f, 0.4f)
        if (t is Tile.Split && t.across == side.across()) {
            val total = t.kids.indices.filter { visible(t.kids[it], shown) }.sumOf { t.sizes[it].toDouble() }.toFloat().takeIf { it > 0f } ?: 1f
            val share = total * f / (1f - f)
            return if (side.first()) Tile.Split(t.across, listOf(card) + t.kids, listOf(share) + t.sizes)
            else Tile.Split(t.across, t.kids + card, t.sizes + share)
        }
        return if (side.first()) Tile.Split(side.across(), listOf(card, t), listOf(f, 1f - f)) else Tile.Split(side.across(), listOf(t, card), listOf(1f - f, f))
    }

    /**
     * The board after [moving] is dropped on [zone], or null when there's no room for it there (every card keeps its
     * minimum). [movingArea] is where the card was (sizes a new edge column like it). Pure; unit-tested.
     */
    fun drop(t: Tile?, moving: CardType, zone: DropZone, w: Float, h: Float, gap: Float, shown: (CardType) -> Boolean = { true }, movingArea: Area? = null): Tile? {
        if (t == null || zone.target == moving) return null
        val next = when {
            zone.side == Side.Center && zone.target != null -> swap(t, moving, zone.target)
            zone.target == null -> {
                val frac = movingArea?.let { if (zone.side.across()) it.w / w else it.h / h } ?: 0.25f
                atEdge(remove(t, moving), moving, zone.side, frac, shown)
            }
            else -> remove(t, moving)?.let { beside(it, zone.target, moving, zone.side, shown) } ?: return null
        }
        return notWorse(t, normalize(next), w, h, gap, shown)
    }

    /**
     * Where a card dragged to ([x], [y]) would go, judged on [areas] (the board without that card): within [edge] of
     * the board's outer edge, a new column or row there; on a card's middle, swap; otherwise beside that card, on
     * the side nearest the pointer. Pure; unit-tested.
     */
    fun zoneAt(areas: Map<CardType, Area>, x: Float, y: Float, w: Float, h: Float, edge: Float): DropZone? {
        when {
            x < edge -> return DropZone(null, Side.Left)
            x > w - edge -> return DropZone(null, Side.Right)
            y < edge -> return DropZone(null, Side.Top)
            y > h - edge -> return DropZone(null, Side.Bottom)
        }
        val (type, a) = areas.entries.firstOrNull { it.value.contains(x, y) }?.toPair()
            ?: areas.entries.minByOrNull { val dx = maxOf(it.value.l - x, 0f, x - it.value.r); val dy = maxOf(it.value.t - y, 0f, y - it.value.b); dx * dx + dy * dy }?.toPair()
            ?: return null
        val u = ((x - a.l) / a.w).coerceIn(0f, 1f); val v = ((y - a.t) / a.h).coerceIn(0f, 1f)
        if (kotlin.math.abs(u - 0.5f) < 0.2f && kotlin.math.abs(v - 0.5f) < 0.2f) return DropZone(type, Side.Center)
        val side = listOf(Side.Left to u, Side.Right to 1f - u, Side.Top to v, Side.Bottom to 1f - v).minBy { it.second }.first
        return DropZone(type, side)
    }

    private fun at(t: Tile, path: List<Int>): Tile = path.fold(t) { x, i -> (x as Tile.Split).kids[i] }

    private fun replaceAt(t: Tile, path: List<Int>, with: Tile): Tile =
        if (path.isEmpty()) with else (t as Tile.Split).copy(kids = t.kids.toMutableList().also { it[path[0]] = replaceAt(it[path[0]], path.drop(1), with) })

    private fun areaOf(t: Tile, path: List<Int>, w: Float, h: Float, gap: Float, shown: (CardType) -> Boolean): Area {
        var box = Area(0f, 0f, w, h); var x = t
        for (i in path) { val s = x as Tile.Split; box = pieces(s, box, gap, shown).first { it.first == i }.second; x = s.kids[i] }
        return box
    }

    /**
     * Moves [d] by [delta] pixels (right or down is positive) from where it is in [t], stopping where either side
     * would go below its minimum. Pure; unit-tested.
     */
    fun resize(t: Tile, d: Divider, delta: Float, w: Float, h: Float, gap: Float, shown: (CardType) -> Boolean = { true }): Tile {
        val s = at(t, d.path) as? Tile.Split ?: return t
        val box = areaOf(t, d.path, w, h, gap, shown)
        val p = pieces(s, box, gap, shown).toMap()
        val pa = p[d.a] ?: return t; val pb = p[d.b] ?: return t
        val la = if (s.across) pa.w else pa.h; val lb = if (s.across) pb.w else pb.h
        val minA = minLen(s.kids[d.a], s.across, w, h, gap, shown); val minB = minLen(s.kids[d.b], s.across, w, h, gap, shown)
        val hi = la + lb - minB
        val na = if (hi < minA) la else (la + delta).coerceIn(minA, hi)
        val pair = s.sizes[d.a] + s.sizes[d.b]
        val sizes = s.sizes.toMutableList()
        sizes[d.a] = pair * na / (la + lb); sizes[d.b] = pair - sizes[d.a]
        val out = replaceAt(t, d.path, s.copy(sizes = sizes))
        return notWorse(t, out, w, h, gap, shown) ?: t
    }

    /**
     * Turning a card on: it takes half of the biggest card showing (split along that card's long side), so it's on
     * screen right away and only that one card gets smaller. Pure; unit-tested.
     */
    fun add(t: Tile?, type: CardType, w: Float = 1600f, h: Float = 900f, gap: Float = 6f, shown: (CardType) -> Boolean = { true }): Tile {
        if (t == null) return Tile.Card(type)
        if (type in types(t)) return t
        val areas = layout(fit(t, w, h, gap, shown), w, h, gap, shown).entries.sortedByDescending { it.value.w * it.value.h }
        if (areas.isEmpty()) return normalize(Tile.Split(false, listOf(t, Tile.Card(type)), listOf(1f, 1f)))!!
        val tries = areas.map { (c, a) -> normalize(beside(t, c, type, if (a.w >= a.h) Side.Right else Side.Bottom, shown))!! }
        tries.forEach { n -> notWorse(t, n, w, h, gap, shown)?.let { return it } }
        return fit(tries.first(), w, h, gap, shown)!!
    }

    /**
     * An old grid layout (cards at x/y on 24 columns) as tiles: cut wherever a line crosses no card, so the board keeps
     * its look; gaps it had go to the cards beside them. Hidden cards are left out. Pure; unit-tested.
     */
    fun fromSlots(slots: List<CardSlot>): Tile? {
        val cards = slots.filter { it.visible }.distinctBy { it.type }
        if (cards.isEmpty()) return null
        fun build(cs: List<CardSlot>, x0: Int, y0: Int, x1: Int, y1: Int): Tile {
            if (cs.size == 1) return Tile.Card(cs[0].type)
            fun cuts(across: Boolean): List<Int> {
                val edges = cs.flatMap { if (across) listOf(it.x, it.right) else listOf(it.y, it.bottom) }.toSortedSet()
                return edges.filter { e ->
                    cs.none { if (across) it.x < e && e < it.right else it.y < e && e < it.bottom } &&
                        cs.any { if (across) it.right <= e else it.bottom <= e } && cs.any { if (across) it.x >= e else it.y >= e }
                }
            }
            val rowsCut = cuts(false); val colsCut = cuts(true)
            if (rowsCut.isEmpty() && colsCut.isEmpty()) {
                val first = cs.minWith(compareBy({ it.y }, { it.x }))
                val rest = cs - first
                val split = (first.bottom).coerceIn(y0 + 1, maxOf(y0 + 1, y1 - 1))
                return Tile.Split(false, listOf(Tile.Card(first.type), build(rest, x0, split, x1, y1)), listOf((split - y0).toFloat(), (y1 - split).coerceAtLeast(1).toFloat()))
            }
            val across = colsCut.size > rowsCut.size
            val lines = if (across) colsCut else rowsCut
            val bounds = listOf(if (across) x0 else y0) + lines + listOf(if (across) x1 else y1)
            val kids = mutableListOf<Tile>(); val sizes = mutableListOf<Float>()
            // Each card goes in the piece its start is in (no cut crosses a card, so it fits there whole).
            fun piece(c: CardSlot) = lines.count { it <= (if (across) c.x else c.y) }
            bounds.zipWithNext().forEachIndexed { n, (a, b) ->
                val part = cs.filter { piece(it) == n }
                if (part.isNotEmpty()) {
                    kids += if (across) build(part, a, y0, b, y1) else build(part, x0, a, x1, b)
                    sizes += (b - a).coerceAtLeast(1).toFloat()
                }
            }
            return Tile.Split(across, kids, sizes)
        }
        return normalize(build(cards, 0, 0, COLS, maxOf(cards.maxOf { it.bottom }, 1)))
    }

    /** The cards in [t] as on/off slots, for the Cards list. */
    fun asSlots(t: Tile?, all: List<CardType>): List<CardSlot> {
        val on = types(t).toSet()
        return all.mapIndexed { i, c -> CardSlot(c, 0, i, c.minW, c.minH, visible = c in on) }
    }

    fun toJson(t: Tile?): String = when (t) {
        null -> "null"
        else -> node(t).toString()
    }

    private fun node(t: Tile): JSONObject = when (t) {
        is Tile.Card -> JSONObject().put("c", t.type.name)
        is Tile.Split -> JSONObject().put("a", t.across)
            .put("k", JSONArray().apply { t.kids.forEach { put(node(it)) } })
            .put("s", JSONArray().apply { t.sizes.forEach { put(it.toDouble()) } })
    }

    /** Reads a saved board; cards this board doesn't have (or a card twice) are dropped. Null if unreadable. */
    fun fromJson(json: String?, allowed: Set<CardType>): Tile? {
        if (json == null || json == "null") return null
        val seen = mutableSetOf<CardType>()
        fun read(o: JSONObject): Tile? {
            if (o.has("c")) {
                val c = runCatching { CardType.valueOf(o.getString("c")) }.getOrNull() ?: return null
                return if (c in allowed && seen.add(c)) Tile.Card(c) else null
            }
            val k = o.getJSONArray("k"); val s = o.getJSONArray("s")
            val kids = mutableListOf<Tile>(); val sizes = mutableListOf<Float>()
            for (i in 0 until k.length()) read(k.getJSONObject(i))?.let { kids += it; sizes += s.optDouble(i, 1.0).toFloat().coerceAtLeast(0.0001f) }
            return Tile.Split(o.optBoolean("a", true), kids, sizes)
        }
        return runCatching { normalize(read(JSONObject(json))) }.getOrNull()
    }
}

/**
 * Saves a wide board's tiles. The first time, the board is made from the grid layout saved by earlier versions
 * ([legacy]), so it keeps its look.
 */
class BoardStore(context: Context, private val key: String, private val legacy: LayoutStore) {
    private val prefs = context.getSharedPreferences("sarahmonitor_layout", Context.MODE_PRIVATE)
    private val allowed = legacy.defaults.map { it.type }.toSet()
    val types: List<CardType> = legacy.defaults.map { it.type }

    fun load(): Tile? {
        val saved = prefs.getString(key, null)
        if (saved != null) return BoardTree.fromJson(saved, allowed)
        return BoardTree.fromSlots(legacy.load())
    }

    fun save(t: Tile?) = prefs.edit().putString(key, BoardTree.toJson(t)).apply()

    fun defaults(): Tile? = BoardTree.fromSlots(legacy.defaults)
}
