package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.home.HomeBase
import com.pulsepointlabs.sarahmonitor.response.MomentVitals
import com.pulsepointlabs.sarahmonitor.response.SarahMemory
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Audit finding 5: a restored chat lost voice/typed, what each line replied to and the readings strip; photo labels doubled. */
@RunWith(RobolectricTestRunner::class)
class ChatRestoreKeepsEverythingTest {
    @Test fun aLineComesBackAsItWent() {
        val v = MomentVitals(hr = 72, stress = 20, rmssd = 35.0)
        val sent = SarahMemory.Line(1_000L, "ben", "Here's the setup", "Said", listOf("p1.jpg"), via = "voice", replyTo = 900L, vitals = v)
        val back = HomeBase.memoryLine(JSONObject(HomeBase.memoryJson(sent).toString()))
        assertEquals("Here's the setup", back.text)
        assertEquals(listOf("p1.jpg"), back.photos)
        assertEquals("voice", back.via)
        assertEquals(900L, back.replyTo)
        assertEquals(72, back.vitals?.hr)
    }

    @Test fun anOlderPhotoLineLosesItsDoubledLabel() {
        val old = JSONObject().put("t", 5L).put("who", "ben").put("text", "[Sent you a photo, general] The dogs").put("photos", org.json.JSONArray(listOf("d.jpg")))
        assertEquals("The dogs", HomeBase.memoryLine(old).text)
    }
}
