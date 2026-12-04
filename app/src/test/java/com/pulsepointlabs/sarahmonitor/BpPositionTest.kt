package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.core.BpPosition
import com.pulsepointlabs.sarahmonitor.session.SessionCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.44.2: BP position choices and the exam-table default for body exploration and sexual sessions. */
class BpPositionTest {
    @Test fun theExamTablePositionsAreOffered() {
        assertEquals(listOf("supine", "semi_fowler", "lithotomy", "sitting", "standing"), BpPosition.postures.map { it.first })
        assertEquals("Semi-Fowler's", BpPosition.postureLabel("semi_fowler"))
        assertEquals("Reclined", BpPosition.postureLabel("reclined")) // older readings still read right
    }

    @Test fun aSexualOrExplorationSessionMovesSittingOrStandingToSemiFowler() {
        BpPosition.setPosture("standing")
        BpPosition.forSession(sexual = false)
        assertEquals("standing", BpPosition.defaultPosture.value)
        BpPosition.forSession(sexual = SessionCategory.Exploration.sexual)
        assertEquals("semi_fowler", BpPosition.defaultPosture.value)
        assertTrue(SessionCategory.Masturbation.sexual && SessionCategory.Sexual.sexual)
    }

    @Test fun aTablePositionHePickedStays() {
        BpPosition.setPosture("lithotomy")
        BpPosition.forSession(sexual = true)
        assertEquals("lithotomy", BpPosition.defaultPosture.value)
        BpPosition.setPosture("supine")
        BpPosition.forSession(sexual = true)
        assertEquals("supine", BpPosition.defaultPosture.value)
    }
}
