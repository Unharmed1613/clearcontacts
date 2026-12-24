package eu.clearcontacts.app.data

import android.Manifest
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.TestAccounts
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Only touches the accounts that the tests have for themselves. */
@RunWith(AndroidJUnit4::class)
class AccountsTest {
    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ClearContactsApp
    private val rows = listOf(DataRow(0, MimeTypes.NAME, mapOf(1 to "ZZ Test Konto")))

    @Before
    fun prepare() {
        TestAccounts.remove()
        TestAccounts.add()
    }

    @After
    fun tearDown() = TestAccounts.remove()

    @Test
    fun an_app_with_an_edit_schema_takes_new_contacts() = runBlocking {
        val info = app.accounts.all().single { it.ref == TestAccounts.syncing }
        assertTrue("$info", info.isPlace && info.acceptsNew)

        assertTrue(app.writer.create(TestAccounts.syncing, rows) is WriteResult.Done)
        assertEquals(1, TestAccounts.rawIds(TestAccounts.syncing).size)
    }

    @Test
    fun an_app_that_does_not_sync_contacts_takes_none() = runBlocking {
        assertFalse(app.accounts.all().any { it.ref == TestAccounts.silent && it.acceptsNew })

        assertEquals(WriteResult.Rejected, app.writer.create(TestAccounts.silent, rows))
        assertEquals(emptyList<Long>(), TestAccounts.rawIds(TestAccounts.silent))
    }
}
