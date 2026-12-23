package eu.clearcontacts.app.ui

import android.Manifest
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.contact
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.data.ContactRead
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.ui.edit.EditUndo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Deleting against Android's real contacts. Works on "ZZ Test" contacts in the Device account only. */
@RunWith(AndroidJUnit4::class)
class UndoHostTest {
    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as ClearContactsApp
    private val store = ViewModelStore()
    private lateinit var host: UndoHost

    @Before
    fun prepare() {
        TestContacts.deleteAll()
        onMain { host = UndoHost(app).also { store.put("host", it) } }
    }

    @After
    fun tearDown() {
        app.pendingDelete.undo()
        onMain { store.clear() }
        TestContacts.deleteAll()
    }

    @Test
    fun undoShowsTheUntouchedContactAgain() {
        val contact = create("ZZ Test Zurück")

        delete(contact)
        waitUntil("hidden") { shown(contact.id) == null }
        onMain { host.snackbar.currentSnackbarData!!.performAction() }

        waitForMessage(R.string.contact_kept)
        waitUntil("shown again") { shown(contact.id) == contact }
        app.pendingDelete.commitNow()
        assertEquals(contact, runBlocking { app.reader.load(contact.id).contact }?.withoutBlobs())
    }

    @Test
    fun leavingTheAppDeletesAndTheContactNeverComesBack() {
        val contact = create("ZZ Test Weg")
        delete(contact)
        waitUntil("hidden") { shown(contact.id) == null }

        val seen = mutableListOf<Boolean>()
        val scope = CoroutineScope(Job() + Dispatchers.Default)
        scope.launch { ready().collect { contacts -> seen += contacts.any { it.id == contact.id } } }
        app.pendingDelete.commitNow()

        waitUntil("deleted") { runBlocking { app.reader.load(contact.id) } == ContactRead.Gone }
        waitUntil("no longer hidden") { app.pendingDelete.hidden.value.isEmpty() }
        waitUntil("no message") { message() == null }
        // Any reload that Android's own notice about the change sets off.
        runBlocking { delay(1_000) }
        scope.cancel()
        assertTrue("the list was watched", seen.isNotEmpty())
        assertEquals(emptyList<Boolean>(), seen.filter { it })
    }

    @Test
    fun aPartThatStaysIsStillShown() {
        val first = create("ZZ Test Teil A")
        val second = create("ZZ Test Teil B")
        TestContacts.link(first.id, second.id)
        val gone = first.raws.single().id
        val stays = second.raws.single().id
        runBlocking { app.reader.reload() }
        assertEquals(setOf(gone, stays), shownWith(stays)!!.raws.map { it.id }.toSet())

        delete(listOf(gone))

        waitUntil("hidden") { shownWith(gone) == null }
        assertEquals(listOf(stays), shownWith(stays)!!.raws.map { it.id })
        assertEquals("ZZ Test Teil B", shownWith(stays)!!.displayName)
        app.pendingDelete.commitNow()
        waitUntil("deleted") { app.pendingDelete.hidden.value.isEmpty() }
        assertEquals(listOf(stays), shownWith(stays)!!.raws.map { it.id })
    }

    @Test
    fun aRefusedDeletionIsToldBeforeWhatComesNext() {
        val contact = create("ZZ Test Belegt")

        runBlocking {
            app.pendingDelete.protect(setOf(ownPart(contact))) {
                onMain {
                    host.delete(listOf(ownPart(contact)))
                    host.tell(R.string.merged, isLong = true)
                }
            }
        }

        waitForMessage(R.string.delete_merging)
        onMain { host.snackbar.currentSnackbarData!!.dismiss() }
        waitForMessage(R.string.merged)
        assertNotNull(shown(contact.id))
    }

