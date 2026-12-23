package eu.clearcontacts.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val UNKNOWN = "vnd.android.cursor.item/vnd.other"

class ContactEditTest {
    private fun raw(vararg rows: DataRow) =
        RawContact(7, AccountRef(null, null), sourceId = null, version = 3, starred = false, rows = rows.toList())

    private val name = DataRow(1, MimeTypes.NAME, mapOf(1 to "Dr. Anna Muster", 2 to "Anna", 3 to "Muster", 4 to "Dr.", 7 to "Ana", 10 to "1"))
    private val mobile = DataRow(2, MimeTypes.PHONE, mapOf(1 to "0151 1", 2 to "2", 4 to "+491511", 9 to "x"), isPrimary = true)
    private val workshop = DataRow(3, MimeTypes.PHONE, mapOf(1 to "0421 2", 2 to "0", 3 to "Werkstatt"))
    private val email = DataRow(4, MimeTypes.EMAIL, mapOf(1 to "a@example.org", 2 to "1", 4 to "Anna"))
    private val address = DataRow(
        5, MimeTypes.ADDRESS,
        mapOf(
            1 to "Hauptstr. 1\nPF 12\nMitte\n28195 Bremen", 2 to "1",
            4 to "Hauptstr. 1", 5 to "PF 12", 6 to "Mitte", 7 to "Bremen", 9 to "28195", 12 to "kept",
        ),
    )
    private val website = DataRow(6, MimeTypes.WEBSITE, mapOf(1 to "https://example.org", 2 to "0", 3 to "Shop"))
    private val company = DataRow(7, MimeTypes.ORGANIZATION, mapOf(1 to "Messe", 2 to "1", 4 to "Leitung", 5 to "Einkauf"))
    private val birthday = DataRow(8, MimeTypes.EVENT, mapOf(1 to "19850503", 2 to "3"))
    private val anniversary = DataRow(9, MimeTypes.EVENT, mapOf(1 to "2010-01-01", 2 to "1"))
    private val note = DataRow(10, MimeTypes.NOTE, mapOf(1 to "Hallo\r\nWelt\r\n\r\n[clearcontacts]\r\nNr:12\r\nohne Feld"))
    private val other = DataRow(11, UNKNOWN, mapOf(1 to "x", 14 to "y"), blob = byteArrayOf(1))
    private val full = raw(name, mobile, workshop, email, address, website, company, birthday, anniversary, note, other)

    private fun edit(raw: RawContact, change: (EditForm) -> EditForm) = changes(raw, change(raw.toForm()))
    private fun update(row: DataRow, vararg values: Pair<Int, String?>): List<RowChange> {
        val new = row.values.toMutableMap()
        values.forEach { (column, value) -> if (value == null) new -= column else new[column] = value }
        return listOf(RowChange.Update(row.copy(values = new)))
    }
    private fun List<FormRow>.change(id: Long, change: (FormRow) -> FormRow) = map { if (it.id == id) change(it) else it }

    // --- Form ---

    @Test
    fun `form shows what the raw contact holds`() {
        val form = full.toForm()

        assertEquals(listOf("Dr.", "Anna", "", "Muster", ""), listOf(form.namePrefix, form.firstName, form.middleName, form.lastName, form.nameSuffix))
        assertEquals("Messe" to "Leitung", form.company to form.jobTitle)
        assertEquals(listOf(FormRow(2, "0151 1", 2, ""), FormRow(3, "0421 2", 0, "Werkstatt")), form.phones)
        assertEquals(listOf(FormRow(5, "", 1, "", AddressParts("Hauptstr. 1", "28195", "Bremen"))), form.addresses)
        assertEquals("19850503", form.birthday)
        assertEquals("Hallo\nWelt\nohne Feld", form.note)
        assertEquals(listOf(CustomField("Nr", "12")), form.fields)
    }

    @Test
    fun `unchanged form yields no changes`() {
        assertEquals(emptyList<RowChange>(), edit(full) { it })
        assertEquals(emptyList<RowChange>(), edit(raw()) { it })
    }

