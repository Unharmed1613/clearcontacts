package eu.clearcontacts.app.ui.edit

import android.Manifest
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.DefaultAccountRule
import eu.clearcontacts.app.FragileContacts
import eu.clearcontacts.app.FragileContacts.Failure
import eu.clearcontacts.app.R
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.contact
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.AddressParts
import eu.clearcontacts.app.core.CustomField
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.EditForm
import eu.clearcontacts.app.core.FormRow
import eu.clearcontacts.app.core.FoundAddress
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.data.AddressLookup
import eu.clearcontacts.app.data.WriteResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val UNKNOWN = "vnd.android.cursor.item/vnd.eu.clearcontacts.test"

/** The form against Android's real contacts. Works on "ZZ Test" contacts in the Device account only. */
@RunWith(AndroidJUnit4::class)
class EditViewModelTest {
    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    @get:Rule
    val defaultAccount = DefaultAccountRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as ClearContactsApp
    private val device = AccountRef(null, null)
    private var chosenBefore: AccountRef? = null

    @Before
    fun prepare() {
        TestContacts.deleteAll()
        chosenBefore = runBlocking { app.settings.newContactAccount.first() }
    }

    @After
    fun tearDown() {
        scope.cancel()
        TestContacts.deleteAll()
        runBlocking { app.settings.setNewContactAccount(chosenBefore) }
    }

    // --- Looking for addresses ---

    @Test
    fun nothingIsAskedOnlineBeforeTheUserAgreesAndTaps() {
        val asked = mutableListOf<String>()
        val lookup = object : AddressLookup {
            override val isAvailable = true
            override suspend fun find(query: String): List<FoundAddress> = listOf(FoundAddress("Testweg", "1", "28195", "Bremen", text = "Testweg 1")).also { asked += query }
        }
        val before = runBlocking { app.settings.addressSearch.first() }
        try {
            runBlocking { app.settings.setAddressSearch(false) }
            val form = main { EditViewModel(app, rawId = null, addressLookup = lookup) }
            waitFor { form.state.form != null }
            val parts = AddressParts("testweg 1")
            main {
                form.addressSearch.typed(1)
                form.addressSearch.search(1, parts)
            }
            assertEquals(emptyList<String>(), asked)

            main { form.addressSearch.answer(true) }
            waitFor { runBlocking { app.settings.addressSearch.first() } == true }
            assertEquals(emptyList<String>(), asked)

            main { form.addressSearch.search(1, parts) }
            waitFor { form.addressSearch.help(1, parts) is AddressHelp.Found }
            assertEquals(listOf("testweg 1"), asked)
        } finally {
            runBlocking {
                if (before != null) app.settings.setAddressSearch(before) else app.settings.phone.edit { it.remove(booleanPreferencesKey("address_search")) }
            }
        }
    }

    // --- Reading fails ---

    private val contacts = FragileContacts()
    private val scope = CoroutineScope(Job())

    private fun fragileForm(rawId: Long?): EditViewModel = contacts.reader(scope).let { main { EditViewModel(app, rawId, it) } }

    @Test
    fun aContactThatCannotBeReadIsNotCalledDeleted() {
        val rawId = create("ZZ Test Störung").id
        contacts.failure = Failure.THROWS

        val form = fragileForm(rawId)

        waitFor { form.state.unreadable || form.state.missing }
        assertFalse(form.state.missing)
    }

    @Test
    fun savedWithoutUndoIfReadingBackFails() {
        val rawId = create("ZZ Test Störung").id
        val form = fragileForm(rawId)
        waitFor { form.state.form != null }
        form.edit { it.copy(note = "neu") }
        contacts.failure = Failure.CUT_OFF

        assertEquals(SaveOutcome.Changed(null), form.saved())
        assertEquals("neu", raw(rawId).only(MimeTypes.NOTE).values[1])
    }

    @Test
    fun createdEvenIfReadingBackFails() {
        runBlocking { app.settings.setNewContactAccount(device) }
        val form = fragileForm(null)
        waitFor { form.state.form != null }
        form.edit { it.copy(firstName = "ZZ Test Störung") }
        contacts.failure = Failure.THROWS

        assertNull((form.saved() as SaveOutcome.Created).contact)
        assertEquals(1, TestContacts.count())
    }

