package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.response.AnatomyLog
import com.pulsepointlabs.sarahmonitor.response.atlasNote
import org.junit.Assert.assertEquals
import org.junit.Test

/** 0.62: a photo sent from Head to toe tells Sarah which exam and region it's for. */
class AtlasPhotoTest {
    @Test fun saysWhichRegion() {
        assertEquals("For head to toe.", atlasNote(null))
        assertEquals("For the pelvic & genital exam.", atlasNote(null, AnatomyLog.Scope.Pelvic))
        assertEquals("For head to toe: neck.", atlasNote(AnatomyLog.region("neck")))
        assertEquals("For the pelvic & genital exam: foreskin.", atlasNote(AnatomyLog.region("foreskin")))
    }
}
