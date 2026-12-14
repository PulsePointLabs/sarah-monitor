package com.pulsepointlabs.sarahmonitor

import com.pulsepointlabs.sarahmonitor.response.SarahChat
import com.pulsepointlabs.sarahmonitor.response.SarahNotebook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dec 11: "the dark pup and the tan one" instead of their names, the third time he asked. Made-up animals here. */
class PetsByNameTest {
    private val notes = listOf(
        SarahNotebook.Entry("a", SarahNotebook.Kind.Fact, "Biscuit is Ben's tan dog with a white blaze; Pepper is Ben's dark gray dog with a purple collar.", 1),
        SarahNotebook.Entry("b", SarahNotebook.Kind.Lesson, "Call them by name.", 2)
    )

    @Test fun herNotebookNamesHisAnimals() {
        assertEquals(listOf("Biscuit", "Pepper"), SarahChat.petsOnFile(notes).map { it.first }.sorted())
    }

    @Test fun byColorWithoutANameIsCaught() {
        val names = listOf("Biscuit", "Pepper")
        assertTrue(SarahChat.petsByColor("The dark pup is curled up and the tan one is watching you.", names))
        assertFalse(SarahChat.petsByColor("Pepper is curled up and Biscuit, the tan one, is watching you.", names))
        assertFalse(SarahChat.petsByColor("Nice light in the kitchen.", names))
        assertFalse(SarahChat.petsByColor("The dark pup is cute.", emptyList()))
    }
}
