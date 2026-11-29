package com.pulsepointlabs.sarahmonitor

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * He doesn't edge: his near-climax builds are involuntary. The word keeps coming back, so this fails if any string the
 * app shows, says or sends (labels, Sarah's prompts, exports) uses "edge"/"edging". Allowed: regex patterns that read
 * his own words (he may still say it) and plain geometry ("screen edge", "edge to edge").
 */
class NoEdgingWordsTest {
    private val word = Regex("(?i)\\bedg(e|es|ed|ing)\\b")
    private val geometry = Regex("(?i)(screen|left|right|top|bottom|card|outer|leading|trailing|live|its|the board's|nearby|a neighbor's) edges?|edge[ -]to[ -]edge|edges? (of|and|snap|too)|onto (nearby )?edges")

    private fun literals(src: String): List<String> {
        val out = mutableListOf<String>()
        Regex("\"\"\"([\\s\\S]*?)\"\"\"").findAll(src).forEach { out += it.groupValues[1] }
        val noRaw = src.replace(Regex("\"\"\"[\\s\\S]*?\"\"\""), "")
        noRaw.lines().forEach { line ->
            val t = line.trimStart()
            if (t.startsWith("*") || t.startsWith("/*") || t.startsWith("//")) return@forEach
            val code = line.substringBefore(" //")
            Regex("\"((?:\\\\.|[^\"\\\\])*)\"").findAll(code).forEach { out += it.groupValues[1] }
        }
        return out
    }

    @Test fun noEdgingInAnythingUserFacing() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        val bad = root.walkTopDown().filter { it.extension == "kt" }.flatMap { f ->
            literals(f.readText()).mapNotNull { raw ->
                // Reading old saved data (the old type id, a migration query, the old wrap-up value).
                if (raw == "edge" || raw == "Edged only" || raw.contains("LIKE '%edge%'")) return@mapNotNull null
                // A regex reading what he said (he may still use the word).
                if (raw.contains("\\\\b") || raw.contains("(?:")) return@mapNotNull null
                // Telling Sarah / Claude never to call it that is the point.
                val s = raw.replace(Regex("(?i)never[^.]{0,40}?\\bedg\\w*"), "")
                val hits = word.findAll(s).filter { m -> !geometry.containsMatchIn(s.substring(maxOf(0, m.range.first - 20), minOf(s.length, m.range.last + 12))) }
                if (hits.any()) "${f.name}: ${raw.trim().take(120)}" else null
            }
        }.toList()
        assertTrue("\"edge/edging\" in user-facing strings:\n" + bad.joinToString("\n"), bad.isEmpty())
    }
}
