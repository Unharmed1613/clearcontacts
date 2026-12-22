package eu.clearcontacts.app.core

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val DEVICE = AccountRef(null, null)
private val CLOUD = AccountRef("me@example.org", "com.example")
private const val GROUP_ROW = "vnd.android.cursor.item/group_membership"

class RestoreDiffTest {
    private var nextRow = 1L

    private fun row(mimeType: String, vararg values: Pair<Int, String>, default: Boolean = false) =
        DataRow(nextRow++, mimeType, mapOf(*values), isPrimary = default, isSuperPrimary = default)

    private fun name(name: String) = row(MimeTypes.NAME, 1 to name, 2 to name)
    private fun phone(number: String, type: String = "2") = row(MimeTypes.PHONE, 1 to number, 2 to type)
    private fun email(address: String) = row(MimeTypes.EMAIL, 1 to address, 2 to "1")
    private fun note(text: String) = row(MimeTypes.NOTE, 1 to text)
    private fun photo() = row(MimeTypes.PHOTO, 14 to "7")

    private fun raw(id: Long, vararg rows: DataRow, account: AccountRef = DEVICE, starred: Boolean = false) =
        RawContact(id, account, null, version = 1, starred = starred, rows = rows.toList())

    private fun contact(vararg raws: RawContact) = Contact(raws.first().id + 1_000, "", null, null, null, raws.toList())

    /** What a Safety copy made now would hold of [contacts]; [photos] are the hashes of the whole ones. */
    private fun copyOf(vararg contacts: Contact, photos: Map<Long, String> = emptyMap()): List<SafetyCard> = contacts.flatMap { contact ->
        val out = ByteArrayOutputStream()
        VCards.write(contact.raws, out, withMeta = true, linkGroup = { if (contact.raws.size > 1) "${contact.id}" else null })
        val read = VCards.read(out.toByteArray().inputStream())
        assertEquals(0, read.broken)
        read.cards.map { SafetyCard(it, photos[it.meta!!.rawId]) }
    }

    private fun diff(copy: List<SafetyCard>, vararg now: Contact, photos: PhotoHashes = emptyMap()): RestoreDiff =
        restoreDiff(copy, now.toList(), matchCards(copy, now.flatMap { it.raws }, "49"), photos)

    private fun RestoreDiff.changed() = differences.single() as Difference.Changed
    private fun RestoreDiff.titles() = differences.map { titleOf(it.card.rows) }

    private fun RawContact.with(vararg more: DataRow) = copy(version = version + 1, rows = rows + more)
    private fun RawContact.without(row: DataRow) = copy(version = version + 1, rows = rows.filter { it.id != row.id })
    private fun RawContact.replacing(row: DataRow, vararg values: Pair<Int, String>) =
        copy(version = version + 1, rows = rows.map { if (it.id == row.id) it.copy(values = mapOf(*values)) else it })

    /** [raw] as Android has it after [changes]. */
    private fun apply(raw: RawContact, changes: List<RowChange>): RawContact = changes.fold(raw) { before, change ->
        when (change) {
            is RowChange.Insert -> before.copy(rows = before.rows + change.row.copy(id = nextRow++))
            is RowChange.Update -> before.copy(rows = before.rows.map { if (it.id == change.row.id) change.row else it })
            is RowChange.Delete -> before.copy(rows = before.rows.filter { it.id != change.rowId })
        }
    }

    // --- What counts as a difference ---

    @Test
    fun `unchanged contact is not listed`() {
        val anna = contact(raw(1, name("Anna"), phone("0421 111"), note("Notiz")))

        assertEquals(emptyList<Difference>(), diff(copyOf(anna), anna).differences)
    }

