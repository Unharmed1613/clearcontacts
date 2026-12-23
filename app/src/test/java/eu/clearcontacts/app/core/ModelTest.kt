package eu.clearcontacts.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelTest {
    private fun row(id: Long, mimeType: String, vararg values: Pair<Int, String>) =
        DataRow(id, "vnd.android.cursor.item/$mimeType", values.toMap())

    private fun raw(id: Long, rows: List<DataRow>, starred: Boolean = false) =
        RawContact(id, AccountRef(null, null), sourceId = null, version = 1, starred = starred, rows = rows)

    private fun contact(vararg raws: RawContact) =
        Contact(1, "key", "ZZ Test", "Test, ZZ", photoUri = null, raws = raws.toList())

    @Test
    fun `typed views read their mime type`() {
        val phone = row(1, "phone_v2", 1 to "0421 123")
        val note = row(2, "note", 1 to "met in Bremen")
        val unknown = row(3, "com.example.unknown", 1 to "x")
        val contact = contact(raw(1, listOf(phone, note, unknown)))

        assertEquals("0421 123", contact.phones.single().values[1])
        assertEquals(listOf(note), contact.notes)
        assertTrue(contact.emails.isEmpty())
        assertTrue(contact.addresses.isEmpty())
        assertTrue(contact.organizations.isEmpty())
        assertTrue(contact.websites.isEmpty())
        assertNull(contact.birthday)
        assertEquals(listOf(phone, note, unknown), contact.raws.single().rows)
    }

    @Test
    fun `a contact is named after the part that android has chosen, or after one that is called so`() {
        val (anna, ben) = listOf("Anna", "Ben").mapIndexed { index, name -> raw(index + 1L, listOf(row(index + 5L, "name", 1 to name))) }
        val both = contact(anna, ben).copy(displayName = "Ben")

        assertEquals(anna, both.copy(nameRawId = 1).namedAfter)
        assertEquals("not among those that are shown", ben, both.copy(nameRawId = 9).namedAfter)
        assertEquals(anna, both.copy(displayName = "Carla").namedAfter)
    }

    @Test
    fun `every view collects its rows from all raw contacts`() {
        val email = row(1, "email_v2", 1 to "zz@example.com")
        val address = row(2, "postal-address_v2", 1 to "Hauptstr. 1")
        val organization = row(3, "organization", 1 to "Probe GmbH")
        val website = row(4, "website", 1 to "example.com")
        val contact = contact(raw(1, listOf(email, address)), raw(2, listOf(organization, website)))

        assertEquals(listOf(email), contact.emails)
        assertEquals(listOf(address), contact.addresses)
        assertEquals(listOf(organization), contact.organizations)
        assertEquals(listOf(website), contact.websites)
    }

    @Test
    fun `birthday is the event of type birthday`() {
        val anniversary = row(1, "contact_event", 1 to "2010-06-01", 2 to "1")
        val birthday = row(2, "contact_event", 1 to "--05-03", 2 to "3")

        assertEquals(birthday, contact(raw(1, listOf(anniversary, birthday))).birthday)
    }

    @Test
    fun `contact is starred if any raw contact is`() {
        assertTrue(contact(raw(1, emptyList()), raw(2, emptyList(), starred = true)).isStarred)
        assertFalse(contact(raw(1, emptyList())).isStarred)
    }

    @Test
    fun `rows with equal blobs are equal`() {
        fun photo(vararg bytes: Byte) = DataRow(1, "vnd.android.cursor.item/photo", emptyMap(), blob = bytes)

        assertEquals(photo(1, 2), photo(1, 2))
        assertEquals(photo(1, 2).hashCode(), photo(1, 2).hashCode())
        assertNotEquals(photo(1, 2), photo(1, 3))
        assertNotEquals(photo(1, 2), DataRow(1, "vnd.android.cursor.item/photo", emptyMap()))
    }
}
