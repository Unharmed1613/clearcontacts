package eu.clearcontacts.app.ui.trash

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.ComparisonFailedException
import eu.clearcontacts.app.data.PutBack
import eu.clearcontacts.app.data.TrashEntry
import eu.clearcontacts.app.data.logProblem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** [entries] is null until they are known. While it [isClearing], nothing else can be asked for. */
data class TrashState(val entries: List<TrashEntry>? = null, val isClearing: Boolean = false)

class TrashViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp
    private val mutableState = MutableStateFlow(TrashState())
    val state: StateFlow<TrashState> = mutableState.asStateFlow()

    init {
        // At once, and whenever a deletion that could still be undone has been carried out.
        viewModelScope.launch { app.pendingDelete.hidden.collect { load() } }
    }

    fun refresh() {
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        val entries = withContext(Dispatchers.IO) { app.trash.entries() }
        mutableState.update { it.copy(entries = entries) }
    }

    /** Deletes [entries], those that the user was asked about, for good. */
    fun clear(entries: List<TrashEntry>) {
        if (state.value.isClearing) return
        mutableState.update { it.copy(isClearing = true) }
        // Not in the scope of the screen, so that it comes to its end if that is left.
        app.scope.launch {
            app.trashRestore.deleteForGood(entries)
            load()
            mutableState.update { it.copy(isClearing = false) }
        }
    }
}

/**
 * One entry of the Trash. [entry] is null until it is known, or if it [isGone]. While it [isBusy], nothing else can be asked for.
 * [isChoosing] asks where the Contact is to go. [outcome] is what came of restoring it, [isDeleted] that it was deleted for good.
 */
data class TrashEntryState(
    val entry: TrashEntry? = null,
    val isGone: Boolean = false,
    val accounts: List<AccountInfo> = emptyList(),
    val isBusy: Boolean = false,
    val isChoosing: Boolean = false,
    val outcome: Result<PutBack>? = null,
    val isDeleted: Boolean = false,
)

class TrashEntryViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp
    private val mutableState = MutableStateFlow(TrashEntryState())
    val state: StateFlow<TrashEntryState> = mutableState.asStateFlow()
    private var fileName: String? = null

    /** Shows the entry in the file [name], once. */
    fun open(name: String) {
        if (fileName != null) return
        fileName = name
        viewModelScope.launch {
            val entry = withContext(Dispatchers.IO) { app.trash.entry(name) }
            val accounts = app.accounts.all()
            mutableState.update { it.copy(entry = entry, isGone = entry == null, accounts = accounts) }
        }
    }

    /** Restores the Contact, after asking for an Account if that is needed and there is no [target] yet. */
    fun putBack(target: AccountRef? = null) = run { entry ->
        if (target == null && needsTarget(entry)) {
            val accounts = app.accounts.all()
            mutableState.update { it.copy(isChoosing = true, accounts = accounts) }
        } else {
            val outcome = app.trashRestore.putBack(entry, target)
            mutableState.update { it.copy(outcome = outcome) }
        }
    }

    private suspend fun needsTarget(entry: TrashEntry): Boolean = try {
        app.trashRestore.needsTarget(entry)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Restoring it fails for the same reason, and says so.
        logProblem("Looking for the parts of a deleted contact failed", e)
        false
    }

    fun stopChoosing() = mutableState.update { it.copy(isChoosing = false) }

    /** Another attempt is possible. */
    fun outcomeSeen() = mutableState.update { it.copy(outcome = null) }

    fun deleteForGood() = run { entry ->
        app.trashRestore.deleteForGood(listOf(entry))
        mutableState.update { it.copy(isDeleted = true) }
    }

    /** One at a time, and not in the scope of the screen, so that it comes to its end if that is left. */
    private fun run(block: suspend (TrashEntry) -> Unit) {
        val now = state.value
        val entry = now.entry ?: return
        if (now.isBusy || now.outcome != null || now.isDeleted) return
        mutableState.update { it.copy(isBusy = true, isChoosing = false) }
        app.scope.launch {
            try {
                block(entry)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logProblem("Changing the trash failed", e)
                mutableState.update { it.copy(outcome = Result.failure(ComparisonFailedException(e))) }
            } finally {
                mutableState.update { it.copy(isBusy = false) }
            }
        }
    }
}
