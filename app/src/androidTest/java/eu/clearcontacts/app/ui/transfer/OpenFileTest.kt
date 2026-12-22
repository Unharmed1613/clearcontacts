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
import eu.clearcontacts.app.MainActivity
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

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as ClearContactsApp
    private val folder = File(app.cacheDir, "shared")
    private val activities = mutableListOf<Activity>()

    @Before
    fun clean() = app.imports.close(app.imports.state.value)

    @After
    fun tearDown() {
        instrumentation.runOnMainSync { activities.forEach { it.finish() } }
        app.imports.close(app.imports.state.value)
        folder.listFiles()?.filter { it.name.startsWith("zz-test") }?.forEach { it.delete() }
        assertEquals("nothing was imported", 0, TestContacts.count())
    }

    private fun file(name: String, content: String): Uri {
        folder.mkdirs()
        return shareUri(app, File(folder, "zz-test-$name.vcf").apply { writeText(content) })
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
        val activity = start(file("one", cards(1)))
        find(found(1))
        find(app.getString(R.string.import_no_undo))

        instrumentation.runOnMainSync { activity.startActivity(view(file("three", cards(3) + "BEGIN:VCARD\r\n"))) }

        assertEquals(ImportCount(3, 1), await<ImportState.Preview> { it.count.contacts == 3 }.count)
        find(found(3))
    }

    @Test
    fun turningThePhoneKeepsThePreview() {
        val activity = start(file("two", cards(2)))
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
            file("empty", "") to R.string.import_empty,
            file("text", "no vCard") to R.string.import_empty,
            // Nobody has granted access, there is no such app, and it is none of ours.
            Uri.parse("content://eu.clearcontacts.missing/1") to R.string.import_unreadable,
            shareUri(app, File(folder, "zz-test-missing.vcf")) to R.string.import_unreadable,
        ).forEach { (uri, text) ->
            val activity = start(uri)
            await<ImportState.Unusable>()
            find(app.getString(text))
            instrumentation.runOnMainSync { activity.finish() }
            await<ImportState.Idle>()
        }
    }

    @Test
    fun onlyContentAddressesAreOpened() {
        start(Uri.fromFile(File(folder, "zz-test-file.vcf").apply { folder.mkdirs() }.apply { writeText(cards(1)) }))

        Thread.sleep(1_000)
        assertEquals(ImportState.Idle, app.imports.state.value)
    }
}
