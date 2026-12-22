package eu.clearcontacts.app.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val GROUP = "vnd.android.cursor.item/group_membership"
private const val OTHER_APP = "vnd.android.cursor.item/vnd.other"

class VCardsTest {
    private fun raw(vararg rows: DataRow, starred: Boolean = false, account: AccountRef = AccountRef("person@example.org", "com.example")) =
        RawContact(7, account, sourceId = "s", version = 3, starred = starred, rows = rows.toList())

    private fun row(mimeType: String, vararg values: Pair<Int, String>, primary: Boolean = false) =
        DataRow(0, mimeType, mapOf(*values), isPrimary = primary)

    private fun name(first: String) = row(MimeTypes.NAME, 1 to first, 2 to first)

    private fun written(vararg raws: RawContact, withMeta: Boolean = false, linkGroup: (RawContact) -> String? = { null }): String {
        val out = ByteArrayOutputStream()
        VCards.write(raws.toList(), out, withMeta, linkGroup)
        return out.toString("UTF-8")
    }

    private fun read(text: String) = VCards.read(text.toByteArray().inputStream())
    private fun file(name: String) = checkNotNull(javaClass.getResourceAsStream("/vcf/$name")).use(VCards::read)
    private fun rowsOf(vararg lines: String, version: String = "3.0") =
        read((listOf("BEGIN:VCARD", "VERSION:$version") + lines + "END:VCARD").joinToString("\r\n")).cards.single().rows

    private fun assertRoundTrip(vararg rows: DataRow) {
        val result = read(written(raw(*rows)))
        assertEquals(0, result.broken)
        assertEquals(rows.toList(), result.cards.single().rows)
    }

    private val jpeg = byteArrayOf(-1, -40, -1, -32) + ByteArray(200) { it.toByte() } + byteArrayOf(-1, -39)

    // --- There and back ---

    @Test
    fun `everything comes back as it was`() = assertRoundTrip(
        row(
            MimeTypes.NAME, 1 to "Dr. Änne Eva Müller-Straße jr.", 2 to "Änne", 3 to "Müller-Straße", 4 to "Dr.", 5 to "Eva", 6 to "jr.",
            7 to "Enne", 8 to "Efa", 9 to "Müller",
        ),
        row(MimeTypes.NICKNAME, 1 to "Änni, die Große", 2 to "1"),
        row(MimeTypes.PHONE, 1 to "0171 3920012", 2 to "2", primary = true),
        row(MimeTypes.PHONE, 1 to "+49 30 23125 001,;5", 2 to "0", 3 to "Werkstatt; hinten, 🎉"),
        row(MimeTypes.EMAIL, 1 to "a@example.org", 2 to "1"),
        row(MimeTypes.EMAIL, 1 to "b@example.org", 2 to "3", primary = true),
        row(
            MimeTypes.ADDRESS, 1 to "Hauptstr. 1\nPF 12\n28195 Bremen", 2 to "1", 4 to "Hauptstr. 1, Hof; links\nHinterhaus", 5 to "PF 12",
            6 to "Mitte", 7 to "Bremen", 8 to "HB", 9 to "28195", 10 to "Österreich",
        ),
        row(MimeTypes.ADDRESS, 2 to "1", 4 to "Nebenstr. 2"),
        row(MimeTypes.ORGANIZATION, 1 to "Beispiel, Söhne; Co", 2 to "1", 4 to "Leitung", 5 to "Einkauf; Lager", 6 to "Alles", 8 to "Baispil"),
        row(MimeTypes.WEBSITE, 1 to "https://example.org/a?b=c,d;e", 2 to "1"),
        row(MimeTypes.EVENT, 1 to "1985-05-03", 2 to "3"),
        row(MimeTypes.EVENT, 1 to "2010-06-12", 2 to "1"),
        row(MimeTypes.EVENT, 1 to "--02-29", 2 to "0", 3 to "Namenstag"),
        row(MimeTypes.RELATION, 1 to "Ben", 2 to "2"),
        row(MimeTypes.RELATION, 1 to "Mia", 2 to "0", 3 to "Patin"),
        row(MimeTypes.MESSENGER, 1 to "a b%c@example.org", 2 to "1", 5 to "7"),
        row(MimeTypes.MESSENGER, 1 to "änne", 5 to "-1", 6 to "Matrix \"neu\"; x"),
        row(MimeTypes.SIP, 1 to "a@example.org", 2 to "2"),
        row(MimeTypes.NOTE, 1 to " Hallo Welt, \\n ist kein Umbruch;\n\n  C:\\neu\n\n[clearcontacts]\nKundennummer: 12345\nohne Feld\n"),
        DataRow(0, MimeTypes.PHOTO, emptyMap(), isPrimary = true, blob = jpeg),
    )