    @Test
    fun aConflictThatCannotBeReadKeepsTheInput() {
        val rawId = create("ZZ Test Störung", note("alt")).id
        val form = fragileForm(rawId)
        waitFor { form.state.form != null }
        form.edit { it.copy(note = "meins") }
        changeElsewhere(rawId) { RowChange.Update(it.only(MimeTypes.NOTE).copy(values = mapOf(1 to "anders"))) }

        contacts.failure = Failure.THROWS
        main { form.save() }
        waitFor { form.state.problem != null }
        assertEquals(SaveProblem.UNREADABLE, form.state.problem)
        assertFalse(form.state.saving)

        contacts.failure = Failure.NONE
        main { form.save() }
        waitFor { form.state.conflict }
        contacts.failure = Failure.CUT_OFF
        main { form.reload() }
        waitFor { form.state.problem != null }
        assertEquals(SaveProblem.UNREADABLE, form.state.problem)
        assertEquals("meins", form.state.form!!.note)
        assertEquals("anders", raw(rawId).only(MimeTypes.NOTE).values[1])
    }

    // --- Editing and undo ---

    @Test
    fun anEditCanBeTakenBackCompletely() {
        val before = create(
            "ZZ Test Dr. Anna Maria Muster",
            DataRow(0, MimeTypes.PHONE, mapOf(1 to "0421 1", 2 to "2"), isPrimary = true),
            DataRow(0, MimeTypes.PHONE, mapOf(1 to "0421 2", 2 to "0", 3 to "Werkstatt")),
            DataRow(0, MimeTypes.ADDRESS, mapOf(1 to "Hauptstr. 1\n28195 Bremen", 4 to "Hauptstr. 1", 7 to "Bremen", 9 to "28195", 2 to "1")),
            DataRow(0, MimeTypes.ORGANIZATION, mapOf(1 to "Messe", 5 to "Einkauf")),
            DataRow(0, MimeTypes.EVENT, mapOf(1 to "im Mai", 2 to "3")),
            DataRow(0, MimeTypes.NOTE, mapOf(1 to "Hallo\r\n[clearcontacts]\r\nNr:1")),
            DataRow(0, UNKNOWN, mapOf(1 to "x", 14 to "y"), blob = byteArrayOf(1)),
        )
        val form = open(before.id)

        form.edit {
            it.copy(
                middleName = "", lastName = "Neu", company = "Neue Messe", birthday = "--05-03", note = "Neu",
                phones = it.phones.drop(1) + FormRow(-1, "0421 3", 1, ""),
                addresses = it.addresses.map { row -> row.copy(parts = AddressParts("Am Markt 2", city = "Bremen")) },
            )
        }
        val undo = (form.saved() as SaveOutcome.Changed).undo

        val after = raw(before.id)
        assertTrue("the full name follows its parts", after.only(MimeTypes.NAME).values[1]!!.endsWith("Neu"))
        assertEquals("Am Markt 2\nBremen", after.only(MimeTypes.ADDRESS).values[1])
        assertFalse("no part of the old address is left", after.only(MimeTypes.ADDRESS).values.values.any { "Hauptstr" in it || "28195" in it })
        assertEquals("Einkauf", after.only(MimeTypes.ORGANIZATION).values[5])
        assertEquals("--05-03", after.only(MimeTypes.EVENT).values[1])
        assertEquals("Neu\n\n[clearcontacts]\nNr: 1", after.only(MimeTypes.NOTE).values[1])
        assertEquals(before.only(UNKNOWN), after.only(UNKNOWN))

        assertEquals(R.string.undone, runBlocking { undo!!.run(app.writer) })

        assertEquals(before.content(), raw(before.id).content())
    }

    /** Every part but the neighbourhood, whose place in the formatted text differs between countries. */
    private val fullAddress = mapOf(
        2 to "1", 4 to "Hauptstr. 1", 5 to "Postfach 12", 7 to "Bremen", 8 to "Land Bremen", 9 to "28195", 10 to "Deutschland",
    )

    @Test
    fun aNewHouseNumberLeavesTheRestOfTheAddress() {
        val before = create("ZZ Test Adresse", DataRow(0, MimeTypes.ADDRESS, fullAddress))
        val old = before.only(MimeTypes.ADDRESS)
        assertTrue("Android composes the text", listOf("Hauptstr. 1", "Postfach 12", "28195", "Bremen").all { it in old.values[1]!! })
        val form = open(before.id)

        form.edit { it.copy(addresses = it.addresses.map { row -> row.copy(parts = row.parts!!.copy(street = "Hauptstr. 27")) }) }
        val undo = (form.saved() as SaveOutcome.Changed).undo!!

        val new = raw(before.id).only(MimeTypes.ADDRESS)
        assertEquals(fullAddress + (4 to "Hauptstr. 27"), new.values - 1)
        assertEquals(old.values[1]!!.replace("Hauptstr. 1", "Hauptstr. 27"), new.values[1])

        assertEquals(R.string.undone, runBlocking { undo.run(app.writer) })
        assertEquals(before.content(), raw(before.id).content())
    }

