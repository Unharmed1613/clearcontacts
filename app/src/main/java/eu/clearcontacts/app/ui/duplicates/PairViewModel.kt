package eu.clearcontacts.app.ui.duplicates

import android.app.Application
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.data.PairRead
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
) {
    val found: PairRead.Found? get() = pair as? PairRead.Found

    /** For [eu.clearcontacts.app.core.MergePlan.changesWith]. */
    val chosen: Map<String, DataRow> get() = found?.plan?.choices.orEmpty().filter { it.mimeType in takenFromOther }.associate { it.mimeType to it.b }
}

/** Reads the pair of the Contacts with the Raw contacts [rawA] and [rawB]. */
class PairViewModel(application: Application, private val rawA: Long, private val rawB: Long) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp
    private val mutableState = MutableStateFlow(PairState())
    val state: StateFlow<PairState> = mutableState.asStateFlow()
    private var reading: Job? = null

    /** Something was refused because of a change, which the user has not been told yet. */
    private var isRefused = false

    /** Nothing was written because one of the two has changed. */
    fun onConflict() {
        isRefused = true
        refresh()
    }

    /** Reads both again. What was chosen only stays if nothing has changed. */
    fun refresh() {
        reading?.cancel()
        reading = viewModelScope.launch {
            val displayOrder = app.settings.displayOrder.first()
            val pair = app.pairs.read(rawA, rawB)
            val wasRefused = isRefused
            isRefused = false
            mutableState.update { before ->
                when {
                    before.pair == pair -> before.copy(hasChanged = before.hasChanged || wasRefused)
                    // Still worth showing.
                    pair == PairRead.Failed && before.found != null -> before.copy(hasChanged = before.hasChanged || wasRefused)
                    else -> PairState(pair, displayOrder, hasChanged = before.found != null)
                }
            }
        }
    }

    fun choose(mimeType: String, isOther: Boolean) =
        mutableState.update { it.copy(takenFromOther = if (isOther) it.takenFromOther + mimeType else it.takenFromOther - mimeType) }

    fun tell(@StringRes problem: Int?) = mutableState.update { it.copy(problem = problem) }
}