    @Test
    fun `every type comes back`() {
        fun types(mimeType: String, last: Int, vararg more: Pair<Int, String>) =
            (1..last).map { row(mimeType, 1 to "$it", 2 to "$it", *more) }.toTypedArray()
        val birthdayIsNoLabel = types(MimeTypes.EVENT, 2)

        assertRoundTrip(
            name("Anna"), *types(MimeTypes.PHONE, 20), *types(MimeTypes.EMAIL, 4), *types(MimeTypes.ADDRESS, 3, 4 to "Weg"),
            *types(MimeTypes.WEBSITE, 7), *types(MimeTypes.MESSENGER, 3, 5 to "3"), *types(MimeTypes.SIP, 3), *types(MimeTypes.NICKNAME, 5),
            *types(MimeTypes.RELATION, 14), *birthdayIsNoLabel,
        )
        assertRoundTrip(*(0..8).map { row(MimeTypes.MESSENGER, 1 to "x$it", 5 to "$it") }.toTypedArray())
    }

    @Test
    fun `rows without a type and with an own label come back`() = listOf(
        MimeTypes.PHONE, MimeTypes.EMAIL, MimeTypes.WEBSITE, MimeTypes.MESSENGER, MimeTypes.SIP, MimeTypes.NICKNAME, MimeTypes.RELATION, MimeTypes.EVENT,
    ).forEach { assertRoundTrip(row(it, 1 to "x"), row(it, 1 to "y", 2 to "0", 3 to "Home"), row(it, 1 to "x")) }

    @Test
    fun `several companies keep their own titles`() = assertRoundTrip(
        row(MimeTypes.ORGANIZATION, 1 to "Eins"),
        row(MimeTypes.ORGANIZATION, 1 to "Zwei", 2 to "0", 3 to "Ehrenamt", 4 to "Kassenwart"),
        row(MimeTypes.ORGANIZATION, 5 to "Nur Abteilung", 6 to "Rolle"),
        row(MimeTypes.ORGANIZATION, 2 to "1", 4 to "Nur Titel"),
    )

    @Test
    fun `mark for the whole contact comes back`() = assertRoundTrip(
        row(MimeTypes.PHONE, 1 to "1", 2 to "2").copy(isPrimary = true, isSuperPrimary = true),
        row(MimeTypes.PHONE, 1 to "2", 2 to "2"),
        row(MimeTypes.EMAIL, 1 to "a@example.org").copy(isPrimary = true),
    )

    @Test
    fun `contact without a name stays without one but others see what it is`() {
        val company = raw(row(MimeTypes.PHONE, 1 to "1"), row(MimeTypes.ORGANIZATION, 1 to "Bäckerei Probe"))

        assertTrue("\r\nFN:Bäckerei Probe\r\n" in written(company))
        assertRoundTrip(*company.rows.toTypedArray())
        assertRoundTrip(row(MimeTypes.NOTE, 1 to "nur eine Notiz"))
        assertRoundTrip(row(MimeTypes.NAME, 7 to "Anna"), row(MimeTypes.EMAIL, 1 to "a@example.org"))
    }

    @Test
    fun `full name alone comes back, even if it is also the company`() {
        assertRoundTrip(row(MimeTypes.NAME, 1 to "Nur ganz"))
        assertRoundTrip(row(MimeTypes.NAME, 1 to "Messe"), row(MimeTypes.ORGANIZATION, 1 to "Messe"))
    }

