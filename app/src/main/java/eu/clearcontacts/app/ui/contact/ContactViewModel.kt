package eu.clearcontacts.app.ui.contact

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.isNamedLike
import eu.clearcontacts.app.core.withoutRawContacts
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.ContactRead
import eu.clearcontacts.app.data.ContactReader
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.data.deviceCountryCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How long the screen may take to show a star that was read. */
private const val SHOW_TIMEOUT_MS = 5_000L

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
        /** What the screen lists of the Contact; see [shownParts]. */
        val parts: List<RawContact>,
        val isStarred: Boolean = contact.isStarred,
    ) : ContactScreenState
}

/**
 * Shows the whole Contact that the Raw contact [rawId] belongs to, also what is in hidden Accounts. It stays with that one if
 * the parts are separated or if this app moves it, also after Android has ended the app, which [saved] is for.
 */
class ContactViewModel(
    application: Application,
    rawId: Long,
    saved: SavedStateHandle,
    private val reader: ContactReader = (application as ClearContactsApp).reader,
) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp

    /** The id of the Contact and its lookup key may be somebody else's after linking and separating. */
    private val opened = OpenedRaw(saved, rawId, app.moving::latestId)

    init {
        // Also while another screen is on top, such as the one that moves the Contact.
        viewModelScope.launch { combine(app.moving.newIds, opened.anchor) { _, _ -> }.collect { opened.save() } }
    }

    private val star = StarSwitch(
        write = { app.writer.setStarred(opened.id, it) },
        read = {
            app.reader.reload()
            (reader.loadByRaw(opened.id) as? ContactRead.Found)?.contact?.isStarred
        },
        // Not for ever: the screen may have been left for good.
        awaitShown = { star -> withTimeoutOrNull(SHOW_TIMEOUT_MS) { state.first { (it as? ContactScreenState.Shown)?.contact?.isStarred == star } } },
    )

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

    val state: StateFlow<ContactScreenState> = combine(contact, star.wish) { state, star ->
        if (state is ContactScreenState.Shown && star != null) state.copy(isStarred = star) else state
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ContactScreenState.Loading)

    /** Makes the Contact a Favorite, with all its parts, or no longer one. While that is going on, the last tap counts. */
    fun switchStar(onFailed: () -> Unit) {
        val now = state.value as? ContactScreenState.Shown ?: return
        if (!star.tap(now.contact.isStarred)) return
        // Not in the scope of the screen, so that it comes to its end if that is left at once.
        app.scope.launch(Dispatchers.Main.immediate) { if (!star.run()) onFailed() }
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
     * Shows the Contact that [opened] belongs to by now, whatever id Android has given it. If that part is gone, the one of
     * another part that was shown with it, if it has the same name. Never another Contact, such as one that was linked with this one.
     */
    private suspend fun follow(contacts: List<Contact>, displayOrder: NameOrder): ContactScreenState {
        val known = opened.known(shown?.contact)
        val found = when (val read = contacts.follow(known, shown?.contact, reader::loadByRaw)) {
            is ContactRead.Found -> read.contact
            ContactRead.Gone -> return ContactScreenState.Gone
            ContactRead.Failed -> shown?.contact ?: return ContactScreenState.Unreadable
        }
        // Android does not know yet what is about to be deleted.
        val contact = listOf(found).withoutRawContacts(app.pendingDelete.hidden.value).firstOrNull() ?: return ContactScreenState.Deleting
        // Nor may the rest stand in for the part that this is about, if it is somebody else.
        val isMeant = contact.raws.any { it.id == known.first() } || shown?.contact?.let(contact::isNamedLike) == true
        if (!isMeant) return ContactScreenState.Deleting
        val rawId = contact.anchor(known)
        opened.stayWith(rawId)
        val countryCode = deviceCountryCode(app)
        val accounts = app.accounts.all()
        return ContactScreenState.Shown(contact, rawId, displayOrder, quickTargets(contact, countryCode), accounts, shownParts(contact.raws, accounts, countryCode))
            .also { shown = it }
    }
}
