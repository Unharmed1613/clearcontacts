package eu.clearcontacts.app.ui.history

import android.app.Application
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.ContactRead
import eu.clearcontacts.app.data.Version
import eu.clearcontacts.app.data.VersionResult
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.data.logProblem
import eu.clearcontacts.app.ui.failureText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [versions] is null until they are known. [isLinked] tells that the Contact has several parts, [isGone] that it is not there any
 * more. While it [isBusy], nothing else can be asked for. [problem] is the text that says what has not worked, [outcome] what has.
 */
data class HistoryState(
    val versions: List<Version>? = null,
    val accounts: List<AccountInfo> = emptyList(),
    val isLinked: Boolean = false,
    val isGone: Boolean = false,
    val isBusy: Boolean = false,
    @param:StringRes val problem: Int? = null,
    val outcome: VersionResult.Done? = null,
)

/** The versions of all parts of the Contact that the Raw contact [rawId] belongs to. */
class HistoryViewModel(application: Application, private val rawId: Long) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp
    private val mutableState = MutableStateFlow(HistoryState())
    val state: StateFlow<HistoryState> = mutableState.asStateFlow()

    /** Compares again with what is there now. */
    fun refresh() {
        if (!state.value.isBusy) viewModelScope.launch { load() }
    }

    private suspend fun load() {
        try {
            val raws = when (val read = app.reader.loadByRaw(rawId)) {
                is ContactRead.Found -> read.contact.raws
                ContactRead.Gone -> return mutableState.update { it.copy(isGone = true) }
                ContactRead.Failed -> return mutableState.update { it.copy(problem = R.string.failure_unreadable) }
            }
            val versions = withContext(Dispatchers.IO) { app.historyRestore.versions(raws.map { it.id }) }
            val accounts = app.accounts.all()
            mutableState.update { it.copy(versions = versions, accounts = accounts, isLinked = raws.size > 1, problem = it.problem.takeIf { text -> text != R.string.failure_unreadable }) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logProblem("Reading the versions of a contact failed", e)
            mutableState.update { it.copy(problem = R.string.failure_unreadable) }
        }
    }

    fun putBack(version: Version) {
        val now = state.value
        if (now.isBusy || now.outcome != null) return
        mutableState.update { it.copy(isBusy = true, problem = null) }
        // Not in the scope of the screen, so that it comes to its end if that is left.
        app.scope.launch {
            when (val result = app.historyRestore.putBack(version)) {
                is VersionResult.Done -> mutableState.update { it.copy(outcome = result, isBusy = false) }
                is VersionResult.NotDone -> {
                    load()
                    val text = if (result.reason == WriteResult.Conflict) R.string.history_changed else failureText(result.reason)
                    mutableState.update { it.copy(problem = text, isBusy = false) }
                }
            }
        }
    }
}
