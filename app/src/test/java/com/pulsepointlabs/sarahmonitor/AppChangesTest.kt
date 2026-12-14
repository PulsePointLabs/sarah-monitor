package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.response.AppChanges
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Sarah reads published releases; committed-but-unreleased work is labeled so she never calls it shipped (audit finding 11). */
class AppChangesTest {
    @Test fun releasesAndUnreleasedWorkReadSeparately() {
        val releases = JSONArray()
            .put(JSONObject().put("name", "Sarah Monitor 0.70.6").put("tag_name", "v0.70.6").put("published_at", "2026-12-12T08:00:00Z")
                .put("body", "0.70.6: a problem report\n\nWhat changed\n- one thing\n\nCo-Authored-By: Someone <x@y>"))
            .put(JSONObject().put("name", "draft").put("draft", true).put("body", "never shown"))
        val staged = JSONArray().put(JSONObject().put("commit", JSONObject().put("message", "Stage 0.70.7 fix\n\nbody")
            .put("author", JSONObject().put("date", "2026-12-12T09:00:00Z"))))
        val o = JSONObject(AppChanges.format(releases, staged, "phone 0.70.6"))
        val r = o.getJSONArray("published_releases_newest_first")
        assertEquals(1, r.length())
        assertEquals("0.70.6: a problem report", r.getJSONObject(0).getString("release"))
        assertEquals("2026-12-12", r.getJSONObject(0).getString("published"))
        assertFalse(r.getJSONObject(0).getString("notes").contains("Co-Authored"))
        assertEquals("Stage 0.70.7 fix", o.getJSONArray("not_released_yet").getJSONObject(0).getString("change"))
        assertEquals("phone 0.70.6", o.getString("installed_here"))
    }
}