    @Test
    fun aFailedDeletionIsToldAndTheContactIsBack() {
        val contact = create("ZZ Test Bleibt")
        // Refused for being too many before anything is written; besides, nobody has the other ids.
        delete(listOf(ownPart(contact)) + (1L..500L).map { Long.MAX_VALUE - it })
        waitUntil("hidden") { shown(contact.id) == null }

        app.pendingDelete.commitNow()

        waitUntil("shown again") { shown(contact.id) == contact }
        assertNotNull(runBlocking { app.reader.load(contact.id).contact })
        runBlocking { delay(500) }
        assertNull("nobody would see it while the app is away", message())

        val visible = CoroutineScope(Job() + Dispatchers.Main)
        visible.launch { host.whileVisible() }
        waitForMessage(R.string.delete_failed)
        visible.cancel()
    }

    @Test
    fun aFailureDoesNotPushAwayTheUndoOfAnotherDeletion() {
        val failing = create("ZZ Test Bleibt")
        val other = create("ZZ Test Andere")
        val visible = CoroutineScope(Job() + Dispatchers.Main)
        visible.launch { host.whileVisible() }
        // Refused for being too many before anything is written; besides, nobody has the other ids.
        delete(listOf(ownPart(failing)) + (1L..500L).map { Long.MAX_VALUE - it })

        delete(other)
        waitUntil("the first one is back") { shown(failing.id) == failing }
        runBlocking { delay(500) }
        assertEquals(app.getString(R.string.deleting), message())

        onMain { host.snackbar.currentSnackbarData!!.performAction() }
        waitForMessage(R.string.delete_failed)
        waitUntil("the second one is back") { shown(other.id) == other }
        visible.cancel()
    }

    @Test
    fun anEditSavedMeanwhileWaitsForTheUndoOfADeletion() {
        val edited = create("ZZ Test Bearbeitet")
        val doomed = create("ZZ Test Andere")
        delete(doomed)
        val undo = changeNumber(edited)

        onMain { host.offer(R.string.saved) { undo.run(app.writer) } }
        runBlocking { delay(500) }
        assertEquals(app.getString(R.string.deleting), message())
        onMain { host.snackbar.currentSnackbarData!!.performAction() }
        waitUntil("the deleted one is back") { shown(doomed.id) == doomed }
        assertEquals("only the deletion is taken back", "0421 2", numberOf(edited))

        waitForMessage(R.string.saved)
        onMain { host.snackbar.currentSnackbarData!!.performAction() }
        waitForMessage(R.string.undone)
        assertEquals("0421 1", numberOf(edited))
    }

    @Test
    fun ofSeveralWaitingMessagesTheLatestComesAfterAFailure() {
        val failing = create("ZZ Test Bleibt")
        val other = create("ZZ Test Andere")
        val visible = CoroutineScope(Job() + Dispatchers.Main)
        visible.launch { host.whileVisible() }
        delete(listOf(ownPart(failing)) + (1L..500L).map { Long.MAX_VALUE - it })
        delete(other)
        onMain {
            host.offer(R.string.saved) { R.string.undone }
            host.tell(R.string.copied)
        }
        waitUntil("the first one is back") { shown(failing.id) == failing }
        runBlocking { delay(500) }
        assertEquals(app.getString(R.string.deleting), message())

        app.pendingDelete.undo()
        waitForMessage(R.string.delete_failed)
        // Stays until the user has seen it.
        runBlocking { delay(1_000) }
        assertEquals(app.getString(R.string.delete_failed), message())
        onMain { host.snackbar.currentSnackbarData!!.dismiss() }
        waitForMessage(R.string.copied)
        visible.cancel()
    }

