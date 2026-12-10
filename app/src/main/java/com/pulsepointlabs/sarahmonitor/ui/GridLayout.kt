package com.pulsepointlabs.sarahmonitor.ui

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class CardType(val title: String, val minW: Int, val minH: Int) {
    HeartRate("Heart rate", 3, 3),
    Ecg("ECG", 5, 3),
    Hrv("HRV", 3, 3),
    Load("Load", 3, 2),
    HrTrend("HR trend", 5, 3),
    HrvTrend("HRV trend", 5, 3),
    Pelvic("Pelvic pressure", 4, 4),
    PelvicTrend("Pressure trend", 5, 3),
    BloodPressure("Blood pressure", 4, 3),
    Glucose("Glucose", 3, 3),
    SpO2("SpO2", 3, 3),
    Body("Body (scale)", 3, 3),
    Emg("EMG", 4, 3),
    Stress("Stress", 3, 2),
    // Response board
    Phase("Phase", 4, 3),
    NearClimax("Near-climax watch", 4, 3),
    Matrix("Threshold matrix", 4, 3),
    ResponseTimeline("Phase timeline", 6, 3),
    Cardiac("Cardiac timeline", 6, 3),
    Recovery("Recovery", 3, 2),
    Respiration("Respiration & motion", 3, 2),
    /** Retired 0.42.2: Sarah's live feedback is a top-bar button and pop-up now (saved layouts drop the card). */
    SarahLive("Sarah, live", 4, 3),
    QuickMarks("Quick marks", 4, 2),
    /** Howl e-stim controls (only shown while Howl is connected). */
    Howl("Howl e-stim", 4, 3);

    /**
     * The optional sensor this card is for: it's on the board only while that sensor is in use (connected, or it
     * recorded something this session). Heart-strap cards have none: the strap is every session's core.
     */
    val sensor: String? get() = when (this) {
        Pelvic, PelvicTrend -> "civet"
        Emg -> "emg"
        BloodPressure -> "bp"
        Howl -> "howl"
        else -> null
    }
}

/**
 * [fitSpan] / [fitHeight]: the phone layout's per-card choices (0 = automatic): how many row slots the card takes,
 * and its row height as a percentage of normal (100 = normal).
 */
data class CardSlot(val type: CardType, val x: Int, val y: Int, val w: Int, val h: Int, val visible: Boolean = true, val fitSpan: Int = 0, val fitHeight: Int = 0) {
    val right: Int get() = x + w
    val bottom: Int get() = y + h
    fun overlaps(o: CardSlot): Boolean = x < o.right && o.x < right && y < o.bottom && o.y < bottom
}

/**
 * Snap-to-grid layout: the card being moved or resized keeps its place, cards it lands on are pushed down,
 * then everything floats up to close gaps. Layout stays tidy with no overlaps however cards are dragged.
 */
object GridLayoutEngine {
    const val COLUMNS = 24
    /** Rows that fill one screen height on a wide display. */
    const val SCREEN_ROWS = 16
    /** A pushed card is never squeezed below this many rows (enough for its title and number). */
    const val READABLE_ROWS = 3
    /** A layout taller than one screen fits it when every row keeps at least this share of its usual height. */
    const val FIT_MIN = 0.65f
    /** The tallest a layout may get by moving or resizing: rows never drop below [FIT_MIN] of their usual height. */
    val MAX_ROWS: Int = (SCREEN_ROWS / FIT_MIN).toInt()

    /**
     * How many rows the screen shows for a layout [rows] tall: always all of them. The board never scrolls; a layout
     * taller than [SCREEN_ROWS] shrinks its rows to fit. Pure; unit-tested.
     */
    fun fitRows(rows: Int): Int = maxOf(rows, SCREEN_ROWS)

