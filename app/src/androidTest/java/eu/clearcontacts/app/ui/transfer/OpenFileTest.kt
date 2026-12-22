package eu.clearcontacts.app.ui.transfer

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.DefaultAccountRule
import eu.clearcontacts.app.MainActivity
import eu.clearcontacts.app.OtherAppFiles
import eu.clearcontacts.app.R
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.data.ImportCount
import eu.clearcontacts.app.data.ImportState
import eu.clearcontacts.app.data.shareUri
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Opens vCard files as another app would. Nothing is ever imported here. */
@RunWith(AndroidJUnit4::class)
class OpenFileTest {
    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    @get:Rule
    val defaultAccount = DefaultAccountRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as ClearContactsApp
    private val folder = File(app.cacheDir, "shared")
    private val activities = mutableListOf<Activity>()

    @Before
    fun clean() {
        TestContacts.deleteAll()
        app.imports.close(app.imports.state.value)
    }

    @After
    fun tearDown() {
        instrumentation.runOnMainSync { activities.forEach { it.finish() } }
        app.imports.close(app.imports.state.value)
        folder.listFiles()?.filter { it.name.startsWith("zz-test") }?.forEach { it.delete() }
        assertEquals("nothing was imported", 0, TestContacts.count())
    }

    private fun ownFile(content: String): File {
        folder.mkdirs()
        return File(folder, "zz-test-own.vcf").apply { writeText(content) }
    }

    private fun cards(count: Int) = (1..count).joinToString("") { "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:ZZ Test Datei $it\r\nEND:VCARD\r\n" }

    private fun view(uri: Uri) = Intent(Intent.ACTION_VIEW).setClass(app, MainActivity::class.java).setDataAndType(uri, "text/x-vcard")

    private fun start(uri: Uri): Activity =
        instrumentation.startActivitySync(view(uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).also { activities += it }

    private inline fun <reified T : ImportState> await(crossinline accepts: (T) -> Boolean = { true }): T =
        runBlocking { withTimeout(10_000) { app.imports.state.first { it is T && accepts(it) } as T } }

    private fun find(text: String) {
        val end = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < end) {
            if (nodes(instrumentation.uiAutomation.rootInActiveWindow).any { it.isVisibleToUser && it.text?.toString() == text }) return
            Thread.sleep(50)
        }
        throw AssertionError("Not on the screen: $text")
    }

    private fun nodes(node: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> = sequence {
        if (node == null) return@sequence
        yield(node)
        for (index in 0 until node.childCount) yieldAll(nodes(node.getChild(index)))
    }

    private fun found(count: Int) = app.resources.getQuantityString(R.plurals.import_found, count, count)

    @Test
    fun aFileIsShownAndASecondOneTakesItsPlaceInTheRunningApp() {
        val activity = start(OtherAppFiles.file(cards(1)))
        find(found(1))
        find(app.getString(R.string.import_no_undo))

        instrumentation.runOnMainSync { activity.startActivity(view(OtherAppFiles.file(cards(3) + "BEGIN:VCARD\r\n"))) }

        assertEquals(ImportCount(3, 1), await<ImportState.Preview> { it.count.contacts == 3 }.count)
        find(found(3))
    }

    @Test
    fun turningThePhoneKeepsThePreview() {
        val activity = start(OtherAppFiles.file(cards(2)))
        val before = await<ImportState.Preview>()
        find(found(2))

        val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
        instrumentation.runOnMainSync { activity.recreate() }
        instrumentation.waitForMonitorWithTimeout(monitor, 5_000)?.let { activities += it }

        find(found(2))
        assertSame("not read again", before, app.imports.state.value)
    }

    @Test
    fun whatCannotBeReadIsSaidAndDoesNotCrash() {
        listOf(
            OtherAppFiles.file("") to R.string.import_empty,
            OtherAppFiles.file("no vCard") to R.string.import_empty,
            // Nobody has granted access, there is no such app, and it is none of ours.
            Uri.parse("content://eu.clearcontacts.missing/1") to R.string.import_unreadable,
            OtherAppFiles.file(null) to R.string.import_unreadable,
        ).forEach { (uri, text) ->
            val activity = start(uri)
            await<ImportState.Unusable>()
            find(app.getString(text))
            instrumentation.runOnMainSync { activity.finish() }
            await<ImportState.Idle>()
        }
    }

    @Test
    fun neitherPathsNorOurOwnFilesAreOpened() {
        val file = ownFile(cards(1))
        val own = shareUri(app, file)
        listOf(Uri.fromFile(file), own, Uri.parse("content://0@${own.authority}${own.path}")).forEach { uri ->
            val activity = start(uri)
            Thread.sleep(1_000)
            assertEquals("$uri", ImportState.Idle, app.imports.state.value)
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun theCloudIsShownAsTargetWhileAndroidPrefersIt() {
        defaultAccount.setCloud()
        val cloud = runBlocking { app.accounts.defaultForNew() }
        // Neither the account nor its name in any message: they belong to a person.
        assertTrue("no cloud account", cloud != null && cloud.name != null)

        start(OtherAppFiles.file(cards(1)))

        find(app.getString(R.string.import_start))
        val shown = nodes(instrumentation.uiAutomation.rootInActiveWindow).mapNotNull { it.text?.toString() }.toList()
        assertTrue("the default account is not shown", shown.contains(app.getString(R.string.account, cloud!!.name)))
        // tearDown checks that nothing was written.
    }
}
