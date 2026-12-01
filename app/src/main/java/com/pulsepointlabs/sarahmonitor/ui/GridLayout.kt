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
        CardSlot(CardType.SarahLive, 18, 0, 6, 4),
        CardSlot(CardType.Matrix, 0, 4, 6, 4),
        CardSlot(CardType.Hrv, 6, 4, 6, 4),
        CardSlot(CardType.QuickMarks, 18, 4, 6, 4),
        CardSlot(CardType.ResponseTimeline, 0, 8, 12, 4),
        CardSlot(CardType.Emg, 12, 8, 6, 4),
        CardSlot(CardType.Recovery, 18, 8, 3, 4),
        CardSlot(CardType.Respiration, 21, 8, 3, 4),
        CardSlot(CardType.Cardiac, 0, 12, 12, 4),
        CardSlot(CardType.HeartRate, 12, 12, 6, 4),
        CardSlot(CardType.Load, 18, 12, 6, 4),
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
        fun shapeOk(i: Int, c: CardSlot) = c.h <= start[i].h || c.h <= c.w * 1.6
        fun free(i: Int, c: CardSlot) = c.x >= 0 && c.right <= COLUMNS && c.y >= 0 && c.bottom <= bottom &&
            out.indices.none { j -> j != i && out[j].visible && out[j].overlaps(c) } && fillable(start[i], c) && shapeOk(i, c)
        val grows = listOf<(CardSlot) -> CardSlot>(
            { it.copy(w = it.w + 1) }, { it.copy(x = it.x - 1, w = it.w + 1) }, { it.copy(h = it.h + 1) }, { it.copy(y = it.y - 1, h = it.h + 1) }
        )
        grows.forEach { grow ->
            out.indices.filter { out[it].visible && out[it].type != fixed }.sortedByDescending { out[it].y }.forEach { i ->
                var c = out[i]
                while (free(i, grow(c))) c = grow(c)
                out[i] = c
            }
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
        listOf(CardType.Phase, CardType.NearClimax, CardType.Howl, CardType.Pelvic, CardType.HeartRate, CardType.ResponseTimeline, CardType.SarahLive, CardType.Hrv),
        listOf(CardType.QuickMarks, CardType.Matrix, CardType.Emg, CardType.Recovery, CardType.Respiration, CardType.Cardiac, CardType.Load,
            CardType.Ecg, CardType.BloodPressure, CardType.PelvicTrend, CardType.HrTrend)
    )
}
