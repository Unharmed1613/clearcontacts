package eu.clearcontacts.app

import android.app.Application
import eu.clearcontacts.app.core.withoutRawContacts
import eu.clearcontacts.app.data.Accounts
import eu.clearcontacts.app.data.ContactReader
import eu.clearcontacts.app.data.ContactWriter
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.data.PendingDelete
import eu.clearcontacts.app.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/** Holds what lives as long as the process. */
class ClearContactsApp : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val reader by lazy { ContactReader(this, scope) }
    val accounts by lazy { Accounts(this) }
    val writer by lazy { ContactWriter(contentResolver, accounts) }
    val settings by lazy { Settings(this) }
    val pendingDelete by lazy { PendingDelete(scope) { rawIds -> writer.delete(rawIds).also { reader.reload() } } }

    /** The phone's contacts as every screen shows them: without those that are being deleted. */
    val contacts: Flow<ContactsState> by lazy {
        combine(reader.state, pendingDelete.hidden) { _, _ ->
            // Asked for anew and in this order: a deleted contact is only un-hidden after it is gone from the
            // reader's state, but the two changes may arrive here the other way round.
            val hidden = pendingDelete.hidden.value
            when (val state = reader.state.value) {
                is ContactsState.Ready -> ContactsState.Ready(state.contacts.withoutRawContacts(hidden))
                else -> state
            }
        }
    }
}
