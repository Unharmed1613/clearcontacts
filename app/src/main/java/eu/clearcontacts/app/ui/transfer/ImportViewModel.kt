package eu.clearcontacts.app.ui.transfer

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.duplicatesOnPhone
import eu.clearcontacts.app.core.matchKeys
import eu.clearcontacts.app.core.withoutAccounts
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.data.ImportState
import eu.clearcontacts.app.data.deviceCountryCode
import eu.clearcontacts.app.data.logProblem
import eu.clearcontacts.app.ui.permission.canWriteContacts
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch

/** Asks where the import goes and starts it; the import itself outlives the screen, see [eu.clearcontacts.app.data.Imports]. */
class ImportViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp
    private val choice = ImportChoice(app::canWriteContacts) { app.accounts.all() to app.accounts.defaultForNew() }

    /** What the user has seen last. */
    private var seen: ImportState = ImportState.Idle

    val state: StateFlow<ImportState> = app.imports.state

    val step: StateFlow<ImportStep> = choice.step(state, app.settings.newContactAccount, app.settings.hiddenAccounts)
        .stateIn(viewModelScope, SharingStarted.Eagerly, ImportStep.Loading)

    /** How many Contacts of the file in the preview may be on the phone already; null as long as that is not known. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val duplicates: StateFlow<Int?> = state.transformLatest { file ->
        emit(null)
        if (file !is ImportState.Preview) return@transformLatest
        val countryCode = deviceCountryCode(app)
        val cards = try {
            // Only what is compared stays in memory, not the photos.
            file.file.cards().map { matchKeys(it.rows, countryCode).keys }.toList()
        } catch (e: IOException) {
            // It is only a hint, and the file may be gone because the import has just begun.
            logProblem("Comparing the file with the contacts failed", e)
            return@transformLatest
        }
        combine(app.contacts, app.settings.hiddenAccounts.distinctUntilChanged()) { contacts, hidden ->
            (contacts as? ContactsState.Ready)?.let { duplicatesOnPhone(cards, it.contacts.withoutAccounts(hidden), countryCode) }
        }.collect { emit(it) }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun refresh() {
        viewModelScope.launch { choice.refresh() }
    }

    fun pick(file: ImportState, account: AccountRef) = choice.pick(file, account)

    /** The user has just given access. Starts nothing: only now it can be shown where the import goes. */
    fun onAccess() {
        // Android tells nobody else that the permission is new.
        app.reader.refresh()
        refresh()
    }

    /** The user agrees to import [preview] into [target]. */
    fun start(preview: ImportState.Preview, target: AccountRef) {
        if (app.canWriteContacts()) app.imports.start(preview, target) else refresh()
    }

    fun stop() = app.imports.stop()

    fun onSeen(state: ImportState) {
        seen = state
    }

    /** The screen is left for good. What came after [seen] stays for whoever opens it next. */
    override fun onCleared() = app.imports.close(seen)
}