    @Test
    fun aNewAddressIsComposedOfItsParts() {
        val before = create("ZZ Test Adresse")
        val form = open(before.id)

        form.edit { it.copy(addresses = listOf(FormRow(-1, "", 1, "", AddressParts("Am Markt 2", "28195", "Bremen")))) }
        form.saved()

        val new = raw(before.id).only(MimeTypes.ADDRESS)
        assertEquals(mapOf(2 to "1", 4 to "Am Markt 2", 7 to "Bremen", 9 to "28195"), new.values - 1)
        assertTrue(listOf("Am Markt 2", "28195", "Bremen").all { it in new.values[1]!! })
    }

    @Test
    fun aDeletedDefaultNumberIsTheDefaultAgainAfterUndo() {
        val rawId = create("ZZ Test Standard", phone("0421 1"), phone("0421 2")).id
        TestContacts.makeDefault(raw(rawId).rows.first { it.values[1] == "0421 1" }.id)
        val before = raw(rawId)
        val form = open(rawId)
        form.edit { it.copy(phones = it.phones.filter { row -> row.value != "0421 1" }) }
        val undo = (form.saved() as SaveOutcome.Changed).undo!!
        assertEquals(emptyList<String>(), TestContacts.defaults(rawId, MimeTypes.PHONE))

        assertEquals(R.string.undone, runBlocking { undo.run(app.writer) })

        assertEquals(listOf("0421 1"), TestContacts.defaults(rawId, MimeTypes.PHONE))
        assertEquals(before.content(), raw(rawId).content())
    }

    @Test
    fun undoAfterAnotherChangeWritesNothing() {
        val before = create("ZZ Test Undo")
        val form = open(before.id)
        form.edit { it.copy(company = "Messe") }
        val undo = (form.saved() as SaveOutcome.Changed).undo!!
        changeElsewhere(before.id) { RowChange.Insert(phone("0421 9")) }
        val now = raw(before.id)

        assertEquals(R.string.undo_conflict, runBlocking { undo.run(app.writer) })

        assertEquals(now, raw(before.id))
    }

    @Test
    fun savingWithoutAChangeWritesNothing() {
        val before = create("ZZ Test Gleich", note("Hallo\r\n[clearcontacts]\r\nNr:1"))
        val form = open(before.id)
        assertFalse(form.state.isTouched)
        form.edit { it.copy(fields = it.fields + CustomField("", "")) }
        assertEquals(Leaving.GO, main { form.leaving() })

        assertEquals(SaveOutcome.Unchanged, form.saved())

        assertEquals(before, raw(before.id))
    }

    // --- Conflicts ---

    @Test
    fun reloadAfterAConflictShowsTheOtherChange() {
        val form = conflict()

        main { form.reload() }
        waitFor { !form.state.saving }

        assertEquals("Anderswo", form.state.form!!.company)
        assertEquals(listOf("0421 1"), form.state.form!!.phones.map { it.value })
        assertFalse(form.state.isTouched)
    }

    @Test
    fun goingOnAfterAConflictKeepsTheInputAndTheOtherChange() {
        val form = conflict()

        main { form.keepEditing() }
        waitFor { !form.state.saving }

        assertEquals("Hier", form.state.form!!.company)
        assertEquals(listOf("Anderswo"), form.state.overlaps.map { it.theirs })
        assertEquals("the screen shows it", 1, form.state.overlapCount)
        assertEquals("nothing is written before saving", "Anderswo", raw(rawId).only(MimeTypes.ORGANIZATION).values[1])
        assertTrue(form.saved() is SaveOutcome.Changed)
        val raw = raw(rawId)
        assertEquals("Hier", raw.only(MimeTypes.ORGANIZATION).values[1])
        assertEquals("0421 1", raw.only(MimeTypes.PHONE).values[1])
    }

    @Test
    fun aSecondChangeElsewhereIsShownAsWell() {
        val form = conflict()
        main { form.keepEditing() }
        waitFor { !form.state.saving }
        changeElsewhere(rawId) { RowChange.Update(it.only(MimeTypes.ORGANIZATION).copy(values = mapOf(1 to "Noch woanders"))) }

        main { form.save() }
        waitFor { form.state.conflict }
        main { form.keepEditing() }
        waitFor { !form.state.saving }

        assertEquals(listOf("Anderswo", "Noch woanders"), form.state.overlaps.map { it.theirs })
        assertEquals(2, form.state.overlapCount)
    }