    @Test
    fun `odd rows alone yield no changes`() {
        val odd = raw(
            DataRow(1, MimeTypes.PHONE, emptyMap()),
            DataRow(2, MimeTypes.PHONE, mapOf(1 to " 0151 ", 2 to "mobile", 3 to "left over")),
            DataRow(3, MimeTypes.EMAIL, mapOf(1 to "a@example.org", 2 to "0")),
            DataRow(4, MimeTypes.NAME, mapOf(1 to "Nur ganz")),
            DataRow(5, MimeTypes.NOTE, mapOf(1 to " ")),
            DataRow(6, MimeTypes.EVENT, mapOf(1 to "irgendwann", 2 to "3")),
            DataRow(7, MimeTypes.ORGANIZATION, emptyMap()),
        )

        assertEquals(emptyList<RowChange>(), edit(odd) { it })
        // Nor do they get lost when something else changes.
        assertEquals(
            listOf(RowChange.Insert(DataRow(0, MimeTypes.WEBSITE, mapOf(1 to "x.de", 2 to "7")))),
            edit(odd) { it.copy(websites = listOf(FormRow(-1, "x.de", 7, ""))) },
        )
    }

    // --- Rows with a type ---

    @Test
    fun `changed number updates only that row`() {
        assertEquals(update(mobile, 1 to "0151 9"), edit(full) { it.copy(phones = it.phones.change(2) { row -> row.copy(value = " 0151 9 ") }) })
    }

    @Test
    fun `emptied value deletes its row`() {
        assertEquals(listOf(RowChange.Delete(2)), edit(full) { it.copy(phones = it.phones.change(2) { row -> row.copy(value = " ") }) })
        assertEquals(listOf(RowChange.Delete(3)), edit(full) { it.copy(phones = it.phones.filter { row -> row.id != 3L }) })
        assertEquals(listOf(RowChange.Delete(8)), edit(full) { it.copy(birthday = "") })
        assertEquals(listOf(RowChange.Delete(10)), edit(full) { it.copy(note = "", fields = emptyList()) })
    }

    @Test
    fun `unknown columns of a changed row survive`() {
        assertEquals(update(email, 1 to "b@example.org"), edit(full) { it.copy(emails = it.emails.map { row -> row.copy(value = "b@example.org") }) })
        assertEquals(update(name, 2 to "Eva"), edit(full) { it.copy(firstName = "Eva") })
        assertEquals(update(company, 4 to null), edit(full) { it.copy(jobTitle = "") })
    }

    // --- Addresses ---

    private fun editAddress(raw: RawContact, change: (FormRow) -> FormRow) =
        edit(raw) { it.copy(addresses = it.addresses.map(change)) }

    private fun FormRow.parts(change: (AddressParts) -> AddressParts) = copy(parts = change(parts!!))

    @Test
    fun `changed part of an address writes only that part`() {
        // Column 1 stays as it was read, so it is not written and Android composes it anew.
        assertEquals(update(address, 4 to "Hauptstr. 2"), editAddress(full) { row -> row.parts { it.copy(street = " Hauptstr. 2 ") } })
        assertEquals(
            update(address, 9 to null, 8 to "Bremen", 10 to "Deutschland"),
            editAddress(full) { row -> row.parts { it.copy(postcode = "", region = "Bremen", country = "Deutschland") } },
        )
        assertEquals(update(address, 2 to "2"), editAddress(full) { it.copy(type = 2) })
    }

    @Test
    fun `unchanged address is not written`() {
        assertEquals(emptyList<RowChange>(), editAddress(full) { it })
        assertEquals(emptyList<RowChange>(), editAddress(full) { row -> row.parts { it.copy(street = "Hauptstr. 1 ") } })
        // With spaces, or a full text that does not match its parts.
        val odd = address.copy(values = mapOf(1 to "c/o Muster", 4 to " Hauptstr. 1 ", 7 to "Bremen"))
        assertEquals(emptyList<RowChange>(), editAddress(raw(odd)) { it })
        assertEquals(update(odd, 7 to "Verden"), editAddress(raw(odd)) { row -> row.parts { it.copy(city = "Verden") } })
    }

    @Test
    fun `emptied address deletes its row, unless something unseen is left`() {
        val empty: (FormRow) -> FormRow = { it.copy(parts = AddressParts(street = " ")) }
        val plain = address.copy(values = address.values - 5 - 6)
        val boxOnly = address.copy(values = mapOf(1 to "PF 12", 2 to "1", 5 to "PF 12"))

        assertEquals(listOf(RowChange.Delete(5)), editAddress(raw(plain), empty))
        assertEquals(update(address, 4 to null, 7 to null, 9 to null), editAddress(full, empty))
        assertEquals("removing it is another matter", listOf(RowChange.Delete(5)), edit(full) { it.copy(addresses = emptyList()) })
        assertEquals("nothing to see is no reason to delete", emptyList<RowChange>(), editAddress(raw(boxOnly)) { it })
        assertEquals(update(boxOnly, 7 to "Bremen"), editAddress(raw(boxOnly)) { row -> row.parts { it.copy(city = "Bremen") } })
    }

