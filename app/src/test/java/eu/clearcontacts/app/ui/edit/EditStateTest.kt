package eu.clearcontacts.app.ui.edit

import eu.clearcontacts.app.core.FormField
import eu.clearcontacts.app.core.Overlap
import org.junit.Assert.assertEquals
import org.junit.Test

class EditStateTest {
    private val company = Overlap(FormField.COMPANY, "Messe")
    private val note = Overlap(FormField.NOTE, "")

    @Test
    fun `whatever was changed elsewhere is named once, and each time it is news`() {
        val first = EditState().withOverlaps(listOf(company))
        assertEquals(listOf(company), first.overlaps)
        assertEquals(1, first.overlapCount)

        val second = first.withOverlaps(listOf(note, company))
        assertEquals(listOf(company, note), second.overlaps)
        assertEquals(2, second.overlapCount)

        assertEquals("changed back to what is named already", 3, second.withOverlaps(listOf(company)).overlapCount)
    }

    @Test
    fun `a change that replaces nothing is no news`() {
        val state = EditState().withOverlaps(listOf(company))

        assertEquals(state, state.withOverlaps(emptyList()))
    }
}
