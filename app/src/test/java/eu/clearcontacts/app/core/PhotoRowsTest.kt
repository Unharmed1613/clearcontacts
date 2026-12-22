package eu.clearcontacts.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhotoRowsTest {
    private val name = DataRow(1, MimeTypes.NAME, mapOf(1 to "Anna"))
    private val thumbnail = byteArrayOf(1)
    private val full = byteArrayOf(1, 2, 3)
    private val new = byteArrayOf(4, 5)

    private fun photo(id: Long, blob: ByteArray? = thumbnail, file: String? = "77", isPrimary: Boolean = false) =
        DataRow(id, MimeTypes.PHOTO, if (file == null) emptyMap() else mapOf(14 to file), isPrimary, blob)

    private fun raw(vararg rows: DataRow) = RawContact(5, AccountRef(null, null), null, 1, false, rows.toList())

    @Test
    fun `the primary photo is the one shown`() {
        assertEquals(3L, raw(name, photo(2), photo(3, isPrimary = true)).shownPhoto?.id)
    }

    @Test
    fun `a photo row without a picture is no photo`() {
        assertNull(raw(name, photo(2, blob = null, file = null)).shownPhoto)
        assertEquals(3L, raw(photo(2, blob = null, file = null, isPrimary = true), photo(3)).shownPhoto?.id)
        assertEquals("the picture can be in the file alone", 2L, raw(photo(2, blob = null)).shownPhoto?.id)
    }

    @Test
    fun `the same photo in a new row is no other photo`() {
        assertEquals(true, raw(photo(2)).hasSamePhoto(raw(name, photo(7, file = "99"))))
        assertEquals(true, raw(name).hasSamePhoto(raw(photo(2, blob = null, file = null))))
        assertEquals(false, raw(photo(2)).hasSamePhoto(raw(photo(2, blob = new))))
        assertEquals(false, raw(photo(2)).hasSamePhoto(raw(name)))
    }

    @Test
    fun `undo of a new photo removes it`() {
        val undo = inverse(raw(name).withFullPhoto(null)!!, raw(name, photo(9)))
        assertEquals(listOf(RowChange.Delete(9)), undo)
    }

    @Test
    fun `undo of a new photo in an empty photo row removes it too`() {
        val undo = inverse(raw(name, photo(2, blob = null, file = null)).withFullPhoto(null)!!, raw(name, photo(2, blob = new)))
        assertEquals(listOf(RowChange.Delete(2)), undo)
    }

    @Test
    fun `undo of a replacement writes the whole old photo and not its thumbnail`() {
        val undo = inverse(raw(name, photo(2)).withFullPhoto(full)!!, raw(name, photo(2, blob = new, file = "78")))
        assertEquals(listOf(RowChange.Update(photo(2, blob = full))), undo)
    }

    @Test
    fun `undo of a removal inserts the whole old photo`() {
        val undo = inverse(raw(name, photo(2)).withFullPhoto(full)!!, raw(name))
        assertEquals(listOf(RowChange.Insert(photo(2, blob = full))), undo)
    }

    @Test
    fun `without the whole old photo there is no undo`() {
        assertNull(raw(name, photo(2)).withFullPhoto(null))
    }

    @Test
    fun `storing a photo is told apart from other changes`() {
        val replaced = listOf(raw(name, photo(2)).photoWrite(new))
        assertEquals(true, isResultOf(raw(name, photo(2)), replaced, raw(name, photo(2, blob = new))))
        assertEquals(false, isResultOf(raw(name, photo(2)), replaced, raw(name.copy(values = mapOf(1 to "Eva")), photo(2, blob = new))))
        val added = listOf(raw(name).photoWrite(new))
        assertEquals(true, isResultOf(raw(name), added, raw(name, photo(9))))
        assertEquals(false, isResultOf(raw(name), added, raw(name)))
    }

    // --- For Safety copies ---

    private val jpeg = byteArrayOf(-1, -40, -1, 1)
    private val small = byteArrayOf(-1, -40, -1)

    @Test
    fun `best photo is the whole one, else the thumbnail, else none`() {
        val raw = raw(name, photo(2, blob = small))
        assertEquals(raw(name, photo(2, blob = jpeg)), raw.withBestPhoto(jpeg))
        assertEquals(raw, raw.withBestPhoto(null))
        assertEquals("no picture", raw, raw.withBestPhoto(full))
        assertEquals("empty", raw, raw.withBestPhoto(ByteArray(0)))
        assertEquals(raw(name, photo(2, blob = null)), raw(name, photo(2)).withBestPhoto(null))
        assertEquals(raw(name), raw(name).withBestPhoto(null))
    }

    @Test
    fun `best photo leaves the other ones alone`() =
        assertEquals(raw(photo(2, blob = small), photo(3, blob = jpeg, isPrimary = true)), raw(photo(2, blob = small), photo(3, blob = small, isPrimary = true)).withBestPhoto(jpeg))

    @Test
    fun `hash tells photos apart`() {
        assertEquals(jpeg.photoHash(), jpeg.copyOf().photoHash())
        assertEquals(false, jpeg.photoHash() == small.photoHash())
    }
}
