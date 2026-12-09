package com.pulsepointlabs.sarahmonitor.session

/**
 * Putting the CIVET pressure sensor in and taking it out, as planned. That is routine placement, not a sensor
 * problem: "Sarah, inserting the sensor", "sensor fully inserted and inflated", "deflating and removing the sensor".
 *
 * Before 0.55 there was only one sensor type ("Sensor problem"), so Claude filed every placement note under it. Each
 * one then cut 30 seconds out of the pressure analysis, showed up as a fault in the report, and (live) stopped pressure
 * analysis until he recalibrated. Now:
 * - a placement note is filed as [TYPE] ("Sensor in / out"), live and from the keyword reading ([fix]);
 * - older notes are re-read the same way when a session is loaded ([normalize]): nothing in the database changes;
 * - the review treats the moments around placement as "Sensor being placed": not analysed, but not a fault either
 *   ([windows]), and a live stop that a placement note caused is undone after the sensor was in place.
 *
 * A real problem still is one: "the probe slipped out again", "the sensor moved", "the balloon deflated on its own",
 * "re-seating the sensor".
 */
object SensorPlacement {
    const val TYPE = "sensor_placement"
    const val LABEL = "Sensor in / out"

    /** After the sensor goes in, the signal is still settling for this long. */
    const val SETTLE_MS = 20_000L
    /** Placement notes this close together are one placement ("inserting the sensor" … "fully inserted and inflated"). */
    const val SAME_PLACEMENT_MS = 5 * 60_000L

    enum class Kind { In, Out }

    private val SENSOR = Regex("\\b(probes?|sensors?|civet|pressure (?:sensor|probe)|balloon)\\b")
    private val NAMES_SENSOR = Regex("\\b(probes?|sensors?|civet)\\b")

    // Going in: inserting, putting it in, in place, seated, positioned, inflating (the first time).
    private val IN = Regex(
        "\\b(insert(?:ing|ed|ion|s)?|putting (?:it |the \\w+ )?in|put (?:it |the \\w+ )?in|going in|(?:is |it's |now )?in place|" +
            "(?:fully|all the way|now|is|it's|sensor|probe)\\s+in\\b|seated|placed|positioned|seating|placing|positioning|inflat(?:e|es|ing|ed)|pump(?:ing|ed)? (?:it )?up)"
    )
    // Coming out on purpose: deflating, removing, taking it out, pulling it out.
    private val OUT = Regex(
        "\\b(deflat(?:e|ing)|(?:i|i've|i have|just) deflated|deflated and|remov(?:e|es|ing|ed|al)|tak(?:e|ing|en) (?:it |the \\w+ )?out|took (?:it |the \\w+ )?out|" +
            "pull(?:ing)? (?:it |the \\w+ )?out|pulled (?:it |the \\w+ )?out|withdraw(?:ing|n)?)"
    )
    // A problem with it, which is never placement.
    private val PROBLEM = Regex(
        "\\b(slip(?:ped|ping|s)?|fell|fall(?:ing|s|en)?|came out|com(?:e|ing) out|pop(?:ped|ping|s)? out|moved|moving|shift(?:ed|ing)|dislodg\\w*|" +
            "leak\\w*|los(?:t|ing) (?:pressure|air|the seal|seal)|re-?seat\\w*|re-?inflat\\w*|re-?insert\\w*|again|problem|issue|wrong|broke|" +
            "not reading|isn't reading|stopped reading|on its own|by itself)\\b" +
            "|\\b(?:probe|sensor|civet|balloon)\\s+(?:has\\s+|just\\s+|is\\s+|got\\s+)?deflated\\b"
    )

    /** Which way a note about the sensor goes, or null when it isn't routine placement. Pure; unit-tested. */
    fun kind(note: String): Kind? {
        val c = note.lowercase().replace('’', '\'')
        if (!SENSOR.containsMatchIn(c) || PROBLEM.containsMatchIn(c)) return null
        return when {
            OUT.containsMatchIn(c) -> Kind.Out
            IN.containsMatchIn(c) -> Kind.In
            else -> null
        }
    }

