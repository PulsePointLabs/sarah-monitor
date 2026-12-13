package com.pulsepointlabs.sarahmonitor.live

import com.pulsepointlabs.sarahmonitor.core.StressEstimator
import com.pulsepointlabs.sarahmonitor.core.StressEvent
import com.pulsepointlabs.sarahmonitor.core.StressReading
import com.pulsepointlabs.sarahmonitor.core.StressShift
import com.pulsepointlabs.sarahmonitor.core.StressVoice
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 0.71, local only: runs his real logged check-ins through the new number handling and the built-in lines. Skipped
 * unless SARAH_DIAG_FILE points at a sarah-diag.txt (and SARAH_VOICE_FILE at a sarah-voice.txt). Nothing of his is in
 * the repo: the output goes to build/live-probe/real-checkins.txt.
 */
class RealCheckInsProbe {
    @Test fun hisRealCheckInsReadCleanly() {
        val diag = System.getenv("SARAH_DIAG_FILE")?.let(::File)
        assumeTrue("no diag file", diag?.exists() == true)
        val out = StringBuilder()
        val problems = mutableListOf<String>()
        val spelled = Regex("(?i)\\b(?:from|to|around|at|near|of|about)\\s+(twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)(-\\w+)?\\b")
        var mixedBefore = 0
        diag!!.readLines().filter { it.contains("| speech | asked |") }.forEach { line ->
            val text = Regex("text=\"(.*?)\" urgent=").find(line)?.groupValues?.get(1) ?: return@forEach
            if (!text.contains("{stress")) return@forEach
            if (spelled.containsMatchIn(text)) mixedBefore++
            val fixed = StressVoice.digits(text)
            out.append(text).append("\n  -> ").append(fixed).append('\n')
            if (spelled.containsMatchIn(fixed)) problems += "still spelled: $fixed"
        }
        out.append("\nLines that mixed digits and words before: $mixedBefore\n")
        // The built-in line for every real "rising, now N, calm" from the voice log.
        System.getenv("SARAH_VOICE_FILE")?.let(::File)?.takeIf { it.exists() }?.readLines()?.forEach { l ->
            val m = Regex("said: \"Stress is rising, now (\\d+), (\\w+)\\.\"").find(l) ?: return@forEach
            val to = m.groupValues[1].toInt()
            val e = StressEvent(StressShift.Rising, (to - 12).coerceAtLeast(0), to, StressEstimator.level(to))
            val now = StressVoice.localLine(e, StressReading(score = to, level = StressEstimator.level(to)), announce = true, relax = false)!!
            val said = com.pulsepointlabs.sarahmonitor.audio.LiveSlots.resolve(now) { null }
            out.append("was: ${m.value}\n  now: $said\n")
            if (said.contains("rising") && said.contains("calm")) problems += "rising and calm: $said"
        }
        File("build/live-probe").mkdirs()
        File("build/live-probe/real-checkins.txt").writeText(out.toString() + (if (problems.isEmpty()) "" else "\nPROBLEMS:\n" + problems.joinToString("\n")))
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }
}
