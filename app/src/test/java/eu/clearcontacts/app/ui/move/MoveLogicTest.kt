package eu.clearcontacts.app.ui.move

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveLogicTest {
    private var nextId = 1L
    private fun row(mimeType: String, partial: Boolean = false, blob: ByteArray? = null) =
        DataRow(nextId++, mimeType, if (blob == null) mapOf(1 to "x") else emptyMap(), blob = blob, isPartial = partial)

    private fun raw(vararg rows: DataRow) = RawContact(1, AccountRef(null, null), null, 1, false, rows.toList())

    @Test
    fun `names each kind of thing that stays behind`() {
        val note = row(MimeTypes.NOTE, partial = true)
        val left = leftBehind(
            raw(
                row(MimeTypes.NAME), note, row(MimeTypes.GROUP), row(MimeTypes.GROUP), row("vnd.example/a"), row("vnd.example/b", partial = true),
                row(MimeTypes.PHOTO, blob = byteArrayOf(1)), row(MimeTypes.PHOTO, blob = byteArrayOf(2)),
            ),
        )
        assertEquals(LeftBehind(groups = 2, otherApps = 2, hasMorePhotos = true, withExtras = listOf(note)), left)
        assertFalse(left.isEmpty)
    }

    @Test
    fun `nothing stays behind of what every account can have`() =
        assertTrue(leftBehind(raw(row(MimeTypes.NAME), row(MimeTypes.PHONE), row(MimeTypes.PHOTO, blob = byteArrayOf(1)))).isEmpty)

    @Test
    fun `a lost lock is named, so not everything goes along`() {
        val locked = row(MimeTypes.PHONE).copy(isReadOnly = true)
        val left = leftBehind(raw(row(MimeTypes.NAME), locked))
        assertEquals(listOf(locked), left.withoutLock)
        assertFalse(left.isEmpty)
    }
}