    /**
     * [place], kept within [MAX_ROWS] so a move or resize can't squash every card to make room: a card made too
     * tall grows only as far as fits (it stops, it doesn't snap back); a move that would overflow stays where it was.
     * Pure; unit-tested.
     */
    fun placeWithinScreen(slots: List<CardSlot>, moved: CardSlot): List<CardSlot> {
        val before = slots.filter { it.visible }.maxOfOrNull { it.bottom } ?: 0
        fun fits(l: List<CardSlot>) = (l.filter { it.visible }.maxOfOrNull { it.bottom } ?: 0).let { it <= MAX_ROWS || it <= before }
        val placed = place(slots, moved)
        if (fits(placed)) return placed
        val old = slots.firstOrNull { it.type == moved.type } ?: return slots
        var h = moved.h - 1
        while (h > old.h) {
            val tryIt = place(slots, moved.copy(h = h))
            if (fits(tryIt)) return tryIt
            h--
        }
        return slots
    }

    /**
     * Where a moved or resized card lands and what happens to the cards in its way. [changed] goes exactly where and
     * how big he put it. Each card it covers, in turn, takes the cheapest of:
     * 1. shrinking away from it (it keeps its far edge and at least its minimum size);
     * 2. sliding into the nearest free space at its own size (the space a moved card left is free);
     * 3. the nearest free space a little smaller (never below its minimum).
     * If one can't be placed that way, the cards in its column are pushed down instead, and the pushed cards give up
     * height until the board fits one screen again (as far as their minimums allow). Nothing else floats or reflows,
     * so the rest of the board stays where he put it. Null when it can't fit even then. Pure; unit-tested.
     */
    fun arrange(slots: List<CardSlot>, changed: CardSlot): List<CardSlot>? {
        val shown = slots.filter { it.visible }
        val limit = maxOf(SCREEN_ROWS, shown.maxOfOrNull { it.bottom } ?: 0)
        val fixed = clampSlot(changed).let { c -> c.copy(y = c.y.coerceAtMost((limit - c.h).coerceAtLeast(0))) }
        val others = shown.filter { it.type != fixed.type }
        val placed = mutableListOf(fixed)
        placed += others.filter { !it.overlaps(fixed) }
        val displaced = others.filter { it.overlaps(fixed) }.sortedWith(compareBy({ it.y }, { it.x }))
        for (b in displaced) {
            val spot = bestSpot(b, fixed, placed, limit) ?: return pushDown(slots, fixed, limit)
            placed += spot
        }
        val byType = placed.associateBy { it.type }
        return slots.map { byType[it.type] ?: it }
    }

    private fun bestSpot(b: CardSlot, fixed: CardSlot, placed: List<CardSlot>, limit: Int): CardSlot? {
        // Occupancy with prefix sums, so each candidate is checked in constant time.
        val occ = Array(limit + 1) { IntArray(COLUMNS + 1) }
        placed.forEach { p -> for (y in p.y until minOf(p.bottom, limit)) for (x in p.x until p.right) occ[y + 1][x + 1] = 1 }
        for (y in 1..limit) for (x in 1..COLUMNS) occ[y][x] += occ[y - 1][x] + occ[y][x - 1] - occ[y - 1][x - 1]
        fun free(c: CardSlot) = c.x >= 0 && c.y >= 0 && c.right <= COLUMNS && c.bottom <= limit &&
            occ[c.bottom][c.right] - occ[c.y][c.right] - occ[c.bottom][c.x] + occ[c.y][c.x] == 0
        var best: CardSlot? = null
        var bestCost = Double.MAX_VALUE
        fun consider(c: CardSlot, cost: Double) { if (cost < bestCost && free(c)) { best = c; bestCost = cost } }
        val area = b.w * b.h
        // 1. Shrink away: trim the side that's covered, keep the far edge.
        listOf(
            b.copy(x = fixed.right, w = b.right - fixed.right),
            b.copy(w = fixed.x - b.x),
            b.copy(y = fixed.bottom, h = b.bottom - fixed.bottom),
            b.copy(h = fixed.y - b.y)
        ).filter { it.w >= b.type.minW && it.h >= b.type.minH }.forEach { c -> consider(c, (area - c.w * c.h).toDouble()) }
        // 2 and 3. The nearest free space, at its own size first, then smaller.
        for (h in b.h downTo b.type.minH) for (w in b.w downTo b.type.minW) {
            val lost = (area - w * h).toDouble()
            for (y in 0..(limit - h)) for (x in 0..(COLUMNS - w)) {
                val dist = kotlin.math.abs(x - b.x) + kotlin.math.abs(y - b.y)
                consider(CardSlot(b.type, x, y, w, h, b.visible, b.fitSpan, b.fitHeight), 2.0 + dist * 0.5 + lost)
            }
        }
        return best
    }

