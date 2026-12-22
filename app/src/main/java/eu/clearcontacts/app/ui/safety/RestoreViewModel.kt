package eu.clearcontacts.app.ui.safety

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.data.RestoreState
import eu.clearcontacts.app.ui.permission.canWriteContacts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the user has chosen in one preview: the places of the differences in the copy, and the Account [target] for missing device contacts. */
data class RestoreChoice(val chosen: Set<Int> = emptySet(), val target: AccountRef? = null)

/** Lets the user choose what to restore; the restore itself outlives the screen, see [eu.clearcontacts.app.data.Restores]. */
class RestoreViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp

    /** What the user has seen last. */
    private var seen: RestoreState = RestoreState.Idle

    private var fileName: String? = null

    val state: StateFlow<RestoreState> = app.restores.state
    val hiddenAccounts: StateFlow<Set<String>> = app.settings.hiddenAccounts.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    private val mutableIsGone = MutableStateFlow(false)

    /** Whether there is no such copy any more. */
    val isGone: StateFlow<Boolean> = mutableIsGone.asStateFlow()

    /** Belongs to one preview only: in the next one the same place can be another difference. */
    private val made = MutableStateFlow<Pair<RestoreState, RestoreChoice>>(RestoreState.Idle to RestoreChoice())
    val choice: StateFlow<RestoreChoice> = combine(state, made) { shown, (preview, choice) -> if (preview === shown) choice else RestoreChoice() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, RestoreChoice())

    /** Compares the copy in the file [name], once. A restore that is running or has not been seen yet is shown instead. */
    fun open(name: String) {
        if (fileName != null) return
        fileName = name
        compare()
    }

    fun compare() {
        val name = fileName ?: return
        viewModelScope.launch {
            val copy = withContext(Dispatchers.IO) { app.safetyCopies.list() }.firstOrNull { it.file.name == name }
            if (copy != null) app.restores.open(copy)
            mutableIsGone.value = copy == null
        }
    }

    /** The user has just given access. */
    fun onAccess() {
        // Android tells nobody else that the permission is new.
        app.reader.refresh()
    }

    fun choose(preview: RestoreState.Preview, change: (RestoreChoice) -> RestoreChoice) =
        made.update { (before, choice) -> preview to change(if (before === preview) choice else RestoreChoice()) }

    /** The user agrees to restore what is chosen in [preview]. */
    fun start(preview: RestoreState.Preview) {
        val choice = made.value.takeIf { it.first === preview }?.second ?: return
        if (app.canWriteContacts()) app.restores.start(preview, choice.chosen, choice.target)
    }

    fun stop() = app.restores.stop()

    fun onSeen(state: RestoreState) {
        seen = state
    }

    /** The screen is left for good. What came after [seen] stays for whoever opens it next. */
    override fun onCleared() = app.restores.close(seen)
}