    @Test
    fun `address without parts stays one text`() {
        val whole = DataRow(5, MimeTypes.ADDRESS, mapOf(1 to "Hauptstr. 1\nBremen", 2 to "1", 4 to " "))

        assertEquals(listOf(FormRow(5, "Hauptstr. 1\nBremen", 1, "")), raw(whole).toForm().addresses)
        assertEquals(emptyList<RowChange>(), editAddress(raw(whole)) { it })
        assertEquals(update(whole, 1 to "Am Markt 2"), editAddress(raw(whole)) { it.copy(value = "Am Markt 2") })
        assertEquals(listOf(RowChange.Delete(5)), editAddress(raw(whole)) { it.copy(value = "") })
    }

    @Test
    fun `address that has parts but no full text is shown`() {
        assertEquals(AddressParts(city = "Bremen"), raw(DataRow(5, MimeTypes.ADDRESS, mapOf(7 to "Bremen"))).toForm().addresses.single().parts)
    }

    @Test
    fun `new address is written by its parts`() {
        val typed = listOf(FormRow(-1, "", 1, "", AddressParts("Am Markt 2", "28195", " Bremen ")), FormRow(-2, "", 1, "", AddressParts()))

        assertEquals(
            listOf(RowChange.Insert(DataRow(0, MimeTypes.ADDRESS, mapOf(2 to "1", 4 to "Am Markt 2", 7 to "Bremen", 9 to "28195")))),
            edit(raw()) { it.copy(addresses = typed) },
        )
    }

    @Test
    fun `custom type label is kept`() {
        assertEquals(update(workshop, 1 to "0421 3"), edit(full) { it.copy(phones = it.phones.change(3) { row -> row.copy(value = "0421 3") }) })
        assertEquals(update(website, 1 to "b.de"), edit(full) { it.copy(websites = it.websites.map { row -> row.copy(value = "b.de") }) })
    }

    @Test
    fun `type and own label change together`() {
        fun phone(id: Long, change: (FormRow) -> FormRow) = edit(full) { it.copy(phones = it.phones.change(id, change)) }

        assertEquals(update(workshop, 2 to "3", 3 to null), phone(3) { it.copy(type = 3) })
        assertEquals(update(workshop, 3 to "Halle"), phone(3) { it.copy(label = "Halle ") })
        assertEquals(update(mobile, 2 to "0", 3 to "Boot"), phone(2) { it.copy(type = 0, label = "Boot") })
        assertEquals("without a label it is just another number", update(mobile, 2 to "7"), phone(2) { it.copy(type = 0) })
        assertEquals("a label that is not in use does not count", emptyList<RowChange>(), phone(2) { it.copy(label = "Boot") })
    }

    @Test
    fun `new rows are inserted, empty ones are not`() {
        assertEquals(
            listOf(
                RowChange.Insert(DataRow(0, MimeTypes.PHONE, mapOf(1 to "1", 2 to "2"))),
                RowChange.Insert(DataRow(0, MimeTypes.EMAIL, mapOf(1 to "a@b.de", 2 to "0", 3 to "Verein"))),
            ),
            edit(raw()) {
                it.copy(phones = listOf(FormRow(-1, " 1 ", 2, ""), FormRow(-2, " ", 2, "")), emails = listOf(FormRow(-3, "a@b.de", 0, "Verein")))
            },
        )
    }

    // --- Name and company ---

    @Test
    fun `emptied name or company deletes its row, unless something unseen is left`() {
        val noName: (EditForm) -> EditForm = { it.copy(namePrefix = "", firstName = "", lastName = "") }
        val plain = name.copy(values = name.values - 7)

        assertEquals(listOf(RowChange.Delete(1)), edit(raw(plain), noName))
        assertEquals(update(name, 2 to null, 3 to null, 4 to null), edit(full, noName))
        assertEquals(update(company, 1 to null, 4 to null), edit(full) { it.copy(company = "", jobTitle = "") })
        assertEquals(listOf(RowChange.Delete(7)), edit(raw(company.copy(values = company.values - 5))) { it.copy(company = "", jobTitle = "") })
    }

