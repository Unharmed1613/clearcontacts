package eu.clearcontacts.app.ui.contact

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.withoutRawContacts
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.data.deviceCountryCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn

/** What the contact screen shows. */
sealed interface ContactScreenState {
    data object Loading : ContactScreenState

    /** The Contact was deleted, here or in another app. */
    data object Gone : ContactScreenState

    /** The user has just deleted the Contact in this app. */
    data object Deleting : ContactScreenState
    data object NoPermission : ContactScreenState
    data class Shown(
        val contact: Contact,
        val displayOrder: NameOrder,
        val targets: Map<QuickAction, List<String>>,
        val accounts: List<AccountInfo>,
    ) : ContactScreenState
}

/** Shows the whole Contact, also what is in hidden Accounts. */
class ContactViewModel(application: Application, contactId: Long, lookupKey: String) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp

    // Android gives a Contact another id when it is linked; these are the latest known.
    private var id = contactId
    private var key = lookupKey

    val state: StateFlow<ContactScreenState> = combine(
        app.contacts,
        app.settings.displayOrder.distinctUntilChanged(),
    ) { state, displayOrder ->
        when (state) {
            ContactsState.Loading -> ContactScreenState.Loading
            ContactsState.NoPermission -> ContactScreenState.NoPermission
            is ContactsState.Ready -> follow(state.contacts, displayOrder)
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ContactScreenState.Loading)

    /** Shows the Contact in [contacts], or wherever Android has it by now. */
    private suspend fun follow(contacts: List<Contact>, displayOrder: NameOrder): ContactScreenState {
        val contact = contacts.firstOrNull { it.id == id } ?: run {
            val found = app.reader.find(id, key) ?: return ContactScreenState.Gone
            // Android does not know yet what is about to be deleted.
            listOf(found).withoutRawContacts(app.pendingDelete.hidden.value).firstOrNull() ?: return ContactScreenState.Deleting
        }
        id = contact.id
        key = contact.lookupKey
        return ContactScreenState.Shown(contact, displayOrder, quickTargets(contact, deviceCountryCode(app)), app.accounts.all())
    }
}
