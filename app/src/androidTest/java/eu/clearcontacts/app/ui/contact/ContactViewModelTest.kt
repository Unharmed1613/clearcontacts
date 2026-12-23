package eu.clearcontacts.app.ui.contact

import android.Manifest
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.FragileContacts
import eu.clearcontacts.app.FragileContacts.Failure
import eu.clearcontacts.app.MainActivity
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.contact
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.ui.Route
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContactViewModelTest {
    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ClearContactsApp
    private val contacts = FragileContacts()
    private val scope = CoroutineScope(Job() + Dispatchers.Default)

    @Before
    fun clean() = TestContacts.deleteAll()

    @After
    fun tearDown() {
        scope.cancel()
        TestContacts.deleteAll()
    }

    /** A screen for [contact] that is being looked at. */
    private fun open(contact: Contact) = open(contact.namedAfter.id, SavedStateHandle())

    private fun open(rawId: Long, saved: SavedStateHandle) =
        ContactViewModel(app, rawId, saved, contacts.reader(scope)).also { scope.launch { it.state.collect {} } }

    private suspend fun ContactViewModel.await(matches: (ContactScreenState) -> Boolean) = withTimeout(5_000) { state.first(matches) }
    private fun ContactViewModel.shownRaws() = (state.value as? ContactScreenState.Shown)?.contact?.raws?.size

    @Test
    fun aContactThatCannotBeReadIsNotCalledDeleted() = runBlocking {
        val contact = app.reader.load(TestContacts.create("ZZ Test Störung")).contact!!
        TestContacts.deleteAll()
        app.reader.reload()
        contacts.failure = Failure.THROWS

        val screen = open(contact)

        assertEquals(ContactScreenState.Unreadable, screen.await { it != ContactScreenState.Loading })
    }

    @Test
    fun whatIsShownStaysWhileItCannotBeReadAndIsMadeUpFor() = runBlocking {
        val both = listOf("ZZ Test Link A", "ZZ Test Link B").map { app.reader.load(TestContacts.create(it)).contact!! }
        app.reader.reload()
        val screens = both.map(::open)
        screens.forEach { screen -> screen.await { it is ContactScreenState.Shown } }
        contacts.failure = Failure.CUT_OFF

        // One of the two loses its id by this, but both parts are still there.
        TestContacts.link(both[0].id, both[1].id)
        app.reader.reload()
        screens.forEach { screen -> screen.await { (it as? ContactScreenState.Shown)?.contact?.raws?.size == 2 } }

        // Now they are not among the contacts any more, and nobody can find out why: cut off alone, Android would still say that they are deleted.
        contacts.failure = Failure.THROWS
        TestContacts.deleteAll()
        app.reader.reload()
        delay(1_000)
        assertEquals("as they were", listOf(2, 2), screens.map { it.shownRaws() })

        contacts.failure = Failure.NONE
        TestContacts.create("ZZ Test Anlass")
        app.reader.reload()
        screens.forEach { screen -> screen.await { it == ContactScreenState.Gone } }
    }

    @Test
    fun aSeparatedContactStaysWithTheNameThatWasShown() = runBlocking {
        val both = listOf("ZZ Test Trennen Anna", "ZZ Test Trennen Ben").map { app.reader.load(TestContacts.create(it)).contact!! }
        val rawIds = both.map { it.raws.single().id }
        app.reader.reload()
        // Each opened on its own; one of them keeps the id of the Contact in the end, the other one does not.
        val own = both.map(::open)
        own.forEach { screen -> screen.await { it is ContactScreenState.Shown } }
        TestContacts.link(both[0].id, both[1].id)
        app.reader.reload()
        own.forEach { screen -> screen.await { (it as? ContactScreenState.Shown)?.contact?.raws?.size == 2 } }
        val linked = app.reader.loadByRaw(rawIds[0]).contact!!
        val whole = open(linked)
        whole.await { it is ContactScreenState.Shown }

        assertTrue(app.writer.setLinked(rawIds, linked = false) is WriteResult.Done)
        app.reader.reload()

        fun ContactScreenState.isOnly(contact: Contact) = this is ContactScreenState.Shown && this.contact.raws.map { it.id } == contact.raws.map { it.id } &&
            this.contact.displayName == contact.displayName && rawId == contact.raws.single().id
        own.zip(both).forEach { (screen, contact) -> screen.await { it.isOnly(contact) } }
        whole.await { it.isOnly(both.single { contact -> contact.displayName == linked.displayName }) }
        val ids = own.map { (it.state.value as ContactScreenState.Shown).contact.id }
        assertEquals("two contacts again, so only one can have the id from before", 1, ids.count { it == linked.id })

        // The star goes to the one on the screen, and to nobody else.
        own.forEachIndexed { index, screen ->
            screen.switchStar { throw AssertionError("not starred") }
            screen.await { (it as? ContactScreenState.Shown)?.contact?.isStarred == true }
            assertEquals(List(2) { it <= index }, rawIds.map { app.reader.loadByRaw(it).contact!!.isStarred })
        }
    }

    /** Links two, opens them as one Contact and separates them; gives the one that the screen shows then, and the other. */
    private suspend fun separated(saved: SavedStateHandle): Triple<ContactViewModel, Long, Long> {
        val both = listOf("ZZ Test Weg Anna", "ZZ Test Weg Ben").map { app.reader.load(TestContacts.create(it)).contact!! }
        val rawIds = both.map { it.raws.single().id }
        TestContacts.link(both[0].id, both[1].id)
        app.reader.reload()
        val shown = app.reader.loadByRaw(rawIds[0]).contact!!.namedAfter.id
        val screen = open(shown, saved)
        screen.await { (it as? ContactScreenState.Shown)?.contact?.raws?.size == 2 }
        assertTrue(app.writer.setLinked(rawIds, linked = false) is WriteResult.Done)
        app.reader.reload()
        screen.await { (it as? ContactScreenState.Shown)?.contact?.raws?.map { raw -> raw.id } == listOf(shown) }
        return Triple(screen, shown, rawIds.single { it != shown })
    }

    @Test
    fun aContactThatIsGoneIsNotReplacedByOneItWasLinkedWith() = runBlocking {
        val saved = SavedStateHandle()
        val (screen, shown, other) = separated(saved)

        assertTrue(app.writer.delete(listOf(shown)) is WriteResult.Done)
        app.reader.reload()

        screen.await { it == ContactScreenState.Gone }
        // Android has ended the app meanwhile.
        assertEquals(ContactScreenState.Gone, open(shown, saved.copied()).await { it != ContactScreenState.Loading })
        assertNotNull("untouched", app.reader.loadByRaw(other).contact)
    }

    @Test
    fun aLinkedContactStaysIfThePartItWasOpenedForGoesAndAnotherHasItsName() = runBlocking<Unit> {
        val rawIds = listOf("ZZ Test Teil", "ZZ Test teil").map { TestContacts.createRaw(it) }
        assertTrue(app.writer.setLinked(rawIds, linked = true) is WriteResult.Done)
        app.reader.reload()
        val saved = SavedStateHandle()
        val screen = open(rawIds[0], saved)
        screen.await { (it as? ContactScreenState.Shown)?.contact?.raws?.size == 2 }

        assertTrue(app.writer.delete(listOf(rawIds[0])) is WriteResult.Done)
        app.reader.reload()

        fun ContactScreenState.isOther() = this is ContactScreenState.Shown && rawId == rawIds[1] && contact.raws.map { it.id } == listOf(rawIds[1])
        screen.await { it.isOther() }
        withTimeout(5_000) { while (saved.get<Long>("rawId") != rawIds[1]) delay(50) }
        open(rawIds[0], saved.copied()).await { it.isOther() }
    }

    @Test
    fun aContactSeparatedAndDeletedWhileNobodyLooksIsGone() = runBlocking {
        val rawIds = listOf("ZZ Test Weg Anna", "ZZ Test Weg Bernd").map { TestContacts.createRaw(it) }
        assertTrue(app.writer.setLinked(rawIds, linked = true) is WriteResult.Done)
        app.reader.reload()
        val shown = app.reader.loadByRaw(rawIds[0]).contact!!.namedAfter.id
        val screen = ContactViewModel(app, shown, SavedStateHandle(), contacts.reader(scope))
        val looking = scope.launch { screen.state.collect {} }
        screen.await { (it as? ContactScreenState.Shown)?.contact?.raws?.size == 2 }

        // Home, for longer than the screen goes on reading.
        looking.cancel()
        delay(6_000)
        assertTrue(app.writer.setLinked(rawIds, linked = false) is WriteResult.Done)
        assertTrue(app.writer.delete(listOf(shown)) is WriteResult.Done)
        app.reader.reload()
        val seen = mutableListOf<ContactScreenState>()
        scope.launch(Dispatchers.Unconfined) { screen.state.collect { seen += it } }

        screen.await { it == ContactScreenState.Gone }
        delay(1_000)
        assertEquals(ContactScreenState.Gone, screen.state.value)
        assertTrue("nobody else in between", seen.filterIsInstance<ContactScreenState.Shown>().all { it.rawId == shown })
        assertNotNull("untouched", app.reader.loadByRaw(rawIds.single { it != shown }).contact)
    }

    @Test
    fun aMovedContactIsShownAgainAfterAndroidHasEndedTheApp() = runBlocking {
        val saved = SavedStateHandle()
        val (screen, shown, _) = separated(saved)
        val moved = TestContacts.createRaw("ZZ Test Weg Verschoben")
        // What a move does in the end.
        app.moving.onMoved(shown, moved)
        assertTrue(app.writer.delete(listOf(shown)) is WriteResult.Done)
        app.reader.reload()
        fun ContactScreenState.isMoved() = this is ContactScreenState.Shown && rawId == moved && contact.raws.map { it.id } == listOf(moved)
        screen.await { it.isMoved() }

        // Under an id that never was one, as nothing else knows of the move after a restart.
        open(Long.MAX_VALUE, saved.copied()).await { it.isMoved() }
        assertEquals(ContactScreenState.Gone, open(Long.MAX_VALUE, SavedStateHandle()).await { it != ContactScreenState.Loading })
    }

    @Test
    fun aReminderOfAContactThatIsGoneOpensNobodyElse() = runBlocking {
        val (_, shown, other) = separated(SavedStateHandle())
        val contact = app.reader.loadByRaw(shown).contact!!
        val route = MainActivity.remindedOf(MainActivity.birthdayIntent(app, contact))
        assertEquals(Route.Contact(shown), route)

        assertTrue(app.writer.delete(listOf(shown)) is WriteResult.Done)
        app.reader.reload()

        assertEquals(ContactScreenState.Gone, open((route as Route.Contact).rawId, SavedStateHandle()).await { it != ContactScreenState.Loading })
        assertNotNull("untouched", app.reader.loadByRaw(other).contact)
        assertEquals(Route.Birthdays, MainActivity.remindedOf(MainActivity.birthdayIntent(app, null)))
    }

    private fun SavedStateHandle.copied() = SavedStateHandle(keys().associateWith { get<Any?>(it) })

    @Test
    fun theStarIsForAllPartsAndCanBeTakenAway() = runBlocking {
        val both = listOf("ZZ Test Stern A", "ZZ Test Stern B").map { app.reader.load(TestContacts.create(it)).contact!! }
        TestContacts.link(both[0].id, both[1].id)
        app.reader.reload()
        val screen = open(app.reader.loadByRaw(both[0].raws.single().id).contact!!)
        fun ContactScreenState.has(star: Boolean) = this is ContactScreenState.Shown && isStarred == star && contact.raws.map { it.starred } == listOf(star, star)
        screen.await { it.has(star = false) }

        for (star in listOf(true, false)) {
            var failures = 0
            screen.switchStar { failures++ }
            screen.await { it.has(star) }
            assertEquals(0, failures)
            delay(500)
        }

        // Every tap counts, so two of them leave it as it was, and it never jumps in between.
        val seen = mutableListOf<Boolean>()
        val watching = scope.launch(Dispatchers.Unconfined) { screen.state.collect { if (it is ContactScreenState.Shown) seen += it.isStarred } }
        screen.switchStar { throw AssertionError("not starred") }
        screen.await { it.has(star = true) }
        screen.switchStar { throw AssertionError("not starred") }
        screen.await { it.has(star = false) }
        delay(1_000)
        watching.cancel()
        assertEquals(listOf(false, true, false), seen.fold(emptyList<Boolean>()) { all, star -> if (all.lastOrNull() == star) all else all + star })
        assertTrue((screen.state.value as ContactScreenState.Shown).contact.raws.none { it.starred })
    }

    @Test
    fun aSecondTapOnTheStarIsNotLost() = runBlocking {
        val screen = open(app.reader.load(TestContacts.create("ZZ Test Stern")).contact!!.also { app.reader.reload() })
        screen.await { it is ContactScreenState.Shown }

        repeat(3) { screen.switchStar { throw AssertionError("not starred") } }

        screen.await { it is ContactScreenState.Shown && it.contact.isStarred && it.isStarred }
        delay(1_000)
        assertTrue((screen.state.value as ContactScreenState.Shown).isStarred)
    }
}