    fun isPlacement(note: String): Boolean = kind(note) != null

    /** Procedure-step types a sensor note picks up from the keyword reading; placement replaces them. */
    private val STEP_TYPES = setOf("insert", "seated", "balloon", "remove", "prep")

    /**
     * Types for a spoken note, with placement fixed: a placement note filed as "Sensor problem" (or as a procedure
     * step or a plain event, when it names the sensor) becomes [TYPE]. Everything else is left alone. Pure; unit-tested.
     */
    fun fix(types: Set<String>, note: String, allowed: Set<String>): Set<String> {
        if (TYPE !in allowed || kind(note) == null) return types
        val namesSensor = NAMES_SENSOR.containsMatchIn(note.lowercase())
        val wasProblem = "sensor_issue" in types
        if (!wasProblem && !(namesSensor && (types.any { it in STEP_TYPES } || types == setOf("event")))) return types
        val kept = types - "sensor_issue" - (if (namesSensor) STEP_TYPES else emptySet()) - "event"
        return kept + TYPE
    }

    /** A saved marker as it should read now (older placement notes filed as "Sensor problem"). Pure; unit-tested. */
    fun normalize(m: MarkerEntity): MarkerEntity {
        val types = MarkerTypes.split(m.types)
        if ("sensor_issue" !in types) return m
        if (kind(words(m)) == null) return m
        val fixed = types - "sensor_issue" + TYPE
        val label = if (m.label.isBlank() || m.label == MarkerTypes.label(types)) MarkerTypes.label(fixed) else m.label
        return m.copy(types = MarkerTypes.join(fixed), label = label)
    }

    fun normalize(markers: List<MarkerEntity>): List<MarkerEntity> = markers.map { normalize(it) }

    /** What he said: the note, plus a label he wrote himself (a type's own label, "Sensor problem", says nothing). */
    private fun words(m: MarkerEntity): String {
        val ownLabel = m.label.takeIf { l -> l.isNotBlank() && MarkerTypes.all.none { it.label == l } && l != MarkerTypes.label(MarkerTypes.split(m.types)) }
        return listOfNotNull(m.note.takeIf { it.isNotBlank() }, ownLabel).joinToString(" ")
    }

    /** A stretch of pressure taken up by placing or removing the sensor. */
    data class Window(val kind: Kind, val startMs: Long, val endMs: Long, val markerMs: List<Long>)

    /**
     * When the sensor was being placed: from the first "going in" note to [SETTLE_MS] after the last one close to it
     * (or its marked range), and from a "coming out" note to the end (or until it goes back in). Pure; unit-tested.
     */
    fun windows(markers: List<MarkerEntity>, sessionEndMs: Long): List<Window> {
        val placed = markers.filter { TYPE in MarkerTypes.split(it.types) }
            .map { m -> m to (kind(words(m)) ?: Kind.In) }
            .sortedBy { it.first.timestampMs }
        val out = mutableListOf<Window>()
        var i = 0
        while (i < placed.size) {
            val (m, k) = placed[i]
            if (k == Kind.Out) {
                val back = placed.drop(i + 1).firstOrNull { it.second == Kind.In }?.first?.timestampMs
                out += Window(Kind.Out, m.timestampMs, back ?: maxOf(sessionEndMs, m.timestampMs), listOf(m.timestampMs))
                i++
                continue
            }
            var j = i
            while (j + 1 < placed.size && placed[j + 1].second == Kind.In &&
                placed[j + 1].first.timestampMs - placed[j].first.timestampMs <= SAME_PLACEMENT_MS) j++
            val run = placed.subList(i, j + 1).map { it.first }
            val end = run.maxOf { it.endTimeMs?.takeIf { e -> e > it.timestampMs } ?: (it.timestampMs + SETTLE_MS) }
            out += Window(Kind.In, run.first().timestampMs, end, run.map { it.timestampMs })
            i = j + 1
        }
        return out
    }
}
