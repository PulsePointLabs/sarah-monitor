package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.response.AppChanges
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** 0.70.7: Sarah reads release notes: title, date, notes, no co-author line. */
class AppChangesTest {
    @Test fun releaseNotesReadCleanly() {
        val gh = JSONArray().put(JSONObject().put("commit", JSONObject()
            .put("message", "0.70.6: a problem report\n\nWhat changed\n- one thing\n\nCo-Authored-By: Someone <x@y>")
            .put("author", JSONObject().put("date", "2026-12-12T08:00:00Z"))))
        val out = JSONObject(AppChanges.format(gh)).getJSONArray("newest_first").getJSONObject(0)
        assertEquals("0.70.6: a problem report", out.getString("release"))
        assertEquals("2026-12-12", out.getString("date"))
        assertFalse(out.getString("notes").contains("Co-Authored"))
    }
}