    @Test
    fun `a name without parts keeps its text when a part is added`() {
        val whole = DataRow(1, MimeTypes.NAME, mapOf(1 to "Anna"))

        assertEquals("Anna", raw(whole).toForm().firstName)
        assertEquals(update(whole, 2 to "Anna", 3 to "Muster"), edit(raw(whole)) { it.copy(lastName = "Muster") })
    }

    @Test
    fun `further names, companies, notes and birthdays stay`() {
        fun second(row: DataRow) = row.copy(id = row.id + 100)
        val double = raw(name, company, birthday, note, second(name), second(company), second(birthday), second(note))

        assertEquals(emptyList<RowChange>(), edit(double) { it })
        assertEquals(
            setOf(1L, 7L, 8L, 10L),
            edit(double) { it.copy(firstName = "Eva", company = "X", birthday = "2000-01-01", note = "N") }.map { (it as RowChange.Update).row.id }.toSet(),
        )
    }

    // --- Birthday ---

    @Test
    fun `birthday is only written if the date changes`() {
        assertEquals(emptyList<RowChange>(), edit(full) { it.copy(birthday = "1985-05-03") })
        assertEquals(update(birthday, 1 to "--05-03"), edit(full) { it.copy(birthday = "--05-03") })
        assertEquals(
            listOf(RowChange.Insert(DataRow(0, MimeTypes.EVENT, mapOf(1 to "--05-03", 2 to "3")))),
            edit(raw(anniversary)) { it.copy(birthday = "--05-03") },
        )
    }

    @Test
    fun `unreadable birthday is shown as text and stays until it is changed`() {
        val odd = birthday.copy(values = mapOf(1 to "im Mai", 2 to "3"))

        assertEquals("im Mai", raw(odd).toForm().birthday)
        assertEquals(update(name, 2 to "Eva"), edit(raw(name, odd)) { it.copy(firstName = "Eva") })
        assertEquals(update(odd, 1 to "1985-05-03"), edit(raw(odd)) { it.copy(birthday = "1985-05-03") })
    }

    // --- Note ---

    @Test
    fun `unchanged note is not rewritten`() {
        assertEquals(update(name, 2 to "Eva"), edit(full) { it.copy(firstName = "Eva") })
        assertEquals("an empty new field is no change", emptyList<RowChange>(), edit(full) { it.copy(fields = it.fields + CustomField(" ", "")) })
    }

    @Test
    fun `note text and fields are written as one note`() {
        assertEquals(update(note, 1 to "Neu\n\n[clearcontacts]\nNr: 12"), edit(full) { it.copy(note = "Neu") })
        assertEquals(
            update(note, 1 to "Hallo\nWelt\nohne Feld\n\n[clearcontacts]\nNr: 12\nOrt: Bremen"),
            edit(full) { it.copy(fields = it.fields + CustomField("Ort", "Bremen")) },
        )
        assertEquals(
            listOf(RowChange.Insert(DataRow(0, MimeTypes.NOTE, mapOf(1 to "[clearcontacts]\nNr: 1")))),
            edit(raw()) { it.copy(fields = listOf(CustomField("Nr", "1"))) },
        )
    }

    @Test
    fun `taking everything out leaves an empty contact`() {
        fun isEmptied(raw: RawContact, change: (EditForm) -> EditForm) = isEmptiedBy(raw, edit(raw, change))
        val group = DataRow(12, "vnd.android.cursor.item/group_membership", mapOf(1 to "5"))
        val photo = DataRow(13, MimeTypes.PHOTO, emptyMap(), blob = byteArrayOf(1))
        val clear: (EditForm) -> EditForm = { EditForm() }

        assertTrue(isEmptied(raw(name.copy(values = mapOf(1 to "Anna", 2 to "Anna")), mobile, email, note), clear))
        assertTrue("a group or what another app keeps is not seen", isEmptied(raw(mobile, group, other), clear))
        assertFalse("something is left", isEmptied(raw(mobile, email)) { it.copy(phones = emptyList()) })
        assertFalse("something is new", isEmptied(raw(mobile)) { EditForm(firstName = "Anna") })
        assertFalse("the anniversary is not in the form", isEmptied(raw(mobile, anniversary), clear))
        assertFalse("the photo stays", isEmptied(raw(mobile, photo), clear))
        assertTrue("the photo goes as well", isEmptiedBy(raw(mobile, photo), listOf(RowChange.Delete(2), RowChange.Delete(13))))
        assertFalse("a phonetic name and more that is not in the form", isEmptied(full, clear))
    }

