package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.home.HomeBundle
import com.pulsepointlabs.sarahmonitor.session.MarkerEntity
import com.pulsepointlabs.sarahmonitor.session.SessionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.StringWriter

/** 0.44.0: what the phone sends the home base. Synthetic rows only. */
class HomeBundleTest {
    private val s = SessionEntity("s1", "Session · test", 1_000L, 61_000L, averageHr = 70.0, category = "General")
    private val m = MarkerEntity("m1", "s1", 5_000L, "activity", "Activity", note = "On the porch, resting")

    @Test fun aSessionIsSentAgainOnlyWhenSomethingChanged() {
        val fp = HomeBundle.fingerprint(s, listOf(m), emptyList())
        assertEquals(fp, HomeBundle.fingerprint(s.copy(), listOf(m.copy()), emptyList()))
        // A wrap-up, a renamed session or an edited note sends it again.
        assertNotEquals(fp, HomeBundle.fingerprint(s.copy(details = "{\"wrap\":1}"), listOf(m), emptyList()))
        assertNotEquals(fp, HomeBundle.fingerprint(s.copy(title = "Porch night"), listOf(m), emptyList()))
        assertNotEquals(fp, HomeBundle.fingerprint(s, listOf(m.copy(note = "On the porch")), emptyList()))
    }

    @Test fun csvCellsStayInTheirColumns() {
        val w = StringWriter()
        HomeBundle.Row(w).row(1L, 72, null, Double.NaN, true, "rejected, too short", "said \"hi\"")
        assertEquals("1,72,,,true,\"rejected, too short\",\"said \"\"hi\"\"\"\n", w.toString())
    }

    @Test fun theSessionRowCarriesWhatThePcShows() {
        val j = HomeBundle.sessionJson(s, "General")
        assertEquals("General", j.getString("categoryLabel"))
        assertEquals(61_000L, j.getLong("endTimeMs"))
        assertEquals(true, j.isNull("rmssdMs"))
    }
}
