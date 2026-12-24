package eu.clearcontacts.app.ui.list

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.SearchHit
import eu.clearcontacts.app.core.SearchIndex
import eu.clearcontacts.app.core.withoutAccounts
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.data.deviceCountryCode
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

/** What was found for [query]. */
data class SearchResult(val query: String, val hits: List<SearchHit>)

/** Everything the list shows; [content] is null until the contacts are read. */
data class ListState(
    val content: ListContent? = null,
    val displayOrder: NameOrder = NameOrder.FIRST_LAST,
    /** Null while nothing is searched for. */
    val search: SearchResult? = null,
    /** There are contacts, but only in hidden Accounts. */
    val allHidden: Boolean = false,
    /** The contacts cannot be read, and there are none from before. */
    val isUnreadable: Boolean = false,
)

/** The visible Contacts and their index, which is only built anew when they change. */
private class Visible(val contacts: List<Contact>, countryCode: String, val allHidden: Boolean) {
    val index = SearchIndex(contacts, countryCode)
}

private const val QUERY = "query"

/** Lists only the Contacts that it [accepts]. */
class ListViewModel @JvmOverloads constructor(
    application: Application,
    private val saved: SavedStateHandle,
    private val accepts: (Contact) -> Boolean = { true },
) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp

    private val typed = mutableStateOf(saved.get<String>(QUERY).orEmpty())

    /** Text of the search field. It is still there if Android has ended the app in the background. */
    var query: String
        get() = typed.value
        set(text) {
            typed.value = text
            saved[QUERY] = text
        }

    // The settings emit all values whenever one of them changes.
    private val visible = combine(
        app.contacts.filterIsInstance<ContactsState.Ready>().distinctUntilChanged(),
        app.settings.hiddenAccounts.distinctUntilChanged(),
    ) { state, hidden ->
        val contacts = state.contacts.withoutAccounts(hidden)
        Visible(contacts.filter(accepts), deviceCountryCode(application), allHidden = contacts.isEmpty() && state.contacts.isNotEmpty())
    }

    private val sorted = combine(visible, app.settings.sortOrder.distinctUntilChanged()) { visible, sort ->
        visible to listContent(visible.contacts, sort, Locale.getDefault())
    }

    private val shown = combine(
        sorted,
        app.settings.displayOrder.distinctUntilChanged(),
        snapshotFlow { query.trim() },
    ) { (visible, content), displayOrder, query ->
        ListState(
            content = content,
            displayOrder = displayOrder,
            search = if (query.isEmpty()) null else SearchResult(query, content.sorted(visible.index.find(query))),
            allHidden = visible.allHidden,
        )
    }

    val state: StateFlow<ListState> = combine(shown.onStart { emit(ListState()) }, app.contacts) { shown, contacts ->
        if (contacts == ContactsState.Unreadable) ListState(isUnreadable = true) else shown
        // Lazily: collected for as long as the screen exists, so that coming back does not start anew.
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Lazily, ListState())

    /** Reads the contacts again. */
    fun retry() = app.reader.retry()
}