    @Test
    fun `values that a card changes or cannot hold are no differences`() {
        val rows = arrayOf(
            row(MimeTypes.NAME, 1 to "Dr. Änne  Müller; jr.", 2 to "Änne ", 3 to "Müller;", 4 to "Dr.", 6 to "jr.", 7 to "Enne", 10 to "2", 11 to "3"),
            row(MimeTypes.NAME, 1 to "Zweiter Name"),
            row(MimeTypes.PHONE, 1 to "0421 / 111,;2", 2 to "2", 3 to "übrig", 4 to "+49421111", default = true),
            row(MimeTypes.PHONE, 1 to "tel:123", 2 to "99"),
            row(MimeTypes.PHONE, 1 to "0421 / 111,;2", 2 to "0"),
            row(MimeTypes.PHONE, 2 to "1"),
            row(MimeTypes.EMAIL, 1 to "a@example.org", 2 to "0", 3 to "_$!<Home>!\$_", 4 to "Anzeige"),
            row(MimeTypes.NOTE, 1 to " Zeile 1\r\nZeile 2\rZeile 3\\n;,\n\n[clearcontacts]\r\nKundennummer: 1 "),
            row(MimeTypes.EVENT, 1 to "19850503", 2 to "3"),
            row(MimeTypes.EVENT, 1 to "--0503", 2 to "1"),
            row(MimeTypes.EVENT, 1 to "irgendwann", 2 to "3"),
            row(MimeTypes.ADDRESS, 1 to "Nur ein Text\r\n28195 Bremen", 2 to "1"),
            row(MimeTypes.ADDRESS, 1 to "Weg 1", 4 to "Weg 1"),
            row(MimeTypes.ORGANIZATION, 1 to "Firma;", 4 to "Chef", 5 to "Abt; 1", 7 to "SYM", 9 to "Büro 3"),
            row(MimeTypes.ORGANIZATION, 4 to "Nur Titel"),
            row(MimeTypes.MESSENGER, 1 to "x y", 5 to "-1", 6 to "Skype"),
            row(MimeTypes.MESSENGER, 1 to "ohne Namen", 5 to "-1"),
            row(MimeTypes.SIP, 1 to "sip:a@example.org"),
            row(MimeTypes.WEBSITE, 1 to "https://example.org/a;b,c"),
            row(MimeTypes.NICKNAME, 1 to "Änni, die 🎉"),
            row(MimeTypes.RELATION, 1 to "Ben", 2 to "2"),
            row(GROUP_ROW, 1 to "5"),
            row("vnd.android.cursor.item/vnd.other", 1 to "x"),
        )
        val difficult = contact(raw(1, *rows))
        // Whatever is lost must not depend on what else the contact holds.
        val alone = rows.mapIndexed { index, row -> contact(raw(index + 2L, row)) }.toTypedArray()

        assertEquals(emptyList<Difference>(), diff(copyOf(difficult, *alone), difficult, *alone).differences)
    }

    @Test
    fun `a stand-in for a missing name is not taken for one`() {
        val company = contact(raw(1, row(MimeTypes.ORGANIZATION, 1 to "Bäckerei"), phone("1")))
        val sameName = contact(raw(2, row(MimeTypes.NAME, 1 to "Bäckerei"), row(MimeTypes.ORGANIZATION, 1 to "Bäckerei"), phone("2")))

        assertEquals(emptyList<Difference>(), diff(copyOf(company, sameName), company, sameName).differences)
    }

    @Test
    fun `contact newer than the copy is never listed`() {
        val anna = contact(raw(1, name("Anna"), phone("0421 111")))
        val new = contact(raw(2, name("Neu"), phone("0421 222")))

        val result = diff(copyOf(anna), new)

        assertEquals(listOf("Anna"), result.titles())
        assertTrue(result.differences.single() is Difference.Missing)
        assertEquals(emptyMap<Int, Long>(), result.rawIds)
    }

    @Test
    fun `changed contact lists only its differences`() {
        val number = phone("0421 111")
        val mail = email("a@example.org")
        val note = note("alt\r\nzwei")
        val before = raw(1, name("Anna"), number, mail, note)
        val now = before.replacing(number, 1 to "0421 999", 2 to "2").without(mail)

        val changes = diff(copyOf(contact(before)), contact(now)).changed().changes

        assertEquals(listOf(RowChange.Update(number), RowChange.Insert(mail.copy(id = 0))), changes)
    }

    @Test
    fun `a value added since is removed`() {
        val before = raw(1, name("Anna"), phone("0421 111"))
        val added = phone("0421 222", type = "1")

        assertEquals(listOf(RowChange.Delete(added.id)), diff(copyOf(contact(before)), contact(before.with(added))).changed().changes)
    }

