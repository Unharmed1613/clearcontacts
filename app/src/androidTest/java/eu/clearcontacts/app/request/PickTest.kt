package eu.clearcontacts.app.request

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Contacts
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.MainActivity
import eu.clearcontacts.app.R
import eu.clearcontacts.app.Screen
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.contact
import eu.clearcontacts.app.contactsAccess
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.PickKind
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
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

/** Asks for contacts as another app would. Works on "ZZ Test" contacts in the Device account only. */
@RunWith(AndroidJUnit4::class)
class PickTest {
    @get:Rule
    val access: TestRule = contactsAccess()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as ClearContactsApp

    @Before
    fun clean() = TestContacts.deleteAll()

    @After
    fun tearDown() = TestContacts.deleteAll()

    private fun create(): Contact {
        val rawId = TestContacts.createRaw(
            "ZZ Test Auswahl", DataRow(0, MimeTypes.PHONE, mapOf(1 to "0421 1", 2 to "2")), DataRow(0, MimeTypes.PHONE, mapOf(1 to "0421 2", 2 to "3")),
        )
        return runBlocking { app.reader.loadByRaw(rawId).contact!! }
    }

    private fun texts(uri: Uri, column: String): List<String> =
        app.contentResolver.query(uri, arrayOf(column), null, null, null)!!.use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    @Test
    fun aContactUriWithoutTypeIsAPickOfContacts() {
        assertEquals(Request.Pick(PickKind.CONTACT), app.requestOf(Intent(Intent.ACTION_PICK, Contacts.CONTENT_URI)))
        assertEquals(Request.Pick(PickKind.PHONE), app.requestOf(Intent(Intent.ACTION_PICK, Phone.CONTENT_URI)))
        assertEquals(Request.Pick(PickKind.PHONE), app.requestOf(Intent(Intent.ACTION_PICK).setType(Phone.CONTENT_TYPE)))
        assertNull(app.requestOf(Intent(Intent.ACTION_PICK).setType("image/*")))
    }

    @Test
    fun theResultLeadsToThePickedNumber() {
        val contact = create()
        val second = contact.phones.first { it.values[1] == "0421 2" }

        assertEquals(listOf("0421 2"), texts(runBlocking { app.pickResult(contact, second) }!!.data!!, Phone.NUMBER))
        assertEquals(listOf("ZZ Test Auswahl"), texts(runBlocking { app.pickResult(contact, null) }!!.data!!, Contacts.DISPLAY_NAME))
    }

    @Test
    fun theResultOnlyAllowsReading() {
        val contact = create()

        listOf(contact.phones.first(), null).forEach { row ->
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, runBlocking { app.pickResult(contact, row) }!!.flags)
        }
    }

    @Test
    fun whoeverIsGoneIsNotGivenOut() {
        val contact = create()
        TestContacts.deleteAll()

        assertNull(runBlocking { app.pickResult(contact, contact.phones.first()) })
        assertNull(runBlocking { app.pickResult(contact, null) })
    }

    @Test
    fun theOtherAppGetsWhatWasTapped() {
        TestContacts.createRaw("ZZ Test Antwort", DataRow(0, MimeTypes.PHONE, mapOf(1 to "0421 93", 2 to "2")))
        // Any activity can ask; ours is one that is there.
        val asking = instrumentation.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val answer = LinkedBlockingQueue<ActivityResult>()
        try {
            instrumentation.runOnMainSync {
                asking.activityResultRegistry.register("test", ActivityResultContracts.StartActivityForResult()) { answer.add(it) }
                    .launch(Intent(Intent.ACTION_PICK, Phone.CONTENT_URI).setClass(app, RequestActivity::class.java))
            }
            Screen.find(app.getString(R.string.choose_number))
            // Of all contacts on this phone only the one of this test may be tapped.
            Screen.type("ZZ Test Antwort")
            Screen.tap("ZZ Test Antwort")
            val result = answer.poll(10, TimeUnit.SECONDS)!!

            assertEquals(Activity.RESULT_OK, result.resultCode)
            assertEquals(listOf("0421 93"), texts(result.data!!.data!!, Phone.NUMBER))
        } finally {
            instrumentation.runOnMainSync { asking.finish() }
        }
    }

    @Test
    fun whatIsNotAnsweredClosesAtOnce() {
        val monitor = instrumentation.addMonitor(RequestActivity::class.java.name, null, false)
        app.startActivity(Intent().setClass(app, RequestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val activity: Activity? = instrumentation.waitForMonitorWithTimeout(monitor, 5_000)
        instrumentation.waitForIdleSync()

        assertTrue(activity!!.isFinishing)
    }
}
