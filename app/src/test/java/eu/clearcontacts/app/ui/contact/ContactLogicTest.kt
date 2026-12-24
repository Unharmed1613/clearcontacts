package eu.clearcontacts.app.ui.contact

import androidx.lifecycle.SavedStateHandle
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Birthday
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.AccountKind
import eu.clearcontacts.app.data.ContactRead
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
    fun `a position without a company is called that`() {
        fun label(vararg values: Pair<Int, String>) = organizationLabel(DataRow(1, MimeTypes.ORGANIZATION, mapOf(*values)))

        assertEquals(R.string.field_job_title, label(1 to " ", 4 to "Leitung", 5 to "Einkauf"))
        assertEquals(R.string.field_organization, label(1 to "Messe Bremen", 4 to "Leitung"))
        assertEquals(R.string.field_organization, label(5 to "Einkauf"))
    }

    private val date = { date: Birthday -> "${date.day}. ${date.month}. ${date.year ?: ""}".trim() }

    @Test
    fun `a date is written as the user reads it, unless nobody can read it`() {
        fun shown(text: String, kind: String = MimeTypes.EVENT) = shownText(DataRow(1, kind, mapOf(1 to text, 2 to "3")), date)

        assertEquals("3. 5. 1985", shown("1985-05-03"))
        assertEquals("3. 5.", shown("--05-03"))
        assertEquals("im Mai", shown("im Mai"))
        assertEquals("no date", "1985-05-03", shown("1985-05-03", MimeTypes.PHONE))
    }

    @Test
    fun `a part with nothing but a birthday is told apart by that`() {
        val rows = listOf(DataRow(1, MimeTypes.NAME, mapOf(1 to "Anna")), DataRow(2, MimeTypes.EVENT, mapOf(1 to "1985-05-03", 2 to "3")))

        assertEquals("Anna · 3. 5. 1985", partSummary(RawContact(1, AccountRef(null, null), null, 1, false, rows), date))
    }

    private fun entriesOf(note: String) = entries(DataRow(1, MimeTypes.NOTE, mapOf(1 to note)))

    @Test
    fun `each custom field is its own entry, the rest of the note follows`() {
        assertEquals(
            listOf(Entry("Kundennummer", "12345"), Entry("Leer", ""), Entry(null, "Hallo")),
            entriesOf("Hallo\n\n[clearcontacts]\nKundennummer: 12345\nLeer:"),
        )
    }

    @Test
    fun `a note of fields alone leaves no note entry`() {
        assertEquals(listOf(Entry("A", "1")), entriesOf("[clearcontacts]\nA: 1"))
        assertEquals(emptyList<Entry>(), entriesOf("[clearcontacts]"))
    }

    @Test
    fun `a URL or time in the block is shown as note text`() {
        assertEquals(
            listOf(Entry("A", "1"), Entry(null, "https://a.de\nMeeting 10:30")),
            entriesOf("[clearcontacts]\nhttps://a.de\nA: 1\nMeeting 10:30"),
        )
    }

    @Test
    fun `other rows are one entry with their own label`() {
        assertEquals(listOf(Entry(null, "A: 1")), entries(DataRow(1, MimeTypes.PHONE, mapOf(1 to "A: 1"))))
    }

    private val google = AccountRef("me", "com.google")
    private val meet = AccountRef("Meet", "com.google.android.apps.tachyon")
    private val withMeet = listOf(
        AccountInfo(google, AccountKind.SYNCED, "me", writable = true, acceptsNew = true),
        AccountInfo(meet, AccountKind.SYNCED, "Meet", writable = false, acceptsNew = false, isPlace = false),
    )

    private fun part(id: Long, account: AccountRef, vararg values: Pair<String, String>) =
        RawContact(id, account, null, 1, false, values.mapIndexed { i, (type, value) -> DataRow(id * 10 + i, type, mapOf(1 to value)) })

    private fun shownParts(vararg raws: RawContact) = shownParts(raws.toList(), withMeet, "49").map { it.id }

    @Test
    fun `what an app only repeats is not shown again`() {
        val own = part(1, google, MimeTypes.PHONE to "0171 1234567", MimeTypes.EMAIL to "a@example.org")
        assertEquals(listOf(1L), shownParts(own, part(2, meet, MimeTypes.PHONE to "+49 171 1234567")))
        assertEquals("nothing to show at all", listOf(1L), shownParts(part(2, meet), own))
    }

    @Test
    fun `what only an app knows stays on the screen`() {
        val own = part(1, google, MimeTypes.PHONE to "0171 1234567")
        assertEquals(listOf(1L, 2L), shownParts(own, part(2, meet, MimeTypes.PHONE to "0171 7654321")))
        assertEquals("the only part", listOf(2L), shownParts(part(2, meet, MimeTypes.PHONE to "0171 1234567")))
    }

    @Test
    fun `parts in places that keep contacts are all shown`() {
        val number = MimeTypes.PHONE to "0171 1234567"
        assertEquals(listOf(1L, 3L), shownParts(part(1, google, number), part(3, google, number)))
        assertEquals("an unknown account", listOf(1L, 4L), shownParts(part(1, google, number), part(4, AccountRef("x", "y"), number)))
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

    @Test
    fun `after a link is undone, the screen stays with the part it was opened for, whoever keeps the id`() {
        fun raw(id: Long) = RawContact(id, AccountRef(null, null), null, 1, false, emptyList())
        fun contact(id: Long, vararg raws: RawContact) = Contact(id, null, null, null, raws.toList())
        val (anna, ben) = listOf(raw(11), raw(12))

        assertEquals(7L, listOf(contact(7, anna, ben)).withRaw(ben.id)?.id)
        for (contacts in listOf(listOf(contact(7, anna), contact(8, ben)), listOf(contact(7, ben), contact(8, anna)))) {
            assertEquals(listOf(anna), contacts.withRaw(anna.id)?.raws)
            assertEquals(listOf(ben), contacts.withRaw(ben.id)?.raws)
        }
        assertEquals("rather nobody than somebody else", null, listOf(contact(7, ben)).withRaw(anna.id))
    }

    @Test
    fun `whoever is gone is not replaced by somebody who was linked with them`() = runTest {
        val ben = RawContact(12, AccountRef(null, null), null, 1, false, emptyList())
        // The id from when Anna and Ben were one Contact is Ben's now.
        val contacts = listOf(Contact(7, "Ben", null, null, listOf(ben)))
        val asked = mutableListOf<Long>()

        // Opened anew: by a reminder, or after Android has ended the app.
        val known = OpenedRaw(SavedStateHandle(), 11) { it }.known(null)
        assertEquals(ContactRead.Gone, contacts.follow(known, null) { rawId -> ContactRead.Gone.also { asked += rawId } })
        assertEquals("nobody asks for anybody else", listOf(11L), asked)
        assertEquals("nobody knows", ContactRead.Failed, contacts.follow(known, null) { ContactRead.Failed })
    }

    @Test
    fun `the screen stays with its part as long as that is there, then with one that was shown with it`() {
        fun contact(vararg ids: Long) = Contact(7, null, null, null, ids.map { RawContact(it, AccountRef(null, null), null, 1, false, emptyList()) })

        assertEquals(12L, contact(11, 12, 13).anchor(listOf(12, 11)))
        assertEquals(11L, contact(11, 13).anchor(listOf(12, 11)))
        assertEquals("nothing known of it yet", 13L, contact(11, 13).copy(nameRawId = 13).anchor(listOf(12)))

        val saved = SavedStateHandle()
        val opened = OpenedRaw(saved, 12) { it }
        assertEquals("linked", listOf(12L, 11L, 13L), opened.known(contact(11, 12, 13)))
        assertEquals("separated", listOf(12L), opened.known(contact(12)))
        // Its part has gone, but the others are still the same Contact.
        opened.stayWith(11)
        opened.save()
        assertEquals(listOf(11L), OpenedRaw(saved, 12) { it }.known(null))
    }

    @Test
    fun `a contact that is newer than the list is read by itself`() = runTest {
        val anna = Contact(8, "Anna", null, null, listOf(RawContact(11, AccountRef(null, null), null, 1, false, emptyList())))

        assertEquals(ContactRead.Found(anna), listOf(anna).follow(listOf(11), null) { throw AssertionError("is in the list") })
        assertEquals(ContactRead.Found(anna), emptyList<Contact>().follow(listOf(11), null) { ContactRead.Found(anna) })
    }

    @Test
    fun `a moved contact is found again after android has ended the app`() {
        val saved = SavedStateHandle()
        val newIds = mutableMapOf<Long, Long>()
        fun opened() = OpenedRaw(saved, 11) { newIds[it] ?: it }
        val before = opened()
        before.save()
        newIds[11] = 21
        assertEquals("at once", 21L, before.id)
        before.save()

        // What was moved is only known as long as the app runs, and the way here still names the old one.
        newIds.clear()

        assertEquals(21L, opened().id)
        newIds[21] = 31
        assertEquals("and moved once more", 31L, opened().id)
        assertEquals("a screen of its own", 11L, OpenedRaw(SavedStateHandle(), 11) { it }.id)
    }

    @Test
    fun `deleting concerns every writable part, and what was asked is all that counts`() {
        val device = AccountInfo(AccountRef(null, null), AccountKind.DEVICE, "", writable = true, acceptsNew = false)
        val cloud = AccountInfo(AccountRef("cloud", "type"), AccountKind.SYNCED, "cloud", writable = true, acceptsNew = true)
        val readOnly = AccountInfo(AccountRef("read only", "type"), AccountKind.SYNCED, "read only", writable = false, acceptsNew = false)
        fun raw(id: Long, account: AccountRef) = RawContact(id, account, null, 1, false, emptyList())
        val accounts = listOf(device, cloud, readOnly)

        val raws = listOf(raw(1, device.ref), raw(2, readOnly.ref), raw(3, cloud.ref), raw(4, device.ref), raw(5, readOnly.ref))
        val deletion = deletion(raws, accounts)!!
        assertEquals(Deletion(parts = listOf(raws[0], raws[2], raws[3]), staying = listOf(readOnly.ref)), deletion)
        assertEquals(listOf(1L, 3L, 4L), deletion.rawIds)

        assertTrue("the order says nothing", deletion.isAgreedBy(listOf(4, 1, 3)))
        assertFalse("one was linked meanwhile", deletion.isAgreedBy(listOf(1, 3)))
        assertEquals("and is not shown until the user is asked again", listOf(1L, 3L), deletion.asked(listOf(1, 3)).rawIds)
        assertFalse("one is gone meanwhile", deletion.isAgreedBy(listOf(1, 3, 4, 9)))
        assertEquals(listOf(1L, 3L, 4L), deletion.asked(listOf(1, 3, 4, 9)).rawIds)
        assertEquals("moved meanwhile, so that all have other ids", listOf(1L, 3L, 4L), deletion.asked(listOf(8, 9)).rawIds)
        assertFalse(deletion.isAgreedBy(listOf(8, 9)))
        assertEquals("nothing to offer", null, deletion(listOf(raw(2, readOnly.ref)), accounts))
    }
}