    @Test
    fun `columns that a card cannot hold survive in a changed row`() {
        val number = row(MimeTypes.PHONE, 1 to "0421 111", 2 to "2", 3 to "übrig", 4 to "+49421111")
        val company = row(MimeTypes.ORGANIZATION, 1 to "Firma", 4 to "Chef", 9 to "Büro 3")
        val before = raw(1, name("Anna"), number, company)
        val now = before.replacing(number, 1 to "0421 111", 2 to "3", 3 to "übrig", 4 to "+49421111")
            .replacing(company, 1 to "Firma", 4 to "Chefin", 9 to "Büro 4")

        val changes = diff(copyOf(contact(before)), contact(now)).changed().changes

        assertEquals(setOf(RowChange.Update(number), RowChange.Update(company.copy(values = company.values + (9 to "Büro 4")))), changes.toSet())
    }

    @Test
    fun `a changed note is compared as a card holds it, not by its line breaks`() {
        val note = note("eins\r\nzwei")
        val before = raw(1, name("Anna"), note)

        val changes = diff(copyOf(contact(before)), contact(before.replacing(note, 1 to "eins\r\ndrei"))).changed().changes

        assertEquals(listOf(RowChange.Update(note.copy(values = mapOf(1 to "eins\nzwei")))), changes)
    }

    @Test
    fun `unknown rows are not reported as removed`() {
        val before = raw(1, name("Anna"), row(GROUP_ROW, 1 to "5"), row("vnd.other", 1 to "x"))
        val copy = copyOf(contact(before))

        assertEquals(emptyList<Difference>(), diff(copy, contact(before)).differences)
        assertEquals("nor as added", emptyList<Difference>(), diff(copy, contact(before.with(row("vnd.other", 1 to "y")))).differences)
    }

    @Test
    fun `after applying the changes nothing is left`() {
        val number = phone("0421 111")
        val address = row(MimeTypes.ADDRESS, 1 to "Weg 1\n28195 Bremen", 2 to "1", 4 to "Weg 1", 7 to "Bremen", 9 to "28195")
        val birthday = row(MimeTypes.EVENT, 1 to "19850503", 2 to "3")
        val before = raw(1, name("Anna"), number, phone("0421 111", "1"), address, birthday, note("Notiz"), row(MimeTypes.PHONE, 1 to "5", 2 to "1", default = true))
        val copy = copyOf(contact(before))
        val now = before.replacing(number, 1 to "0421 999", 2 to "1").replacing(address, 1 to "Weg 2", 4 to "Weg 2").without(birthday)
            .with(email("neu@example.org"), row(MimeTypes.EVENT, 1 to "2010-01-01", 2 to "1"))
        val changed = diff(copy, contact(now)).changed()

        val restored = apply(now, changed.changes)

        assertEquals(emptyList<Difference>(), diff(copy, contact(restored)).differences)
        assertEquals("only one default number", 1, restored.rows.count { it.isSuperPrimary })
    }

    @Test
    fun `the default number is a difference, but not the mark that Android moves by itself`() {
        val number = phone("0421 111")
        val before = raw(1, name("Anna"), number)
        val copy = copyOf(contact(before))
        fun marked(isDefault: Boolean) = contact(before.copy(rows = before.rows.map { if (it == number) it.copy(isPrimary = true, isSuperPrimary = isDefault) else it }))

        assertEquals(emptyList<Difference>(), diff(copy, marked(false)).differences)
        assertEquals(listOf(RowChange.Update(number)), diff(copy, marked(true)).changed().changes)
    }

    @Test
    fun `an empty card is never missing`() = assertEquals(emptyList<Difference>(), diff(copyOf(contact(raw(1, row(GROUP_ROW, 1 to "5"))))).differences)

    // --- Who is who ---

