package eu.clearcontacts.app.ui.contact

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.AccountKind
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
    fun `account is called by its label, the device by its own word even if its account has a name`() {
        val google = AccountRef("anna@example.org", "com.google")
        val phone = AccountRef("vnd.sec.contact.phone", "vnd.sec.contact.phone")
        val sim = AccountRef("primary.sim.account_name", "vnd.sec.contact.sim")
        val accounts = listOf(
            AccountInfo(phone, AccountKind.DEVICE, "Gerät", writable = true, acceptsNew = true),
            AccountInfo(sim, AccountKind.SIM, "SIM card", writable = true, acceptsNew = true),
            AccountInfo(google, AccountKind.SYNCED, "anna@example.org", writable = true, acceptsNew = true),
        )

        assertEquals("anna@example.org", accountLabel(google, accounts, "Device"))
        assertEquals("SIM card", accountLabel(sim, accounts, "Device"))
        assertEquals("Device", accountLabel(phone, accounts, "Device"))
    }

    @Test
    fun `an account that is not known yet is called by its name, else by its type`() {
        assertEquals("anna@example.org", accountLabel(AccountRef("anna@example.org", "com.google"), emptyList(), "Device"))
        assertEquals("org.example", accountLabel(AccountRef(null, "org.example"), emptyList(), "Device"))
        assertEquals("Device", accountLabel(AccountRef(null, null), emptyList(), "Device"))
    }
}
