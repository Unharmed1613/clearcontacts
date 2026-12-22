package eu.clearcontacts.app.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.MainActivity
import eu.clearcontacts.app.R
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.contact
import eu.clearcontacts.app.core.AccountRef
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Goes through the real app while a "ZZ Test" contact of the Device account is about to be deleted. */
@RunWith(AndroidJUnit4::class)
class MessageOnEveryScreenTest {
    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as ClearContactsApp
    private var activity: Activity? = null
    private var chosenBefore: AccountRef? = null

    @Before
    fun prepare() {
        TestContacts.deleteAll()
        // Otherwise the form may start with the question for the Account.
        chosenBefore = runBlocking { app.settings.newContactAccount.first() }
        runBlocking { app.settings.setNewContactAccount(AccountRef(null, null)) }
    }

    @After
    fun tearDown() {
        app.pendingDelete.undo()
        instrumentation.runOnMainSync { activity?.finish() }
        runBlocking { app.settings.setNewContactAccount(chosenBefore) }
        TestContacts.deleteAll()
    }

    @Test
    fun aDeletionCanBeTakenBackFromEveryScreen() {
        val contactId = startWithPendingDeletion()
        assertApart(R.string.undo, R.string.add_contact)

        click(R.string.add_contact)
        find(R.string.field_first_name)
        assertApart(R.string.undo, R.string.save)

        click(R.string.back)
        click(R.string.menu_more)
        click(R.string.accounts)
        find(R.string.accounts_hint)
        click(R.string.undo)

        find(R.string.contact_kept)
        assertEquals(emptySet<Long>(), app.pendingDelete.hidden.value)
        app.pendingDelete.commitNow()
        assertNotNull(runBlocking { app.reader.load(contactId).contact })
    }

    @Test
    fun aRefusedSaveSaysSoWhileADeletionIsPending() {
        startWithPendingDeletion()
        click(R.string.add_contact)
        find(R.string.field_first_name)

        click(R.string.save)
        find(R.string.save_empty)
        find(R.string.undo)

        // Again from the button at the lower end of the form, where the top is out of sight.
        repeat(12) {
            nodes(instrumentation.uiAutomation.rootInActiveWindow).firstOrNull { it.isScrollable }
                ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            Thread.sleep(300)
        }
        assertEquals("the problem is scrolled away", emptyList<AccessibilityNodeInfo>(), visible(R.string.save_empty))
        val lower = visible(R.string.save).maxBy { it.bounds().top }
        generateSequence(lower) { it.parent }.first { it.isClickable }.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        find(R.string.save_empty)
        find(R.string.undo)
    }

    /** Opens the app with a test contact that is about to be deleted; returns its id. */
    private fun startWithPendingDeletion(): Long {
        val contactId = TestContacts.create("ZZ Test Überall")
        val rawIds = runBlocking { app.reader.load(contactId).contact }!!.raws.map { it.id }
        val activity = instrumentation.startActivitySync(
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        this.activity = activity
        find(R.string.add_contact)

        // More time than the test needs; the host then only adds its message to the same request.
        app.pendingDelete.request(rawIds, delayMs = 60_000)
        instrumentation.runOnMainSync { ViewModelProvider(activity)[UndoHost::class.java].delete(rawIds) }
        return contactId
    }

    private fun assertApart(@StringRes first: Int, @StringRes second: Int) {
        // Screens fade into each other and the message moves in.
        Thread.sleep(1_000)
        assertFalse("one covers the other", Rect.intersects(find(first).bounds(), find(second).bounds()))
    }

    private fun AccessibilityNodeInfo.bounds() = Rect().also(::getBoundsInScreen)

    private fun click(@StringRes label: Int) {
        val node = generateSequence(find(label)) { it.parent }.first { it.isClickable }
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    /** Waits for what carries the text [label], also as its description. */
    private fun find(@StringRes label: Int): AccessibilityNodeInfo {
        val end = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < end) {
            visible(label).firstOrNull()?.let { return it }
            Thread.sleep(50)
        }
        throw AssertionError("Not on the screen: ${app.getString(label)}")
    }

    private fun visible(@StringRes label: Int): List<AccessibilityNodeInfo> {
        val text = app.getString(label)
        return nodes(instrumentation.uiAutomation.rootInActiveWindow)
            .filter { it.isVisibleToUser && (it.text?.toString() == text || it.contentDescription?.toString() == text) }.toList()
    }

    private fun nodes(node: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> = sequence {
        if (node == null) return@sequence
        yield(node)
        for (index in 0 until node.childCount) yieldAll(nodes(node.getChild(index)))
    }
}