    private var rawId = 0L

    /** A form whose saving met a change elsewhere: another company and a new number. */
    private fun conflict(): EditViewModel {
        rawId = create("ZZ Test Konflikt", DataRow(0, MimeTypes.ORGANIZATION, mapOf(1 to "Vorher"))).id
        val form = open(rawId)
        form.edit { it.copy(company = "Hier") }
        changeElsewhere(rawId) { RowChange.Update(it.only(MimeTypes.ORGANIZATION).copy(values = mapOf(1 to "Anderswo"))) }
        changeElsewhere(rawId) { RowChange.Insert(phone("0421 1")) }
        val now = raw(rawId)

        main { form.save() }
        waitFor { form.state.conflict }

        assertEquals("nothing is written", now, raw(rawId))
        assertEquals("Hier", form.state.form!!.company)
        assertFalse(form.state.saving)
        return form
    }

    @Test
    fun aChangeThatTheFormDoesNotShowIsNoConflict() {
        val before = create("ZZ Test Fremd", DataRow(0, UNKNOWN, mapOf(1 to "x")))
        val form = open(before.id)
        form.edit { it.copy(company = "Messe") }
        changeElsewhere(before.id) { RowChange.Update(it.only(UNKNOWN).copy(values = mapOf(1 to "y"))) }

        assertTrue(form.saved() is SaveOutcome.Changed)

        assertEquals("y", raw(before.id).only(UNKNOWN).values[1])
        assertEquals("Messe", raw(before.id).only(MimeTypes.ORGANIZATION).values[1])
    }

    @Test
    fun aContactDeletedMeanwhileKeepsTheForm() {
        val before = create("ZZ Test Weg")
        val form = open(before.id)
        form.edit { it.copy(company = "Messe") }
        runBlocking { app.writer.delete(listOf(before.id)) }

        main { form.save() }
        waitFor { form.state.problem != null }

        assertEquals(SaveProblem.GONE, form.state.problem)
        assertEquals("Messe", form.state.form!!.company)
        assertFalse(form.state.saving)
        assertTrue(open(before.id, loaded = false).state.missing)
    }

    // --- New contacts ---

    @Test
    fun aDoubleTapCreatesOneContactInTheChosenAccount() {
        val form = openNew()
        main { form.chooseAccount(device) }
        form.edit { it.copy(firstName = "ZZ Test", lastName = "Doppelt", phones = listOf(FormRow(-1, "0421 1", 2, ""))) }

        assertEquals(Leaving.ASK, main { form.leaving() })
        main {
            form.save()
            form.save()
            assertEquals("Back does nothing while it is being saved", Leaving.WAIT, form.leaving())
        }
        waitFor { form.state.outcome != null }
        // A third one, after it is done. Then time for whatever should not have been started.
        main { form.save() }
        Thread.sleep(500)

        val contact = (form.state.outcome as SaveOutcome.Created).contact!!
        assertEquals("ZZ Test Doppelt", contact.displayName)
        assertEquals(device, contact.raws.single().account)
        assertEquals(1, TestContacts.count())
        assertEquals(device, runBlocking { app.settings.newContactAccount.first() })
    }

    @Test
    fun anEmptyNewContactIsNotSaved() {
        val form = openNew()
        main { form.chooseAccount(device) }
        form.edit { it.copy(firstName = " ") }

        main { form.save() }

        assertEquals(SaveProblem.EMPTY, form.state.problem)
        assertFalse(form.state.saving)
        assertNull(form.state.outcome)
    }

    @Test
    fun anAccountThatIsGoneIsReportedAndTheInputStays() {
        val form = openNew()
        main { form.chooseAccount(AccountRef("zz-test", "eu.clearcontacts.none")) }
        form.edit { it.copy(firstName = "ZZ Test Konto") }

        main { form.save() }
        waitFor { form.state.problem != null }

        assertEquals(SaveProblem.REJECTED, form.state.problem)
        assertEquals("ZZ Test Konto", form.state.form!!.firstName)
        assertEquals(0, TestContacts.count())
    }

