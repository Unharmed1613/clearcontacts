package eu.clearcontacts.app.ui.transfer

import android.Manifest
import android.app.Activity
import android.app.Instrumentation.ActivityMonitor
import android.app.Instrumentation.ActivityResult
import android.content.Intent
import android.content.IntentFilter
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.MainActivity
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.data.ExportRequest
import eu.clearcontacts.app.data.ExportScope
import eu.clearcontacts.app.data.ExportState
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A file that one screen has asked for must not be offered by another without a tap. Android's dialog is never really opened. */
@RunWith(AndroidJUnit4::class)
class ShareScopeTest {
    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as ClearContactsApp
    private val chooser = ActivityMonitor(IntentFilter(Intent.ACTION_CHOOSER), ActivityResult(Activity.RESULT_CANCELED, null), true)
    private var activity: Activity? = null

    @After
    fun tearDown() {
        instrumentation.removeMonitor(chooser)
        instrumentation.runOnMainSync { activity?.finish() }
        app.exports.close()
        File(app.cacheDir, "shared/zz-test-all.vcf").delete()
    }

    private fun nodes(node: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> = sequence {
        if (node == null) return@sequence
        yield(node)
        for (index in 0 until node.childCount) yieldAll(nodes(node.getChild(index)))
    }

    private fun find(text: Int): AccessibilityNodeInfo {
        val wanted = app.getString(text)
        val end = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < end) {
            nodes(instrumentation.uiAutomation.rootInActiveWindow)
                .firstOrNull { it.isVisibleToUser && (it.text?.toString() == wanted || it.contentDescription?.toString() == wanted) }?.let { return it }
            Thread.sleep(50)
        }
        throw AssertionError("Not on the screen: $wanted")
    }

    private fun tap(text: Int) {
        var node: AccessibilityNodeInfo? = find(text)
        while (node != null && !node.isClickable) node = node.parent
        assertTrue(checkNotNull(node).performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    @Test
    fun anotherScreenNamesTheExportAndWaitsForATap() {
        val name = DataRow(1, MimeTypes.NAME, mapOf(1 to "ZZ Test Teilen"))
        val contact = Contact(1, "zz", "ZZ Test Teilen", null, null, listOf(RawContact(1, AccountRef(null, null), null, 1, false, listOf(name))))
        activity = instrumentation.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        instrumentation.addMonitor(chooser)
        // As if the screen that asked for it had been left meanwhile.
        assertTrue(app.exports.share(ExportRequest(ExportScope.All), "zz-test-all.vcf", listOf(contact)))
        runBlocking { withTimeout(10_000) { app.exports.state.first { it is ExportState.Done } } }

        tap(R.string.menu_more)
        tap(R.string.export)
        find(R.string.export_scope_all)
        Thread.sleep(1_000)
        assertEquals("opened without a tap", 0, chooser.hits)

        tap(R.string.share)
        instrumentation.waitForIdleSync()
        Thread.sleep(500)
        assertEquals(1, chooser.hits)
    }
}