    // --- Undo ---

    /** What [changes] make of this Raw contact; new rows get ids from 100. */
    private fun RawContact.after(changes: List<RowChange>): RawContact {
        var id = 100L
        return changes.fold(this) { raw, change ->
            raw.copy(
                rows = when (change) {
                    is RowChange.Insert -> raw.rows + change.row.copy(id = id++)
                    is RowChange.Update -> raw.rows.map { if (it.id == change.row.id) change.row else it }
                    is RowChange.Delete -> raw.rows.filter { it.id != change.rowId }
                },
            )
        }
    }

    private fun RawContact.content() = rows.map { it.copy(id = 0) }.toSet()

    @Test
    fun `inverse restores the old values`() {
        val edited = full.after(
            edit(full) {
                it.copy(
                    firstName = "Eva", company = "", jobTitle = "", birthday = "", note = "Neu",
                    phones = it.phones.drop(1) + FormRow(-1, "5", 1, ""),
                    emails = it.emails.map { row -> row.copy(type = 0, label = "Verein") },
                )
            },
        )

        val undo = inverse(full, edited)

        assertFalse(edited.content() == full.content())
        assertEquals(full.content(), edited.after(undo).content())
        assertTrue("untouched rows stay out of it", undo.none { it is RowChange.Update && it.row.id in listOf(3L, 5L, 11L) })
        assertEquals(emptyList<RowChange>(), inverse(full, full))
    }

    @Test
    fun `inverse inserts last, so that the old primary row wins`() {
        // Android makes another number the primary one when that is deleted.
        val after = raw(workshop.copy(isPrimary = true))

        assertEquals(listOf(RowChange.Update(workshop), RowChange.Insert(mobile)), inverse(raw(mobile, workshop), after))
    }

    @Test
    fun `changes by others next to the own ones are noticed`() {
        val before = raw(name, mobile, workshop)
        val own = listOf(RowChange.Update(name.copy(values = mapOf(1 to "Eva"))), RowChange.Delete(2), RowChange.Insert(email))
        val after = before.after(own)

        assertTrue(isResultOf(before, own, after))
        assertTrue("Android moves the primary mark", isResultOf(before, own, after.copy(rows = after.rows.map { it.copy(isPrimary = true) })))
        assertFalse(isResultOf(before, own, after.copy(rows = after.rows + website)))
        assertFalse(isResultOf(before, own, after.copy(rows = after.rows.filter { it.id != 3L })))
        assertFalse(isResultOf(before, own, after.copy(rows = after.rows.map { if (it.id == 3L) it.copy(values = mapOf(1 to "9")) else it })))
    }

    // --- Going on after a conflict ---

    @Test
    fun `changes elsewhere are taken over where nothing was typed`() {
        val now = raw(name, mobile.copy(values = mobile.values + (1 to "0151 7")), workshop, website)
        val base = raw(name, mobile, workshop, email)
        val form = base.toForm().let { it.copy(lastName = "Neu", phones = it.phones + FormRow(-1, "5", 2, "")) }

        val rebased = rebase(base, form, now)

        assertEquals(emptyList<Overlap>(), rebased.overlaps)
        assertEquals("Neu", rebased.form.lastName)
        assertEquals(listOf("0151 7", "0421 2", "5"), rebased.form.phones.map { it.value })
        assertEquals(emptyList<FormRow>(), rebased.form.emails)
        assertEquals(listOf("https://example.org"), rebased.form.websites.map { it.value })
        assertEquals(
            update(name, 3 to "Neu") + RowChange.Insert(DataRow(0, MimeTypes.PHONE, mapOf(1 to "5", 2 to "2"))),
            changes(now, rebased.form),
        )
    }