    /**
     * The fallback: the cards under [fixed] and below them in their columns move down (no floating back up), then
     * the cards that moved give up height, most to spare first, until the board is back within [limit] rows.
     */
    private fun pushDown(slots: List<CardSlot>, fixed: CardSlot, limit: Int): List<CardSlot>? {
        val heights = slots.associate { it.type to it.h }.toMutableMap()
        fun run(): List<CardSlot> {
            val out = mutableListOf(fixed)
            slots.filter { it.visible && it.type != fixed.type }.sortedWith(compareBy({ it.y }, { it.x })).forEach { card ->
                var c = card.copy(h = heights[card.type] ?: card.h)
                // A wide card bumped at one end by a pushed card gives up that end (keeping its minimum width)
                // instead of dropping its whole width and leaving an empty patch above it.
                val bumped = out.filter { it.overlaps(c) }
                if (bumped.isNotEmpty() && card.type != fixed.type) {
                    val left = c.copy(w = bumped.minOf { it.x } - c.x)
                    val right = c.copy(x = bumped.maxOf { it.right }, w = c.right - bumped.maxOf { it.right })
                    listOf(left, right).filter { it.w >= it.type.minW && out.none { o -> o.overlaps(it) } }.maxByOrNull { it.w }?.let { c = it }
                }
                while (out.any { it.overlaps(c) }) c = c.copy(y = out.filter { it.overlaps(c) }.maxOf { it.bottom })
                out += c
            }
            return out
        }
        var out = run()
        for (i in 0 until 120) {
            if (out.maxOf { it.bottom } <= limit) break
            // Pushed cards give up height, but never below a readable 3 rows (a 2-row card showed no number at all).
            // Past that the board's rows shrink a little instead (up to MAX_ROWS), which keeps every card legible.
            fun floor(c: CardSlot) = maxOf(c.type.minH, minOf(READABLE_ROWS, slots.first { it.type == c.type }.h))
            val pushed = out.filter { c -> c.type != fixed.type && slots.first { it.type == c.type }.y != c.y && c.h > floor(c) }
            val give = pushed.maxByOrNull { it.h - floor(it) } ?: break
            heights[give.type] = give.h - 1
            out = run()
        }
        if (out.maxOf { it.bottom } > MAX_ROWS) return null
        val byType = out.associateBy { it.type }
        return slots.map { byType[it.type] ?: it }
    }

    /**
     * What the board looks like if [changed] is dropped now: [arrange], then the neighbors close any gap it left. A
     * resize that can't fit grows only as far as it can. Unchanged when nothing fits. Pure; unit-tested.
     */
    fun dropAt(slots: List<CardSlot>, changed: CardSlot): List<CardSlot> {
        val old = slots.firstOrNull { it.type == changed.type } ?: return slots
        arrange(slots, changed)?.let { return closeGaps(it, changed.type) }
        // A resize that doesn't fit: back off toward the old size until it does.
        var c = changed
        while (c.w != old.w || c.h != old.h || c.x != old.x || c.y != old.y) {
            c = c.copy(
                x = c.x + Integer.signum(old.x - c.x), y = c.y + Integer.signum(old.y - c.y),
                w = c.w + Integer.signum(old.w - c.w), h = c.h + Integer.signum(old.h - c.h)
            )
            arrange(slots, c)?.let { return closeGaps(it, changed.type) }
        }
        return slots
    }

