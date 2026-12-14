package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.session.ProcedureLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Dec 13, 9:22 PM: a 12 oz beer went into the procedure tally as 12 oz instilled. */
class DrinkIsNotInstilledTest {
    @Test fun aDrinkIsNeverInstilledVolume() {
        val m = ProcedureLog.parseLocal("Finishing a Heineken and starting another one. They're all 12 ounces.")
        assertNull(m.totalMl); assertNull(m.addedMl)
        assertNull(ProcedureLog.parseLocal("Just started a 16 oz protein shake").totalMl)
        // A real procedure note still counts, even with a drink mentioned.
        assertEquals(355, ProcedureLog.parseLocal("12 ounces of the enema in so far, sipping water").totalMl)
        assertEquals(500, ProcedureLog.parseLocal("500 cc in the bag going in").totalMl)
    }
}
