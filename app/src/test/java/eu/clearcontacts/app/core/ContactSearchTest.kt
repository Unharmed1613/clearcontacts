package eu.clearcontacts.app.core

import kotlin.system.measureNanoTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactSearchTest {
    private fun row(mimeType: String, value: String, column: Int = 1) = DataRow(0, mimeType, mapOf(column to value))

    private fun contact(id: Long, name: String?, vararg rows: DataRow) = Contact(
        id, "key$id", name, name, photoUri = null,
        raws = listOf(RawContact(id, AccountRef(null, null), sourceId = null, version = 1, starred = false, rows = rows.toList())),
    )

    private fun find(query: String, vararg contacts: Contact) = SearchIndex(contacts.toList(), "49").find(query)
    private fun ids(query: String, vararg contacts: Contact) = find(query, *contacts).map { it.contact.id }

    @Test
    fun `ignores case and accents`() {
        val mueller = contact(1, "Jörg Müller")

        assertEquals(listOf(1L), ids("muller", mueller, contact(2, "Miller")))
        assertEquals(listOf(1L), ids("JÖRG", mueller))
        assertEquals(listOf(1L), ids("strasse", contact(1, "Anna", row(MimeTypes.ADDRESS, "Lange Straße 1"))))
    }

    @Test
    fun `all words must match, in any field`() {
        val anna = contact(1, "Anna Muster", row(MimeTypes.ADDRESS, "Hauptstr. 1\n28195 Bremen"))
        val otherAnna = contact(2, "Anna Probe", row(MimeTypes.ADDRESS, "Hamburg"))

        assertEquals(listOf(1L), ids("anna bremen", anna, otherAnna))
        assertEquals("28195 Bremen", find("anna  bremen ", anna).single().foundIn)
    }

    @Test
    fun `finds numbers in any notation`() {
        val international = contact(1, "Anna", row(MimeTypes.PHONE, "+49 151-23456"))
        val national = contact(2, "Berta", row(MimeTypes.PHONE, "0151/23456"))
        val other = contact(3, "Carl", row(MimeTypes.PHONE, "0151 99234"))

        for (query in listOf("0151 234", "+49151234", "0049 151 / 234", "15123456", "151-23")) {
            assertEquals(query, listOf(1L, 2L), ids(query, international, national, other))
        }
        assertEquals("0151/23456", find("+49151234", national).single().foundIn)
        assertEquals(listOf(2L), ids("berta 0151", international, national, other))
    }

    @Test
    fun `finds part of a number that starts with 0, whatever the separators`() {
        val national = contact(1, "Anna", row(MimeTypes.PHONE, "0151 20 02 34"))
        val international = contact(2, "Berta", row(MimeTypes.PHONE, "+49 151 20 02 34"))
        val other = contact(3, "Carl", row(MimeTypes.PHONE, "0151 20 03 45"))

        assertEquals(listOf(1L, 2L), ids("0234", national, international, other))
        assertEquals(listOf(1L, 2L), ids("00234", national, international, other))
        assertEquals(listOf(1L), ids("anna 0234", national, international, other))
    }

    @Test
    fun `digits that are no phone number are still separate words`() {
        val anna = contact(1, "Anna", row(MimeTypes.ADDRESS, "01067 Dresden"), row(MimeTypes.NOTE, "since 2024"))

        assertEquals(listOf(1L), ids("01067 2024", anna))
    }

    @Test
    fun `names the field when the name does not match`() {
        val anna = contact(1, "Anna", row(MimeTypes.ORGANIZATION, "Messe Bremen"), row(MimeTypes.ORGANIZATION, "Einkauf", column = 5))

        assertEquals("Messe Bremen", find("messe", anna).single().foundIn)
        assertEquals("Einkauf", find("einkauf", anna).single().foundIn)
        assertEquals(null, find("anna", anna).single().foundIn)
    }

    @Test
    fun `text shown as the title is not named again`() {
        assertEquals(null, find("probe", contact(1, null, row(MimeTypes.ORGANIZATION, "Probe GmbH"))).single().foundIn)
        assertEquals(null, find("+49151", contact(1, "0151/23456", row(MimeTypes.PHONE, "0151/23456"))).single().foundIn)
    }

    @Test
    fun `long text is cut down to the place of the hit`() {
        val note = "word ".repeat(1_000) + "Kundennummer 12345 " + "word ".repeat(1_000)

        val foundIn = find("12345", contact(1, "Anna", row(MimeTypes.NOTE, "First line\n$note"))).single().foundIn!!

        assertTrue(foundIn, foundIn.contains("Kundennummer 12345") && foundIn.length < 120)
        assertTrue(foundIn, foundIn.startsWith("…") && foundIn.endsWith("…"))
    }

    @Test
    fun `cut text shows a number with spaces`() {
        // Accents and ß change their length when they are compared, so they stand before the hit.
        val note = "Größe geändert, ".repeat(8) + "neue Nummer 0151 23456"

        val foundIn = find("0151 23456", contact(1, "Anna", row(MimeTypes.NOTE, note))).single().foundIn!!

        assertTrue(foundIn, foundIn.startsWith("…") && foundIn.endsWith("neue Nummer 0151 23456"))
    }

    @Test
    fun `cut text shows a hit late in one long part`() {
        val url = "https://example.com/" + "a".repeat(300) + "/leuchtturm/" + "b".repeat(300)

        val foundIn = find("leuchtturm", contact(1, "Anna", row(MimeTypes.WEBSITE, url))).single().foundIn!!

        assertTrue(foundIn, foundIn.contains("/leuchtturm/") && foundIn.length <= 82)
        assertTrue(foundIn, foundIn.startsWith("…") && foundIn.endsWith("…"))
    }

    @Test
    fun `note text and custom fields are found as written, the marker is not`() {
        val anna = contact(1, "Anna", row(MimeTypes.NOTE, "Hallo\n\n [clearcontacts] \r\nKundennummer: 12345"))

        assertEquals("Kundennummer: 12345", find("12345", anna).single().foundIn)
        assertEquals("Kundennummer: 12345", find("kundennummer", anna).single().foundIn)
        assertEquals("Hallo", find("hallo", anna).single().foundIn)
        assertEquals(emptyList<Long>(), ids("clearcontacts", anna))
        assertEquals("About [clearcontacts]", find("clearcontacts", contact(2, "Berta", row(MimeTypes.NOTE, "About [clearcontacts]"))).single().foundIn)
    }

    @Test
    fun `a URL or time in the block is found as written`() {
        val anna = contact(1, "Anna", row(MimeTypes.NOTE, "[clearcontacts]\nhttps://a.de\nMeeting 10:30"))

        assertEquals("https://a.de", find("a.de", anna).single().foundIn)
        assertEquals("Meeting 10:30", find("10:30", anna).single().foundIn)
    }

    @Test
    fun `technical values are not found`() {
        val anna = contact(1, "Anna", row(MimeTypes.PHONE, "2", column = 2), row("vnd.android.cursor.item/group_membership", "2"))

        assertEquals(emptyList<Long>(), ids("2", anna))
    }

    @Test
    fun `blank query finds nothing`() {
        assertEquals(emptyList<Long>(), ids("  ", contact(1, "Anna")))
    }

    @Test
    fun `finds 1 of 2000 contacts in under 50 ms`() {
        val contacts = (1L..2_000L).map { id ->
            contact(
                id, "Name$id Muster",
                row(MimeTypes.PHONE, "0151 ${1_000_000 + id}"),
                row(MimeTypes.EMAIL, "name$id@example.com"),
                row(MimeTypes.ADDRESS, "Hauptstr. $id\n28195 Bremen"),
                row(MimeTypes.NOTE, "Met at the fair. ".repeat(20)),
            )
        } + contact(2_001, "Zoe", row(MimeTypes.NOTE, "Kennengelernt: Leuchtturm"))
        val index = SearchIndex(contacts, "49")
        fun search() = index.find("zoe leuchtturm").map { it.contact.id }
        // Warm up, then the best run counts: pauses of a busy machine say nothing about the search.
        repeat(5) { search() }

        val best = (1..10).minOf { measureNanoTime { assertEquals(listOf(2_001L), search()) } }

        assertTrue("took ${best / 1_000} µs", best < 50_000_000)
    }
}
