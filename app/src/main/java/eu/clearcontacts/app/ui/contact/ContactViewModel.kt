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
        /** The Raw contact that this is about, also if its Contact gets another id or loses its other parts. */
        val rawId: Long,
        val displayOrder: NameOrder,
        val targets: Map<QuickAction, List<String>>,
        val accounts: List<AccountInfo>,
        val isStarred: Boolean = contact.isStarred,
    ) : ContactScreenState
}

/**
 * Shows the whole Contact that the Raw contact [rawId] belongs to, also what is in hidden Accounts. If that one is not there
 * any more, [contactId] and [lookupKey] lead to it.
 */
class ContactViewModel(
    application: Application,
    private val contactId: Long,
    private val lookupKey: String,
    rawId: Long,
    private val reader: ContactReader = (application as ClearContactsApp).reader,
) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp

    /** The Raw contact that this screen stays with. The id of the Contact may be somebody else's after linking and separating. */
    private var anchor = rawId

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
            val result = app.writer.setStarred(now.rawId, !now.isStarred)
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

    /** What was shown last; stays if the Contact cannot be read for a while. */
    private var shown: ContactScreenState.Shown? = null

    /**
     * Shows the Contact that the [anchor] belongs to by now, whatever id Android has given it. If that is gone, the one of
     * another part that was shown with it. Never another Contact, such as one that was linked with this one.
     */
    private suspend fun follow(contacts: List<Contact>, displayOrder: NameOrder): ContactScreenState {
        val known = (listOf(anchor) + shown?.contact?.raws.orEmpty().map { it.id }).map(app.moving::latestId).distinct()
        val contact = contacts.withRaw(known.first()) ?: run {
            var read = reader.loadByFirst(known)
            // A sync may have made it anew since it was asked for, but not under the user's eyes.
            if (read == ContactRead.Gone && shown == null) read = reader.find(contactId, lookupKey)
            val found = when (read) {
                is ContactRead.Found -> read.contact
                ContactRead.Gone -> return ContactScreenState.Gone
                ContactRead.Failed -> shown?.contact ?: return ContactScreenState.Unreadable
            }
            // Android does not know yet what is about to be deleted.
            listOf(found).withoutRawContacts(app.pendingDelete.hidden.value).firstOrNull() ?: return ContactScreenState.Deleting
        }
        anchor = contact.anchor(known)
        return ContactScreenState.Shown(contact, anchor, displayOrder, quickTargets(contact, deviceCountryCode(app)), app.accounts.all()).also { shown = it }
    }
}
