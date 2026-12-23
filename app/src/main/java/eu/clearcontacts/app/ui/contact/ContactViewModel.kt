package eu.clearcontacts.app.ui.contact

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.withoutRawContacts
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.ContactRead
import eu.clearcontacts.app.data.ContactReader
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.data.deviceCountryCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What the contact screen shows. */
sealed interface ContactScreenState {
    data object Loading : ContactScreenState

    /** The Contact was deleted, here or in another app. */
    data object Gone : ContactScreenState

    /** The user has just deleted the Contact in this app. */
    data object Deleting : ContactScreenState
    data object NoPermission : ContactScreenState

    /** The Contact cannot be read right now and was not shown before. */
    data object Unreadable : ContactScreenState
    data class Shown(
        val contact: Contact,
        val displayOrder: NameOrder,
        val targets: Map<QuickAction, List<String>>,
        val accounts: List<AccountInfo>,
        val isStarred: Boolean = contact.isStarred,
    ) : ContactScreenState
}

/** Shows the whole Contact, also what is in hidden Accounts. */
class ContactViewModel(
    application: Application,
    contactId: Long,
    lookupKey: String,
    private val reader: ContactReader = (application as ClearContactsApp).reader,
) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp

    // Android gives a Contact another id when it is linked; these are the latest known.
    private var id = contactId
    private var key = lookupKey

    /** What the user has just made of the star, until the Contact was read with it. */
    private val newStar = MutableStateFlow<Boolean?>(null)

    private val contact = combine(
        app.contacts,
        app.settings.displayOrder.distinctUntilChanged(),
    ) { state, displayOrder ->
        when (state) {
            ContactsState.Loading -> ContactScreenState.Loading
            ContactsState.NoPermission -> ContactScreenState.NoPermission
            ContactsState.Unreadable -> ContactScreenState.Unreadable
            is ContactsState.Ready -> follow(state.contacts, displayOrder)
        }
    }

    val state: StateFlow<ContactScreenState> = combine(contact, newStar) { state, star ->
        if (state is ContactScreenState.Shown && star != null) state.copy(isStarred = star) else state
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ContactScreenState.Loading)

    /** Makes the Contact a Favorite, with all its parts, or no longer one. A second tap while that is going on does nothing. */
    fun switchStar(onFailed: () -> Unit) {
        val now = state.value as? ContactScreenState.Shown ?: return
        if (!newStar.compareAndSet(null, !now.isStarred)) return
        // Not in the scope of the screen, so that it comes to its end if that is left at once.
        app.scope.launch(Dispatchers.Main.immediate) {
            val result = app.writer.setStarred(now.contact.id, !now.isStarred)
            if (result is WriteResult.Done) app.reader.reload() else onFailed()
            newStar.value = null
        }
    }

    /** Separates all parts of the Contact from each other. [onDone] gets the result and the ids of the parts. */
    fun unlink(onDone: (WriteResult, List<Long>) -> Unit) {
        val rawIds = shown?.contact?.raws?.map { it.id }.orEmpty()
        // Not in the scope of the screen: the way back has to be offered even if that is left at once.
        if (rawIds.size > 1) app.scope.launch(Dispatchers.Main.immediate) { onDone(app.writer.setLinked(rawIds, linked = false), rawIds) }
    }

    /** The Contact after this app has moved it; null if it has not. Its old id and key lead nowhere, or to a namesake. */
    private suspend fun moved(): Contact? = shown?.contact?.raws.orEmpty().firstNotNullOfOrNull { raw ->
        val newId = generateSequence(raw.id) { app.moving.newIds[it] }.last()
        if (newId == raw.id) null else (reader.loadByRaw(newId) as? ContactRead.Found)?.contact
    }

    /** What was shown last; stays if the Contact cannot be read for a while. */
    private var shown: ContactScreenState.Shown? = null

    /** Shows the Contact in [contacts], or wherever Android has it by now. */
    private suspend fun follow(contacts: List<Contact>, displayOrder: NameOrder): ContactScreenState {
        val contact = contacts.firstOrNull { it.id == id } ?: run {
            val found = moved() ?: when (val read = reader.find(id, key)) {
                is ContactRead.Found -> read.contact
                ContactRead.Gone -> return ContactScreenState.Gone
                ContactRead.Failed -> shown?.contact ?: return ContactScreenState.Unreadable
            }
            // Android does not know yet what is about to be deleted.
            listOf(found).withoutRawContacts(app.pendingDelete.hidden.value).firstOrNull() ?: return ContactScreenState.Deleting
        }
        id = contact.id
        key = contact.lookupKey
        return ContactScreenState.Shown(contact, displayOrder, quickTargets(contact, deviceCountryCode(app)), app.accounts.all()).also { shown = it }
    }
}
