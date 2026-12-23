package eu.clearcontacts.app.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.Collections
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

    @Test
    fun `semicolon at the end of a company comes back`() {
        assertRoundTrip(name("Anna"), row(MimeTypes.ORGANIZATION, 1 to "Foo;"))
        assertRoundTrip(name("Anna"), row(MimeTypes.ORGANIZATION, 1 to "Foo", 5 to "D;"))
        assertRoundTrip(name("Anna"), row(MimeTypes.ORGANIZATION, 5 to "D;;"))
        // Without a name, the company stands in for it.
        assertRoundTrip(row(MimeTypes.ORGANIZATION, 1 to "Foo;"))
    }

    @Test
    fun `odd characters at the end come back in every kind of row`() = listOf(";", "\\", ",", ":", "=", "\\;", ";;").forEach { end ->
        assertRoundTrip(
            row(MimeTypes.NAME, 1 to "A$end", 2 to "B$end", 3 to "C$end", 4 to "D$end", 5 to "E$end", 6 to "F$end", 7 to "G$end", 9 to "H$end"),
            *listOf(MimeTypes.PHONE, MimeTypes.EMAIL, MimeTypes.WEBSITE, MimeTypes.NICKNAME, MimeTypes.RELATION, MimeTypes.EVENT, MimeTypes.MESSENGER, MimeTypes.SIP, MimeTypes.NOTE)
                .map { row(it, 1 to "x$end") }.toTypedArray(),
            row(MimeTypes.PHONE, 1 to "1", 2 to "0", 3 to "Label$end"),
            row(MimeTypes.ADDRESS, 1 to "Ganz$end", 4 to "Weg$end", 10 to "Land$end"),
            row(MimeTypes.ORGANIZATION, 1 to "Foo$end", 4 to "T$end", 5 to "D$end", 6 to "R$end", 8 to "P$end"),
        )
    }

    @Test
    fun `text that reads like the start or end of a card comes back wherever the line is folded`() {
        for (word in listOf("BEGIN:VCARD", "END:VCARD")) for (length in 0..230) {
            val text = "x".repeat(length) + word
            assertRoundTrip(
                name("Anna"), row(MimeTypes.NOTE, 1 to text), row(MimeTypes.NICKNAME, 1 to text), row(MimeTypes.EMAIL, 1 to text), row(MimeTypes.WEBSITE, 1 to text),
            )
        }
    }

    @Test
    fun `number that looks like an address of a call comes back`() = assertRoundTrip(
        row(MimeTypes.PHONE, 1 to "sip:anna@example.org", 2 to "2", primary = true),
        row(MimeTypes.PHONE, 1 to "tel:+49 30 23125 001;ext=5", 2 to "0", 3 to "Pforte"),
        row(MimeTypes.PHONE, 1 to "TEL:030 23125 002"),
    )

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

    /** The file is the promise that copies made by the first version can always be read. It must never be changed. */
    @Test
    fun `a safety copy of version 1 stays readable, also without the line that says so`() {
        val anna = raw(
            row(MimeTypes.NAME, 1 to "Anna Muster", 2 to "Anna", 3 to "Muster"),
            row(MimeTypes.PHONE, 1 to "0171 3920012", 2 to "2", primary = true),
            row(MimeTypes.NOTE, 1 to "Kundin\n\n[clearcontacts]\nKundennummer: 12345"),
            DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = byteArrayOf(-1, -40, -1, -32, 0)),
            starred = true, account = AccountRef("me@example.org", "com.example"),
        )
        val nobody = raw(account = AccountRef(null, null)).copy(id = 8)
        val stored = checkNotNull(javaClass.getResourceAsStream("/vcf/safety-copy-1.vcf")).use { it.readBytes() }.toString(Charsets.UTF_8)
        val expected = listOf(Card(anna.rows, CardMeta(anna.account, true, "3", 7)), Card(emptyList(), CardMeta(nobody.account, false, null, 8, photoIncomplete = true)))

        assertEquals(ParseResult(expected, 0), read(stored))
        val before = stored.replace("X-CLEARCONTACTS-VERSION:1\r\n", "")
        assertFalse("VERSION:1" in before)
        assertEquals(ParseResult(expected, 0), read(before))

        val out = ByteArrayOutputStream()
        VCards.write(listOf(anna, nobody), out, withMeta = true, linkGroup = { if (it.id == 7L) "3" else null }, isPhotoIncomplete = { it.id == 8L })
        assertEquals("written in the same way until there is a version 2", stored, out.toString("UTF-8"))
    }

    @Test
    fun `what a card holds besides is noticed`() {
        fun hasSkipped(line: String) = read("BEGIN:VCARD\nVERSION:3.0\nN:Muster;Anna;;;\nFN:Anna\n$line\nEND:VCARD").cards.single().hasSkipped

        for (line in listOf(
            "CATEGORIES:Verein", "GENDER:F", "GEO:53.1;8.8", "X-HOBBY:Rudern", "PHOTO:https://example.org/a.jpg", "RELATED:urn:uuid:1",
            "X-ANDROID-CUSTOM:vnd.example/other;1;;;;;;;;;;;;;;", "item1.LOGO:https://example.org/b.png",
        )) assertTrue(line, hasSkipped(line))
        for (line in listOf(
            "CATEGORIES:", "PRODID:-//x", "REV:2026-12-22", "UID:1", "TEL:1", "X-JABBER:a@example.org", "X-SPOUSE:Ben", "ANNIVERSARY:2010-06-12", "TITLE:Leitung",
            "item1.TEL:1\nitem1.X-ABLabel:Hof", "ADR:;;Weg 1;;;;\nLABEL:Weg 1", "X-CLEARCONTACTS-NEW:1", "X-PHONETIC-FIRST-NAME:Anna",
            "X-ANDROID-CUSTOM:vnd.android.cursor.item/nickname;Anni;1;;;;;;;;;;;;;",
        )) assertFalse(line, hasSkipped(line))
        assertFalse("nothing of our own", read(written(raw(name("Anna")), withMeta = true)).cards.single().hasSkipped)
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
    fun `card without rows needs its account and id not to be broken`() {
        fun broken(vararg lines: String) = read((listOf("BEGIN:VCARD", "VERSION:3.0", "N:;;;;", "FN:") + lines + "END:VCARD").joinToString("\n")).broken
        val account = "X-CLEARCONTACTS-ACCOUNT:[null\\,null\\,null]"
        val id = "X-CLEARCONTACTS-RAWID:7"

        assertEquals(0, broken(account, id))
        assertEquals(1, broken("X-CLEARCONTACTS-ANYTHING:1"))
        assertEquals(1, broken(account))
        assertEquals(1, broken(id))
        assertEquals(1, broken(account, "X-CLEARCONTACTS-RAWID:x"))
        assertEquals(1, broken("X-CLEARCONTACTS-ACCOUNT:person", id))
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

    @Test
    fun `addresses of calls in other files become numbers`() {
        assertEquals(listOf(row(MimeTypes.PHONE, 1 to "+49-30-23125001,5")), rowsOf("TEL;VALUE=uri:tel:+49-30-23125001;ext=5", version = "4.0"))
        assertEquals(listOf(row(MimeTypes.PHONE, 1 to "+49-30-23125001")), rowsOf("TEL:tel:+49-30-23125001"))
        assertEquals(listOf(row(MimeTypes.SIP, 1 to "anna@example.org")), rowsOf("TEL:sip:anna@example.org"))
    }

    @Test
    fun `encoding that cannot be used is ignored`() {
        for (name in listOf("ISO-2022-CN", "x-JISAutoDetect", "nope", "?", "IBM037", "UTF-16")) {
            assertEquals("ä", rowsOf("NOTE;CHARSET=$name:ä", version = "2.1").single().values[1])
            assertEquals("ä", rowsOf("NOTE;CHARSET=$name;ENCODING=QUOTED-PRINTABLE:=C3=A4", version = "2.1").single().values[1])
        }
    }

    @Test
    fun `photo that is no picture is dropped and named`() {
        fun card(line: String) = read("BEGIN:VCARD\nVERSION:3.0\nFN:Anna\n$line\nEND:VCARD").cards.single()
        fun photo(bytes: ByteArray) = card("PHOTO;ENCODING=b:${java.util.Base64.getEncoder().encodeToString(bytes)}")
        val anna = listOf(row(MimeTypes.NAME, 1 to "Anna"))

        for (line in listOf("PHOTO;ENCODING=b:aGFsbG8gV2VsdCwgZGFzIGlzdCBrZWluIEJpbGQ=", "PHOTO;ENCODING=b:%%%", "PHOTO:data:image/jpeg", "PHOTO:data:image/jpeg;base64,aGFsbG8=")) {
            assertEquals(Card(anna, null, photoDropped = true), card(line))
        }
        for (line in listOf("PHOTO:https://example.com/a.jpg", "PHOTO;ENCODING=b:", "NOTE: ")) assertFalse(card(line).photoDropped)

        fun bytes(text: String) = text.toByteArray(Charsets.ISO_8859_1) + ByteArray(20)
        val pictures = listOf(
            jpeg, bytes("\u0089PNG\r\n\u001A\n"), bytes("GIF89a"), bytes("GIF87a"), bytes("RIFF1234WEBPVP8 "), bytes("\u0000\u0000\u0000\u0018ftypheic"),
            bytes("\u0000\u0000\u0000\u0018ftypmif1"),
        )
        for (picture in pictures) assertEquals(Card(anna + DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = picture), null), photo(picture))
        for (other in listOf(bytes("RIFF1234WAVE"), bytes("\u0000\u0000\u0000\u0018ftypisom"), jpeg.copyOf(2))) assertTrue(photo(other).photoDropped)
    }

    @Test
    fun `a photo that is not whole is marked, and copies without the mark can be read`() {
        val anna = raw(name("Anna"))
        fun written(isIncomplete: Boolean) = ByteArrayOutputStream().also {
            VCards.write(listOf(anna), it, withMeta = true, isPhotoIncomplete = { isIncomplete })
        }.toString("UTF-8")

        assertEquals(listOf(true, false), listOf(true, false).map { read(written(it)).cards.single().meta!!.photoIncomplete })
        assertEquals("the format is the old one otherwise", written(withMeta = true, raws = arrayOf(anna)), written(false))
        assertEquals(1, written(true).lines().count { "PHOTO" in it })
    }

    // --- Card by card ---

    @Test
    fun `cards are handed over as they are read`() {
        val text = written(raw(name("Anna")), raw(name("Ben")))
        val seen = mutableListOf<String?>()
        val failing = SequenceInputStream(text.toByteArray().inputStream(), object : InputStream() {
            override fun read(): Int = throw IOException("gone")
        })

        assertThrows(IOException::class.java) { VCards.read(failing) { seen += it.rows.single().values[1] } }
        assertEquals(listOf("Anna", "Ben"), seen)
        assertEquals(1, VCards.read(("$text\nBEGIN:VCARD\n").toByteArray().inputStream()) {})
    }

    @Test
    fun `what the caller throws is not a broken card`() {
        var calls = 0
        val text = written(raw(name("Anna")), raw(name("Ben")))

        assertThrows(IllegalStateException::class.java) {
            VCards.read(text.toByteArray().inputStream()) {
                calls++
                error("full")
            }
        }
        assertEquals(1, calls)
    }

    // --- Very large files ---

    /** [text] so often that it makes up [length] bytes, without having them in memory. */
    private fun repeated(text: String, length: Long) = object : InputStream() {
        private val bytes = text.toByteArray()
        private var position = 0L
        override fun read(): Int = if (position == length) -1 else bytes[(position++ % bytes.size).toInt()].toInt() and 255
        override fun read(target: ByteArray, offset: Int, count: Int): Int {
            val size = minOf(count.toLong(), length - position).toInt()
            if (size == 0) return -1
            for (index in 0 until size) target[offset + index] = bytes[((position + index) % bytes.size).toInt()]
            position += size
            return size
        }
    }

    private fun joined(vararg parts: Any): InputStream =
        SequenceInputStream(Collections.enumeration(parts.map { if (it is String) it.toByteArray().inputStream() else it as InputStream }))

    @Test
    fun `huge card is broken, the others are read`() {
        val anna = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Anna\r\nEND:VCARD\r\n"
        val start = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Riese\r\n"
        val size = 100_000_000L
        val contents = listOf(
            // One endless line, many folded ones, many empty ones and many properties.
            joined("NOTE:", repeated("x", size), "\r\n"),
            joined("PHOTO;ENCODING=b:/9j/\r\n", repeated(" ${"A".repeat(74)}\r\n", 77 * 1_000_000L)),
            joined(repeated("\n", 50_000_000L)),
            joined(repeated("X-A:1\r\n", 7 * 10_000_000L)),
        )
        for ((index, content) in contents.withIndex()) {
            val result = VCards.read(joined(anna, start, content, "END:VCARD\r\n", anna))
            assertEquals("$index", listOf("Anna", "Anna"), result.cards.map { it.rows.single().values[1] }.filter { it != "Riese" })
            // Empty lines hold nothing and need no room.
            assertEquals("$index", if (index == 2) 0 else 1, result.broken)
        }
    }

    @Test
    fun `line of countless parts is a huge card too`() {
        val anna = "BEGIN:VCARD\nVERSION:3.0\nFN:Anna\nEND:VCARD\n"
        for (start in listOf("NICKNAME:", "ORG:", "TEL;TYPE=")) for (part in listOf("a,", "a;")) {
            val result = VCards.read(joined("BEGIN:VCARD\nVERSION:3.0\nFN:Riese\n$start", repeated(part, 10_000_000L), "a:1\nEND:VCARD\n", anna))
            assertEquals("$start $part", 1 to 1, result.broken to result.cards.size)
        }
        // In a text of our own they are no separators.
        assertRoundTrip(name("Anna"), row(MimeTypes.NOTE, 1 to ",;".repeat(1_000_000)))
    }

    @Test
    fun `huge card may hold another one or lack its end`() {
        val anna = "BEGIN:VCARD\nVERSION:2.1\nFN:Anna\nEND:VCARD\n"
        fun huge() = joined("BEGIN:VCARD\nVERSION:2.1\nNOTE:", repeated("x", 100_000_000L), "\n")

        val inside = VCards.read(joined(huge(), "AGENT:\n", anna, "END:VCARD\n", anna))
        assertEquals(1 to 1, inside.broken to inside.cards.size)
        val noEnd = VCards.read(joined(huge(), anna))
        assertEquals(1 to 1, noEnd.broken to noEnd.cards.size)
        val cutOff = VCards.read(joined(anna, huge()))
        assertEquals(1 to 1, cutOff.broken to cutOff.cards.size)
    }

    @Test
    fun `endless line without a card is not collected`() {
        assertEquals(ParseResult(emptyList(), 0), VCards.read(repeated("x", 600_000_000L)))
        val anna = "\r\nBEGIN:VCARD\r\nVERSION:3.0\r\nFN:Änne 🎉\r\nEND:VCARD\r\n"
        val wide = joined("\uFEFFx".toByteArray(Charsets.UTF_16LE).inputStream(), repeated("x\u0000", 600_000_000L), anna.toByteArray(Charsets.UTF_16LE).inputStream())
        assertEquals("Änne 🎉", VCards.read(wide).cards.single().rows.single().values[1])
    }

    @Test
    fun `largest photo and note that Android can hold are no huge card`() = assertRoundTrip(
        row(MimeTypes.NAME, 1 to "Anna", 2 to "Anna"),
        row(MimeTypes.NOTE, 1 to "ä,\n".repeat(400_000)),
        DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = jpeg + ByteArray(1024 * 1024 * 3) { (it * 31).toByte() }),
    )

    @Test(timeout = 5_000)
    fun `many rows in one card take no long time`() {
        val rows = List(20_000) { row(MimeTypes.PHONE, 1 to "$it") }
        assertEquals(rows, read(written(raw(*rows.toTypedArray()))).cards.single().rows)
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