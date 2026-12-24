package eu.clearcontacts.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PickingTest {
    private var nextId = 1L

    private fun phone(number: String, isPrimary: Boolean = false) = DataRow(nextId++, MimeTypes.PHONE, mapOf(1 to number), isPrimary)

    private fun contact(vararg parts: List<DataRow>) = Contact(
        1, "Anna Beispiel", "Beispiel, Anna", photoUri = null,
        raws = parts.map { RawContact(nextId++, AccountRef(null, null), sourceId = null, version = 1, starred = false, rows = it) },
    )

    private fun numbers(contact: Contact) = pickRows(contact, PickKind.PHONE, "49").map { it.values[1] }

    @Test
    fun `the type says what is looked for`() {
        assertEquals(PickKind.CONTACT, pickKind("vnd.android.cursor.dir/contact"))
        assertEquals(PickKind.PHONE, pickKind("vnd.android.cursor.dir/phone_v2"))
        assertEquals(PickKind.EMAIL, pickKind("vnd.android.cursor.dir/email_v2"))
        assertEquals(PickKind.ADDRESS, pickKind("vnd.android.cursor.dir/postal-address_v2"))
        listOf("image/*", "*/*", "vnd.android.cursor.dir/raw_contact", null).forEach { assertNull(it, pickKind(it)) }
    }

    @Test
    fun `the default number comes first`() {
        assertEquals(listOf("0421 2", "0421 1"), numbers(contact(listOf(phone("0421 1"), phone("0421 2", isPrimary = true)))))
    }

    @Test
    fun `one number in two linked parts is offered once`() {
        assertEquals(listOf("0151 234"), numbers(contact(listOf(phone("0151 234")), listOf(phone("+49 151 234")))))
    }

    @Test
    fun `the same number with another extension is another one`() {
        assertEquals(listOf("0421 1,12", "0421 1,13"), numbers(contact(listOf(phone("0421 1,12"), phone("0421 1,13")))))
    }

    @Test
    fun `email addresses count as the same whatever their case`() {
        val rows = listOf("Anna@example.org", " anna@example.org").map { DataRow(nextId++, MimeTypes.EMAIL, mapOf(1 to it)) }
        assertEquals(listOf("Anna@example.org"), pickRows(contact(rows), PickKind.EMAIL, "49").map { it.values[1] })
    }

    @Test
    fun `a contact with only blank numbers is not listed`() {
        assertFalse(isPickable(contact(listOf(phone(" "))), PickKind.PHONE))
        assertTrue(isPickable(contact(listOf(phone("0421 1"))), PickKind.PHONE))
        assertFalse(isPickable(contact(listOf(phone("0421 1"))), PickKind.EMAIL))
    }

    @Test
    fun `every contact can be picked as a whole`() {
        val contact = contact(emptyList())
        assertTrue(isPickable(contact, PickKind.CONTACT))
        assertEquals(emptyList<DataRow>(), pickRows(contact, PickKind.CONTACT, "49"))
    }
}
