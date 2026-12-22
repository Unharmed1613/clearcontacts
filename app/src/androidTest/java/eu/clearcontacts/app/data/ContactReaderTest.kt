package eu.clearcontacts.app.data

import android.Manifest
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.TestContacts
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
import org.junit.Assume.assumeTrue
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

        val loaded = reader.load(id)!!
        assertArrayEquals(blob, loaded.raws.single().rows.single { it.mimeType == UNKNOWN }.blob)
        assertEquals(contact.lookupKey, loaded.lookupKey)
    }

    @Test
    fun load_returns_null_for_a_contact_that_is_gone() = runBlocking {
        val id = TestContacts.create("ZZ Test Gone")
        TestContacts.deleteAll()

        assertNull(reader.load(id))
    }

    @Test
    fun find_follows_a_contact_whose_id_changed_by_linking() = runBlocking {
        val before = listOf("ZZ Test Link A", "ZZ Test Link B").map { reader.load(TestContacts.create(it))!! }
        TestContacts.link(before[0].id, before[1].id)

        val found = before.map { reader.find(it.id, it.lookupKey)!! }

        // One of the two ids is gone, yet both lead to the linked contact.
        assertEquals(1, before.count { reader.load(it.id) == null })
        assertEquals(1, found.map { it.id }.distinct().size)
        val rawIds = before.flatMap { it.raws }.map { it.id }.toSet()
        found.forEach { contact -> assertEquals(rawIds, contact.raws.map { it.id }.toSet()) }
    }

    @Test
    fun find_returns_null_for_a_contact_that_is_gone() = runBlocking {
        val contact = reader.load(TestContacts.create("ZZ Test Gone"))!!
        TestContacts.deleteAll()

        assertNull(reader.find(contact.id, contact.lookupKey))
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

    /** Hands queries on to Android's contacts, or fails as a broken database does. */
    private class FragileProvider(private val real: ContentResolver) : ContentProvider() {
        @Volatile
        var broken = true
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? {
            if (broken) throw SQLiteException("broken")
            return real.query(uri, projection, selection, args, order)
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }

    @Test
    fun failed_reads_keep_what_is_known_and_are_made_up_for() = runBlocking {
        assumeTrue("Needs ContentResolver.wrap", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val provider = FragileProvider(target.contentResolver)
        val fragile = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getContentResolver(): ContentResolver = ContentResolver.wrap(provider)
        }
        val reader = ContactReader(fragile, scope)

        val firstRead = launch { reader.reload() }
        delay(500)
        assertEquals("not known is not the same as none", true, reader.state.value == ContactsState.Loading)
        assertEquals(true, firstRead.isActive)

        provider.broken = false
        reader.refresh()
        withTimeout(5_000) { firstRead.join() }
        val known = reader.state.value
        assertEquals(true, known is ContactsState.Ready)

        provider.broken = true
        reader.refresh()
        delay(500)
        assertEquals(true, reader.state.value === known)

        provider.broken = false
        val id = TestContacts.create("ZZ Test Später")
        withTimeout(5_000) { reader.reload() }
        assertEquals(true, (reader.state.value as ContactsState.Ready).contacts.any { it.id == id })
    }
}
