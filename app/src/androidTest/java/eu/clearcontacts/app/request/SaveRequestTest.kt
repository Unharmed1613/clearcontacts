package eu.clearcontacts.app.request

import android.app.ActivityManager
import android.content.Intent
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Intents.Insert
import android.provider.ContactsContract.RawContacts
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.Screen
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.contactsAccess
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.Prefill
import eu.clearcontacts.app.ui.edit.SaveOutcome
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** Asks to save something as another app would. Works on "ZZ Test" contacts in the Device account only. */
@RunWith(AndroidJUnit4::class)
class SaveRequestTest {
    @get:Rule
    val access: TestRule = contactsAccess()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as ClearContactsApp
    private val phone = Prefill(listOf(DataRow(0, MimeTypes.PHONE, mapOf(1 to "0421 1", 2 to "2"))))

    @Before
    fun clean() = TestContacts.deleteAll()

    @After
    fun tearDown() = TestContacts.deleteAll()

    private fun request(action: String, fill: Intent.() -> Unit) = app.requestOf(Intent(action).apply(fill).putExtra(Insert.PHONE, "0421 1"))

    @Test
    fun insertIsARequestToCreate() {
        listOf<Intent.() -> Unit>(
            { type = Contacts.CONTENT_TYPE },
            { type = RawContacts.CONTENT_TYPE },
            { data = Contacts.CONTENT_URI },
            { data = RawContacts.CONTENT_URI },
        ).forEach { assertEquals(Request.Create(phone), request(Intent.ACTION_INSERT, it)) }
        assertNull(request(Intent.ACTION_INSERT) { type = "vnd.android.cursor.dir/event" })
    }

    @Test
    fun insertOrEditAsksWhichContact() {
        assertEquals(Request.AddTo(phone), request(Intent.ACTION_INSERT_OR_EDIT) { type = Contacts.CONTENT_ITEM_TYPE })
        assertEquals(Request.AddTo(phone), request(Intent.ACTION_INSERT_OR_EDIT) { type = RawContacts.CONTENT_ITEM_TYPE })
    }

    @Test
    fun theSavedContactIsNamedButNotOpened() {
        val rawId = TestContacts.createRaw("ZZ Test Gespeichert")
        val result = runBlocking { app.savedResult(rawId) }!!

        assertEquals(0, result.flags)
        val name = app.contentResolver.query(result.data!!, arrayOf(Contacts.DISPLAY_NAME), null, null, null)!!.use {
            it.moveToFirst()
            it.getString(0)
        }
        assertEquals("ZZ Test Gespeichert", name)
    }

    @Test
    fun aPreviousVersionThatIsNotKeptIsTold() {
        assertEquals(R.string.saved, savedText(SaveOutcome.Created(contact = null, rawId = 1)))
        assertEquals(R.string.saved_in_history, savedText(SaveOutcome.Changed(undo = null)))
        assertEquals(R.string.saved_not_kept, savedText(SaveOutcome.Changed(undo = null, isKept = false)))
        assertNull(savedText(SaveOutcome.Unchanged))
    }

    private fun start(action: String, type: String) = instrumentation.startActivitySync(
        Intent(action).setClass(app, RequestActivity::class.java).setType(type).putExtra(Insert.NAME, "ZZ Test Neu").putExtra(Insert.PHONE, "0421 77")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )

    @Test
    fun nothingIsWrittenWithoutSaving() {
        val activity = start(Intent.ACTION_INSERT, Contacts.CONTENT_TYPE)
        Screen.find("0421 77")
        instrumentation.runOnMainSync { activity.finish() }

        assertEquals(0, TestContacts.count())
    }

    private fun insert(number: String) = Intent(Intent.ACTION_INSERT).setClass(app, RequestActivity::class.java).setType(Contacts.CONTENT_TYPE)
        .putExtra(Insert.PHONE, number).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    @Test
    fun aSecondRequestIsNotAnsweredWithTheFormOfTheFirst() {
        try {
            app.startActivity(insert("0421 81"))
            Screen.find("0421 81")
            app.startActivity(insert("0421 82"))
            Screen.find("0421 82")
        } finally {
            val tasks = app.getSystemService(ActivityManager::class.java).appTasks
            tasks.filter { it.taskInfo?.baseActivity?.className == RequestActivity::class.java.name }.forEach { it.finishAndRemoveTask() }
        }
    }

    @Test
    fun addingOffersANewContactToo() {
        val activity = start(Intent.ACTION_INSERT_OR_EDIT, Contacts.CONTENT_ITEM_TYPE)
        Screen.find(app.getString(R.string.add_to_contact))
        Screen.find(app.getString(R.string.add_contact))
        instrumentation.runOnMainSync { activity.finish() }
    }
}
