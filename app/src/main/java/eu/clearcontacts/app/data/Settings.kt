package eu.clearcontacts.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DEFAULT_REMINDER_TIME
import eu.clearcontacts.app.core.LATEST_REMINDER_TIME
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.dismissalKeysWith
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/** A damaged settings file is replaced by the defaults instead of breaking every read. */
private val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * What only makes sense on this phone, such as the ids of Raw contacts, or is nobody else's business, such as the names of
 * Accounts, which are mail addresses. It is not backed up, unlike the settings.
 */
private object PhoneStore {
    private var store: DataStore<Preferences>? = null

    @Synchronized
    fun of(context: Context): DataStore<Preferences> = store ?: PreferenceDataStoreFactory.create(ReplaceFileCorruptionHandler { emptyPreferences() }) {
        File(context.applicationContext.noBackupFilesDir, "phone.preferences_pb")
    }.also { store = it }
}

/** App settings in DataStore; [store] comes along to another phone with Android's backup, [phone] does not. */
class Settings(internal val store: DataStore<Preferences>, internal val phone: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.settingsStore, PhoneStore.of(context))

    /** By which part of the name the list is sorted. */
    val sortOrder: Flow<NameOrder> = store.data.map { it.nameOrder(SORT_ORDER) }

    /** How names are written. */
    val displayOrder: Flow<NameOrder> = store.data.map { it.nameOrder(DISPLAY_ORDER) }

    /** Accounts whose Contacts are not shown, by [AccountRef.key]. */
    val hiddenAccounts: Flow<Set<String>> = ofAccounts { it[HIDDEN_ACCOUNTS] ?: emptySet() }

    /** Account for new Contacts; null until one is chosen. */
    val newContactAccount: Flow<AccountRef?> = ofAccounts { prefs ->
        prefs[NEW_CONTACT_ACCOUNT]?.let { json ->
            val (name, type, dataSet) = Json.decodeFromString<List<String?>>(json)
            AccountRef(name, type, dataSet)
        }
    }

    /** True once the user refused to share the contacts, until access is granted. */
    val contactsDenied: Flow<Boolean> = phone.data.map { it[CONTACTS_DENIED] ?: false }

    /** Whether the user wants to be reminded of birthdays; null without a choice. See [eu.clearcontacts.app.core.ownReminderActive]. */
    val birthdayReminder: Flow<Boolean?> = store.data.map { it[BIRTHDAY_REMINDER] }

    /** When the reminder of birthdays comes, at [LATEST_REMINDER_TIME] at the latest. */
    val reminderTime: Flow<LocalTime> = store.data.map { prefs ->
        prefs[REMINDER_MINUTE]?.let { minOf(LocalTime.of(it / 60, it % 60), LATEST_REMINDER_TIME) } ?: DEFAULT_REMINDER_TIME
    }

    /** For which day a reminder of birthdays was shown last. */
    val remindedOn: Flow<LocalDate?> = phone.data.map { it[REMINDED_ON]?.let(LocalDate::ofEpochDay) }

    /** For which day was looked for birthdays last, whether there were any or not. */
    val birthdaysCheckedOn: Flow<LocalDate?> = phone.data.map { it[BIRTHDAYS_CHECKED_ON]?.let(LocalDate::ofEpochDay) }

    /** How often another try to remind was planned on [day], after one that failed. */
    fun reminderRetriesOn(day: LocalDate): Flow<Int> = phone.data.map { prefs -> prefs[REMINDER_RETRIES]?.takeIf { prefs[REMINDER_RETRIES_ON] == day.toEpochDay() } ?: 0 }

    /** Whether addresses may be looked for online; null until the user was asked. Not backed up: another phone can have another service. */
    val addressSearch: Flow<Boolean?> = phone.data.map { it[ADDRESS_SEARCH] }

    /** Pairs that the user does not take for Duplicates; see [eu.clearcontacts.app.core.dismissalKeys]. */
    val dismissedPairs: Flow<Set<String>> = phone.data.map { it[DISMISSED_PAIRS] ?: emptySet() }

    suspend fun dismissPairs(keys: Set<String>) { phone.edit { it[DISMISSED_PAIRS] = it[DISMISSED_PAIRS].orEmpty() + keys } }

    /** Suggests the pairs with [keys] again. */
    suspend fun restorePairs(keys: Set<String>) { phone.edit { it[DISMISSED_PAIRS] = it[DISMISSED_PAIRS].orEmpty() - keys } }

    /** The Raw contact [new] has taken the place of [old]. */
    suspend fun replaceRawId(old: Long, new: Long) {
        phone.edit { prefs -> prefs[DISMISSED_PAIRS]?.let { prefs[DISMISSED_PAIRS] = dismissalKeysWith(it, old, new) } }
    }

    suspend fun setSortOrder(order: NameOrder) { store.edit { it[SORT_ORDER] = order.name } }

    suspend fun setDisplayOrder(order: NameOrder) { store.edit { it[DISPLAY_ORDER] = order.name } }

    suspend fun setHiddenAccounts(accounts: Set<String>) { editAccounts { it[HIDDEN_ACCOUNTS] = accounts } }

    /** Hides or shows one Account, by [AccountRef.key]. */
    suspend fun setAccountHidden(account: String, hidden: Boolean) {
        editAccounts { prefs ->
            val before = prefs[HIDDEN_ACCOUNTS].orEmpty()
            prefs[HIDDEN_ACCOUNTS] = if (hidden) before + account else before - account
        }
    }

    suspend fun setNewContactAccount(account: AccountRef?) {
        editAccounts { prefs ->
            if (account == null) {
                prefs.remove(NEW_CONTACT_ACCOUNT)
            } else {
                // The Device account has a key too, so it differs from "not chosen" (no entry).
                prefs[NEW_CONTACT_ACCOUNT] = account.key
            }
        }
    }

    suspend fun setContactsDenied(denied: Boolean) { phone.edit { it[CONTACTS_DENIED] = denied } }

    suspend fun setBirthdayReminder(isWanted: Boolean) { store.edit { it[BIRTHDAY_REMINDER] = isWanted } }

    suspend fun setReminderTime(time: LocalTime) { store.edit { it[REMINDER_MINUTE] = time.hour * 60 + time.minute } }

    suspend fun setRemindedOn(day: LocalDate) { phone.edit { it[REMINDED_ON] = day.toEpochDay() } }

    suspend fun setBirthdaysCheckedOn(day: LocalDate) { phone.edit { it[BIRTHDAYS_CHECKED_ON] = day.toEpochDay() } }

    suspend fun setReminderRetries(day: LocalDate, count: Int) {
        phone.edit {
            it[REMINDER_RETRIES_ON] = day.toEpochDay()
            it[REMINDER_RETRIES] = count
        }
    }

    suspend fun setAddressSearch(isAllowed: Boolean) { phone.edit { it[ADDRESS_SEARCH] = isAllowed } }

    private val moving = Mutex()

    /**
     * Takes what names Accounts out of [store], where the first versions kept it, so that Android no longer backs it up. In
     * this order, nothing is lost if it is cut off; what is set in [phone] already is newer.
     */
    private suspend fun moveAccounts() {
        moving.withLock {
            val old = store.data.first()
            if (HIDDEN_ACCOUNTS !in old && NEW_CONTACT_ACCOUNT !in old && CONTACTS_DENIED !in old) return
            phone.edit { prefs ->
                if (HIDDEN_ACCOUNTS !in prefs) old[HIDDEN_ACCOUNTS]?.let { prefs[HIDDEN_ACCOUNTS] = it }
                if (NEW_CONTACT_ACCOUNT !in prefs) old[NEW_CONTACT_ACCOUNT]?.let { prefs[NEW_CONTACT_ACCOUNT] = it }
            }
            store.edit { prefs ->
                prefs.remove(HIDDEN_ACCOUNTS)
                prefs.remove(NEW_CONTACT_ACCOUNT)
                // Whether the contacts were refused is only known anew: on another phone it would be wrong.
                prefs.remove(CONTACTS_DENIED)
            }
        }
    }

    /** What [read] finds about Accounts, all of which is in [phone] from the first look on. */
    private fun <T> ofAccounts(read: (Preferences) -> T): Flow<T> = flow {
        moveAccounts()
        emitAll(phone.data.map(read))
    }

    private suspend fun editAccounts(change: (MutablePreferences) -> Unit) {
        moveAccounts()
        phone.edit { change(it) }
    }

    private fun Preferences.nameOrder(key: Preferences.Key<String>): NameOrder =
        NameOrder.entries.firstOrNull { it.name == this[key] } ?: NameOrder.FIRST_LAST

    private companion object {
        val SORT_ORDER = stringPreferencesKey("sort_order")
        val DISPLAY_ORDER = stringPreferencesKey("display_order")
        val HIDDEN_ACCOUNTS = stringSetPreferencesKey("hidden_accounts")
        val NEW_CONTACT_ACCOUNT = stringPreferencesKey("new_contact_account")
        val DISMISSED_PAIRS = stringSetPreferencesKey("dismissed_pairs")
        val BIRTHDAY_REMINDER = booleanPreferencesKey("birthday_reminder")
        val REMINDER_MINUTE = intPreferencesKey("reminder_minute")
        val REMINDED_ON = longPreferencesKey("reminded_on")
        val BIRTHDAYS_CHECKED_ON = longPreferencesKey("birthdays_checked_on")
        val REMINDER_RETRIES_ON = longPreferencesKey("reminder_retries_on")
        val REMINDER_RETRIES = intPreferencesKey("reminder_retries")
        val ADDRESS_SEARCH = booleanPreferencesKey("address_search")
        val CONTACTS_DENIED = booleanPreferencesKey("contacts_denied")
    }
}
