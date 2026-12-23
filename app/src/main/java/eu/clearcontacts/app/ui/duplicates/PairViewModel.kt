package eu.clearcontacts.app.ui.duplicates

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.data.PairRead
import eu.clearcontacts.app.data.WriteResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the view of a pair shows; [pair] is null until it is read. */
data class PairState(
    val pair: PairRead? = null,
    val displayOrder: NameOrder = NameOrder.FIRST_LAST,
    /** The kinds of the choices for which the value of the Contact that is removed was chosen. */
    val takenFromOther: Set<String> = emptySet(),
    /** One of the two has changed since the user saw them first. */
    val hasChanged: Boolean = false,
    /** Why the last attempt to link or merge did not work. */
    @param:StringRes val problem: Int? = null,
    /** The last attempt to read them again has failed. */
    val isUnreadable: Boolean = false,
) {
    /** All that there is to say about what has not worked. */
    val problems: List<Int> get() = listOfNotNull(problem, if (isUnreadable) R.string.pair_unreadable else null).distinct()

    val found: PairRead.Found? get() = pair as? PairRead.Found

    /** For [eu.clearcontacts.app.core.MergePlan.changesWith]. */
    val chosen: Map<String, DataRow> get() = found?.plan?.choices.orEmpty().filter { it.mimeType in takenFromOther }.associate { it.mimeType to it.b }
}

/** What makes a difference to the user: the names of the Accounts change with the language. */
private fun PairRead.withoutLabels() = if (this is PairRead.Found) copy(accounts = accounts.map { it.copy(label = "") }) else this

/** Shows the pair that [read] gives. */
class PairViewModel(private val read: suspend () -> PairRead, private val displayOrder: suspend () -> NameOrder) : ViewModel() {
    constructor(app: ClearContactsApp, rawA: Long, rawB: Long) : this({ app.pairs.read(rawA, rawB) }, { app.settings.displayOrder.first() })

    private val mutableState = MutableStateFlow(PairState())
    val state: StateFlow<PairState> = mutableState.asStateFlow()
    private var reading: Job? = null

    /** Something was refused because of a change, which the user has not been told yet. */
    private var isRefused = false
    private var isLeft = false

    /**
     * Shows why linking or merging has not worked, for which [failure] is the text unless something has changed. The text
     * is returned if this is not shown any more, so that it has to be told elsewhere.
     */
    fun onResult(result: WriteResult, @StringRes failure: Int): Int? {
        when {
            result is WriteResult.Done -> Unit
            isLeft -> return if (result == WriteResult.Conflict) R.string.pair_conflict else failure
            result == WriteResult.Conflict -> {
                isRefused = true
                refresh()
            }
            else -> tell(failure)
        }
        return null
    }

    override fun onCleared() {
        isLeft = true
    }

    /** Reads both again. What was chosen only stays if nothing has changed. */
    fun refresh() {
        reading?.cancel()
        reading = viewModelScope.launch {
            val displayOrder = displayOrder()
            val pair = read()
            // What was read before is still worth showing, but nobody knows whether it has changed.
            if (pair == PairRead.Failed && state.value.found != null) return@launch mutableState.update { it.copy(isUnreadable = true) }
            val wasRefused = isRefused
            isRefused = false
            mutableState.update { known ->
                when {
                    // What was chosen stays, but the names of the Accounts may be in another language now.
                    known.pair?.withoutLabels() == pair.withoutLabels() -> known.copy(pair = pair, hasChanged = known.hasChanged || wasRefused, isUnreadable = false)
                    // Why the last attempt was refused is still worth knowing.
                    else -> PairState(pair, displayOrder, hasChanged = known.found != null, problem = known.problem)
                }
            }
        }
    }

    fun choose(mimeType: String, isOther: Boolean) =
        mutableState.update { it.copy(takenFromOther = if (isOther) it.takenFromOther + mimeType else it.takenFromOther - mimeType) }

    fun tell(@StringRes problem: Int?) = mutableState.update { it.copy(problem = problem) }
}
