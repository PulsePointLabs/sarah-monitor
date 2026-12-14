package com.pulsepointlabs.sarahhome

import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Local only: re-runs analysis on copies of his recordings (folders under SARAH_PRESSURE_COPY) and prints counts. */
class RealPressureProbe {
    @Test fun pressureOnHisRecordings() {
        val root = System.getenv("SARAH_PRESSURE_COPY")?.let(::File)
        assumeTrue(root != null && root.isDirectory)
        root!!.listFiles()!!.filter { File(it, "pelvic.csv.gz").exists() }.sortedBy { it.name }.forEach { d ->
            val rep = Analysis.run(d, "probe")
            val s = JSONObject(File(d, "series.json").readText())
            fun n(k: String) = s.optJSONArray(k)?.let { a -> (0 until a.length()).count { !a.isNull(it) } } ?: -1
            println("PROBE ${d.name}: numeric pressure bins ${n("pelvic")}, raw bins ${n("pelvicRaw")}, marked-not-usable bins ${n("pelvicExcluded")}; ${rep.optJSONObject("pressure")}")
        }
    }
}
