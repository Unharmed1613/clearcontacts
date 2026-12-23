package eu.clearcontacts.app.ui.contact

import android.Manifest
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.FragileContacts
import eu.clearcontacts.app.FragileContacts.Failure
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.contact
import eu.clearcontacts.app.core.Contact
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
    private fun open(contact: Contact) =
        ContactViewModel(app, contact.id, contact.lookupKey, contacts.reader(scope)).also { scope.launch { it.state.collect {} } }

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

        // One of the two loses its id by this and has to be looked for.
        TestContacts.link(both[0].id, both[1].id)
        app.reader.reload()
        delay(1_000)
        assertEquals("one as it was, one linked", setOf(1, 2), screens.map { it.shownRaws() }.toSet())

        contacts.failure = Failure.NONE
        TestContacts.create("ZZ Test Anlass")
        app.reader.reload()
        screens.forEach { screen -> screen.await { (it as? ContactScreenState.Shown)?.contact?.raws?.size == 2 } }
    }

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
            screen.switchStar { failures++ }
            screen.await { it.has(star) }
            assertEquals(0, failures)
            delay(500)
        }
    }
}
