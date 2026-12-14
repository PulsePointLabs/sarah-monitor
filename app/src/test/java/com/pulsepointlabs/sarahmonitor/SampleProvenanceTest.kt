package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.session.SessionDetails
import com.pulsepointlabs.sarahmonitor.session.SessionEntity
import com.pulsepointlabs.sarahmonitor.session.SessionKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit finding 6 on the phone: a sample stays a sample after a rename or an edit of its details. */
class SampleProvenanceTest {
    @Test fun aRenamedSampleIsStillASample() {
        val details = """{"v":1,"sample":true,"activities":["Foley"]}"""
        assertTrue(SessionKind.synthetic(SessionEntity("a", "Porch evening", 0L, 1L, details = details)))
        // Editing the details (which rewrites the JSON) keeps the mark.
        val edited = SessionDetails.parse(details).copy(post = mapOf("outcome" to "x")).toJson()
        assertTrue(SessionKind.synthetic(SessionEntity("a", "Porch evening", 0L, 1L, details = edited)))
        // Older samples by title still count; his own sessions don't.
        assertTrue(SessionKind.synthetic(SessionEntity("b", "Sample exploration (synthetic)", 0L, 1L)))
        assertFalse(SessionKind.synthetic(SessionEntity("c", "Session · Mon Dec 7", 0L, 1L, details = """{"v":1}""")))
    }
}
