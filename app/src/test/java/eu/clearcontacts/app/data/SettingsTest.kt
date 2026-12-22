package eu.clearcontacts.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.NameOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Preferences in memory; the file-backed store needs Android to move files. */
private class MemoryStore : DataStore<Preferences> {
    override val data = MutableStateFlow(emptyPreferences())

    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
        transform(data.value).also { data.value = it }
}

class SettingsTest {
    private fun test(block: suspend (Settings) -> Unit) = runTest { block(Settings(MemoryStore(), MemoryStore())) }

    @Test
    fun `starts with first name first, nothing hidden and no account chosen`() = test { settings ->
        assertEquals(NameOrder.FIRST_LAST, settings.sortOrder.first())
        assertEquals(NameOrder.FIRST_LAST, settings.displayOrder.first())
        assertEquals(emptySet<String>(), settings.hiddenAccounts.first())
        assertNull(settings.newContactAccount.first())
        assertFalse(settings.contactsDenied.first())
    }

    @Test
    fun `hides and shows single accounts`() = test { settings ->
        settings.setHiddenAccounts(setOf("a"))
        settings.setAccountHidden("b", true)
        settings.setAccountHidden("a", false)

        assertEquals(setOf("b"), settings.hiddenAccounts.first())
    }

    @Test
    fun `keeps what was set`() = test { settings ->
        settings.setSortOrder(NameOrder.LAST_FIRST)
        settings.setHiddenAccounts(setOf("a", "b"))
        settings.setContactsDenied(true)

        assertEquals(NameOrder.LAST_FIRST, settings.sortOrder.first())
        assertEquals(NameOrder.FIRST_LAST, settings.displayOrder.first())
        assertEquals(setOf("a", "b"), settings.hiddenAccounts.first())
        assertTrue(settings.contactsDenied.first())

        settings.setDisplayOrder(NameOrder.LAST_FIRST)
        assertEquals(NameOrder.LAST_FIRST, settings.displayOrder.first())
    }

    @Test
    fun `chosen device account differs from no choice`() = test { settings ->
        for (account in listOf(AccountRef(null, null), AccountRef("zz@example.com", "com.example", "plus"))) {
            settings.setNewContactAccount(account)
            assertEquals(account, settings.newContactAccount.first())
        }
        settings.setNewContactAccount(null)
        assertNull(settings.newContactAccount.first())
    }

    @Test
    fun `pairs that are no duplicates are remembered and can come back`() = runTest {
        val phone = MemoryStore()
        val backedUp = MemoryStore()
        Settings(backedUp, phone).run {
            dismissPairs(setOf("1-2", "1-3"))
            dismissPairs(setOf("4-5"))
            restorePairs(setOf("1-2", "1-3"))
        }

        assertEquals("after a restart", setOf("4-5"), Settings(backedUp, phone).dismissedPairs.first())
        assertEquals("another phone has other ids", emptyPreferences(), backedUp.data.value)
    }

    @Test
    fun `a moved contact takes its dismissed pairs along`() = test { settings ->
        settings.replaceRawId(1, 9)
        assertEquals(emptySet<String>(), settings.dismissedPairs.first())
        settings.dismissPairs(setOf("1-2", "3-4"))
        settings.replaceRawId(1, 9)
        assertEquals(setOf("2-9", "3-4"), settings.dismissedPairs.first())
    }
}
