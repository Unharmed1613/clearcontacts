package eu.clearcontacts.app.ui.transfer

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.data.ImportState
import eu.clearcontacts.app.ui.permission.canWriteContacts
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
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