    val defaultLayout: List<CardSlot> = listOf(
        CardSlot(CardType.HeartRate, 0, 0, 5, 5),
        CardSlot(CardType.Hrv, 0, 5, 5, 5),
        CardSlot(CardType.Load, 0, 10, 5, 3),
        CardSlot(CardType.Stress, 0, 13, 5, 3),
        CardSlot(CardType.Ecg, 5, 0, 11, 5),
        CardSlot(CardType.HrTrend, 5, 5, 11, 4),
        CardSlot(CardType.HrvTrend, 5, 9, 11, 3),
        CardSlot(CardType.PelvicTrend, 5, 12, 11, 4),
        CardSlot(CardType.Pelvic, 16, 0, 8, 10),
        CardSlot(CardType.BloodPressure, 16, 10, 8, 6),
        CardSlot(CardType.Glucose, 0, 16, 5, 3, visible = false),
        CardSlot(CardType.SpO2, 6, 16, 5, 4, visible = false),
        CardSlot(CardType.Body, 5, 16, 5, 4, visible = false),
        CardSlot(CardType.Emg, 10, 16, 8, 5, visible = false),
        CardSlot(CardType.Howl, 0, 21, 8, 6, visible = false)
    )

    /** The Response board: phase and near-climax up top, pelvic floor / HRV / EMG, timelines underneath. */
    val responseLayout: List<CardSlot> = listOf(
        CardSlot(CardType.Phase, 0, 0, 6, 4),
        CardSlot(CardType.NearClimax, 6, 0, 6, 4),
        CardSlot(CardType.Pelvic, 12, 0, 6, 8),
        CardSlot(CardType.QuickMarks, 18, 0, 6, 4),
        // 0.58: each number once per board: HR and RMSSD live in the Cardiac timeline's title here.
        CardSlot(CardType.Matrix, 0, 4, 12, 4),
        CardSlot(CardType.Recovery, 18, 4, 3, 4),
        CardSlot(CardType.Respiration, 21, 4, 3, 4),
        CardSlot(CardType.ResponseTimeline, 0, 8, 12, 4),
        CardSlot(CardType.Emg, 12, 8, 6, 4),
        CardSlot(CardType.Load, 18, 8, 6, 4),
        CardSlot(CardType.Cardiac, 0, 12, 24, 4),
        CardSlot(CardType.HeartRate, 0, 30, 12, 4, visible = false),
        CardSlot(CardType.Hrv, 12, 30, 6, 4, visible = false),
        CardSlot(CardType.Ecg, 0, 16, 12, 4, visible = false),
        CardSlot(CardType.BloodPressure, 12, 16, 6, 4, visible = false),
        CardSlot(CardType.PelvicTrend, 0, 20, 12, 4, visible = false),
        CardSlot(CardType.HrTrend, 12, 20, 12, 4, visible = false),
        CardSlot(CardType.Howl, 0, 24, 8, 6, visible = false)
    )

    fun clampSlot(slot: CardSlot): CardSlot {
        val w = slot.w.coerceIn(slot.type.minW, COLUMNS)
        val h = slot.h.coerceAtLeast(slot.type.minH)
        return slot.copy(x = slot.x.coerceIn(0, COLUMNS - w), y = slot.y.coerceAtLeast(0), w = w, h = h)
    }

    /** Places [changed] (already moved/resized) and rearranges the rest around it. */
    fun place(slots: List<CardSlot>, changed: CardSlot): List<CardSlot> {
        val fixed = clampSlot(changed)
        val others = slots.filter { it.type != fixed.type }
        val placed = mutableListOf(fixed)
        others.filter { !it.visible }.forEach { placed += it }
        // Push visible cards down in reading order until nothing overlaps.
        others.filter { it.visible }.sortedWith(compareBy({ it.y }, { it.x })).forEach { card ->
            var candidate = card
            while (placed.any { it.visible && it.overlaps(candidate) }) {
                val blocker = placed.filter { it.visible && it.overlaps(candidate) }.maxOf { it.bottom }
                candidate = candidate.copy(y = blocker)
            }
            placed += candidate
        }
        return compact(placed, keep = fixed.type)
    }

