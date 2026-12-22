package eu.clearcontacts.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HiddenAccountsTest {
    private val device = AccountRef(null, null)
    private val google = AccountRef("zz@example.com", "com.google")

    private fun row(mimeType: String, vararg values: Pair<Int, String>) = DataRow(0, mimeType, values.toMap())

    private fun raw(id: Long, account: AccountRef, vararg rows: DataRow) =
        RawContact(id, account, sourceId = null, version = 1, starred = false, rows = rows.toList())

    private fun contact(name: String?, vararg raws: RawContact) =
        Contact(1, "key", name, name, photoUri = "content://photo", raws = raws.toList())

    @Test
    fun `different accounts have different keys`() {
        val accounts = listOf(
            device,
            AccountRef("null", null),
            AccountRef(null, "null"),
            AccountRef("", ""),
            AccountRef("a", "b"),
            AccountRef("a", "b", "c"),
            AccountRef("a", null, "b"),
            AccountRef("a,b", null),
            AccountRef("a\",\"b", "c"),
            AccountRef("a", "b\",\"c"),
        )

        assertEquals(accounts.size, accounts.map { it.key }.toSet().size)
        assertEquals(AccountRef("a", "b").key, AccountRef("a", "b").key)
    }

    @Test
    fun `nothing hidden changes nothing`() {
        val contacts = listOf(contact("Anna", raw(1, google), raw(2, device)))

        assertEquals(contacts, contacts.withoutAccounts(emptySet()))
    }

    @Test
    fun `contact keeps its visible raws and disappears without any`() {
        val linked = contact("Anna", raw(1, google), raw(2, device, row(MimeTypes.NAME, 1 to "Anna")))
        val hidden = contact("Berta", raw(3, google))

        val visible = listOf(linked, hidden).withoutAccounts(setOf(google.key))

        assertEquals(listOf(2L), visible.single().raws.map { it.id })
        assertEquals("Anna", visible.single().displayName)
    }

    @Test
    fun `name and photo of a hidden account do not show`() {
        val linked = contact(
            "Dr. Secret",
            raw(1, google, row(MimeTypes.NAME, 1 to "Dr. Secret")),
            raw(2, device, row(MimeTypes.NAME, 1 to "Anna Maria Muster", 2 to "Anna", 5 to "Maria", 3 to "Muster")),
        )

        val visible = listOf(linked).withoutAccounts(setOf(google.key)).single()

        assertEquals("Anna Maria Muster", visible.displayName)
        assertEquals("Muster, Anna Maria", visible.displayNameAlt)
        assertNull(visible.photoUri)
    }

    @Test
    fun `visible part without a name falls back to its other data`() {
        val linked = contact("Secret", raw(1, google), raw(2, device, row(MimeTypes.PHONE, 1 to "0421 123")))

        assertEquals("0421 123", listOf(linked).withoutAccounts(setOf(google.key)).single().title(NameOrder.FIRST_LAST))
    }

    @Test
    fun `without some raw contacts only the others are left`() {
        val linked = contact("Anna", raw(1, google), raw(2, device, row(MimeTypes.NAME, 1 to "Anna Device")))
        val whole = contact("Berta", raw(3, device))
        val other = contact("Clara", raw(4, device))

        val visible = listOf(linked, whole, other).withoutRawContacts(setOf(1, 3))

        assertEquals(listOf(listOf(2L), listOf(4L)), visible.map { contact -> contact.raws.map { it.id } })
        assertEquals("Anna Device", visible.first().displayName)
        assertEquals(listOf(linked, whole), listOf(linked, whole).withoutRawContacts(emptySet()))
    }
}