    @Test
    fun `re-created contact is matched by name and number`() {
        val before = raw(1, name("Anna Muster"), phone("0421 111"), email("anna@example.org"))
        val copy = copyOf(contact(before))
        fun again(vararg rows: DataRow, account: AccountRef = DEVICE) = contact(raw(9, *rows, account = account))

        assertEquals(9L, diff(copy, again(name("anna  muster "), phone("+49 421 111"))).changed().current.id)
        assertEquals(9L, diff(copy, again(name("Anna Muster"), email("ANNA@example.org"))).changed().current.id)
        listOf(
            again(name("Anna Muster"), phone("0421 222")),
            again(name("Bernd Muster"), phone("0421 111")),
            again(name("Anna Muster"), phone("0421 111"), account = CLOUD),
        ).forEach { assertTrue(diff(copy, it).differences.single() is Difference.Missing) }
    }

    @Test
    fun `an id that belongs to another person now is not followed`() {
        val anna = raw(1, name("Anna"), phone("0421 111"))
        val ben = raw(2, name("Ben"), phone("0421 222"))
        val copy = copyOf(contact(anna), contact(ben))

        // The ids have changed hands.
        val result = diff(copy, contact(ben.copy(id = 1)), contact(raw(2, name("Carl"), phone("0421 333"))))

        assertEquals(listOf("Anna"), result.titles())
        assertTrue(result.differences.single() is Difference.Missing)
        assertEquals(mapOf(1 to 1L), result.rawIds)
    }

    @Test
    fun `an id in another account is another contact`() {
        val copy = copyOf(contact(raw(1, name("Anna"), phone("0421 111"))))

        assertTrue(diff(copy, contact(raw(1, name("Anna"), phone("0421 111"), account = CLOUD))).differences.single() is Difference.Missing)
    }

    @Test
    fun `a renamed contact is the same if its id and its number are`() {
        val name = name("Anna")
        val before = raw(1, name, phone("0421 111"))
        val copy = copyOf(contact(before))

        assertEquals(listOf(RowChange.Update(name)), diff(copy, contact(before.replacing(name, 1 to "Anna Neu", 2 to "Anna Neu"))).changed().changes)
    }

    @Test
    fun `a shared number does not turn one person into another`() {
        val anna = raw(1, name("Anna"), phone("0421 111"))
        val ben = raw(2, name("Ben"), phone("0421 111"))
        val copy = copyOf(contact(anna), contact(ben))

        // After a reset Ben has Anna's id, and the two have the same landline.
        val benOnly = diff(copy, contact(ben.copy(id = 1)))
        assertEquals(listOf("Anna"), benOnly.titles())
        assertEquals(mapOf(1 to 1L), benOnly.rawIds)

        val both = diff(copy, contact(ben.copy(id = 1)), contact(anna.copy(id = 2)))
        assertEquals(emptyList<Difference>(), both.differences)
        assertEquals(mapOf(0 to 2L, 1 to 1L), both.rawIds)
    }

    @Test
    fun `an id with another name is unclear if there is somebody with the old name`() {
        val name = name("Anna")
        val before = raw(1, name, phone("0421 111"))

        val result = diff(copyOf(contact(before)), contact(before.replacing(name, 1 to "Ben")), contact(raw(9, name("Anna"), phone("0421 111"), note("x"))))

        assertEquals(emptyList<Difference>(), result.differences)
        assertEquals(setOf(0), result.unclear)
    }

    @Test
    fun `of two equal candidates none is chosen`() {
        val copy = copyOf(contact(raw(1, name("Anna"), phone("0421 111"), note("alt"))))
        val first = contact(raw(8, name("Anna"), phone("0421 111"), note("eins")))
        val second = contact(raw(9, name("Anna"), phone("0421 111"), note("zwei")))

        val result = diff(copy, first, second)

        assertEquals("neither changed nor missing", emptyList<Difference>(), result.differences)
        assertEquals(setOf(0), result.unclear)
        assertEquals(emptyMap<Int, Long>(), result.rawIds)
    }

    @Test
    fun `the candidate that has more in common is chosen`() {
        val copy = copyOf(contact(raw(1, name("Anna"), phone("0421 111"), email("a@example.org"), note("alt"))))
        val less = contact(raw(8, name("Anna"), phone("0421 111")))
        val more = contact(raw(9, name("Anna"), phone("0421 111"), email("a@example.org")))

        assertEquals(9L, diff(copy, less, more).changed().current.id)
    }