    @Test
    fun `where both changed the same, the input stays and the other value is named`() {
        val base = raw(name, mobile, workshop, note)
        val now = raw(
            name.copy(values = name.values + (2 to "Ina")),
            mobile.copy(values = mobile.values + (1 to "0151 7")),
            workshop.copy(values = workshop.values + (1 to "0421 7")),
            note.copy(values = mapOf(1 to "[clearcontacts]\nNr: 13")),
        )
        val form = base.toForm().let {
            it.copy(firstName = "Eva", phones = listOf(it.phones[0].copy(value = "0151 9")), fields = listOf(CustomField("Nr", "14")))
        }

        val rebased = rebase(base, form, now)

        assertEquals("Eva", rebased.form.firstName)
        assertEquals(listOf(FormRow(2, "0151 9", 2, "")), rebased.form.phones)
        assertEquals(listOf(CustomField("Nr", "14")), rebased.form.fields)
        assertEquals("not typed in, so taken over", "", rebased.form.note)
        assertEquals(
            listOf(
                Overlap(FormField.NAME, "Ina"), Overlap(FormField.NUMBER, "0151 7"), Overlap(FormField.NUMBER, "0421 7"),
                Overlap(FormField.CUSTOM_FIELDS, "Nr: 13"),
            ),
            rebased.overlaps,
        )
    }

    @Test
    fun `typed value whose row was deleted elsewhere becomes a new row`() {
        val base = raw(mobile, workshop)
        val form = base.toForm().let { it.copy(phones = listOf(it.phones[0].copy(value = "9"), it.phones[1], FormRow(-1, "5", 2, ""))) }

        val rebased = rebase(base, form, raw())

        assertEquals(listOf("9", "5"), rebased.form.phones.map { it.value })
        assertEquals("the untouched one is just gone", listOf(Overlap(FormField.NUMBER, "")), rebased.overlaps)
        assertEquals(2, rebased.form.phones.map { it.id }.filter { it < 0 }.toSet().size)
        assertEquals(2, changes(raw(), rebased.form).count { it is RowChange.Insert })
    }

    @Test
    fun `parts of an address changed on both sides come together`() {
        val base = raw(address)
        fun now(vararg values: Pair<Int, String>) = raw(address.copy(values = address.values + values))
        val form = base.toForm().let { it.copy(addresses = it.addresses.map { row -> row.parts { p -> p.copy(street = "Hauptstr. 2") } }) }

        val apart = rebase(base, form, now(9 to "28199", 5 to "PF 13", 2 to "2"))
        assertEquals(emptyList<Overlap>(), apart.overlaps)
        assertEquals(listOf(FormRow(5, "", 2, "", AddressParts("Hauptstr. 2", "28199", "Bremen"))), apart.form.addresses)

        val same = rebase(base, form, now(4 to "Hauptstr. 3", 9 to "28199"))
        assertEquals(listOf(Overlap(FormField.ADDRESS, "Hauptstr. 3\n28199 Bremen")), same.overlaps)
        assertEquals(listOf(AddressParts("Hauptstr. 2", "28199", "Bremen")), same.form.addresses.map { it.parts })
    }

    @Test
    fun `address deleted elsewhere comes back with what was typed`() {
        val base = raw(address)
        val form = base.toForm().let { it.copy(addresses = it.addresses.map { row -> row.parts { p -> p.copy(street = "Hauptstr. 2") } }) }

        val rebased = rebase(base, form, raw())

        assertEquals(listOf(Overlap(FormField.ADDRESS, "")), rebased.overlaps)
        assertEquals(
            listOf(RowChange.Insert(DataRow(0, MimeTypes.ADDRESS, mapOf(2 to "1", 4 to "Hauptstr. 2", 7 to "Bremen", 9 to "28195")))),
            changes(raw(), rebased.form),
        )
    }

    @Test
    fun `rows that a sync wrote anew are still the same`() {
        val base = raw(mobile, workshop)
        val now = raw(mobile.copy(id = 52), workshop.copy(id = 53), email)
        val form = base.toForm().let { it.copy(phones = listOf(it.phones[0].copy(value = "0151 9"))) }

        val rebased = rebase(base, form, now)

        assertEquals(listOf(FormRow(52, "0151 9", 2, "")), rebased.form.phones)
        assertEquals(emptyList<Overlap>(), rebased.overlaps)
        assertEquals(setOf("Update 52", "Delete 53"), changes(now, rebased.form).map {
            when (it) {
                is RowChange.Update -> "Update ${it.row.id}"
                is RowChange.Delete -> "Delete ${it.rowId}"
                is RowChange.Insert -> "Insert"
            }
        }.toSet())
    }
}
