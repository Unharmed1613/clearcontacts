package eu.clearcontacts.app.ui.history

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.contactsAccess
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.data.Cause
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.ui.edit.EditUndo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** Works on "ZZ Test" contacts in the Device account only, and never changes the default Account. */
@RunWith(AndroidJUnit4::class)
class HistoryViewModelTest {
    @get:Rule
    val access: TestRule = contactsAccess()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ClearContactsApp
    private val created = mutableListOf<Long>()

    @Before
    fun clean() = TestContacts.deleteAll()

    @After
    fun tearDown() {
        runBlocking { app.history.forget(created) }
        TestContacts.deleteAll()
    }

    private suspend fun raw(id: Long): RawContact = app.restoring.load(id)!!
    private fun RawContact.phone() = rows.single { it.mimeType == MimeTypes.PHONE }
    private suspend fun HistoryViewModel.awaits(what: (HistoryState) -> Boolean) = withTimeout(15_000) { state.first(what) }

    @Test
    fun puttingBackAndUndoLeaveTheContactAsItWas() = runBlocking {
        val id = TestContacts.createRaw("ZZ Test Stand", DataRow(0, MimeTypes.PHONE, mapOf(1 to "0421 1", 2 to "2"))).also { created += it }
        val before = raw(id)
        val change = RowChange.Update(before.phone().let { it.copy(values = it.values + (1 to "0421 2")) })
        assertTrue(app.history.keeping(Cause.EDIT, before) { app.writer.update(before, listOf(change)) } is WriteResult.Done)

        val screen = HistoryViewModel(app, id)
        screen.refresh()
        val version = screen.awaits { it.versions != null }.versions!!.single()
        screen.putBack(version)
        val done = screen.awaits { it.outcome != null }.outcome!!
        assertEquals("0421 1", raw(id).phone().values[1])

        assertEquals(R.string.undone, EditUndo(done.before!!, done.after!!).run(app.writer))
        assertEquals("0421 2", raw(id).phone().values[1])
    }
}