    /**
     * Removes overlaps between visible cards (earlier in reading order wins; later ones move down), then floats
     * everything up. A layout without overlaps comes back as [compact] would leave it. Pure; unit-tested.
     */
    fun settle(slots: List<CardSlot>, floatUp: Boolean = true): List<CardSlot> {
        val placed = slots.filter { !it.visible }.toMutableList()
        slots.filter { it.visible }.sortedWith(compareBy({ it.y }, { it.x })).forEach { card ->
            var candidate = card
            while (placed.any { it.visible && it.overlaps(candidate) }) {
                candidate = candidate.copy(y = placed.filter { it.visible && it.overlaps(candidate) }.maxOf { it.bottom })
            }
            placed += candidate
        }
        return if (floatUp) compact(placed) else CardType.entries.mapNotNull { t -> placed.firstOrNull { it.type == t } }
    }

    /** Floats every visible card up as far as it can go without overlapping. [keep] stays put. */
    fun compact(slots: List<CardSlot>, keep: CardType? = null): List<CardSlot> {
        if (slots.isEmpty()) return slots
        val result = mutableListOf<CardSlot>()
        slots.filter { !it.visible }.forEach { result += it }
        val kept = slots.firstOrNull { it.type == keep && it.visible }
        if (kept != null) result += kept
        slots.filter { it.visible && it.type != keep }.sortedWith(compareBy({ it.y }, { it.x })).forEach { card ->
            var candidate = card
            while (candidate.y > 0 && result.none { it.visible && it.overlaps(candidate.copy(y = candidate.y - 1)) }) {
                candidate = candidate.copy(y = candidate.y - 1)
            }
            result += candidate
        }
        // Keep a stable order for persistence.
        return CardType.entries.mapNotNull { type -> result.firstOrNull { it.type == type } }
    }

    /**
     * After he moves or resizes [moved]: the cards around it take up any gap it left (sideways first), so the board
     * never has an empty patch, and [moved] keeps exactly the size and place he gave it. Saved that way, so nothing
     * grows back later. Pure; unit-tested.
     */
    fun closeGaps(slots: List<CardSlot>, moved: CardType): List<CardSlot> = fillGaps(slots, anywhere = true, fixed = moved)

    /**
     * Saving a board he arranged while [hidden] sensor cards weren't showing: the visible cards as he left them, and
     * each hidden card (that he hasn't switched off) parked below everything, stacked. When its sensor connects it
     * appears there instead of pushing into the space he arranged. Pure; unit-tested.
     */
    fun parkHidden(edited: List<CardSlot>, saved: List<CardSlot>, hidden: Set<CardType>): List<CardSlot> {
        var y = edited.filter { it.visible && it.type !in hidden }.maxOfOrNull { it.bottom } ?: 0
        return edited.map { n ->
            if (n.type !in hidden) n else {
                val old = saved.firstOrNull { it.type == n.type } ?: n
                if (!old.visible) old else old.copy(x = 0, y = y).also { y += old.h }
            }
        }
    }

