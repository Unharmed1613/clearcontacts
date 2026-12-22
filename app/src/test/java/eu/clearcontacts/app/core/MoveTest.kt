package eu.clearcontacts.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveTest {
    private var nextId = 1L
    private val google = AccountRef("someone@example.org", "com.google")

    private fun row(mimeType: String, vararg values: Pair<Int, String>, default: Boolean = false, blob: ByteArray? = null, partial: Boolean = false) =
        DataRow(nextId++, mimeType, mapOf(*values), isPrimary = default, blob = blob, isSuperPrimary = default, isPartial = partial)

    private fun raw(vararg rows: DataRow, starred: Boolean = false, calls: CallOptions = CallOptions()) =
        RawContact(nextId++, google, "source", 3, starred, rows.toList(), calls)

    /** The first byte stands for the size of a picture. */
    private fun photo(size: Int, seed: Int = 0, file: String? = null) =
        row(MimeTypes.PHOTO, *listOfNotNull(file?.let { 14 to it }).toTypedArray(), blob = byteArrayOf(size.toByte(), seed.toByte()))

    private fun sizeOf(photo: ByteArray) = if (photo[0] == 0.toByte()) null else PictureSize(photo[0].toInt(), 1)
    private fun RawContact.copied(copy: RawContact) = copiedTo(copy, ::sizeOf)

    private val name = row(MimeTypes.NAME, 1 to "Anna Alt", 2 to "Anna", 3 to "Alt", 10 to "1", 11 to "0")
    private val number = row(MimeTypes.PHONE, 1 to "0421 1", 2 to "2", 4 to "+494211")

    @Test
    fun `groups, rows of other apps, parts that are no text and further photos stay behind`() {
        val raw = raw(
            name, number, row(MimeTypes.GROUP, 1 to "7"), row(MimeTypes.GROUP, 1 to "8"), row("vnd.example/profile", 1 to "x"),
            row(MimeTypes.NOTE, 1 to "Text", partial = true), photo(1), photo(2),
        )
        assertEquals(
            listOf(MimeTypes.GROUP, MimeTypes.GROUP, "vnd.example/profile", MimeTypes.NOTE, MimeTypes.PHOTO),
            notCarried(raw),
        )
        assertEquals("the text of the note goes along", listOf(MimeTypes.NAME, MimeTypes.PHONE, MimeTypes.NOTE, MimeTypes.PHOTO), raw.rowsToMove.map { it.mimeType })
        assertEquals(raw.shownPhoto!!.id, raw.rowsToMove.last().id)
    }

    @Test
    fun `nothing is named if everything goes along`() {
        val all = raw(name, number, photo(1, file = "5"), row(MimeTypes.SIP, 1 to "sip:a"), row(MimeTypes.MESSENGER, 1 to "a", 5 to "-1"))
        assertEquals(emptyList<String>(), notCarried(all))
        assertEquals("an empty photo row holds nothing", emptyList<String>(), notCarried(raw(name, row(MimeTypes.PHOTO))))
        assertEquals(emptyList<DataRow>(), raw(row(MimeTypes.PHOTO)).rowsToMove)
    }

    @Test
    fun `is the same after a sync, but not after an edit`() {
        val before = raw(name, number, photo(1, file = "5"), starred = true)
        val synced = before.copy(sourceId = "other", version = 9, rows = before.rows.map { it.copy(id = nextId++) }.reversed())
        assertTrue(synced.isSameAs(before))
        assertTrue("the file of a photo has a new number", before.copy(rows = listOf(name, number, photo(1, file = "6"))).isSameAs(before))

        assertFalse(before.copy(starred = false).isSameAs(before))
        assertFalse(before.copy(calls = CallOptions(toVoicemail = true)).isSameAs(before))
        assertFalse(before.copy(account = AccountRef(null, null)).isSameAs(before))
        assertFalse(before.copy(rows = before.rows.drop(1)).isSameAs(before))
        assertFalse(before.copy(rows = before.rows + row(MimeTypes.GROUP, 1 to "7")).isSameAs(before))
        assertFalse(before.copy(rows = before.rows + number).isSameAs(before))
        assertFalse(before.copy(rows = listOf(name, number, photo(1, seed = 1))).isSameAs(before))
        assertFalse(before.copy(rows = listOf(name, number.copy(isSuperPrimary = true), photo(1))).isSameAs(before))
        assertFalse(before.copy(rows = listOf(name, number.copy(values = number.values + (1 to "0421 1 ")), photo(1))).isSameAs(before))
    }

    @Test
    fun `what Android derives is no difference`() {
        val original = raw(name, number, row(MimeTypes.ADDRESS, 1 to "Weg 1"), row(MimeTypes.ORGANIZATION, 1 to "Firma"))
        val copy = raw(
            row(MimeTypes.NAME, 1 to "Anna Alt", 2 to "Anna", 3 to "Alt", 10 to "3", 11 to "1"),
            row(MimeTypes.PHONE, 1 to "0421 1", 2 to "2"),
            row(MimeTypes.ADDRESS, 1 to "Weg 1", 4 to "Weg 1"),
            row(MimeTypes.ORGANIZATION, 1 to "Firma", 10 to "0"),
            // Some accounts put everybody into a group.
            row(MimeTypes.GROUP, 1 to "7"),
        )
        assertNotNull(original.copied(copy))
        assertNotNull("the name was put together", raw(row(MimeTypes.NAME, 2 to "Anna")).copied(raw(row(MimeTypes.NAME, 1 to "Anna", 2 to "Anna"))))
    }

    @Test
    fun `every other difference counts`() {
        val original = raw(name, number, row(MimeTypes.NOTE, 1 to "Eins"), starred = true, calls = CallOptions("ring", true))
        val rows = original.rows
        fun without(change: (List<DataRow>) -> List<DataRow>) = original.copied(original.copy(rows = change(rows)))
        assertNotNull(without { it })
        assertNull("a row is missing", without { it.dropLast(1) })
        assertNull("a row was added", without { it + row(MimeTypes.EMAIL, 1 to "a@example.org") })
        assertNull("a blank more", without { listOf(name, number, row(MimeTypes.NOTE, 1 to "Eins ")) })
        assertNull("another type", without { listOf(name, number.copy(values = number.values + (2 to "1")), rows[2]) })
        assertNull("a part of the name is gone", without { listOf(name.copy(values = name.values - 3), number, rows[2]) })
        assertNull("not derived from anything", without { listOf(name, number.copy(values = number.values + (5 to "x")), rows[2]) })
        assertNull(original.copied(original.copy(starred = false)))
        assertNull(original.copied(original.copy(calls = CallOptions())))
    }

    @Test
    fun `equal rows have to be there as often`() {
        val twice = raw(name, number, number.copy(id = nextId++))
        assertNull(twice.copied(raw(name, number, row(MimeTypes.NOTE, 1 to "x"))))
        assertNull(twice.copied(raw(name, number)))
        assertNotNull(twice.copied(raw(name, number, number.copy(id = nextId++))))
    }

    @Test
    fun `a derived value does not take the place of the row that fits exactly`() {
        val short = row(MimeTypes.ADDRESS, 1 to "Weg 1")
        val long = row(MimeTypes.ADDRESS, 1 to "Weg 1", 4 to "Weg 1", 7 to "Bremen")
        val copies = listOf(long.copy(id = nextId++), row(MimeTypes.ADDRESS, 1 to "Weg 1", 4 to "Weg 1"))
        assertNotNull(raw(short, long).copied(raw(*copies.toTypedArray())))
        assertNotNull(raw(long, short).copied(raw(*copies.reversed().toTypedArray())))
    }

    @Test
    fun `a photo counts as copied if it has the same size`() {
        val original = raw(name, photo(4, seed = 1, file = "5"))
        assertNotNull("encoded anew", original.copied(raw(name, photo(4, seed = 2, file = "6"))))
        assertNull("smaller", original.copied(raw(name, photo(3, seed = 1))))
        assertNull("gone", original.copied(raw(name)))
        assertNull("without a picture", original.copied(raw(name, row(MimeTypes.PHOTO, 14 to "6"))))
        assertNull("none of the two is a picture", raw(name, photo(0)).copied(raw(name, photo(0))))
        assertNull("one more", raw(name).copied(raw(name, photo(4))))
    }

    @Test
    fun `the default marks follow later`() {
        val second = row(MimeTypes.PHONE, 1 to "0421 2", 2 to "2", default = true)
        val original = raw(name, number, second)
        val copy = raw(name, number.copy(id = 100), second.copy(id = 101, isSuperPrimary = false))

        val copied = original.copied(copy)!!
        assertFalse(copied.hasDefaults)
        val change = copied.defaults.single() as RowChange.Update
        assertEquals(copy.rows[2].copy(isPrimary = true, isSuperPrimary = true), change.row)

        val marked = original.copied(copy.copy(rows = copy.rows.dropLast(1) + change.row))!!
        assertTrue(marked.hasDefaults)
        assertEquals(emptyList<RowChange>(), marked.defaults)
        assertTrue("nothing to mark", raw(name).copied(raw(name))!!.hasDefaults)
    }

    private val sim = PreferredSim("com.android.phone/.Sims", "89490")

    @Test
    fun `the preferred SIM card of a number has to come along`() {
        val original = raw(name, number.copy(preferredSim = sim))
        assertNotNull(original.copied(original))
        assertNull("it is gone", original.copied(raw(name, number)))
        assertNull("another one", original.copied(raw(name, number.copy(preferredSim = sim.copy(id = "1")))))
        assertNull("one more", raw(name, number).copied(original))
        assertFalse("changed since the preview", raw(name, number).copy(id = original.id).isSameAs(original))
    }

    @Test
    fun `a locked row goes along, and its lock is named`() {
        val original = raw(name, number.copy(isReadOnly = true), row(MimeTypes.GROUP, 1 to "7").copy(isReadOnly = true))
        assertEquals(listOf(MimeTypes.PHONE), original.lostLocks.map { it.mimeType })
        assertEquals(emptyList<DataRow>(), raw(name, number).lostLocks)
        assertNotNull(original.copied(raw(name, number)))
        assertFalse("locked since the preview", original.isSameAs(raw(name, number, original.rows[2].copy(isReadOnly = false)).copy(id = original.id)))
    }

    @Test
    fun `the first difference is told by its kind`() {
        val original = raw(name, number, row(MimeTypes.NOTE, 1 to "Eins"), photo(4), starred = true, calls = CallOptions("ring"))
        fun kind(change: (RawContact) -> RawContact) = original.differenceFrom(change(original), ::sizeOf)
        fun without(mimeType: String) = kind { raw -> raw.copy(rows = raw.rows.filter { it.mimeType != mimeType }) }
        assertNull(kind { it })
        listOf(MimeTypes.NAME, MimeTypes.PHONE, MimeTypes.NOTE, MimeTypes.PHOTO).forEach { assertEquals(it, without(it)) }
        assertEquals("one more", MimeTypes.EMAIL, kind { it.copy(rows = it.rows + row(MimeTypes.EMAIL, 1 to "a@example.org")) })
        assertEquals(STAR, kind { it.copy(starred = false) })
        assertEquals(CALLS, kind { it.copy(calls = CallOptions()) })
    }

    @Test
    fun `only cleared default marks are what Android does by itself`() {
        val before = raw(name, number.copy(isPrimary = true, isSuperPrimary = true), row(MimeTypes.PHONE, 1 to "0421 2"))
        fun marked(vararg marks: Int) = before.copy(version = 9, rows = before.rows.mapIndexed { index, row -> row.copy(isPrimary = index in marks, isSuperPrimary = index in marks) })
        assertTrue(marked().hasOnlyLostDefaults(before))
        assertFalse("nothing is lost", marked(1).hasOnlyLostDefaults(before))
        assertFalse("somebody has chosen another one", marked(2).hasOnlyLostDefaults(before))
        assertFalse(marked().copy(starred = true).hasOnlyLostDefaults(before))
        assertFalse(marked().copy(sourceId = "new").hasOnlyLostDefaults(before))
        assertFalse(marked().let { it.copy(rows = it.rows.drop(1)) }.hasOnlyLostDefaults(before))
    }
}
