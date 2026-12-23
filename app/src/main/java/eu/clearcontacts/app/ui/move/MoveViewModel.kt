package eu.clearcontacts.app.ui.move

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.data.MoveState
import eu.clearcontacts.app.ui.permission.canWriteContacts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** Lets the user choose where a Contact goes; the move itself outlives the screen, see [eu.clearcontacts.app.data.Moves]. */
class MoveViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp

    /** What the user has seen last. */
    private var seen: MoveState = MoveState.Idle

    private var isOpened = false

    val state: StateFlow<MoveState> = app.moves.state
    val hiddenAccounts: StateFlow<Set<String>> = app.settings.hiddenAccounts.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Belongs to one preview only: the next one can be of a Contact that is somewhere else by then. */
    private val chosen = MutableStateFlow<Pair<MoveState, AccountRef?>>(MoveState.Idle to null)
    val target: StateFlow<AccountRef?> = combine(state, chosen) { shown, (preview, target) -> if (preview === shown) target else null }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Reads the Contact with the Raw contact [rawId], once. A move that is running or has not been seen yet is shown instead. */
    fun open(rawId: Long) {
        if (isOpened) return
        isOpened = true
        app.moves.open(rawId)
    }

    fun retry(rawId: Long) {
        app.moves.open(rawId)
    }

    fun choose(preview: MoveState.Preview, target: AccountRef) {
        chosen.value = preview to target
    }

    /** The user agrees to move the Contact of [preview] to what is chosen for it. */
    fun start(preview: MoveState.Preview) {
        val target = chosen.value.takeIf { it.first === preview }?.second ?: return
        if (app.canWriteContacts()) app.moves.start(preview, target)
    }

    fun stop() = app.moves.stop()

    /** The screen is in front and shows [state]. If another Move screen on top of it has taken its Contact away, that is read again. */
    fun onSeen(state: MoveState, rawId: Long) {
        seen = state
        if (isOpened && app.moves.state.value == MoveState.Idle) app.moves.open(rawId)
    }

    /** The screen is left for good. What came after [seen] stays for whoever opens it next. */
    override fun onCleared() = app.moves.close(seen)
}