    /**
     * Stretches cards over the holes hidden cards leave (a sensor not in use), so the board has no empty patch.
     * Only into [fillable] space: the cells that some card covers when every card shows ([withAll], the layout with
     * the sensor cards in). A gap he made himself (shrinking a card) is left alone, so a card he shrinks stays small.
     * Sideways first (a wider card reads better than a tall narrow one), then down, then up. Pure; unit-tested.
     */
    fun fillGaps(slots: List<CardSlot>, withAll: List<CardSlot>? = null, anywhere: Boolean = false, fixed: CardType? = null): List<CardSlot> {
        val bottom = slots.filter { it.visible }.maxOfOrNull { it.bottom } ?: return slots
        val covered = Array(maxOf(bottom, withAll?.filter { it.visible }?.maxOfOrNull { it.bottom } ?: 0)) { BooleanArray(COLUMNS) }
        (withAll ?: slots.map { it.copy(visible = true) }).filter { it.visible }.forEach { s ->
            for (y in s.y until minOf(s.bottom, covered.size)) for (x in s.x until minOf(s.right, COLUMNS)) covered[y][x] = true
        }
        val out = slots.toMutableList()
        fun fillable(orig: CardSlot, c: CardSlot): Boolean {
            if (anywhere) return true
            for (y in c.y until c.bottom) for (x in c.x until c.right) {
                val own = x in orig.x until orig.right && y in orig.y until orig.bottom
                if (!own && (y >= covered.size || !covered[y][x])) return false
            }
            return true
        }
        val start = slots.toList()
        // Never stretch a card into a tall, narrow strip: growing down or up stops at about 1.6 rows per column.
        // First pass also avoids long, flat ribbons (wider than about 5 columns per row, unless it was already that
        // wide), so a better-shaped neighbor takes a gap when one can; a second pass lets anything fill what's left,
        // because an empty patch is worse than a wide card.
        var noRibbons = true
        fun shapeOk(i: Int, c: CardSlot) = (c.h <= start[i].h || c.h <= c.w * 1.6) && (!noRibbons || c.w <= start[i].w || c.w <= c.h * 5)
        fun free(i: Int, c: CardSlot) = c.x >= 0 && c.right <= COLUMNS && c.y >= 0 && c.bottom <= bottom &&
            out.indices.none { j -> j != i && out[j].visible && out[j].overlaps(c) } && fillable(start[i], c) && shapeOk(i, c)
        val grows = listOf<(CardSlot) -> CardSlot>(
            { it.copy(w = it.w + 1) }, { it.copy(x = it.x - 1, w = it.w + 1) }, { it.copy(h = it.h + 1) }, { it.copy(y = it.y - 1, h = it.h + 1) }
        )
        repeat(2) {
            grows.forEach { grow ->
                out.indices.filter { out[it].visible && out[it].type != fixed }.sortedByDescending { out[it].y }.forEach { i ->
                    var c = out[i]
                    while (free(i, grow(c))) c = grow(c)
                    out[i] = c
                }
            }
            noRibbons = false
        }
        return out
    }

    fun setVisible(slots: List<CardSlot>, type: CardType, visible: Boolean): List<CardSlot> {
        val current = slots.firstOrNull { it.type == type } ?: return slots
        if (!visible) return compact(slots.map { if (it.type == type) it.copy(visible = false) else it })
        // Re-show at the bottom so nothing else moves.
        val bottom = slots.filter { it.visible }.maxOfOrNull { it.bottom } ?: 0
        return compact(slots.map { if (it.type == type) clampSlot(it.copy(x = 0, y = bottom, visible = true)) else it })
    }

    fun toJson(slots: List<CardSlot>): String = JSONArray().apply {
        slots.forEach { put(JSONObject().put("type", it.type.name).put("x", it.x).put("y", it.y).put("w", it.w).put("h", it.h).put("visible", it.visible).put("fit_span", it.fitSpan).put("fit_height", it.fitHeight)) }
    }.toString()

    fun fromJson(json: String?, defaults: List<CardSlot> = defaultLayout): List<CardSlot> {
        val allowed = defaults.map { it.type }.toSet()
        val parsed = runCatching {
            val array = JSONArray(json ?: return defaults)
            (0 until array.length()).mapNotNull { i ->
                val o = array.getJSONObject(i)
                val type = runCatching { CardType.valueOf(o.getString("type")) }.getOrNull()?.takeIf { it in allowed } ?: return@mapNotNull null
                clampSlot(CardSlot(type, o.getInt("x"), o.getInt("y"), o.getInt("w"), o.getInt("h"), o.optBoolean("visible", true), o.optInt("fit_span", 0), o.optInt("fit_height", 0)))
            }
        }.getOrNull() ?: return defaults
        // Cards added in a newer version start hidden (turn them on from Cards) so a saved layout doesn't shift.
        val missing = defaults.map { it.type }.filter { t -> parsed.none { it.type == t } }
        val bottom = parsed.filter { it.visible }.maxOfOrNull { it.bottom } ?: 0
        // (Stress was asked for on the main screen, so it arrives visible.)
        return compact(parsed + missing.mapIndexed { i, t -> defaults.first { it.type == t }.copy(x = 0, y = bottom + i * 4, visible = t == CardType.Stress && defaults.first { it.type == t }.visible) })
    }
}

