package eu.clearcontacts.app.ui.contact

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import org.junit.Assert.assertEquals
import org.junit.Test

class ContactLogicTest {
    private fun shown(vararg rows: DataRow): List<Long> =
        shownRows(RawContact(1, AccountRef(null, null), sourceId = null, version = 1, starred = false, rows = rows.toList())).map { it.id }

    @Test
    fun `numbers come first and the note last, each kind in its own order`() {
        assertEquals(
            listOf(3L, 4L, 2L, 1L),
            shown(
                DataRow(1, MimeTypes.NOTE, mapOf(1 to "Note")),
                DataRow(2, MimeTypes.EMAIL, mapOf(1 to "a@example.org")),
                DataRow(3, MimeTypes.PHONE, mapOf(1 to "2")),
                DataRow(4, MimeTypes.PHONE, mapOf(1 to "1")),
            ),
        )
    }

    @Test
    fun `empty rows and those of other apps are left out`() {
        assertEquals(
            emptyList<Long>(),
            shown(
                DataRow(1, MimeTypes.PHONE, mapOf(1 to " ")),
                DataRow(2, MimeTypes.NOTE, emptyMap()),
                DataRow(3, "vnd.android.cursor.item/vnd.other", mapOf(1 to "x")),
                DataRow(4, MimeTypes.PHOTO, emptyMap()),
            ),
        )
    }

    @Test
    fun `organization shows company, job title and department`() {
        val row = DataRow(1, MimeTypes.ORGANIZATION, mapOf(1 to "Messe Bremen", 4 to "Leitung", 5 to " "))

        assertEquals("Messe Bremen\nLeitung", rowText(row))
        assertEquals(listOf(2L), shown(DataRow(2, MimeTypes.ORGANIZATION, mapOf(4 to "Leitung"))))
    }

    @Test
    fun `account is called by its name, else by its type, the device by its own word`() {
        assertEquals("anna@example.org", accountLabel(AccountRef("anna@example.org", "com.google"), "Device"))
        assertEquals("org.example", accountLabel(AccountRef(null, "org.example"), "Device"))
        assertEquals("Device", accountLabel(AccountRef(null, null), "Device"))
    }
}
