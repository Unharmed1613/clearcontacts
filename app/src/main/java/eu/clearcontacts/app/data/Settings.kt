package eu.clearcontacts.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.dismissalKeysWith
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

/** A damaged settings file is replaced by the defaults instead of breaking every read. */
private val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** What only makes sense on this phone, because it names Raw contacts by their ids. It is not backed up, unlike the settings. */
private object PhoneStore {
    private var store: DataStore<Preferences>? = null

    @Synchronized
    fun of(context: Context): DataStore<Preferences> = store ?: PreferenceDataStoreFactory.create(ReplaceFileCorruptionHandler { emptyPreferences() }) {
        File(context.applicationContext.noBackupFilesDir, "phone.preferences_pb")
    }.also { store = it }
}

/** App settings in DataStore; [phone] is for those that must not come along to another phone. */
class Settings(private val store: DataStore<Preferences>, private val phone: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.settingsStore, PhoneStore.of(context))

    /** By which part of the name the list is sorted. */
    val sortOrder: Flow<NameOrder> = store.data.map { it.nameOrder(SORT_ORDER) }

    /** How names are written. */
    val displayOrder: Flow<NameOrder> = store.data.map { it.nameOrder(DISPLAY_ORDER) }

    /** Accounts whose Contacts are not shown, by [AccountRef.key]. */
    val hiddenAccounts: Flow<Set<String>> = store.data.map { it[HIDDEN_ACCOUNTS] ?: emptySet() }

    /** Account for new Contacts; null until one is chosen. */
    val newContactAccount: Flow<AccountRef?> = store.data.map { prefs ->
        prefs[NEW_CONTACT_ACCOUNT]?.let { json ->
            val (name, type, dataSet) = Json.decodeFromString<List<String?>>(json)
            AccountRef(name, type, dataSet)
        }
    }

    /** True once the user refused to share the contacts, until access is granted. */
    val contactsDenied: Flow<Boolean> = store.data.map { it[CONTACTS_DENIED] ?: false }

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

    suspend fun setHiddenAccounts(accounts: Set<String>) { store.edit { it[HIDDEN_ACCOUNTS] = accounts } }

    /** Hides or shows one Account, by [AccountRef.key]. */
    suspend fun setAccountHidden(account: String, hidden: Boolean) {
        store.edit { prefs ->
            val before = prefs[HIDDEN_ACCOUNTS].orEmpty()
            prefs[HIDDEN_ACCOUNTS] = if (hidden) before + account else before - account
        }
    }

    suspend fun setNewContactAccount(account: AccountRef?) {
        store.edit { prefs ->
            if (account == null) {
                prefs.remove(NEW_CONTACT_ACCOUNT)
            } else {
                // The Device account has a key too, so it differs from "not chosen" (no entry).
                prefs[NEW_CONTACT_ACCOUNT] = account.key
            }
        }
    }

    suspend fun setContactsDenied(denied: Boolean) { store.edit { it[CONTACTS_DENIED] = denied } }

    private fun Preferences.nameOrder(key: Preferences.Key<String>): NameOrder =
        NameOrder.entries.firstOrNull { it.name == this[key] } ?: NameOrder.FIRST_LAST

    private companion object {
        val SORT_ORDER = stringPreferencesKey("sort_order")
        val DISPLAY_ORDER = stringPreferencesKey("display_order")
        val HIDDEN_ACCOUNTS = stringSetPreferencesKey("hidden_accounts")
        val NEW_CONTACT_ACCOUNT = stringPreferencesKey("new_contact_account")
        val DISMISSED_PAIRS = stringSetPreferencesKey("dismissed_pairs")
        val CONTACTS_DENIED = booleanPreferencesKey("contacts_denied")
    }
}