class LayoutStore(context: Context, private val key: String = "grid_v1", val defaults: List<CardSlot> = GridLayoutEngine.defaultLayout) {
    private val prefs = context.getSharedPreferences("sarahmonitor_layout", Context.MODE_PRIVATE)

    fun load(): List<CardSlot> = GridLayoutEngine.fromJson(prefs.getString(key, null), defaults)
    fun save(slots: List<CardSlot>) = prefs.edit().putString(key, GridLayoutEngine.toJson(slots)).apply()
}

/**
 * Phone layouts (portrait or landscape): no scrolling, like a bedside monitor. Visible cards are packed in order
 * into rows of [units] slots — waveform/trend cards take two slots, numeric cards one — and the rows share the
 * screen height. A gap left in a row is filled by pulling the next small card forward; anything left over is
 * absorbed by stretching the row's cards.
 */
object FitLayout {
    val wideTypes = setOf(CardType.Ecg, CardType.HrTrend, CardType.HrvTrend, CardType.PelvicTrend, CardType.ResponseTimeline, CardType.Cardiac, CardType.QuickMarks)

    fun span(type: CardType, units: Int) = if (type in wideTypes) minOf(2, units) else 1

    /** The card's span: the user's choice when set (capped to the row), otherwise the default. */
    fun span(slot: CardSlot, units: Int) = if (slot.fitSpan > 0) slot.fitSpan.coerceIn(1, units) else span(slot.type, units)

    /** Row-height multiplier the user chose (1 = normal), within 0.5–3×. */
    fun heightFactor(slot: CardSlot): Float = if (slot.fitHeight > 0) (slot.fitHeight / 100f).coerceIn(0.5f, 3f) else 1f

    /** Rows of slots in order, honoring each card's span (same packing as [rows]). */
    fun slotRows(cards: List<CardSlot>, units: Int): List<List<CardSlot>> {
        val left = cards.toMutableList()
        val rows = mutableListOf<List<CardSlot>>()
        while (left.isNotEmpty()) {
            val row = mutableListOf<CardSlot>()
            var used = 0
            while (used < units) {
                val next = left.firstOrNull { span(it, units) <= units - used } ?: break
                left.remove(next); row += next; used += span(next, units)
            }
            if (row.isEmpty()) { val f = left.removeAt(0); row += f }
            rows += row
        }
        return rows
    }

    /** No row may be squeezed below this (title, number and a line of stats stay readable). */
    const val MIN_ROW_DP = 80f

    /** True if the smallest row stays readable or doesn't get smaller. Pure; unit-tested. */
    fun resizeAllowed(shortestBefore: Float, shortestAfter: Float): Boolean =
        shortestAfter >= MIN_ROW_DP || shortestAfter >= shortestBefore - 0.5f

    /** Height (dp) of the shortest row when these cards share [heightDp]. Pure; unit-tested. */
    fun shortestRowDp(cards: List<CardSlot>, units: Int, heightDp: Float, gapDp: Float): Float {
        val rows = slotRows(cards, units)
        if (rows.isEmpty()) return heightDp
        val needs = rows.map { r -> r.maxOf { rowNeed(it.type) * heightFactor(it) } }
        val room = heightDp - gapDp * (rows.size - 1)
        return room * needs.min() / needs.sum()
    }

