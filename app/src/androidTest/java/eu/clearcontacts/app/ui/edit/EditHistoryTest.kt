package eu.clearcontacts.app.ui.edit

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.contactsAccess
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.data.CardFiles
import eu.clearcontacts.app.data.CardStore
import eu.clearcontacts.app.data.Cause
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** Saving in the form fills the history. Works on "ZZ Test" contacts in the Device account only, and never changes the default Account. */
@RunWith(AndroidJUnit4::class)
class EditHistoryTest {
    @get:Rule
    val access: TestRule = contactsAccess()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as ClearContactsApp

    /** Only to look into the folder of the app. */
    private val store = CardStore(File(app.filesDir, "history"), CardFiles(app.reader))
    private val created = mutableListOf<Long>()

    @Before
    fun clean() = TestContacts.deleteAll()

    @After
    fun tearDown() {
        runBlocking { app.history.forget(created) }
        TestContacts.deleteAll()
    }

    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!main(condition)) {
            check(System.currentTimeMillis() < end) { "It takes too long" }
            Thread.sleep(20)
        }
    }

    @Test
    fun savingKeepsThePreviousState() {
        val rawId = TestContacts.createRaw("ZZ Test Verlauf", DataRow(0, MimeTypes.PHONE, mapOf(1 to "0421 1", 2 to "2"))).also { created += it }
        val form = main { EditViewModel(app, rawId) }
        waitFor { form.state.form != null }

        main {
            form.update { it.copy(phones = it.phones.map { row -> if (row.value == "0421 1") row.copy(value = "0421 2") else row }) }
            form.save()
        }
        waitFor { form.state.outcome != null }

        assertEquals(true, (form.state.outcome as SaveOutcome.Changed).isKept)
        val kept = store.list().single { it.key == rawId }
        assertEquals(Cause.EDIT, kept.cause)
        val card = runBlocking { store.files.read(kept.file) }.cards.single().card
        assertEquals("0421 1", card.rows.single { it.mimeType == MimeTypes.PHONE }.values[1])
    }
}
