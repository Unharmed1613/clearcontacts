package eu.clearcontacts.app.ui.list

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.SearchHit
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class ListLogicTest {
    private fun contact(id: Long, name: String, starred: Boolean = false, nameAlt: String = name) = Contact(
        id, "key$id", name, nameAlt, photoUri = null,
        raws = listOf(RawContact(id, AccountRef(null, null), sourceId = null, version = 1, starred = starred, rows = emptyList())),
    )

    private fun content(vararg contacts: Contact, sort: NameOrder = NameOrder.FIRST_LAST) =
        listContent(contacts.toList(), sort, Locale.GERMANY)

    @Test
    fun `favorites come first, sorted by name`() {
        val content = content(contact(1, "Zoe", starred = true), contact(2, "Berta"), contact(3, "Änne", starred = true))

        assertEquals(listOf(3L, 1L), content.favorites.map { it.id })
        assertEquals(listOf("B"), content.sections.map { it.label })
    }

    @Test
    fun `letter bar leads to the header of each group`() {
        val favorite = contact(1, "Zoe", starred = true)
        val others = arrayOf(contact(2, "Anna"), contact(3, "Anton"), contact(4, "Berta"))

        assertEquals(listOf("★" to 0, "A" to 2, "B" to 5), content(favorite, *others).jumps.map { it.label to it.itemIndex })
        assertEquals(listOf("A" to 0, "B" to 3), content(*others).jumps.map { it.label to it.itemIndex })
    }

    @Test
    fun `hits in the name come first, each group in the order of the list`() {
        val berta = contact(1, "Berta Adam", nameAlt = "Adam, Berta")
        val anna = contact(2, "Anna Zeller", nameAlt = "Zeller, Anna")
        val carl = contact(3, "Carl Muster", nameAlt = "Muster, Carl")
        val hits = listOf(SearchHit(anna, null), SearchHit(carl, "Berlin"), SearchHit(berta, null))

        assertEquals(listOf(2L, 1L, 3L), content(berta, anna, carl).sorted(hits).map { it.contact.id })
        assertEquals(
            listOf(1L, 2L, 3L),
            content(berta, anna, carl, sort = NameOrder.LAST_FIRST).sorted(hits).map { it.contact.id },
        )
    }

    @Test
    fun `finger position picks a letter and stays inside the bar`() {
        assertEquals(0, letterAt(y = -5f, height = 100f, count = 4))
        assertEquals(0, letterAt(y = 24f, height = 100f, count = 4))
        assertEquals(1, letterAt(y = 25f, height = 100f, count = 4))
        assertEquals(3, letterAt(y = 100f, height = 100f, count = 4))
        assertEquals(3, letterAt(y = 500f, height = 100f, count = 4))
    }

    @Test
    fun `low bar shows only every second or third letter`() {
        assertEquals(1, letterStep(height = 540f, count = 27, minLetterHeight = 16f))
        assertEquals(2, letterStep(height = 300f, count = 27, minLetterHeight = 16f))
        assertEquals(3, letterStep(height = 150f, count = 27, minLetterHeight = 16f))
    }
}