    @Test
    fun whatHasEndedIsToldOneAfterTheOtherAndAfterADeletion() {
        val contact = create("ZZ Test Andere")
        val told = mutableListOf<Int>()
        onMain {
            host.tellInTurn(R.string.import_over, about = "import") { told += R.string.import_over }
            host.tellInTurn(R.string.export_over, about = "export") { told += R.string.export_over }
        }
        runBlocking { delay(500) }
        assertNull("nobody would see it while the app is away", message())
        var visible = CoroutineScope(Job() + Dispatchers.Main)
        visible.launch { host.whileVisible() }
        waitForMessage(R.string.import_over)

        // Left while it is there, and away for longer than it would have been shown.
        visible.cancel()
        waitUntil("no message") { message() == null }
        runBlocking { delay(5_000) }
        assertEquals("not seen to its end", emptyList<Int>(), told)
        visible = CoroutineScope(Job() + Dispatchers.Main)
        visible.launch { host.whileVisible() }
        waitForMessage(R.string.import_over)
        delete(contact)
        assertEquals("pushed aside, so not told yet", emptyList<Int>(), told)

        onMain { host.snackbar.currentSnackbarData!!.performAction() }
        for (message in listOf(R.string.contact_kept, R.string.import_over, R.string.export_over)) {
            waitForMessage(message)
            onMain { host.snackbar.currentSnackbarData!!.dismiss() }
        }
        waitUntil("no message") { message() == null }
        assertEquals(listOf(R.string.import_over, R.string.export_over), told)
        assertNotNull(shown(contact.id))
        visible.cancel()
    }

    /** An edit as the form makes it. */
    private fun changeNumber(contact: Contact): EditUndo = runBlocking {
        val before = app.reader.load(contact.id).contact!!.raws.single()
        val phone = before.rows.single { it.mimeType == MimeTypes.PHONE }
        app.writer.update(before, listOf(RowChange.Update(phone.copy(values = phone.values + (1 to "0421 2")))))
        EditUndo(before, app.reader.load(contact.id).contact!!.raws.single())
    }

    private fun numberOf(contact: Contact): String? = runBlocking { app.reader.load(contact.id).contact }!!.phones.single().values[1]

    @Test
    fun theUndoOfAnEditStillRunsOnTap() {
        var ran = 0
        onMain {
            host.offer(R.string.saved) {
                ran++
                R.string.undone
            }
        }
        waitForMessage(R.string.saved)

        onMain { host.snackbar.currentSnackbarData!!.performAction() }

        waitForMessage(R.string.undone)
        assertEquals(1, ran)
        onMain { host.snackbar.currentSnackbarData!!.dismiss() }
        waitUntil("no message") { message() == null }
    }

    /** Deletes [contact], which has to consist of nothing but the one part that this test has created. */
    private fun delete(contact: Contact) = delete(listOf(ownPart(contact)))

    private fun ownPart(contact: Contact): Long {
        val now = runBlocking { app.reader.load(contact.id).contact }!!.raws.map { it.id }
        assertEquals("linked with somebody else", 1, now.size)
        assertTrue("not created by the test", TestContacts.isOwn(now.single()))
        assertEquals(contact.raws.map { it.id }, now)
        return now.single()
    }

    private fun delete(rawIds: List<Long>) {
        onMain { host.delete(rawIds) }
        waitForMessage(R.string.deleting)
        assertNull("nothing is deleted yet", rawIds.firstOrNull { it < 1_000_000_000 && runBlocking { app.reader.loadByRaw(it) } == ContactRead.Gone })
    }

    private fun create(name: String): Contact {
        val id = TestContacts.create(name, DataRow(0, MimeTypes.PHONE, mapOf(1 to "0421 1", 2 to "2")))
        runBlocking { app.reader.reload() }
        return shown(id)!!
    }

    private fun ready() = app.contacts.filterIsInstance<ContactsState.Ready>().map { it.contacts }
    private fun shown(contactId: Long): Contact? = runBlocking { ready().first() }.firstOrNull { it.id == contactId }
    private fun shownWith(rawId: Long): Contact? = runBlocking { ready().first() }.firstOrNull { contact -> contact.raws.any { it.id == rawId } }
    private fun Contact.withoutBlobs() = copy(raws = raws.map { raw -> raw.copy(rows = raw.rows.map { it.copy(blob = null) }) })

    private fun message(): String? = host.snackbar.currentSnackbarData?.visuals?.message
    private fun waitForMessage(id: Int) = waitUntil(app.getString(id)) { message() == app.getString(id) }

    private fun waitUntil(what: String, condition: () -> Boolean) = runBlocking {
        try {
            withTimeout(5_000) { while (!condition()) delay(20) }
        } catch (e: Exception) {
            throw AssertionError("Not reached: $what", e)
        }
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)
}
