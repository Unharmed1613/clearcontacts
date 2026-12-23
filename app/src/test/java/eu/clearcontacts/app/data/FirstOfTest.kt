package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class FirstOfTest {
    private fun raw(id: Long, name: String?, company: String? = null) = RawContact(
        id, AccountRef(null, null), null, 1, false,
        listOfNotNull(name?.let { DataRow(0, MimeTypes.NAME, mapOf(1 to it)) }, company?.let { DataRow(0, MimeTypes.ORGANIZATION, mapOf(1 to it)) }),
    )

    private fun contact(vararg raws: RawContact, nameRawId: Long = raws.first().id) = Contact(raws.first().id + 100, null, null, null, raws.toList(), nameRawId)

    /** What is found for the parts of [shown], opened for the first one, if only [there] are left. */
    private suspend fun left(shown: Contact?, vararg there: Contact, known: List<Long> = shown!!.raws.map { it.id }) =
        firstOf(known, shown) { rawId -> there.firstOrNull { contact -> contact.raws.any { it.id == rawId } }?.let(ContactRead::Found) ?: ContactRead.Gone }

    @Test
    fun `another part of the same name goes on`() = runTest {
        val rest = contact(raw(12, " anna MUSTER "))
        assertEquals(ContactRead.Found(rest), left(contact(raw(11, "Anna Muster"), raw(12, "Anna Muster")), rest))
    }

    @Test
    fun `another part of another name is somebody else`() = runTest {
        assertEquals(ContactRead.Gone, left(contact(raw(11, "Anna"), raw(12, "Bernd")), contact(raw(12, "Bernd"))))
    }

    @Test
    fun `parts without a name are not the same, whatever else they share`() = runTest {
        for (name in listOf(null, "", "  ")) {
            assertEquals(ContactRead.Gone, left(contact(raw(11, name, "Muster GmbH"), raw(12, name, "Muster GmbH")), contact(raw(12, name, "Muster GmbH"))))
        }
    }

    @Test
    fun `a part of the same name is found behind one of another name`() = runTest {
        val anna = contact(raw(13, "Anna"))
        assertEquals(ContactRead.Found(anna), left(contact(raw(11, "Anna"), raw(12, "Bernd"), raw(13, "Anna")), contact(raw(12, "Bernd")), anna))
    }

    @Test
    fun `the name is the one that the contact was shown with`() = runTest {
        // Opened for Bernd, who was just linked with Anna, and called Anna.
        val shown = contact(raw(11, "Bernd"), raw(12, "Anna"), nameRawId = 12)
        val rest = contact(raw(12, "Anna"))
        assertEquals(ContactRead.Found(rest), left(shown, rest))
        val both = contact(raw(12, "Anna"), raw(13, "Bernd"), nameRawId = 13)
        assertEquals("called otherwise by now", ContactRead.Gone, left(shown, both))
    }

    @Test
    fun `the part it was opened for counts under any name`() = runTest {
        val renamed = contact(raw(11, "Anna Neu"))
        assertEquals(ContactRead.Found(renamed), left(contact(raw(11, "Anna"), raw(12, "Bernd")), renamed, contact(raw(12, "Bernd"))))
        assertEquals("nothing shown yet", ContactRead.Found(renamed), left(null, renamed, known = listOf(11)))
    }

    @Test
    fun `what cannot be read is not called gone`() = runTest {
        assertEquals(ContactRead.Failed, firstOf(listOf(11, 12), contact(raw(11, "Anna"), raw(12, "Anna"))) { if (it == 11L) ContactRead.Gone else ContactRead.Failed })
    }
}
