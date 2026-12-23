package eu.clearcontacts.app.ui.birthdays

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.Upcoming
import eu.clearcontacts.app.core.sortedByTitle
import eu.clearcontacts.app.core.unreadableBirthdays
import eu.clearcontacts.app.core.upcoming
import eu.clearcontacts.app.core.withoutAccounts
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.data.clockChanges
import eu.clearcontacts.app.data.today
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn

/** What the list of the birthdays shows. */
sealed interface BirthdaysState {
    data object Loading : BirthdaysState
    data object NoPermission : BirthdaysState

    /** The contacts cannot be read, and there are none from before. */
    data object Unreadable : BirthdaysState

    /** Those of [today] and all that come [later]; [unreadable] are the Contacts whose birthday is no date. */
    data class Ready(val today: List<Upcoming>, val later: List<Upcoming>, val unreadable: List<Contact>, val displayOrder: NameOrder) : BirthdaysState
}

class BirthdaysViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp

    val state: StateFlow<BirthdaysState> = combine(
        app.contacts.distinctUntilChanged(),
        app.settings.hiddenAccounts.distinctUntilChanged(),
        app.settings.sortOrder.distinctUntilChanged(),
        app.settings.displayOrder.distinctUntilChanged(),
        today(application.clockChanges()),
    ) { state, hidden, sort, displayOrder, today ->
        when (state) {
            ContactsState.Loading -> BirthdaysState.Loading
            ContactsState.NoPermission -> BirthdaysState.NoPermission
            ContactsState.Unreadable -> BirthdaysState.Unreadable
            is ContactsState.Ready -> {
                val contacts = state.contacts.withoutAccounts(hidden).sortedByTitle(sort, Locale.getDefault())
                val (now, later) = upcoming(contacts, today).partition { it.date == today }
                BirthdaysState.Ready(now, later, unreadableBirthdays(contacts), displayOrder)
            }
        }
        // Ends as soon as nobody looks, so that whoever comes back finds the right day.
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(), BirthdaysState.Loading)

    /** Reads the contacts again. */
    fun retry() = app.reader.retry()
}
