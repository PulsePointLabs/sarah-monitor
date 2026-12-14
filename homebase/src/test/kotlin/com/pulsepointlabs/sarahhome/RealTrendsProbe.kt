package com.pulsepointlabs.sarahhome

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Local only: Trends on a copy of his archive (SARAH_HOME_COPY). Prints counts and sample titles, no readings. */
class RealTrendsProbe {
    @Test fun trendsOnHisArchive() {
        val dir = System.getenv("SARAH_HOME_COPY")?.let(::File)
        assumeTrue(dir != null && dir.isDirectory)
        val a = Archive(dir!!)
        val t = Views.trends(a)
        val samples = Views.sessionRows(a).filter { it.optBoolean("sample") }.map { it.optString("title") }
        println("PROBE trends: ${t.getInt("eligibleSessions")} of ${a.ids().size} sessions used, ${t.getInt("samplesExcluded")} left out: $samples")
    }
}