    @Test
    fun `one contact is matched by one card at most`() {
        val anna = arrayOf(name("Anna"), phone("0421 111"))
        val copy = copyOf(contact(raw(1, *anna)), contact(raw(2, *anna)), contact(raw(3, *anna)))

        val oneLeft = diff(copy, contact(raw(9, *anna)))
        assertEquals(1, oneLeft.rawIds.size)
        assertEquals("the same number of contacts as before", 2, oneLeft.differences.count { it is Difference.Missing })

        val allLeft = diff(copy, contact(raw(7, *anna)), contact(raw(8, *anna)), contact(raw(9, *anna)))
        assertEquals(emptyList<Difference>(), allLeft.differences)
        assertEquals(setOf(7L, 8L, 9L), allLeft.rawIds.values.toSet())
    }

    @Test
    fun `an unchanged twin tells which one the other is`() {
        val copy = copyOf(contact(raw(1, name("Anna"), phone("0421 111"), note("a"))), contact(raw(2, name("Anna"), phone("0421 111"), note("b"))))

        val result = diff(copy, contact(raw(8, name("Anna"), phone("0421 111"), note("c"))), contact(raw(9, name("Anna"), phone("0421 111"), note("a"))))

        assertEquals(mapOf(0 to 9L, 1 to 8L), result.rawIds)
        assertEquals(1, result.changed().index)
    }

    @Test
    fun `two different cards for one contact are unclear`() {
        val copy = copyOf(contact(raw(1, name("Anna"), phone("0421 111"), note("a"))), contact(raw(2, name("Anna"), phone("0421 111"), note("b"))))

        val result = diff(copy, contact(raw(9, name("Anna"), phone("0421 111"), note("c"))))

        assertEquals(setOf(0, 1), result.unclear)
        assertEquals(emptyList<Difference>(), result.differences)
    }

    @Test
    fun `contacts without a name are found by their number`() {
        val copy = copyOf(contact(raw(1, phone("0421 111"))))

        assertEquals(emptyList<Difference>(), diff(copy, contact(raw(9, phone("0421 111")))).differences)
        assertTrue(diff(copy, contact(raw(9, name("Wer"), phone("0421 111")))).differences.single() is Difference.Missing)
    }

    @Test
    fun `a contact that nothing identifies is only the same if nothing has changed`() {
        val note = note("nur eine Notiz")
        val before = raw(1, note)
        val copy = copyOf(contact(before))

        assertEquals(emptyList<Difference>(), diff(copy, contact(before)).differences)
        assertTrue(diff(copy, contact(before.replacing(note, 1 to "eine andere"))).differences.single() is Difference.Missing)
    }

    @Test
    fun `thousands of contacts are compared in reasonable time`() {
        val before = (1L..2_000L).map { contact(raw(it, name("Name $it"), phone("0421 $it"), email("a$it@example.org"), note("Notiz $it"))) }.toTypedArray()
        val copy = copyOf(*before)
        val reset = before.map { contact(it.raws.single().copy(id = it.raws.single().id + 5_000)) }.toTypedArray()

        val start = System.nanoTime()
        assertEquals(emptyList<Difference>(), diff(copy, *before).differences)
        assertEquals(emptyList<Difference>(), diff(copy, *reset).differences)
        assertTrue("too slow", (System.nanoTime() - start) / 1_000_000 < 20_000)
    }

    // --- Favorites and Links ---

    @Test
    fun `a favorite is a difference in both directions`() {
        val plain = raw(1, name("Anna"))
        val starred = plain.copy(starred = true)

        assertEquals(true, diff(copyOf(contact(starred)), contact(plain)).changed().starred)
        val removed = diff(copyOf(contact(plain)), contact(starred)).changed()
        assertEquals(false, removed.starred)
        assertEquals(emptyList<RowChange>(), removed.changes)
    }

    @Test
    fun `a separated link is listed for each part`() {
        val anna = raw(1, name("Anna"))
        val work = raw(2, name("A. Muster"), account = CLOUD)

        val result = diff(copyOf(contact(anna, work)), contact(anna), contact(work))

        assertEquals(listOf(LinkChange(with = listOf("A. Muster")), LinkChange(with = listOf("Anna"))), result.differences.map { it.link })
    }