    /**
     * Growing [grown] on a phone board that never scrolls: when that would leave some row shorter than [MIN_ROW_DP],
     * the tallest other row gives up a quarter of its height at a time (never under half its usual height) until
     * everything is readable again. Returns the cards as far as that got; the caller still checks the result.
     * [cards] are the visible cards in board order. Pure; unit-tested.
     */
    fun makeRoom(cards: List<CardSlot>, grown: CardType, units: Int, heightDp: Float, gapDp: Float): List<CardSlot> {
        var c = cards
        repeat(48) {
            if (shortestRowDp(c, units, heightDp, gapDp) >= MIN_ROW_DP) return c
            val rows = slotRows(c, units)
            val need = { s: CardSlot -> rowNeed(s.type) * heightFactor(s) }
            val donor = rows.filter { r -> r.none { it.type == grown } && r.any { heightFactor(it) > 0.5f } }
                .maxByOrNull { r -> r.maxOf(need) } ?: return c
            val tallest = donor.maxOf(need)
            val shrink = donor.filter { need(it) >= tallest - 0.01f && heightFactor(it) > 0.5f }.map { it.type }.toSet()
            c = c.map { s ->
                if (s.type in shrink) s.copy(fitHeight = (maxOf(0.5f, heightFactor(s) - 0.25f) * 100).toInt()) else s
            }
        }
        return c
    }

    fun bestUnitsFor(cards: List<CardSlot>, widthDp: Float, heightDp: Float): Int =
        (2..6).maxBy { u -> minOf(widthDp / u / 1.5f, heightDp / slotRows(cards, u).size.coerceAtLeast(1)) }

    /** Relative row height a card needs on a phone (its design height, kept within a sensible band). */
    fun rowNeed(type: CardType): Float = designSize(type).second.coerceIn(170f, 300f)

    fun rows(cards: List<CardType>, units: Int): List<List<CardType>> {
        val left = cards.toMutableList()
        val rows = mutableListOf<List<CardType>>()
        while (left.isNotEmpty()) {
            val row = mutableListOf<CardType>()
            var used = 0
            while (used < units) {
                val next = left.firstOrNull { span(it, units) <= units - used } ?: break
                // Keep order unless the very next card doesn't fit (then pull a smaller one forward).
                left.remove(next)
                row += next
                used += span(next, units)
            }
            rows += row
        }
        return rows
    }

    /**
     * Picks how many slots per row (2–6) give the biggest readable tiles for this screen: each candidate is scored by
     * the smaller of tile height and tile width ÷ 1.5 (cards read best a little wider than tall).
     */
    fun bestUnits(cards: List<CardType>, widthDp: Float, heightDp: Float): Int =
        (2..6).maxBy { u -> minOf(widthDp / u / 1.5f, heightDp / rows(cards, u).size.coerceAtLeast(1)) }

    private fun compactSlots(order: List<CardType>, hidden: List<CardType>): List<CardSlot> =
        order.mapIndexed { i, t -> CardSlot(t, 0, i, t.minW, t.minH) } +
            hidden.mapIndexed { i, t -> CardSlot(t, 0, order.size + i, t.minW, t.minH, visible = false) }

    val monitorDefaults = compactSlots(
        listOf(CardType.HeartRate, CardType.Stress, CardType.Ecg, CardType.Hrv, CardType.Load, CardType.Pelvic, CardType.BloodPressure, CardType.HrTrend),
        listOf(CardType.HrvTrend, CardType.PelvicTrend, CardType.Glucose, CardType.SpO2, CardType.Body, CardType.Emg, CardType.Howl)
    )

    val responseDefaults = compactSlots(
        // 0.58: HR and HRV are on the Monitor board; here they're in the Cardiac timeline, once.
        listOf(CardType.Phase, CardType.NearClimax, CardType.Howl, CardType.Pelvic, CardType.Cardiac, CardType.ResponseTimeline, CardType.QuickMarks, CardType.Recovery),
        listOf(CardType.Matrix, CardType.Emg, CardType.HeartRate, CardType.Hrv, CardType.Respiration, CardType.Load,
            CardType.Ecg, CardType.BloodPressure, CardType.PelvicTrend, CardType.HrTrend)
    )
}
