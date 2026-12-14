package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.SarahControls
import org.junit.Assert.assertEquals
import org.junit.Test

/** Dec 8: "turn off all sounds" and "turn off heartbeat beat" were filed as notes and changed nothing. */
class AllSoundsOffTest {
    private fun ids(said: String) = SarahControls.parseLocal(said) { "on" }?.map { "${it.id}=${it.value}" }?.sorted()

    @Test fun allSoundsMeansEverySoundTheAppMakesOnItsOwn() {
        assertEquals(listOf("alerts=off", "heartbeat_beep=off", "stress_announce=off", "stress_relax=off"), ids("Turn off all sounds"))
        assertEquals(listOf("alerts=on", "heartbeat_beep=on", "stress_announce=on", "stress_relax=on"), ids("turn all the sounds back on"))
    }

    @Test fun heartbeatBeatIsTheBeep() {
        assertEquals(listOf("heartbeat_beep=off"), ids("Turn off heartbeat beat"))
        assertEquals(listOf("heartbeat_beep=on"), ids("Turn on heartbeat beep"))
    }
}
