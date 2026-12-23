package eu.clearcontacts.app.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportCardTest {
    private val google = AccountRef("someone@example.org", "com.google")
    private val messenger = AccountRef("Messenger", "com.example.messenger")
    private var nextId = 1L

    private fun row(mimeType: String, vararg values: Pair<Int, String>, primary: Boolean = false, default: Boolean = false, blob: ByteArray? = null) =
        DataRow(nextId++, mimeType, mapOf(*values), isPrimary = primary, blob = blob, isSuperPrimary = default)

    private fun raw(account: AccountRef, vararg rows: DataRow) = RawContact(nextId++, account, "source", 3, starred = true, rows = rows.toList())
    private fun contact(name: String?, vararg raws: RawContact, photoUri: String? = null) = Contact(1, "key", name, name, photoUri, raws.toList())
    private fun Contact.rows(mimeType: String) = united(null, "49").rows.filter { it.mimeType == mimeType }
    private fun Contact.texts(mimeType: String) = rows(mimeType).map { it.values[1] }

    @Test
    fun `linked parts become one card with equal values once`() {
        val contact = contact(
            "Anna Beispiel",
            raw(google, row(MimeTypes.NAME, 1 to "Anna Beispiel"), row(MimeTypes.PHONE, 1 to "0151 123456", 2 to "2"), row(MimeTypes.EMAIL, 1 to "anna@example.org")),
            raw(messenger, row(MimeTypes.NAME, 1 to "Anna Beispiel"), row(MimeTypes.PHONE, 1 to "+49 151 123456", 2 to "7"), row(MimeTypes.PHONE, 1 to "0421 1"), row(MimeTypes.EMAIL, 1 to "Anna@Example.org ")),
        )

        assertEquals(listOf("Anna Beispiel"), contact.texts(MimeTypes.NAME))
        assertEquals(listOf("0151 123456", "0421 1"), contact.texts(MimeTypes.PHONE))
        assertEquals(listOf("anna@example.org"), contact.texts(MimeTypes.EMAIL))
        val text = ByteArrayOutputStream().also { VCards.write(listOf(contact.united(null, "49")), it, withMeta = false) }.toString("UTF-8")
        assertEquals(1, Regex("BEGIN:VCARD").findAll(text).count())
        listOf("someone@example.org", "com.google", "Messenger", "X-CLEARCONTACTS").forEach { assertFalse(it, it in text) }
    }

    @Test
    fun `the shown name is the only one`() {
        val contact = contact(
            "Anna Beispiel",
            raw(messenger, row(MimeTypes.NAME, 1 to "annab")),
            raw(messenger, row(MimeTypes.NAME, 1 to "Anna Beispiel")),
            raw(google, row(MimeTypes.NAME, 1 to "Anna Beispiel", 2 to "Anna", 3 to "Beispiel")),
        )

        assertEquals(listOf(mapOf(1 to "Anna Beispiel", 2 to "Anna", 3 to "Beispiel")), contact.rows(MimeTypes.NAME).map { it.values })
        assertEquals("a name that is not the shown one is better than none", listOf("annab"), contact.copy(displayName = null).texts(MimeTypes.NAME))
        assertEquals(emptyList<String>(), contact("Firma", raw(google, row(MimeTypes.ORGANIZATION, 1 to "Firma"))).texts(MimeTypes.NAME))
    }

    @Test
    fun `all notes are kept but the same one only once`() {
        val contact = contact(
            null,
            raw(google, row(MimeTypes.NOTE, 1 to "Eins\n\n[clearcontacts]\nKundennummer: 1")),
            raw(messenger, row(MimeTypes.NOTE, 1 to "Zwei"), row(MimeTypes.NOTE, 1 to "Zwei\n")),
        )

        assertEquals(listOf("Eins\n\n[clearcontacts]\nKundennummer: 1", "Zwei"), contact.texts(MimeTypes.NOTE))
    }

    @Test
    fun `what differs in a part that counts stays`() {
        val contact = contact(
            null,
            raw(
                google,
                row(MimeTypes.ORGANIZATION, 1 to "Firma", 4 to "Chefin"), row(MimeTypes.EVENT, 1 to "1985-05-03", 2 to "3"),
                row(MimeTypes.MESSENGER, 1 to "anna", 5 to "3"), row(MimeTypes.ADDRESS, 1 to "Weg 1\nBremen", 4 to "Weg 1", 7 to "Bremen", 2 to "1"),
            ),
            raw(
                messenger,
                row(MimeTypes.ORGANIZATION, 1 to "Firma", 4 to "Beraterin"), row(MimeTypes.EVENT, 1 to "1985-05-03", 2 to "1"),
                row(MimeTypes.EVENT, 1 to "19850503", 2 to "3"),
                row(MimeTypes.MESSENGER, 1 to "anna", 5 to "7"), row(MimeTypes.ADDRESS, 1 to "Weg 1, Bremen", 4 to "Weg 1", 7 to "Bremen", 2 to "3"),
            ),
        )

        assertEquals(listOf("Chefin", "Beraterin"), contact.rows(MimeTypes.ORGANIZATION).map { it.values[4] })
        assertEquals(listOf("3", "1"), contact.rows(MimeTypes.EVENT).map { it.values[2] })
        assertEquals(2, contact.rows(MimeTypes.MESSENGER).size)
        assertEquals(1, contact.rows(MimeTypes.ADDRESS).size)
    }

    @Test
    fun `a number with an extension after a pause is another one`() {
        val numbers = listOf("0421 1234,5", "0421 12345", "0421 1234")
        val contact = contact("Anna", raw(google, *numbers.map { row(MimeTypes.PHONE, 1 to it) }.toTypedArray()), raw(google, row(MimeTypes.PHONE, 1 to "+49 421 1234,5")))

        assertEquals(numbers, contact.texts(MimeTypes.PHONE))
    }

    @Test
    fun `only one number is the primary one`() {
        val contact = contact(
            null,
            raw(google, row(MimeTypes.PHONE, 1 to "1", primary = true), row(MimeTypes.EMAIL, 1 to "a@example.org", primary = true)),
            raw(messenger, row(MimeTypes.PHONE, 1 to "2", primary = true, default = true), row(MimeTypes.EMAIL, 1 to "b@example.org", primary = true)),
        )

        assertEquals(listOf(false, true), contact.rows(MimeTypes.PHONE).map { it.isPrimary })
        assertEquals(listOf(true, false), contact.rows(MimeTypes.EMAIL).map { it.isPrimary })
    }

    @Test
    fun `the photo that Android shows is the only one`() {
        fun photo(file: String?, default: Boolean = false) = row(MimeTypes.PHOTO, *listOfNotNull(file?.let { 14 to it }).toTypedArray(), default = default, blob = byteArrayOf(1))
        val first = raw(google, photo("7"))
        val second = raw(messenger, photo("8", default = true))
        val third = raw(messenger, photo("9"))
        fun part(uri: String?) = contact(null, raw(google), first, second, third, photoUri = uri).photoPart

        assertEquals(third, part("content://com.android.contacts/display_photo/9"))
        assertEquals("only a thumbnail", second, part("content://com.android.contacts/contacts/5/photo"))
        assertEquals(second, part(null))
        assertEquals(first, contact(null, first, third).photoPart)
        assertNull(contact(null, raw(google, row(MimeTypes.PHOTO))).photoPart)

        val chosen = photo(null)
        assertEquals(listOf(chosen), contact(null, first, second).united(chosen, "").rows.filter { it.mimeType == MimeTypes.PHOTO })
    }

    @Test
    fun `an exported card is read again as it was`() {
        val jpeg = byteArrayOf(-1, -40, -1, -32) + ByteArray(5_000) { it.toByte() }
        val united = contact(
            "Jörg Müller",
            raw(google, row(MimeTypes.NAME, 1 to "Jörg Müller", 2 to "Jörg", 3 to "Müller"), row(MimeTypes.PHONE, 1 to "0421 1", 2 to "3"), row(MimeTypes.NOTE, 1 to "a;b,c\nd: \\ 😀")),
            raw(messenger, row(MimeTypes.EVENT, 1 to "--05-03", 2 to "3"), row(MimeTypes.NICKNAME, 1 to "Jo"), row("vnd.example/foreign", 1 to "x")),
        ).united(row(MimeTypes.PHOTO, blob = jpeg), "49")
        val file = ByteArrayOutputStream().also { VCards.write(listOf(united), it, withMeta = false) }.toByteArray()

        val card = VCards.read(ByteArrayInputStream(file)).cards.single()

        assertNull(card.meta)
        fun List<DataRow>.plain() = map { it.copy(id = 0) }.sortedBy { it.mimeType }
        assertEquals(united.rows.filter { it.mimeType != "vnd.example/foreign" }.plain(), card.rows.plain())
    }

    @Test
    fun `a file name has nothing in it that leads elsewhere`() {
        assertEquals("Anna Müller-Lüdenscheidt.vcf", fileName("Anna Müller-Lüdenscheidt"))
        assertEquals("etc passwd.vcf", fileName("../../etc/passwd\n"))
        assertEquals("contact.vcf", fileName("?!/"))
        assertEquals("contact.vcf", fileName(null))
        assertTrue(fileName("x".repeat(59) + "😀😀").length < 70)
        assertFalse(fileName("x".repeat(59) + "😀😀").any { it.isSurrogate() })
    }

    @Test
    fun `rows are called by their name or what stands in for it`() {
        assertEquals("Anna", titleOf(listOf(row(MimeTypes.PHONE, 1 to "1"), row(MimeTypes.NAME, 1 to "Anna"))))
        assertEquals("Dr. Anna Beispiel", titleOf(listOf(row(MimeTypes.NAME, 2 to "Anna", 3 to "Beispiel", 4 to "Dr."))))
        assertEquals("Firma", titleOf(listOf(row(MimeTypes.PHONE, 1 to "1"), row(MimeTypes.ORGANIZATION, 1 to "Firma"))))
        assertNull(titleOf(listOf(row(MimeTypes.NOTE, 1 to "Notiz"))))
    }
}
