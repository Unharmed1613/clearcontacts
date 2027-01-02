package eu.clearcontacts.app.data

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.NameOrder
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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

    /** As the first versions left it. */
    private suspend fun oldStore() = MemoryStore().also { store ->
        store.edit {
            it[stringPreferencesKey("sort_order")] = "LAST_FIRST"
            it[stringSetPreferencesKey("hidden_accounts")] = setOf("a", "b")
            it[stringPreferencesKey("new_contact_account")] = AccountRef(null, null).key
            it[booleanPreferencesKey("contacts_denied")] = true
        }
    }

    @Test
    fun `nothing that names an account is backed up`() = runTest {
        val backedUp = MemoryStore()
        val phone = MemoryStore()
        Settings(backedUp, phone).run {
            setHiddenAccounts(setOf("a"))
            setAccountHidden("b", true)
            setNewContactAccount(AccountRef("me@example.org", "com.example"))
            setContactsDenied(true)
        }

        assertEquals(emptyPreferences(), backedUp.data.value)
        assertEquals("after a restart", setOf("a", "b"), Settings(backedUp, phone).hiddenAccounts.first())
        assertTrue(Settings(backedUp, phone).contactsDenied.first())
    }

    @Test
    fun `accounts of an older version stay chosen and leave the backup`() = runTest {
        val backedUp = oldStore()
        val settings = Settings(backedUp, MemoryStore())

        assertEquals(setOf("a", "b"), settings.hiddenAccounts.first())
        assertEquals(AccountRef(null, null), settings.newContactAccount.first())
        assertFalse("may be asked once more", settings.contactsDenied.first())
        assertEquals("only the order is left", setOf("sort_order"), backedUp.data.value.asMap().keys.map { it.name }.toSet())
        assertEquals(NameOrder.LAST_FIRST, settings.sortOrder.first())
    }

    @Test
    fun `a change right after the update goes by what was chosen before`() = runTest {
        val settings = Settings(oldStore(), MemoryStore())
        settings.setAccountHidden("a", false)
        settings.setNewContactAccount(null)

        assertEquals(setOf("b"), settings.hiddenAccounts.first())
        assertNull(settings.newContactAccount.first())
    }

    @Test
    fun `what was set since does not give way to an older backup`() = runTest {
        val phone = MemoryStore()
        Settings(MemoryStore(), phone).setHiddenAccounts(emptySet())
        val settings = Settings(oldStore(), phone)

        assertEquals("nothing hidden is a choice as well", emptySet<String>(), settings.hiddenAccounts.first())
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

    @Test
    fun `the birthday reminder starts at 9 without a choice, and keeps both`() = test { settings ->
        assertNull(settings.birthdayReminder.first())
        assertEquals(LocalTime.of(9, 0), settings.reminderTime.first())

        settings.setBirthdayReminder(false)
        settings.setReminderTime(LocalTime.of(18, 45))

        assertEquals("a choice as well", false, settings.birthdayReminder.first())
        assertEquals(LocalTime.of(18, 45), settings.reminderTime.first())
    }

    @Test
    fun `nobody has agreed to the address search before being asked, and the answer stays on this phone`() = runTest {
        val backedUp = MemoryStore()
        val settings = Settings(backedUp, MemoryStore())
        assertNull(settings.addressSearch.first())

        settings.setAddressSearch(false)
        assertEquals(false, settings.addressSearch.first())
        settings.setAddressSearch(true)
        assertEquals(true, settings.addressSearch.first())
        assertNull(Settings(backedUp, MemoryStore()).addressSearch.first())
    }

    @Test
    fun `a reminder time after 22 o'clock counts as 22 o'clock`() = test { settings ->
        settings.setReminderTime(LocalTime.of(22, 0))
        assertEquals(LocalTime.of(22, 0), settings.reminderTime.first())
        for (late in listOf(LocalTime.of(22, 1), LocalTime.of(23, 59))) {
            settings.setReminderTime(late)
            assertEquals(LocalTime.of(22, 0), settings.reminderTime.first())
        }
        settings.setReminderTime(LocalTime.MIDNIGHT)
        assertEquals(LocalTime.MIDNIGHT, settings.reminderTime.first())
    }

    @Test
    fun `on which day was reminded does not come along to another phone`() = runTest {
        val phone = MemoryStore()
        val backedUp = MemoryStore()
        val settings = Settings(backedUp, phone)
        assertNull(settings.remindedOn.first())
        assertNull(settings.birthdaysCheckedOn.first())

        settings.setRemindedOn(LocalDate.of(2026, 12, 30))
        settings.setBirthdaysCheckedOn(LocalDate.of(2026, 12, 31))

        assertEquals(LocalDate.of(2026, 12, 30), settings.remindedOn.first())
        assertEquals(LocalDate.of(2026, 12, 31), settings.birthdaysCheckedOn.first())
        assertEquals(emptyPreferences(), backedUp.data.value)
    }
}
