package com.pulsepointlabs.sarahmonitor.overlay

import com.pulsepointlabs.sarahmonitor.core.Pressure

/** What changes an overlay's shape: the session kind, which sensors are in use, and the EMG channel names. */
data class ShapeContext(
    val exploring: Boolean = false,
    val climaxLogic: Boolean = true,
    val tension: Boolean = true,
    val emgNames: List<String> = listOf("Sensor 1", "Sensor 2")
)

/**
 * Every overlay's fixed shape: one name (the same at every size and on its pill), its unit, its widest reading, its
 * state words and its readings in the order they drop out (last first). Pure; unit-tested.
 */
object TileShapes {
    /** The phase words a Phase overlay sizes for: the longest short form, so the word's size never jumps. */
    const val PHASE_TEMPLATE = "Approaching"
    const val EXPLORE_TEMPLATE = "Responding"

    fun of(kind: OverlayKind, c: ShapeContext = ShapeContext()): TileShape? = when (kind) {
        OverlayKind.HeartRate -> TileShape(
            "HR", "bpm", "000", arrows = true, wordTemplate = "Very high",
            chips = listOf(TileChip("Avg", "000"), TileChip("Max", "000"), TileChip("Min", "000"), TileChip("RMSSD", "000"), TileChip("Load", "000")),
            trend = TileTrend.Spark, pillChip = TileChip("Avg", "000")
        )
        OverlayKind.Hrv -> TileShape(
            "HRV", "RMSSD ms", "000", arrows = true, wordTemplate = "Very low",
            chips = listOf(TileChip("SDNN", "000"), TileChip("pNN50", "100%")),
            trend = TileTrend.Spark, pillChip = TileChip("SDNN", "000")
        )
        OverlayKind.Load -> TileShape(
            "LOAD", "0–100", "100", arrows = true, wordTemplate = "Elevated",
            chips = listOf(TileChip("HR", "100%"), TileChip("HRV", "100%")),
            trend = TileTrend.Spark, pillChip = TileChip("HR", "100%")
        )
        OverlayKind.Stress -> TileShape(
            "STRESS", "0–100", "100", arrows = true, wordTemplate = "Elevated",
            // 0.64: Moving reads a word (Still … Vigorous); it was sized for "100" and spilled out of its chip.
            chips = StressChips.labels(c.tension).map { TileChip(it, StressChips.template(it)) },
            trend = TileTrend.Spark, pillChip = TileChip("HRV", "100")
        )
        OverlayKind.BloodPressure -> TileShape(
            "BP", "mmHg", "000/000", arrows = true, wordTemplate = "Elevated",
            chips = listOf(TileChip("Pulse", "000"), TileChip("Taken", "just now"), TileChip("MAP", "000"), TileChip("Vs first", "+00"), TileChip("Readings", "00")),
            trend = TileTrend.Spark, pillChip = TileChip("Taken", "just now")
        )
        OverlayKind.Pelvic -> TileShape(
            "PELVIC", Pressure.label, "00.0", arrows = true, wordTemplate = "Check sensor",
            chips = listOf(TileChip("Pulses", "00/min"), TileChip("Tone", "00.0"), TileChip("30 s peak", "00.0")),
            trend = TileTrend.Spark, pillChip = TileChip("Pulses", "00/min")
        )
        OverlayKind.Phase -> TileShape(
            "PHASE", "00:00", if (c.exploring) EXPLORE_TEMPLATE else PHASE_TEMPLATE, heroIsWord = true, arrows = false, wordTemplate = null,
            chips = listOf(TileChip("Arousal", "100"), TileChip("HR", "+00")) +
                if (c.climaxLogic) listOf(TileChip("Builds", "00"), TileChip("Climax", "just now")) else emptyList(),
            trend = TileTrend.Spark, pillChip = TileChip("Arousal", "100")
        )
        OverlayKind.NearClimax -> TileShape(
            "NEAR CLIMAX", "0–100", "100", arrows = true, wordTemplate = "Very close",
            chips = listOf(
                TileChip("Plateau", "100"), TileChip("HR", "+00"), TileChip("HRV", "100%"),
                TileChip("Breath", "00"), TileChip("Builds", "00"), TileChip("Strokes", "000")
            ),
            trend = TileTrend.Spark, pillChip = TileChip("Plateau", "100")
        )
        OverlayKind.Respiration -> TileShape(
            "BREATHING", "/min", "00", arrows = true, wordTemplate = "Very fast",
            chips = listOf(TileChip("Pattern", "Shallow"), TileChip("Position", "Right side"), TileChip("Moving", StressChips.ACTIVITY_TEMPLATE), TileChip("Strokes", "000/m")),
            trend = TileTrend.Spark, pillChip = TileChip("Pattern", "Shallow")
        )
        OverlayKind.Emg -> TileShape(
            "EMG", "% hold", "100", arrows = true, wordTemplate = "Relaxed",
            chips = c.emgNames.take(2).map { TileChip(chipName(it), "100%") },
            trend = TileTrend.Spark, pillChip = TileChip(chipName(c.emgNames.firstOrNull() ?: "Sensor 1"), "100%")
        )
        OverlayKind.Ecg -> TileShape(
            "ECG", "bpm", "000", arrows = true, wordTemplate = "Very high",
            chips = listOf(TileChip("RR", "0000 ms"), TileChip("Avg", "000")),
            trend = TileTrend.Wave, pillChip = TileChip("RR", "0000 ms")
        )
        OverlayKind.MarkEvent -> null
    }

    /** An EMG channel's name as a chip label: short, one line. */
    fun chipName(name: String): String = name.trim().let { if (it.length <= 8) it else it.take(7).trimEnd() + "." }
}

/** The stress drivers as chips: short one-word labels in the stress card's fixed order. */
object StressChips {
    /** Component key → chip label. */
    val KEYS = listOf("hrv" to "HRV", "hr" to "Heart", "breath" to "Breath", "tension" to "Pelvic", "activity" to "Moving")

    fun labels(tension: Boolean): List<String> = KEYS.filter { tension || it.first != "tension" }.map { it.second }

    /** The widest value a chip shows: numbers for the drivers, the longest activity word for Moving (same as Breathing's). */
    fun template(label: String): String = when (label) { "Moving" -> ACTIVITY_TEMPLATE; "Pelvic" -> "100%"; else -> "100" }
    val ACTIVITY_TEMPLATE: String = com.pulsepointlabs.sarahmonitor.core.Activity.entries.maxBy { it.label.length }.label

    /** Still reads calm, moving reads amber (heart rate and breathing are partly exertion then), the same on every overlay. */
    fun activityColor(a: com.pulsepointlabs.sarahmonitor.core.Activity?): androidx.compose.ui.graphics.Color? = when {
        a == null -> null
        a == com.pulsepointlabs.sarahmonitor.core.Activity.Still -> com.pulsepointlabs.sarahmonitor.ui.MonitorColors.good
        a.moving -> com.pulsepointlabs.sarahmonitor.ui.MonitorColors.warn
        else -> null
    }

    /**
     * What a chip reads. Activity is context, never scored, so it reads what the strap says he's doing (0.63.1: the
     * 0.60 "real values" change showed "--" for any unscored driver, and Moving went blank for good). Pure; tested.
     */
    fun text(key: String, c: com.pulsepointlabs.sarahmonitor.core.StressComponent?, activity: com.pulsepointlabs.sarahmonitor.core.Activity?): String =
        if (key == "activity") activity?.label ?: "--" else c?.takeIf { it.score != null }?.shown ?: "--"
}
