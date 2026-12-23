package eu.clearcontacts.app.data

import android.Manifest
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.FragileContacts
import eu.clearcontacts.app.FragileContacts.Failure
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.contact
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val UNKNOWN = "vnd.android.cursor.item/vnd.eu.clearcontacts.test"

// Assertions look at the test's own contacts only: nothing about the others may show up in a report.
@RunWith(AndroidJUnit4::class)
class ContactReaderTest {
    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    private val scope = CoroutineScope(Job())
    private val reader by lazy { ContactReader(InstrumentationRegistry.getInstrumentation().targetContext, scope) }

    @Before
    fun clean() = TestContacts.deleteAll()

    @After
    fun tearDown() {
        scope.cancel()
        TestContacts.deleteAll()
    }

    /** Waits until the reader's state holds the contact [id] in a way [matches] accepts. */
    private suspend fun awaitContact(id: Long, matches: (Contact) -> Boolean = { true }): Contact =
        withTimeout(5_000) {
            reader.state.mapNotNull { state ->
                (state as? ContactsState.Ready)?.contacts?.firstOrNull { it.id == id && matches(it) }
            }.first()
        }

    @Test
    fun reads_all_rows_of_a_device_contact_including_unknown_mime_types() = runBlocking {
        val blob = byteArrayOf(1, 2, 3)
        val id = TestContacts.create(
            "ZZ Test Reader",
            DataRow(0, MimeTypes.PHONE, mapOf(1 to "0421 123456", 2 to "2"), isPrimary = true),
            DataRow(0, UNKNOWN, mapOf(1 to "first", 14 to "fourteenth"), blob = blob),
        )
        reader.refresh()
        val contact = awaitContact(id)

        assertEquals("ZZ Test Reader", contact.displayName)
        val raw = contact.raws.single()
        assertEquals(AccountRef(null, null), raw.account)
        assertEquals(false, raw.starred)
        assertEquals(setOf(MimeTypes.NAME, MimeTypes.PHONE, UNKNOWN), raw.rows.map { it.mimeType }.toSet())
        val phone = contact.phones.single()
        assertEquals("0421 123456", phone.values[1])
        assertEquals("2", phone.values[2])
        assertEquals(true, phone.isPrimary)
        val unknown = raw.rows.single { it.mimeType == UNKNOWN }
        assertEquals(mapOf(1 to "first", 14 to "fourteenth"), unknown.values)
        assertNull(unknown.blob)

        val loaded = reader.load(id).contact!!
        assertArrayEquals(blob, loaded.raws.single().rows.single { it.mimeType == UNKNOWN }.blob)
        assertEquals(contact.lookupKey, loaded.lookupKey)
    }

    @Test
    fun load_returns_null_for_a_contact_that_is_gone() = runBlocking {
        val id = TestContacts.create("ZZ Test Gone")
        TestContacts.deleteAll()

        assertEquals(ContactRead.Gone, reader.load(id))
    }

    @Test
    fun find_follows_a_contact_whose_id_changed_by_linking() = runBlocking {
        val before = listOf("ZZ Test Link A", "ZZ Test Link B").map { reader.load(TestContacts.create(it)).contact!! }
        TestContacts.link(before[0].id, before[1].id)

        val found = before.map { reader.find(it.id, it.lookupKey).contact!! }

        // One of the two ids is gone, yet both lead to the linked contact.
        assertEquals(1, before.count { reader.load(it.id) == ContactRead.Gone })
        assertEquals(1, found.map { it.id }.distinct().size)
        val rawIds = before.flatMap { it.raws }.map { it.id }.toSet()
        found.forEach { contact -> assertEquals(rawIds, contact.raws.map { it.id }.toSet()) }
    }

    @Test
    fun find_returns_null_for_a_contact_that_is_gone() = runBlocking {
        val contact = reader.load(TestContacts.create("ZZ Test Gone")).contact!!
        TestContacts.deleteAll()

        assertEquals(ContactRead.Gone, reader.find(contact.id, contact.lookupKey))
    }

    @Test
    fun emits_again_after_an_outside_change() = runBlocking {
        val first = TestContacts.create("ZZ Test First")
        reader.refresh()
        awaitContact(first)

        // No refresh here: the reader has to notice the change itself.
        val second = TestContacts.create("ZZ Test Second")

        assertEquals("ZZ Test Second", awaitContact(second).displayName)
    }

    @Test
    fun failed_reads_keep_what_is_known_and_are_made_up_for() = runBlocking {
        val contacts = FragileContacts()
        contacts.failure = Failure.THROWS
        val reader = contacts.reader(scope)

        val firstRead = launch { reader.reload() }
        delay(500)
        assertEquals("not known is not the same as none", true, reader.state.value == ContactsState.Unreadable)
        assertEquals(true, firstRead.isActive)

        contacts.failure = Failure.NONE
        reader.refresh()
        withTimeout(5_000) { firstRead.join() }
        val known = reader.state.value
        assertEquals(true, known is ContactsState.Ready)

        contacts.failure = Failure.THROWS
        reader.refresh()
        delay(500)
        assertEquals(true, reader.state.value === known)

        contacts.failure = Failure.NONE
        val id = TestContacts.create("ZZ Test Später")
        withTimeout(5_000) { reader.reload() }
        assertEquals(true, (reader.state.value as ContactsState.Ready).contacts.any { it.id == id })
    }

    @Test
    fun a_failed_read_of_one_contact_is_not_taken_for_a_deleted_one() = runBlocking {
        val contact = reader.load(TestContacts.create("ZZ Test Störung")).contact!!
        val contacts = FragileContacts()
        val fragile = contacts.reader(scope)

        // In the last case the Raw contacts are there, but the names end early.
        for (failure in listOf(Failure.THROWS, Failure.CUT_OFF, Failure.NAMES_CUT_OFF)) {
            contacts.failure = failure
            assertEquals("load, $failure", ContactRead.Failed, runCatching { fragile.load(contact.id) }.getOrElse { it.javaClass })
            assertEquals("loadByRaw, $failure", ContactRead.Failed, runCatching { fragile.loadByRaw(contact.raws.single().id) }.getOrElse { it.javaClass })
            assertEquals("find, $failure", ContactRead.Failed, runCatching { fragile.find(contact.id, contact.lookupKey) }.getOrElse { it.javaClass })
        }

        contacts.failure = Failure.NONE
        assertEquals(contact, fragile.load(contact.id).contact)
    }
}
