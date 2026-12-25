package eu.clearcontacts.app.request

import android.content.ContentUris
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.RawContacts
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.MainActivity
import eu.clearcontacts.app.Screen
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.contactsAccess
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.contact
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith

private const val EMAIL = "zz@example.org"

/** Asks to show or edit a contact as another app would. Works on "ZZ Test" contacts in the Device account only. */
@RunWith(AndroidJUnit4::class)
class OpenContactTest {
    @get:Rule
    val access: TestRule = contactsAccess()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as ClearContactsApp

    @Before
    fun clean() = TestContacts.deleteAll()

    @After
    fun tearDown() = TestContacts.deleteAll()

    private fun create(): Contact = TestContacts.createRaw("ZZ Test Öffnen", DataRow(0, MimeTypes.EMAIL, mapOf(1 to EMAIL, 2 to "1"))).let { rawId -> runBlocking { app.reader.loadByRaw(rawId).contact!! } }
    private fun view(uri: Uri) = Intent(Intent.ACTION_VIEW, uri)
    private fun address(contact: Contact) = ContentUris.withAppendedId(Contacts.CONTENT_URI, contact.id)
    private fun rawAddress(rawId: Long) = ContentUris.withAppendedId(RawContacts.CONTENT_URI, rawId)

    /** The id of the Contact and of the part that [uri] leads to, never more: it could belong to a person. */
    private fun resolved(uri: Uri): Pair<Long, Long?>? = when (val resolved = runBlocking { app.resolve(uri) }) {
        is Resolved.Found -> resolved.contact.id to resolved.rawId
        Resolved.Unknown -> null
    }

    @Test
    fun contactLookupAndRawAddressesLeadToTheContact() {
        val contact = create()
        val rawId = contact.raws.single().id
        val lookup = Contacts.getLookupUri(app.contentResolver, address(contact))!!

        listOf(address(contact) to null, lookup to null, rawAddress(rawId) to rawId).forEach { (uri, part) ->
            assertEquals(uri, app.contactUriOf(view(uri)))
            assertEquals(contact.id to part, resolved(uri))
        }
        // The id in it is that of nobody any more, but the key still says who is meant.
        assertEquals(contact.id to null, resolved(Contacts.getLookupUri(Int.MAX_VALUE.toLong(), lookup.pathSegments[2])))
    }

    @Test
    fun aCardOfTheContactsProviderIsStillAFile() {
        val key = Contacts.getLookupUri(app.contentResolver, address(create()))!!.pathSegments[2]
        val card = Uri.withAppendedPath(Contacts.CONTENT_VCARD_URI, key)

        assertNull(app.contactUriOf(view(card)))
        assertNull(app.contactUriOf(Intent(Intent.ACTION_VIEW).setDataAndType(card, Contacts.CONTENT_VCARD_TYPE)))
    }

    @Test
    fun addressesOfOtherProvidersAreNotOpened() {
        listOf("content://eu.clearcontacts.missing/contacts/1", "content://0@com.android.contacts/contacts/1", "file:///contacts/1").forEach {
            // Still said to be a contact, so that nobody takes it for a vCard file.
            assertEquals(Uri.parse(it), app.contactUriOf(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(it), Contacts.CONTENT_ITEM_TYPE)))
            assertNull(it, resolved(Uri.parse(it)))
        }
    }

    @Test
    fun whatDoesNotExistIsUnknown() {
        val contact = create()
        TestContacts.deleteAll()

        listOf(
            address(contact),
            rawAddress(contact.raws.single().id),
            ContentUris.withAppendedId(Contacts.CONTENT_URI, Long.MAX_VALUE),
            rawAddress(Long.MAX_VALUE),
            Uri.parse("content://${ContactsContract.AUTHORITY}/contacts/lookup/encoded?directory=5#{}"),
            Uri.parse("content://${ContactsContract.AUTHORITY}/raw_contacts/abc"),
            Contacts.CONTENT_URI,
            Uri.parse("content://${ContactsContract.AUTHORITY}"),
        ).forEach { assertNull("$it", resolved(it)) }
    }

    @Test
    fun theIdOfAValueIsNotTakenForThatOfAContact() {
        val contact = create()

        assertNull(resolved(Uri.parse("content://${ContactsContract.AUTHORITY}/data/${contact.id}")))
        assertEquals("the phone's own directory", contact.id to null, resolved(Uri.parse("${address(contact)}?directory=0")))
    }

    @Test
    fun editNamesTheContact() {
        val uri = address(create())

        assertEquals(uri, (app.requestOf(Intent(Intent.ACTION_EDIT, uri)) as Request.Edit).uri)
        assertNull(app.requestOf(Intent(Intent.ACTION_EDIT, Uri.parse("content://eu.clearcontacts.missing/1"))))
    }

    @Test
    fun editOpensTheFormOfThatContact() {
        val activity = instrumentation.startActivitySync(
            Intent(Intent.ACTION_EDIT, address(create())).setClass(app, RequestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        // The form has the parts of the name in fields of their own, as Android has split it.
        Screen.find("ZZ")
        Screen.find("Öffnen")
        instrumentation.runOnMainSync { activity.finish() }
    }

    @Test
    fun viewShowsTheContactAndBackLeaves() {
        val activity = instrumentation.startActivitySync(view(address(create())).setClass(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        // Not in the list, which is there for a moment before.
        Screen.find(EMAIL)
        instrumentation.runOnMainSync { activity.onBackPressedDispatcher.onBackPressed() }
        instrumentation.waitForIdleSync()

        assertTrue(activity.isFinishing)
    }
}
