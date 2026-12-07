package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.SarahControls
import com.pulsepointlabs.sarahmonitor.core.SarahControls.Change
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SarahControlsTest {
    private val now = mapOf("voice_volume" to "130", "overlay_opacity" to "80", "alert_volume" to "90", "beep_volume" to "80")
    private fun parse(s: String) = SarahControls.parseLocal(s) { now[it] }

    @Test fun overlaysShowAndHide() {
        assertEquals(listOf(Change("overlays", "off")), parse("hide the overlays"))
        assertEquals(listOf(Change("overlays", "on")), parse("Can you show the overlays, please?"))
        assertEquals(listOf(Change("overlays", "on")), parse("turn the overlays back on"))
        assertEquals(listOf(Change("overlay_hrv", "off")), parse("Turn off the HRV overlay."))
        assertEquals(listOf(Change("overlay_heart_rate", "on")), parse("show the heart rate overlay"))
        assertEquals(listOf(Change("overlay_blood_pressure", "off")), parse("hide the blood pressure overlay"))
    }

    @Test fun overlayOpacity() {
        assertEquals(listOf(Change("overlay_opacity", "50")), parse("overlays at 50 percent"))
        assertEquals(listOf(Change("overlay_opacity", "75")), parse("set the overlay opacity to seventy five percent"))
        assertEquals(listOf(Change("overlay_opacity", "60")), parse("make the overlays more see-through"))
        assertEquals(listOf(Change("overlay_opacity", "100")), parse("make the overlays fully opaque"))
    }

    @Test fun volumes() {
        assertEquals(listOf(Change("voice_volume", "150")), parse("louder"))
        assertEquals(listOf(Change("voice_volume", "110")), parse("Talk quieter."))
        assertEquals(listOf(Change("voice_volume", "150")), parse("set your volume to 150"))
        assertEquals(listOf(Change("alert_volume", "80")), parse("turn the alerts down a little"))
        assertEquals(listOf(Change("beep_volume", "100")), parse("turn the beep up"))
    }

    @Test fun switches() {
        assertEquals(listOf(Change("alerts", "off")), parse("mute the alerts"))
        assertEquals(listOf(Change("alerts", "on")), parse("turn the alerts back on"))
        assertEquals(listOf(Change("heartbeat_beep", "off")), parse("turn the beep off"))
        assertEquals(listOf(Change("always_listening", "off")), parse("turn off always listening"))
        assertEquals(listOf(Change("popups", "off")), parse("turn off the pop-ups"))
    }

    @Test fun notesAreNotSettings() {
        assertNull(parse("I'm getting softer"))
        assertNull(parse("the volume is at 500 cc"))
        assertNull(parse("increase the volume to 750 ml"))
        assertNull(parse("don't hide the overlays"))
        assertNull(parse("heart rate is up"))
        assertNull(parse("turn it down"))
        assertNull(parse("that feedback was off"))
        assertFalse(SarahControls.soundsLikeSetting("feeling pretty relaxed"))
        assertFalse(SarahControls.soundsLikeSetting("instilled 500 ml, the volume feels good"))
        assertTrue(SarahControls.soundsLikeSetting("set the high heart rate alert to tone only"))
        assertTrue(SarahControls.soundsLikeSetting("change your feedback style to minimal"))
    }

    @Test fun valuesAreChecked() {
        assertEquals("100", SarahControls.normalize(SarahControls.Kind.Percent, 20, 100, emptyList(), "140%"))
        assertEquals("20", SarahControls.normalize(SarahControls.Kind.Percent, 20, 100, emptyList(), "5"))
        assertEquals("Tone", SarahControls.normalize(SarahControls.Kind.Choice, 0, 0, listOf("Off", "Tone"), "tone"))
        assertNull(SarahControls.normalize(SarahControls.Kind.Choice, 0, 0, listOf("Off", "Tone"), "loud"))
        assertEquals("on", SarahControls.normalize(SarahControls.Kind.Toggle, 0, 0, emptyList(), "On"))
        assertEquals(75, SarahControls.percentIn("seventy five percent"))
    }

    @Test fun claudesAnswerIsChecked() {
        val list = listOf(
            SarahControls.Control("alert_high_hr", "The high heart rate alert", SarahControls.Kind.Choice, options = listOf("Off", "Tone", "Voice", "Both"), get = { "Voice" }, set = { _, _ -> }),
            SarahControls.Control("voice_volume", "My voice", SarahControls.Kind.Percent, 10, 200, get = { "130" }, set = { _, _ -> })
        )
        val ok = SarahControls.parseClaude("""{"changes":[{"id":"alert_high_hr","value":"tone"},{"id":"made_up","value":"on"},{"id":"voice_volume","value":"900"}],"say":"Done."}""", list)!!
        assertEquals(listOf(Change("alert_high_hr", "Tone"), Change("voice_volume", "200")), ok.first)
        assertNull(SarahControls.parseClaude("""{"changes":[]}""", list))
        val no = SarahControls.parseClaude("""{"changes":[],"unsupported":true,"say":"I can't change that one yet."}""", list)!!
        assertTrue(no.first.isEmpty())
        assertEquals("I can't change that one yet.", no.second)
    }

    @Test fun severalSwitchesInOneBreath() {
        // 0.51: only the last one used to take ("…and relaxation coaching" turned off live feedback instead).
        assertEquals(listOf(Change("stress_announce", "off"), Change("stress_relax", "off")),
            parse("turn off stress announcements and relaxation coaching"))
        assertEquals(listOf(Change("alerts", "off"), Change("heartbeat_beep", "off")), parse("mute the alerts and the beep"))
    }
}
