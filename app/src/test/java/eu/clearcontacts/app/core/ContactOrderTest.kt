package eu.clearcontacts.app.core

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContactOrderTest {
    private fun contact(
        id: Long,
        name: String?,
        nameAlt: String? = name,
        starred: Boolean = false,
        rows: List<DataRow> = emptyList(),
    ) = Contact(
        id, "key$id", name, nameAlt, photoUri = null,
        raws = listOf(RawContact(id, AccountRef(null, null), sourceId = null, version = 1, starred = starred, rows = rows)),
    )

    private fun row(mimeType: String, value: String) = DataRow(0, mimeType, mapOf(1 to value))

    private fun sectionsOf(vararg contacts: Contact, sort: NameOrder = NameOrder.FIRST_LAST) =
        sections(contacts.toList(), sort, Locale.GERMANY).map { section -> section.label to section.contacts.map { it.id } }

    @Test
    fun `contact without a name shows company, then number, then email`() {
        val email = row(MimeTypes.EMAIL, "zz@example.com")
        val phone = row(MimeTypes.PHONE, "0421 123")
        val company = row(MimeTypes.ORGANIZATION, "Probe GmbH")
        fun title(vararg rows: DataRow) = contact(1, name = null, rows = rows.toList()).title(NameOrder.FIRST_LAST)

        assertEquals("Probe GmbH", title(email, phone, company))
        assertEquals("0421 123", title(email, phone))
        assertEquals("zz@example.com", title(email))
        assertNull(title())
        assertNull(contact(1, name = " ", rows = listOf(row(MimeTypes.PHONE, ""))).title(NameOrder.FIRST_LAST))
    }

    @Test
    fun `name is shown in the asked order`() {
        val anna = contact(1, name = "Anna Muster", nameAlt = "Muster, Anna")

        assertEquals("Anna Muster", anna.title(NameOrder.FIRST_LAST))
        assertEquals("Muster, Anna", anna.title(NameOrder.LAST_FIRST))
    }

    @Test
    fun `sorting follows the sort order`() {
        val anna = contact(1, name = "Anna Zeller", nameAlt = "Zeller, Anna")
        val berta = contact(2, name = "Berta Adam", nameAlt = "Adam, Berta")

        assertEquals(listOf("A" to listOf(1L), "B" to listOf(2L)), sectionsOf(anna, berta))
        assertEquals(listOf("A" to listOf(2L), "Z" to listOf(1L)), sectionsOf(anna, berta, sort = NameOrder.LAST_FIRST))
    }

    @Test
    fun `umlauts sort with their base letter in German`() {
        val berg = contact(1, "Berg")
        val aerger = contact(2, "Ärger")
        val anton = contact(3, "anton")

        assertEquals(listOf("A" to listOf(3L, 2L), "B" to listOf(1L)), sectionsOf(berg, aerger, anton))
    }

    @Test
    fun `digits and symbols go to the last section`() {
        val digits = contact(1, "3M")
        val symbol = contact(2, "@home")
        val zoe = contact(3, "Zoe")

        assertEquals(listOf("Z" to listOf(3L), "#" to listOf(2L, 1L)), sectionsOf(digits, symbol, zoe))
    }

    @Test
    fun `untitled contact is kept and sorts into the last section`() {
        val untitled = contact(1, name = null)
        val digits = contact(2, "3M")
        val zoe = contact(3, "Zoe")

        assertEquals(listOf("Z" to listOf(3L), "#" to listOf(2L, 1L)), sectionsOf(untitled, digits, zoe))
    }

    @Test
    fun `favorites are left out`() {
        val favorite = contact(1, "Anna", starred = true)
        val other = contact(2, "Berta")

        assertEquals(listOf("B" to listOf(2L)), sectionsOf(favorite, other))
    }

    @Test
    fun `below the name stand position and company, as far as there are any`() {
        fun company(name: String?, position: String? = null, department: String? = null) =
            DataRow(0, MimeTypes.ORGANIZATION, listOf(1 to name, 4 to position, 5 to department).mapNotNull { (column, text) -> text?.let { column to it } }.toMap())
        fun line(vararg rows: DataRow, title: String? = "Anna Muster") = contact(1, name = "Anna Muster", rows = rows.toList()).positionAndCompany(title)

        assertEquals("Vertriebsleiterin, Muster GmbH", line(company("Muster GmbH", "Vertriebsleiterin")))
        assertEquals("Muster GmbH", line(company("Muster GmbH")))
        assertEquals("Vertriebsleiterin", line(company(null, " Vertriebsleiterin ")))
        assertEquals("the title already", "Vertriebsleiterin", line(company("Muster GmbH", "Vertriebsleiterin"), title = "Muster GmbH"))
        assertNull(line(company("Muster GmbH "), title = "Muster GmbH"))
        assertNull(line())
        assertNull(line(company(" ", "")))
        assertNull("the position is the title", line(company(null, "Vertriebsleiterin"), title = "Vertriebsleiterin"))
        assertNull("only a department", line(company(null, department = "Einkauf")))
        assertEquals("the first that has one", "Muster GmbH", line(company("", " "), company("Muster GmbH"), company("Andere AG", "Chefin")))
    }

    @Test
    fun `position and company come from the first part that has them`() {
        fun part(id: Long, vararg values: Pair<Int, String>) = RawContact(id, AccountRef(null, null), null, 1, false, listOf(DataRow(id, MimeTypes.ORGANIZATION, mapOf(*values))))
        val parts = listOf(part(1, 1 to " "), part(2, 4 to "Chefin"), part(3, 1 to "Muster GmbH", 4 to "Vertriebsleiterin"))

        assertEquals("never mixed", "Chefin", contact(1, "Anna").copy(raws = parts).positionAndCompany("Anna"))
    }
}
