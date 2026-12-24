package eu.clearcontacts.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrefillTest {
    private fun row(mimeType: String, vararg values: Pair<Int, String>) = DataRow(0, mimeType, mapOf(*values))
    private fun phone(number: String) = row(MimeTypes.PHONE, 1 to number, 2 to "2")
    private fun prefill(vararg rows: DataRow) = Prefill(rows.toList())

    /** As the form starts for a new contact. */
    private val empty = EditForm(phones = listOf(FormRow(-1, "", 2, "")), emails = listOf(FormRow(-1, "", 1, "")))

    /** The form of a contact that is there already. */
    private fun existing(vararg rows: DataRow) =
        RawContact(7, AccountRef(null, null), null, 1, false, rows.mapIndexed { index, row -> row.copy(id = 10L + index) }).toForm()

    private fun EditForm.with(prefill: Prefill) = with(prefill, "49")

    @Test
    fun `an empty form takes everything`() {
        val (form, note) = empty.with(
            prefill(
                row(MimeTypes.NAME, 1 to "Anna Muster"), phone("0421 1"), row(MimeTypes.PHONE, 1 to "0421 2", 2 to "0", 3 to "Ferienhaus"),
                row(MimeTypes.EMAIL, 1 to "anna@example.org", 2 to "2"), row(MimeTypes.ADDRESS, 1 to "Weg 1, 28195 Bremen", 2 to "1"),
                row(MimeTypes.ORGANIZATION, 1 to "Probe GmbH", 4 to "Leiterin"), row(MimeTypes.WEBSITE, 1 to "example.org"),
                row(MimeTypes.EVENT, 1 to "1985-05-03", 2 to "3"), row(MimeTypes.NOTE, 1 to "Messe"),
            ),
        )

        assertEquals("Anna" to "Muster", form.firstName to form.lastName)
        assertEquals(listOf(Triple("0421 1", 2, ""), Triple("0421 2", 0, "Ferienhaus")), form.phones.map { Triple(it.value, it.type, it.label) })
        assertEquals(listOf("anna@example.org"), form.emails.map { it.value })
        assertEquals(listOf("Weg 1, 28195 Bremen"), form.addresses.map { it.text })
        assertEquals("Probe GmbH" to "Leiterin", form.company to form.jobTitle)
        assertEquals(listOf("example.org"), form.websites.map { it.value })
        assertEquals("1985-05-03", form.birthday)
        assertEquals("Messe", form.note)
        assertNull(note)
    }

    @Test
    fun `the empty rows of a new contact give way`() {
        val form = empty.with(prefill(phone("0421 1"))).form

        assertEquals(listOf("0421 1"), form.phones.map { it.value })
        assertEquals("still there to be filled in", listOf(""), form.emails.map { it.value })
    }

    @Test
    fun `a full name is split`() {
        assertEquals("Anna Maria" to "Muster", splitName("Anna Maria Muster"))
        assertEquals("Anna" to "Muster", splitName("Muster, Anna"))
        assertEquals("Anna" to "", splitName(" Anna "))
        assertEquals("" to "", splitName(" "))
        assertEquals("Muster" to "", splitName("Muster,"))
    }

    @Test
    fun `a name in parts stays as it is`() {
        val form = empty.with(prefill(row(MimeTypes.NAME, 1 to "Anna van der Muster", 2 to "Anna", 3 to "van der Muster"))).form

        assertEquals("Anna" to "van der Muster", form.firstName to form.lastName)
    }

    @Test
    fun `a new number is added and the others stay`() {
        val before = existing(phone("0421 1"))
        val (form, note) = before.with(prefill(phone("0421 2")))

        assertEquals(listOf("0421 1", "0421 2"), form.phones.map { it.value })
        assertEquals(before.phones.single(), form.phones.first())
        assertNull(note)
    }

    @Test
    fun `a number that is there already is not added`() {
        val before = existing(phone("0151 234"))

        assertEquals(Prefilled(before, PrefillNote.KNOWN), before.with(prefill(phone("+49151234"))))
    }

    @Test
    fun `the same address in another layout is not added`() {
        val before = existing(row(MimeTypes.ADDRESS, 1 to "Weg 1\n28195 Bremen", 4 to "Weg 1", 7 to "Bremen", 9 to "28195"))

        assertEquals(Prefilled(before, PrefillNote.KNOWN), before.with(prefill(row(MimeTypes.ADDRESS, 1 to "Weg 1, 28195 Bremen"))))
    }

    @Test
    fun `the same number twice is added once`() {
        assertEquals(listOf("0421 1"), empty.with(prefill(phone("0421 1"), phone("0421-1"))).form.phones.map { it.value })
    }

    @Test
    fun `an existing company is not replaced`() {
        val before = existing(row(MimeTypes.ORGANIZATION, 1 to "Probe GmbH"))

        assertEquals(Prefilled(before, PrefillNote.PARTIAL), before.with(prefill(row(MimeTypes.ORGANIZATION, 1 to "Andere AG", 4 to "Leiterin"))))
    }

    @Test
    fun `another name is ignored without a word`() {
        val (form, note) = existing(row(MimeTypes.NAME, 1 to "Anna Muster", 2 to "Anna", 3 to "Muster")).with(prefill(row(MimeTypes.NAME, 1 to "Annchen"), phone("0421 1")))

        assertEquals("Anna" to "Muster", form.firstName to form.lastName)
        assertNull(note)
    }

    @Test
    fun `a company does not get the name of a person`() {
        assertEquals("", existing(row(MimeTypes.ORGANIZATION, 1 to "Probe GmbH")).with(prefill(row(MimeTypes.NAME, 1 to "Anna"), phone("0421 1"))).form.firstName)
    }

    @Test
    fun `the note is appended once`() {
        val before = existing(row(MimeTypes.NOTE, 1 to "alt"))
        val once = before.with(prefill(row(MimeTypes.NOTE, 1 to "neu"))).form

        assertEquals("alt\nneu", once.note)
        assertEquals(Prefilled(once, PrefillNote.KNOWN), once.with(prefill(row(MimeTypes.NOTE, 1 to "neu"))))
    }

    @Test
    fun `custom fields in the note become custom fields`() {
        val form = empty.with(prefill(row(MimeTypes.NOTE, 1 to "Messe\n\n[clearcontacts]\nKundennummer: 12345"))).form

        assertEquals("Messe", form.note)
        assertEquals(listOf(CustomField("Kundennummer", "12345")), form.fields)
    }

    @Test
    fun `a note that only occurs within another word is still appended`() {
        assertEquals("Rosenheim\nRosen", existing(row(MimeTypes.NOTE, 1 to "Rosenheim")).with(prefill(row(MimeTypes.NOTE, 1 to "Rosen"))).form.note)
    }

    @Test
    fun `custom fields that are there twice stay so`() {
        val before = existing(row(MimeTypes.NOTE, 1 to "[clearcontacts]\nHund: Bello\nHund: Bello"))
        assertEquals("the contact itself has both", 2, before.fields.size)

        assertEquals(before.fields, before.with(prefill(phone("0421 1"))).form.fields)
    }

    @Test
    fun `new rows never have the id of an existing one`() {
        val before = existing(phone("0421 1")).let { it.copy(phones = it.phones + FormRow(-5, "0421 9", 2, "")) }
        val new = before.with(prefill(phone("0421 2"), phone("0421 3"), row(MimeTypes.EMAIL, 1 to "a@example.org"))).form.let { it.phones + it.emails } - before.phones.toSet()

        assertEquals(3, new.map { it.id }.distinct().size)
        assertTrue(new.all { it.id < -5 })
    }

    @Test
    fun `what the form does not know is told`() {
        assertEquals(PrefillNote.PARTIAL, empty.with(prefill(phone("0421 1"), row(MimeTypes.MESSENGER, 1 to "anna"))).note)
        assertEquals("another date than the birthday", PrefillNote.PARTIAL, empty.with(prefill(row(MimeTypes.EVENT, 1 to "2010-05-03", 2 to "1"))).note)
        assertEquals("a second company", PrefillNote.PARTIAL, empty.with(prefill(row(MimeTypes.ORGANIZATION, 1 to "A"), row(MimeTypes.ORGANIZATION, 1 to "B"))).note)
        assertEquals("not readable", PrefillNote.PARTIAL, empty.with(Prefill(emptyList(), isIncomplete = true)).note)
    }

    @Test
    fun `nothing handed over changes nothing`() {
        assertEquals(Prefilled(empty, null), empty.with(prefill()))
    }
}