    @Test
    fun `a missing part is linked again with those that are there`() {
        val parts = listOf(raw(1, name("Anna")), raw(2, name("Anna Arbeit")), raw(3, name("Anna Alt")))
        val new = raw(4, name("Neu"))

        val result = diff(copyOf(contact(*parts.toTypedArray())), contact(parts[0], new))

        assertEquals(listOf("Anna Arbeit", "Anna Alt"), result.titles())
        assertEquals(LinkChange(with = listOf("Anna"), ifChosen = listOf("Anna Alt"), others = listOf("Neu")), result.differences[0].link)
    }

    @Test
    fun `a link added since is no difference of its own, but it is named`() {
        val note = note("alt")
        val anna = raw(1, name("Anna"), note)
        val ben = raw(2, name("Ben"))
        val copy = copyOf(contact(anna), contact(ben))

        assertEquals(emptyList<Difference>(), diff(copy, contact(anna, ben)).differences)
        assertEquals(LinkChange(others = listOf("Ben")), diff(copy, contact(anna.replacing(note, 1 to "neu"), ben)).changed().link)
    }

    // --- Photos ---

    @Test
    fun `photos are compared by their hash`() {
        val with = raw(1, name("Anna"), photo())
        val without = raw(1, name("Anna"))
        val copy = copyOf(contact(with), photos = mapOf(1L to "a"))
        val copyWithout = copyOf(contact(without))

        assertEquals(emptyList<Difference>(), diff(copy, contact(with), photos = mapOf(1L to "a")).differences)
        assertEquals(PhotoChange("b", "a"), diff(copy, contact(with), photos = mapOf(1L to "b")).changed().photo)
        assertEquals(PhotoChange(null, "a"), diff(copy, contact(without)).changed().photo)
        assertEquals("added since", PhotoChange("b", null), diff(copyWithout, contact(with), photos = mapOf(1L to "b")).changed().photo)
        assertEquals("cannot be compared", emptyList<Difference>(), diff(copy, contact(with), photos = mapOf(1L to null)).differences)
        assertEquals("a", (diff(copy).differences.single() as Difference.Missing).photo)
    }

    @Test
    fun `a thumbnail never replaces a photo`() {
        val raw = raw(1, name("Anna"), photo())
        fun copy(hash: String?) = copyOf(contact(raw)).map { SafetyCard(it.card.copy(meta = it.card.meta!!.copy(photoIncomplete = true)), hash) }

        assertEquals(emptyList<Difference>(), diff(copy("thumb"), contact(raw), photos = mapOf(1L to "a")).differences)
        assertEquals("better than none", PhotoChange(null, "thumb"), diff(copy("thumb"), contact(raw(1, name("Anna")))).changed().photo)
        // The copy lacks a photo that there was, so nobody has added this one.
        assertEquals(emptyList<Difference>(), diff(copy(null), contact(raw), photos = mapOf(1L to "a")).differences)
    }

    // --- Changed after the preview ---

    @Test
    fun `only what was agreed to is allowed`() {
        val number = phone("0421 111")
        val note = note("alt")
        val before = raw(1, name("Anna"), number, note)
        val card = copyOf(contact(before)).single()
        val shown = before.replacing(number, 1 to "0421 999", 2 to "2").replacing(note, 1 to "neu")
        val agreed = changedFrom(0, card, shown, emptyMap())!!
        fun isAllowed(now: RawContact, photos: PhotoHashes = emptyMap()) = agreed.allows(changedFrom(0, card, now, photos)!!)

        assertTrue("another version of the same", isAllowed(shown.copy(version = 9)))
        assertTrue("less to do", isAllowed(shown.replacing(note, 1 to "alt")))
        assertFalse("the note was changed again", isAllowed(shown.replacing(note, 1 to "ganz neu")))
        assertFalse("something was added", isAllowed(shown.with(phone("0421 333", "1"))))
        assertFalse("something was removed", isAllowed(shown.without(number)))
        assertFalse("a Favorite now", isAllowed(shown.copy(starred = true)))
        assertFalse("another photo", isAllowed(shown.with(photo()), mapOf(1L to "x")))
        assertNull("nothing left to do", changedFrom(0, card, before.copy(version = 9), emptyMap()))
    }
}
