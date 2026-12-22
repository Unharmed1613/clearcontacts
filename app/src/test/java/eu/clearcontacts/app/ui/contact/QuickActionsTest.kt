package eu.clearcontacts.app.ui.contact

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import org.junit.Assert.assertEquals
import org.junit.Test

class QuickActionsTest {
    private fun row(mimeType: String, value: String, primary: Boolean = false) =
        DataRow(0, mimeType, mapOf(1 to value), isPrimary = primary)

    private fun phone(number: String, primary: Boolean = false) = row(MimeTypes.PHONE, number, primary)

    /** A Contact with one Raw contact for each list of rows. */
    private fun contact(vararg raws: List<DataRow>) = Contact(
        1, "key", "Anna", "Anna", photoUri = null,
        raws = raws.mapIndexed { index, rows ->
            RawContact(index.toLong(), AccountRef("account$index", "type"), sourceId = null, version = 1, starred = false, rows = rows)
        },
    )

    @Test
    fun `actions without data are missing`() {
        assertEquals(emptyMap<QuickAction, List<String>>(), quickTargets(contact(emptyList()), "49"))
        assertEquals(emptyMap<QuickAction, List<String>>(), quickTargets(contact(listOf(phone(" "))), "49"))
        assertEquals(
            mapOf(QuickAction.EMAIL to listOf("anna@example.org")),
            quickTargets(contact(listOf(row(MimeTypes.EMAIL, "anna@example.org"))), "49"),
        )
    }

    @Test
    fun `a number can be called and messaged, an address leads to a route`() {
        val contact = contact(listOf(phone("0421 1"), row(MimeTypes.ADDRESS, "Hauptstr. 1")))

        assertEquals(
            mapOf(
                QuickAction.CALL to listOf("0421 1"),
                QuickAction.MESSAGE to listOf("0421 1"),
                QuickAction.ROUTE to listOf("Hauptstr. 1"),
            ),
            quickTargets(contact, "49"),
        )
    }

    @Test
    fun `primary number comes first`() {
        val contact = contact(listOf(phone("0421 1"), phone("0421 2")), listOf(phone("0421 3", primary = true)))

        assertEquals(listOf("0421 3", "0421 1", "0421 2"), quickTargets(contact, "49")[QuickAction.CALL])
    }

    @Test
    fun `same number in two accounts is offered once`() {
        val first = contact(listOf(phone("0151 23456")), listOf(phone("+49 151 23456")))
        val primary = contact(listOf(phone("0151 23456")), listOf(phone("+49 151 23456", primary = true)))

        assertEquals(listOf("0151 23456"), quickTargets(first, "49")[QuickAction.CALL])
        assertEquals(listOf("+49 151 23456"), quickTargets(primary, "49")[QuickAction.CALL])
        assertEquals(listOf("0151 23456", "+49 151 23456"), quickTargets(first, "43")[QuickAction.CALL])
    }

    @Test
    fun `same email or address in two accounts is offered once`() {
        val contact = contact(
            listOf(row(MimeTypes.EMAIL, "Anna@example.org"), row(MimeTypes.ADDRESS, "Hauptstr. 1\nBremen")),
            listOf(row(MimeTypes.EMAIL, "anna@example.org "), row(MimeTypes.ADDRESS, "Hauptstr. 1, Bremen")),
        )

        assertEquals(
            mapOf(QuickAction.EMAIL to listOf("Anna@example.org"), QuickAction.ROUTE to listOf("Hauptstr. 1\nBremen")),
            quickTargets(contact, "49"),
        )
    }

    @Test
    fun `addresses are encoded`() {
        assertEquals("geo:0,0?q=Hauptstr.%201%2C%20Bremen", intentUri(QuickAction.ROUTE, "Hauptstr. 1, Bremen"))
        assertEquals("geo:0,0?q=Hauptstr.%201%2C%20Bremen", intentUri(QuickAction.ROUTE, "Hauptstr. 1\r\nBremen\n"))
        assertEquals("geo:0,0?q=C%26A%20%2B%20Caf%C3%A9", intentUri(QuickAction.ROUTE, "C&A + Café"))
    }

    @Test
    fun `numbers and emails get their scheme`() {
        assertEquals("tel:+49%20151%2023456", intentUri(QuickAction.CALL, "+49 151 23456"))
        assertEquals("tel:*100%23", intentUri(QuickAction.CALL, "*100#"))
        assertEquals("smsto:0151%2F23456", intentUri(QuickAction.MESSAGE, "0151/23456"))
        assertEquals("mailto:anna@example.org", intentUri(QuickAction.EMAIL, " anna@example.org"))
        // Unencoded, "?" would start the headers of the mail.
        assertEquals("mailto:a%3Fcc%3Db@example.org", intentUri(QuickAction.EMAIL, "a?cc=b@example.org"))
    }
}