    @Test
    fun `birthday that is no date is kept as text`() {
        assertRoundTrip(name("Anna"), row(MimeTypes.EVENT, 1 to "im Mai, abends", 2 to "3"))
        assertRoundTrip(name("Anna"), row(MimeTypes.EVENT, 1 to "2023-02-30", 2 to "3"))
        assertTrue("BDAY;VALUE=text:im Mai" in written(raw(row(MimeTypes.EVENT, 1 to "im Mai", 2 to "3"))))
    }

    @Test
    fun `line breaks of Windows become plain ones`() {
        val rows = read(written(raw(row(MimeTypes.NOTE, 1 to "a\r\nb\r\n\r\n[clearcontacts]\r\nNr:12")))).cards.single().rows

        assertEquals(listOf(row(MimeTypes.NOTE, 1 to "a\nb\n\n[clearcontacts]\nNr:12")), rows)
    }

    @Test
    fun `long values survive folding`() {
        val text = (1..400).joinToString("") { if (it % 7 == 0) "   " else "ä🎉" }

        assertRoundTrip(row(MimeTypes.NOTE, 1 to text), row(MimeTypes.PHONE, 1 to "1", 2 to "0", 3 to text.trim()))
        assertTrue(written(raw(row(MimeTypes.NOTE, 1 to text))).lines().all { it.length <= 80 })
    }