    @Test
    fun aDeviceLockedMeanwhileIsReportedAndTheInputStays() {
        val form = openNew()
        main { form.chooseAccount(device) }
        form.edit { it.copy(firstName = "ZZ Test Gesperrt") }
        defaultAccount.setCloud()

        main { form.save() }
        waitFor { form.state.problem != null }

        assertEquals(SaveProblem.DEVICE_LOCKED, form.state.problem)
        assertEquals("ZZ Test Gesperrt", form.state.form!!.firstName)
        assertFalse("the picker shows it as locked now", form.state.accounts.first { it.ref == device }.acceptsNew)
        assertEquals(0, TestContacts.count())

        val next = openNew()
        assertFalse("a new form starts with the default account instead", next.state.account == device)
        assertTrue("and says so", next.state.accountStandsIn)
        assertEquals("the choice stays", device, runBlocking { app.settings.newContactAccount.first() })
        main { next.chooseAccount(next.state.account!!) }
        assertFalse(next.state.accountStandsIn)
    }

    // --- Helpers ---

    // --- Problems ---

    @Test
    fun aProblemStaysUntilTheFormTheAccountOrTheNextAttemptChangesIt() {
        val form = openNew()
        main { form.chooseAccount(device) }
        fun refuse() {
            main { form.save() }
            assertEquals(SaveProblem.EMPTY, form.state.problem)
        }

        refuse()
        form.edit { it.copy() }
        assertEquals("nothing was changed", SaveProblem.EMPTY, form.state.problem)
        form.edit { it.copy(firstName = "ZZ Test") }
        assertNull(form.state.problem)

        form.edit { it.copy(firstName = "") }
        refuse()
        main { form.chooseAccount(device) }
        assertNull(form.state.problem)

        main { form.report(SaveProblem.NO_ACCESS) }
        form.edit { it.copy(firstName = "ZZ Test Neu") }
        main { form.report(SaveProblem.NO_ACCESS) }
        form.saved()
        assertNull(form.state.problem)
    }

    @Test
    fun aContactCannotBeEmptied() {
        val before = create("ZZ Test Leer", phone("0421 1"))
        val form = open(before.id)
        form.edit { EditForm() }

        main { form.save() }
        waitFor { form.state.problem != null }

        assertEquals(SaveProblem.EMPTIED, form.state.problem)
        assertFalse(form.state.saving)
        assertEquals(before, raw(before.id))
        form.edit { it.copy(company = "ZZ Test Firma") }
        assertTrue(form.saved() is SaveOutcome.Changed)
    }

    @Test
    fun aPartOfALinkedContactIsNotCalledTheContact() {
        val before = create("ZZ Test Teil", phone("0421 1"))
        val other = create("ZZ Test Anderer")
        assertTrue(runBlocking { app.writer.setLinked(listOf(before.id, other.id), linked = true) } is WriteResult.Done)
        val form = open(before.id)
        form.edit { EditForm() }

        main { form.save() }
        waitFor { form.state.problem != null }

        assertEquals(SaveProblem.EMPTIED_PART, form.state.problem)
        assertEquals(before.content(), raw(before.id).content())
    }

    private fun open(rawId: Long, loaded: Boolean = true): EditViewModel {
        val viewModel = main { EditViewModel(app, rawId) }
        waitFor { viewModel.state.form != null || viewModel.state.missing }
        assertEquals(loaded, viewModel.state.form != null)
        return viewModel
    }

    private fun openNew(): EditViewModel = main { EditViewModel(app, null) }.also { waitFor { it.state.form != null } }

    private fun EditViewModel.edit(change: (EditForm) -> EditForm) = main { update(change) }

    private fun EditViewModel.saved(): SaveOutcome {
        main { save() }
        waitFor { state.outcome != null }
        return state.outcome!!
    }

    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!main(condition)) {
            check(System.currentTimeMillis() < end) { "Timed out" }
            Thread.sleep(20)
        }
    }

    private fun phone(number: String) = DataRow(0, MimeTypes.PHONE, mapOf(1 to number, 2 to "2"))
    private fun note(text: String) = DataRow(0, MimeTypes.NOTE, mapOf(1 to text))

    private fun create(name: String, vararg rows: DataRow): RawContact =
        runBlocking { app.reader.load(TestContacts.create(name, *rows)).contact!!.raws.single() }

    private fun raw(rawId: Long): RawContact = runBlocking { app.reader.loadByRaw(rawId).contact!!.raws.single { it.id == rawId } }
    private fun RawContact.only(mimeType: String): DataRow = rows.single { it.mimeType == mimeType }

    /** Everything but the ids, which change for rows that were deleted and written again. */
    private fun RawContact.content() = rows.map { it.copy(id = 0) }.toSet()

    private fun changeElsewhere(rawId: Long, change: (RawContact) -> RowChange) {
        val raw = raw(rawId)
        assertNotNull(runBlocking { app.writer.update(raw, listOf(change(raw))) } as? WriteResult.Done)
    }
}
