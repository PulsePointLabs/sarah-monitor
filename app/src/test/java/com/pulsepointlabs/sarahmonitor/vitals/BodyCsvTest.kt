package com.pulsepointlabs.sarahmonitor.vitals

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** VeSync's "Download Data" export, with made-up numbers in its exact format. */
class BodyCsvTest {
    private val zone = ZoneId.of("America/New_York")
    private val csv = "Time,Weight,BMI,Body Fat,Fat-Free Body Weight,Subcutaneous Fat,Visceral Fat,Body Water,Muscle Mass,Skeletal Muscles,Bone Mass,Protein,BMR,Metabolic Age\n" +
        "\"\t1/2/2025, 07:05\",200.0lb,27.1 ,25.0 %,150.0lb,20.0%,10,55.0%,140.0lb,48.0 %,7.5lb,17.0 %,1800kcal,50\n" +
        "\"\t1/3/2025, 19:40\",90.0kg,27.0 ,24.5 %,68.0kg,19.5%,9,55.5%,63.5kg,48.5 %,3.4kg,17.2 %,1790kcal,49\n" +
        "\"\tnot a date\",1lb,,,,,,,,,,,,\n"

    @Test fun everyMeasurementComesThrough() {
        assertEquals("body", VitalCsv.classify(csv, "export.csv"))
        val r = VitalCsv.parseBody(csv, "CSV · test", zone)
        assertNull(r.error)
        assertEquals(2, r.rows.size)
        assertEquals(1, r.skipped)
        val a = r.rows[0]
        assertEquals(LocalDateTime.of(2025, 1, 2, 7, 5).atZone(zone).toInstant().toEpochMilli(), a.timestampMs)
        assertEquals(90.72, a.weightKg, 0.01)
        assertEquals(27.1, a.bmi!!, 1e-9); assertEquals(25.0, a.bodyFatPct!!, 1e-9)
        assertEquals(68.04, a.leanMassKg!!, 0.01); assertEquals(20.0, a.subcutaneousFatPct!!, 1e-9)
        assertEquals(10, a.visceralFat); assertEquals(55.0, a.bodyWaterPct!!, 1e-9)
        assertEquals(63.5, a.muscleMassKg!!, 0.01); assertEquals(48.0, a.skeletalMusclePct!!, 1e-9)
        assertEquals(3.4, a.boneMassKg!!, 0.01); assertEquals(17.0, a.proteinPct!!, 1e-9)
        assertEquals(1800, a.bmrKcal); assertEquals(50, a.metabolicAge)
        // kilograms stay kilograms
        assertEquals(90.0, r.rows[1].weightKg, 1e-9)
        assertNotNull(r.rows[1].boneMassKg)
    }
}