    @Test
    fun `other language of the phone changes nothing`() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr"))
            `everything comes back as it was`()
            assertEquals("a@example.org", rowsOf("email;type=internet,home:a@example.org").single().values[1])
        } finally {
            Locale.setDefault(before)
        }
    }

    // --- Writing ---

    @Test
    fun `others can read what is written`() {
        val text = written(
            raw(
                row(MimeTypes.NAME, 1 to "Anna Muster", 2 to "Anna", 3 to "Muster"),
                row(MimeTypes.PHONE, 1 to "0171 3920012", 2 to "2", primary = true),
                row(MimeTypes.EVENT, 1 to "--05-03", 2 to "3"),
                row(MimeTypes.RELATION, 1 to "Ben", 2 to "14"),
                row(MimeTypes.MESSENGER, 1 to "anna", 5 to "3"),
            ),
        )

        assertEquals(
            """
            BEGIN:VCARD
            VERSION:3.0
            N:Muster;Anna;;;
            FN:Anna Muster
            TEL;TYPE=CELL,PREF:0171 3920012
            BDAY:--05-03
            item1.X-ABRELATEDNAMES:Ben
            item1.X-ABLabel:_${'$'}!<Spouse>!${'$'}_
            IMPP;X-SERVICE-TYPE=Skype:skype:anna
            END:VCARD

            """.trimIndent().replace("\n", "\r\n"),
            text,
        )
    }

    @Test
    fun `export contains no X-CLEARCONTACTS line`() {
        val text = written(raw(name("Anna"), starred = true), linkGroup = { "4" })

        assertFalse("X-CLEARCONTACTS" in text)
        assertFalse("person@example.org" in text)
        assertNull(read(text).cards.single().meta)
    }

    @Test
    fun `safety copy keeps account, favorite, link and id`() {
        val google = raw(name("Anna"), starred = true, account = AccountRef("a,b;c\\n\"@example.org", "com.example", "plus"))
        val device = raw(name("Ben"), account = AccountRef(null, null)).copy(id = 8)
        val result = read(written(google, device, withMeta = true) { if (it.id == 7L) "group 1" else null })

        assertEquals(
            listOf(CardMeta(google.account, true, "group 1", 7), CardMeta(device.account, false, null, 8)),
            result.cards.map { it.meta },
        )
    }

    @Test
    fun `rows of other apps are left out`() {
        val anna = raw(name("Anna"), row(GROUP, 1 to "5"), DataRow(0, OTHER_APP, mapOf(1 to "x"), blob = byteArrayOf(1)))
        assertEquals(listOf(name("Anna")), read(written(anna)).cards.single().rows)
    }

    @Test
    fun `raw contact with nothing to write is in a safety copy but not in an export`() {
        val empty = raw(row(GROUP, 1 to "5"))

        assertEquals("", written(empty))
        val copy = read(written(empty, withMeta = true))
        assertEquals(0, copy.broken)
        assertEquals(Card(emptyList(), CardMeta(empty.account, false, null, 7)), copy.cards.single())
    }

    @Test
    fun `writing leaves the stream open and can go on`() {
        var closed = false
        val out = object : ByteArrayOutputStream() {
            override fun close() {
                closed = true
            }
        }
        VCards.write(listOf(raw(name("Anna"))), out, withMeta = false)
        VCards.write(listOf(raw(name("Ben"))), out, withMeta = false)

        assertFalse(closed)
        assertEquals(listOf("Anna", "Ben"), VCards.read(out.toByteArray().inputStream()).cards.map { it.rows.single().values[1] })
    }

    // --- Files of other apps ---

    @Test
    fun `reads what Google Contacts exports`() {
        val result = file("google.vcf")

        assertEquals(0, result.broken)
        assertEquals(
            listOf(
                row(MimeTypes.NAME, 1 to "Dr. Anna Eva Müller", 2 to "Anna", 3 to "Müller", 4 to "Dr.", 5 to "Eva"),
                row(MimeTypes.NICKNAME, 1 to "Anni"),
                row(MimeTypes.EMAIL, 1 to "anna@example.org", 2 to "1"),
                row(MimeTypes.EMAIL, 1 to "werkstatt@example.org", 2 to "0", 3 to "Werkstatt"),
                row(MimeTypes.PHONE, 1 to "0171 3920012", 2 to "2", primary = true),
                row(MimeTypes.PHONE, 1 to "+49 30 23125 001", 2 to "3"),
                row(MimeTypes.PHONE, 1 to "+49 30 23125 002"),
                row(MimeTypes.ADDRESS, 2 to "1", 4 to "Hauptstr. 1", 7 to "Bremen", 9 to "28195", 10 to "Deutschland"),
                row(MimeTypes.ORGANIZATION, 1 to "Beispiel, Söhne GmbH", 4 to "Leitung", 5 to "Einkauf"),
                row(MimeTypes.EVENT, 1 to "--05-03", 2 to "3"),
                row(MimeTypes.WEBSITE, 1 to "https://example.org/anna", 2 to "1"),
                row(MimeTypes.EVENT, 1 to "2010-06-12", 2 to "1"),
                row(MimeTypes.RELATION, 1 to "Ben Beispiel", 2 to "2"),
                row(MimeTypes.NOTE, 1 to "Erste Zeile\nZweite Zeile ist so lang, dass sie in der Datei umgebrochen wird 🎉"),
            ),
            result.cards[0].rows,
        )
        assertEquals(
            listOf(row(MimeTypes.ORGANIZATION, 1 to "Bäckerei Probe"), row(MimeTypes.PHONE, 1 to "+49 30 23125 003", 2 to "3")),
            result.cards[1].rows,
        )
    }

    @Test
    fun `reads what Samsung exports`() {
        val result = file("samsung.vcf")

        assertEquals(0, result.broken)
        assertEquals(
            listOf(
                row(MimeTypes.NAME, 1 to "Jürgen Müller", 2 to "Jürgen", 3 to "Müller"),
                row(MimeTypes.PHONE, 1 to "0171 3920013", 2 to "2", primary = true),
                row(MimeTypes.PHONE, 1 to "03023125004", 2 to "4"),
                row(MimeTypes.PHONE, 1 to "03023125005", 2 to "0", 3 to "Laube"),
                row(MimeTypes.EMAIL, 1 to "juergen@example.org", 2 to "1"),
                row(MimeTypes.ADDRESS, 2 to "1", 4 to "Gartenstr. 2", 7 to "Köln", 9 to "50667"),
                row(MimeTypes.ORGANIZATION, 1 to "Muster AG", 4 to "Meister", 5 to "Lager"),
                row(MimeTypes.WEBSITE, 1 to "https://example.com"),
                row(MimeTypes.NOTE, 1 to "Erste Zeile\nZweite ä"),
                row(MimeTypes.EVENT, 1 to "1985-05-03", 2 to "3"),
                row(MimeTypes.NICKNAME, 1 to "Jürg", 2 to "1"),
                row(MimeTypes.EVENT, 1 to "2010-06-12", 2 to "1"),
                row(MimeTypes.RELATION, 1 to "Eva", 2 to "0", 3 to "Patin"),
                row(MimeTypes.MESSENGER, 1 to "juergen.example", 5 to "3"),
                DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = jpeg),
            ),
            result.cards.single().rows,
        )
    }

    @Test
    fun `reads what an iPhone exports`() {
        val result = file("ios.vcf")

        assertEquals(0, result.broken)
        assertEquals(
            listOf(
                row(MimeTypes.NAME, 1 to "Carla Muster", 2 to "Carla", 3 to "Muster", 7 to "Karla"),
                row(MimeTypes.ORGANIZATION, 1 to "Example Org"),
                row(MimeTypes.EMAIL, 1 to "carla@example.net", 2 to "3", primary = true),
                row(MimeTypes.PHONE, 1 to "0171 3920014", 2 to "2", primary = true),
                row(MimeTypes.PHONE, 1 to "+49 30 23125 006", 2 to "0", 3 to "Ferienhaus"),
                row(MimeTypes.PHONE, 1 to "+49 30 23125 007", 2 to "12"),
                row(MimeTypes.ADDRESS, 2 to "1", 4 to "Am Markt 3\nHinterhaus", 7 to "Bremen", 9 to "28195", 10 to "Germany", primary = true),
                row(MimeTypes.WEBSITE, 1 to "https://example.net", 2 to "1", primary = true),
                row(MimeTypes.EVENT, 1 to "--02-29", 2 to "3"),
                // The same address is in the file a second time as X-JABBER.
                row(MimeTypes.MESSENGER, 1 to "carla@example.net", 2 to "1", 5 to "7", primary = true),
                row(MimeTypes.MESSENGER, 1 to "carla m", 2 to "2", 5 to "-1", 6 to "Telegram"),
                DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = jpeg),
            ),
            result.cards.single().rows,
        )
    }

    @Test
    fun `reads version 4 as Nextcloud exports it`() {
        val result = file("nextcloud.vcf")

        assertEquals(0, result.broken)
        assertEquals(
            listOf(
                row(MimeTypes.NAME, 1 to "Dora Beispiel", 2 to "Dora", 3 to "Beispiel", 4 to "Dr. Prof.", 5 to "Mia Lea"),
                row(MimeTypes.PHONE, 1 to "+49 30 23125 008", 2 to "1"),
                row(MimeTypes.PHONE, 1 to "+49-171-3920015", 2 to "2", primary = true),
                row(MimeTypes.EMAIL, 1 to "dora@example.org", 2 to "2"),
                row(
                    MimeTypes.ADDRESS, 1 to "Beispielweg 4\n20095 Hamburg", 2 to "2", 4 to "Beispielweg 4", 5 to "PF 12", 7 to "Hamburg", 8 to "HH",
                    9 to "20095", 10 to "Deutschland",
                ),
                row(MimeTypes.EVENT, 1 to "1979-01-01", 2 to "3"),
                row(MimeTypes.EVENT, 1 to "2005-06-07", 2 to "1"),
                row(MimeTypes.RELATION, 1 to "Emil Beispiel", 2 to "14"),
                row(MimeTypes.MESSENGER, 1 to "dora", 5 to "-1", 6 to "matrix"),
                row(MimeTypes.SIP, 1 to "dora@example.org"),
                row(MimeTypes.NOTE, 1 to "Zeile 1\n\n[clearcontacts]\nKundennummer: 12345"),
                DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = jpeg),
            ),
            result.cards.single().rows,
        )
    }

    @Test
    fun `reads Latin-1, declared or not`() {
        val result = file("latin1.vcf")

        assertEquals(0, result.broken)
        assertEquals(
            listOf(
                listOf(
                    row(MimeTypes.NAME, 1 to "Jörg Größe", 2 to "Jörg", 3 to "Größe"),
                    row(MimeTypes.NOTE, 1 to "Früher hier, jetzt dort"),
                    row(MimeTypes.PHONE, 1 to "030 23125 009", 2 to "1"),
                ),
                listOf(row(MimeTypes.NAME, 2 to "Käthe", 3 to "Schäfer"), row(MimeTypes.NOTE, 1 to "schön und schön")),
            ),
            result.cards.map { it.rows },
        )
    }

    // --- Single properties ---

    @Test
    fun `versions can be mixed in one file`() {
        val text = listOf("2.1", "3.0", "4.0").joinToString("\n") { "BEGIN:VCARD\nVERSION:$it\nFN:V $it\nTEL;TYPE=home:1\nEND:VCARD" }

        assertEquals(
            listOf("2.1", "3.0", "4.0").map { listOf(row(MimeTypes.NAME, 1 to "V $it"), row(MimeTypes.PHONE, 1 to "1", 2 to "1")) },
            read(text).cards.map { it.rows },
        )
    }

    @Test
    fun `byte order mark and UTF-16 are understood`() {
        val card = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Änne\r\nEND:VCARD\r\n"
        val expected = ParseResult(listOf(Card(listOf(row(MimeTypes.NAME, 1 to "Änne")), null)), 0)

        assertEquals(expected, read("\uFEFF$card"))
        assertEquals(ParseResult(expected.cards + expected.cards, 0), read("$card\uFEFF$card"))
        assertEquals(expected, VCards.read("\uFEFF$card".toByteArray(Charsets.UTF_16LE).inputStream()))
        assertEquals(expected, VCards.read("\uFEFF$card".toByteArray(Charsets.UTF_16BE).inputStream()))
    }

    @Test
    fun `character split by a fold is put together`() {
        val bytes = "FN:Ä".toByteArray()
        val card = "BEGIN:VCARD\r\nVERSION:3.0\r\n".toByteArray() + bytes.dropLast(1) + "\r\n ".toByteArray() + bytes.last() + "\r\nEND:VCARD".toByteArray()
        assertEquals("Ä", VCards.read(card.inputStream()).cards.single().rows.single().values[1])
    }

    @Test
    fun `any line break will do`() {
        val card = "BEGIN:VCARD\nVERSION:3.0\nFN:Anna\n  Muster\nNOTE:x\nEND:VCARD\n"
        for (lineBreak in listOf("\n", "\r", "\r\n", "\r\r\n")) {
            val rows = read(card.replace("\n", lineBreak)).cards.single().rows
            assertEquals(listOf(row(MimeTypes.NAME, 1 to "Anna Muster"), row(MimeTypes.NOTE, 1 to "x")), rows)
        }
    }

    @Test
    fun `only the omit-year mark of Apple removes a year`() {
        fun birthday(line: String) = rowsOf(line).single().values[1]

        assertEquals("--05-03", birthday("BDAY;X-APPLE-OMIT-YEAR=1604:1604-05-03"))
        assertEquals("--05-03", birthday("BDAY;VALUE=date;X-APPLE-OMIT-YEAR=1604:16040503"))
        assertEquals("1985-05-03", birthday("BDAY;X-APPLE-OMIT-YEAR=1604:1985-05-03"))
        assertEquals("1604-05-03", birthday("BDAY:1604-05-03"))
        assertEquals("--05-03", birthday("BDAY:--05-03"))
        assertEquals("1985-05-03", birthday("BDAY:19850503"))
        assertEquals("1985-02-30", birthday("BDAY:1985-02-30"))
    }

    @Test
    fun `broken quoted-printable keeps the text`() {
        assertEquals("100 = gut ä", rowsOf("NOTE;ENCODING=QUOTED-PRINTABLE:100 = gut =C3=A4", version = "2.1").single().values[1])
        // A soft break in the last line must not swallow the end of the card.
        assertEquals("x", rowsOf("NOTE;ENCODING=QUOTED-PRINTABLE:x=", version = "2.1").single().values[1])
    }

    @Test
    fun `photo behind a link is not loaded`() {
        assertEquals(listOf(row(MimeTypes.NAME, 1 to "Anna")), rowsOf("FN:Anna", "PHOTO;VALUE=uri:https://example.com/a.jpg"))
        assertEquals(listOf(row(MimeTypes.NAME, 1 to "Anna")), rowsOf("FN:Anna", "PHOTO:https://example.com/a.jpg", version = "4.0"))
    }

    // --- Broken files ---

    @Test
    fun `broken card is counted, the others are read`() {
        val good = "BEGIN:VCARD\nVERSION:3.0\nFN:%s\nEND:VCARD\n"
        val bad = listOf(
            "BEGIN:VCARD\nVERSION:3.0\nFN:ohne Ende\n",
            "BEGIN:VCARD\nVERSION:3.0\nEND:VCARD\n",
            "BEGIN:VCARD\nVERSION:3.0\nFN:\nN:;;;;\nTEL:\nX-UNKNOWN:1\nEND:VCARD\n",
            "BEGIN:VCARD\n\u0000\u0001 nur Unsinn\nEND:VCARD\n",
        )
        val result = read(good.format("Anna") + bad.joinToString(good.format("Ben")) + good.format("Eva"))

        assertEquals(4, result.broken)
        assertEquals(listOf("Anna", "Ben", "Ben", "Ben", "Eva"), result.cards.map { it.rows.single().values[1] })
    }

    @Test
    fun `line that makes no sense does not break its card`() {
        assertEquals(
            listOf(name("Anna").copy(values = mapOf(1 to "Anna")), row(MimeTypes.PHONE, 1 to "1")),
            rowsOf("FN:Anna", "Unsinn ohne Doppelpunkt", ":", "GEO:x", "REV:gestern", "KEY;ENCODING=b:%%%", "TZ:?", "PHOTO;ENCODING=b:", "IMPP:", "IMPP:xmpp:", "PHOTO:data:image/jpeg", "TEL:1"),
        )
    }

    @Test
    fun `card inside a card belongs to it`() {
        val text = "BEGIN:VCARD\nVERSION:2.1\nFN:Anna\nAGENT:\nBEGIN:VCARD\nVERSION:2.1\nFN:Ben\nTEL:1\nEND:VCARD\nNOTE:x\nEND:VCARD"
        assertEquals(ParseResult(listOf(Card(listOf(row(MimeTypes.NAME, 1 to "Anna"), row(MimeTypes.NOTE, 1 to "x")), null)), 0), read(text))
    }

    @Test
    fun `cut off file keeps the complete cards`() {
        val text = written(raw(name("Anna")), raw(name("Ben"), DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = jpeg)))
        val result = read(text.dropLast(100))

        assertEquals(1, result.broken)
        assertEquals(listOf("Anna"), result.cards.map { it.rows.single().values[1] })
    }

    @Test
    fun `cut off anywhere never throws`() {
        val bytes = checkNotNull(javaClass.getResourceAsStream("/vcf/samsung.vcf")).use { it.readBytes() }
        for (length in 0 until bytes.size step 3) {
            val result = VCards.read(bytes.copyOf(length).inputStream())
            assertTrue(result.cards.size + result.broken <= 1)
        }
    }

    @Test
    fun `a jpeg or empty file yields no cards and does not throw`() {
        val nothing = ParseResult(emptyList(), 0)

        assertEquals(nothing, VCards.read(jpeg.inputStream()))
        assertEquals(nothing, read(""))
        assertEquals(nothing, read("\uFEFF"))
        assertEquals(nothing, read("Nur Text: ohne Karte\n"))
    }

    @Test
    fun `failing stream is not taken for the end of the file`() {
        val failing = object : InputStream() {
            private val start = ByteArrayInputStream("BEGIN:VCARD\n".toByteArray())
            override fun read(): Int = start.read().also { if (it < 0) throw IOException("gone") }
        }
        assertThrows(IOException::class.java) { VCards.read(failing) }
    }
}