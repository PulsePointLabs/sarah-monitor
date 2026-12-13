package com.pulsepointlabs.sarahmonitor.audio

import com.pulsepointlabs.sarahmonitor.core.StressEvent
import com.pulsepointlabs.sarahmonitor.core.StressLevel
import com.pulsepointlabs.sarahmonitor.core.StressReading
import com.pulsepointlabs.sarahmonitor.core.StressShift
import com.pulsepointlabs.sarahmonitor.core.StressVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.65: the numbers Sarah says are the ones on screen as she says them. */
class LiveSlotsTest {
    @Test fun eachNumberIsReadWhenSheGetsToIt() {
        // The line was written when stress read 54; by the time she reaches the number it reads 58.
        var screen = 54.0
        val line = StressVoice.localLine(StressEvent(StressShift.Rising, 30, 54, StressLevel.Elevated), StressReading(score = 54), announce = true, relax = false)!!
        val parts = LiveSlots.parse(line)
        val reading = LiveSlots.Reading { k -> if (k == "stress") screen else null }
        val said = StringBuilder()
        for (p in parts) {
            if (p is LiveSlots.Part.Text) { said.append(p.text); screen = 58.0 } // the words before it take time
            else said.append(reading.say(p as LiveSlots.Part.Live))
        }
        assertEquals("Stress is up from 30 to 58, elevated.", said.toString())
    }

    @Test fun aReadingAndItsChangeAddUp() {
        var hr = 121.0
        val r = LiveSlots.Reading { hr.also { hr += 3 } } // it keeps climbing while she talks
        val parts = LiveSlots.parse("Heart rate surge: {hr|121}, up {hr^93|28} in 40 seconds.").filterIsInstance<LiveSlots.Part.Live>()
        assertEquals("121", r.say(parts[0]))
        assertEquals("28", r.say(parts[1])) // the same reading, not a later one
    }

    @Test fun theLineStillReadsWhenTheStrapIsGone() {
        assertEquals("Heart rate 142, up 30 in the last minute.", LiveSlots.resolve("Heart rate {hr|142}, up {hr^112|30} in the last minute.") { null })
        // A change that no longer goes that way falls back to what was seen.
        assertEquals("up 30", LiveSlots.resolve("up {hr^112|30}") { 110.0 })
    }

    @Test fun theStressWordMatchesTheScreen() {
        assertEquals("Stress is still high, around 72.", LiveSlots.resolve("Stress is still {stresslevel|elevated}, around {stress|66}.") { 72.0 })
        assertEquals("mild", LiveSlots.resolve("{stresslevel|elevated}") { 49.0 })
    }

    @Test fun claudesLinesGetSlots() {
        assertEquals("You're up around {stress|58}, ease your shoulders.", LiveSlots.fromModel("You're up around {stress}, ease your shoulders.", "stress", "58"))
        // She wrote the digits anyway: that number becomes the slot, not a nearby one that means something else.
        assertEquals("Up to {stress|58} now. Breathe in for 4.", LiveSlots.fromModel("Up to 58 now. Breathe in for 4.", "stress", "58"))
        assertEquals("Hit 58 seconds.", LiveSlots.fromModel("Hit 58 seconds.", "stress", "58"))
        assertEquals("Peaked at 140, now {hr|128}.", LiveSlots.fromModel("Peaked at 140, now {hr}.", "hr", "128", literal = false))
        assertEquals("Peaked at 128.", LiveSlots.fromModel("Peaked at 128.", "hr", "128", literal = false))
        // Stray braces are read as words, not "brace".
        assertEquals("easy now", LiveSlots.plainBraces("{easy} now"))
        assertFalse(LiveSlots.has("{easy} now"))
        assertTrue(LiveSlots.has("now {hr}"))
    }

    @Test fun theVoicePlan() {
        assertEquals("elevated.", LivePlan.words(", elevated."))
        assertEquals("Stress is rising, now", LivePlan.words("Stress is rising, now "))
        assertEquals(45, LivePlan.pauseMs("Stress is rising, now ", ""))
        assertEquals(170, LivePlan.pauseMs("now 54", ", elevated."))
        assertEquals(330, LivePlan.pauseMs("down to 20", ". Nicely settled."))
        assertEquals("54.", LivePlan.numberClip("54", "."))
        assertEquals("54", LivePlan.numberClip("54", ", elevated."))
        // Ready ahead: the reading now first, then outward; changes never below 1.
        assertEquals(listOf("58", "59", "57"), LivePlan.candidates(LiveSlots.Part.Live("stress", null, null, null), 58.0).take(3))
        assertEquals("2", LivePlan.candidates(LiveSlots.Part.Live("hr", '^', 119.0, "2"), 121.0).first())
        assertTrue(LivePlan.candidates(LiveSlots.Part.Live("hr", '^', 119.0, "2"), 121.0).all { it.toInt() >= 1 })
        assertEquals("elevated", LivePlan.candidates(LiveSlots.Part.Live("stresslevel", null, null, null), 60.0).first())
        // Near-silence at the ends comes off; the word keeps a little lead-in.
        val pcm = ShortArray(24_000) { i -> if (i in 6_000..12_000) 5_000 else 30 }
        val t = LivePlan.trim(pcm)
        assertEquals(6_001 + 2 * 600, t.size)
    }
}
