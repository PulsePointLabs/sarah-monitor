package com.pulsepointlabs.sarahhome

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.71: on the home base too, a straight cath is never a sexual session, and sample sessions aren't his history. */
class SessionKindPcTest {
    private fun s(category: String, details: String?, title: String = "") =
        JSONObject().put("category", category).put("title", title).put("details", details ?: JSONObject.NULL)

    @Test fun aStraightCathIsAProcedure() {
        val o = SessionKindPc.describe(JSONObject(), s("Exploration", """{"v":1,"activities":["StraightCath"]}"""))
        assertEquals(false, o.getBoolean("sexual_activity"))
        assertEquals("Straight catheter", o.getJSONArray("involves").getString(0))
    }

    @Test fun masturbatingWithAFoleyInIsSexualAndListsBoth() {
        val o = SessionKindPc.describe(JSONObject(), s("Exploration", """{"v":1,"activities":["Foley","Masturbation"]}"""))
        assertEquals(true, o.getBoolean("sexual_activity"))
        assertEquals(2, o.getJSONArray("involves").length())
    }

    @Test fun olderSessionsGoByTheirType() {
        assertEquals(true, SessionKindPc.describe(JSONObject(), s("Masturbation", null)).getBoolean("sexual_activity"))
        assertEquals(false, SessionKindPc.describe(JSONObject(), s("Exploration", null)).getBoolean("sexual_activity"))
        assertFalse(SessionKindPc.describe(JSONObject(), s("General", null)).has("sexual_activity"))
    }

    @Test fun sampleSessionsAreLeftOut() {
        assertTrue(SessionKindPc.synthetic(s("Exploration", null, "Sample exploration (synthetic)")))
        assertFalse(SessionKindPc.synthetic(s("Exploration", null, "Post-void residual")))
    }
}
