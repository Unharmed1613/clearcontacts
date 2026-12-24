package eu.clearcontacts.app.ui.edit

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.contact
import eu.clearcontacts.app.contactsAccess
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.Prefill
import eu.clearcontacts.app.core.PrefillNote
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.data.CardFiles
import eu.clearcontacts.app.data.CardStore
import eu.clearcontacts.app.data.WriteResult
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** The form with what another app hands over. Works on "ZZ Test" contacts in the Device account only, and never changes the default Account. */
@RunWith(AndroidJUnit4::class)
class EditPrefillTest {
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

    private fun phone(number: String) = DataRow(0, MimeTypes.PHONE, mapOf(1 to number, 2 to "2"))
    private fun create(): Long = TestContacts.createRaw("ZZ Test Ergänzen", phone("0421 1")).also { created += it }
    private fun raw(rawId: Long): RawContact = runBlocking { app.reader.loadByRaw(rawId).contact!!.raws.single { it.id == rawId } }
    private fun numbers(rawId: Long) = raw(rawId).rows.filter { it.mimeType == MimeTypes.PHONE }.map { it.values[1] }.toSet()

    private fun open(rawId: Long?, vararg rows: DataRow): EditViewModel =
        main { EditViewModel(app, rawId, prefill = Prefill(rows.toList())) }.also { form -> waitFor { form.state.form != null } }

    @Test
    fun aNewContactIsFilledInAndNothingIsWrittenYet() {
        val form = open(null, DataRow(0, MimeTypes.NAME, mapOf(1 to "ZZ Test Neu")), phone("0421 1"))

        assertEquals("ZZ Test" to "Neu", main { form.state.form!!.firstName to form.state.form!!.lastName })
        assertEquals(listOf("0421 1"), main { form.state.form!!.phones.map { it.value } })
        assertEquals(0, TestContacts.count())
    }

    @Test
    fun withoutAccessNoAccountIsAskedForYet() {
        var hasAccess = false
        val form = main { EditViewModel(app, null, prefill = Prefill(listOf(phone("0421 1"))), seesAccounts = { hasAccess }) }.also { waitFor { it.state.form != null } }
        assertNull("nobody knows yet what there is", main { form.state.account })
        assertEquals(emptyList<Any>(), main { form.state.accounts })
        assertFalse(main { form.state.pickingAccount })

        hasAccess = true
        main { form.pickAccount() }
        waitFor { form.state.pickingAccount }
        assertTrue(main { form.state.accounts.isNotEmpty() })
        assertEquals("the input stays", listOf("0421 1"), main { form.state.form!!.phones.map { it.value } })
    }

    @Test
    fun leavingAnUntouchedFormAsksNothing() {
        assertEquals(Leaving.GO, open(null, phone("0421 1")).let { main { it.leaving() } })
        assertEquals(Leaving.GO, open(create(), phone("0421 2")).let { main { it.leaving() } })
    }

    @Test
    fun leavingAfterTypingAsks() {
        val form = open(null, phone("0421 1"))
        main { form.update { it.copy(firstName = "ZZ Test") } }

        assertEquals(Leaving.ASK, main { form.leaving() })
    }

    @Test
    fun aNumberIsAddedToAnExistingContact() {
        val rawId = create()
        val form = open(rawId, phone("0421 2"))
        main { form.save() }
        waitFor { form.state.outcome != null }

        assertTrue(form.state.outcome is SaveOutcome.Changed)
        assertEquals(setOf<String?>("0421 1", "0421 2"), numbers(rawId))
        assertEquals("the state before is in the history", 1, store.list().count { it.key == rawId })
    }

    @Test
    fun reloadingAfterAConflictKeepsWhatWasHandedOver() {
        val rawId = create()
        val form = open(rawId, phone("0421 2"))
        val now = raw(rawId)
        val row = now.rows.single { it.mimeType == MimeTypes.PHONE }
        assertTrue(runBlocking { app.writer.update(now, listOf(RowChange.Update(row.copy(values = row.values + (1 to "0421 9"))))) } is WriteResult.Done)

        main { form.save() }
        waitFor { form.state.conflict }
        main { form.reload() }
        waitFor { !form.state.saving }

        assertEquals(listOf("0421 9", "0421 2"), main { form.state.form!!.phones.map { it.value } })
    }

    @Test
    fun savingWhatIsKnownAlreadyWritesNothing() {
        val rawId = create()
        val form = open(rawId, phone("0421-1"))
        assertEquals(PrefillNote.KNOWN, main { form.state.prefillNote })
        main { form.save() }
        waitFor { form.state.outcome != null }

        assertEquals(SaveOutcome.Unchanged, form.state.outcome)
    }
}
