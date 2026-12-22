package eu.clearcontacts.app.ui.duplicates

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.DuplicatePair
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.commonValues
import eu.clearcontacts.app.core.dismissalKeys
import eu.clearcontacts.app.core.findDuplicates
import eu.clearcontacts.app.core.withoutAccounts
import eu.clearcontacts.app.data.CleanupSession
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.data.PairRead
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.data.deviceCountryCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface DuplicatesState {
    data object Searching : DuplicatesState
    data object NoPermission : DuplicatesState

    /** [common] are values that too many share, [dismissed] the keys of pairs that the user does not want to see. */
    data class Found(val pairs: List<DuplicatePair>, val common: List<String>, val dismissed: Set<String>, val dismissedCount: Int, val displayOrder: NameOrder) : DuplicatesState
}

/** One visit of the Duplicates, with the view of a single pair. Its Safety copy lasts as long as this. */
class DuplicatesViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp
    private val session = CleanupSession()

    // Finding all of them takes longer than leaving some out, and only depends on the Contacts.
    private val all = combine(app.contacts.distinctUntilChanged(), app.settings.hiddenAccounts.distinctUntilChanged()) { state, hidden ->
        when (state) {
            ContactsState.Loading -> DuplicatesState.Searching
            ContactsState.NoPermission -> DuplicatesState.NoPermission
            is ContactsState.Ready -> {
                val contacts = state.contacts.withoutAccounts(hidden)
                val countryCode = deviceCountryCode(app)
                DuplicatesState.Found(findDuplicates(contacts, emptySet(), countryCode), commonValues(contacts, countryCode), emptySet(), 0, NameOrder.FIRST_LAST)
            }
        }
    }

    val state: StateFlow<DuplicatesState> =
        combine(all, app.settings.dismissedPairs, app.settings.displayOrder.distinctUntilChanged()) { found, dismissed, displayOrder ->
            if (found !is DuplicatesState.Found) return@combine found
            val (hidden, pairs) = found.pairs.partition { pair -> dismissalKeys(pair.a, pair.b).any { it in dismissed } }
            found.copy(
                pairs = pairs,
                dismissed = hidden.flatMap { dismissalKeys(it.a, it.b) }.toSet(),
                dismissedCount = hidden.size,
                displayOrder = displayOrder,
            )
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Lazily, DuplicatesState.Searching)

    private val mutableIsBusy = MutableStateFlow(false)

    /** Two Contacts are being linked or merged. */
    val isBusy: StateFlow<Boolean> = mutableIsBusy.asStateFlow()

    /** Links all parts of [pair]; [onDone] gets the result. */
    fun link(pair: PairRead.Found, onDone: (WriteResult) -> Unit) = work(pair, onDone) {
        app.writer.setLinked((pair.a.raws + pair.b.raws).map { it.id }, linked = true)
    }

    /** Merges [pair] as its plan says, with what was [chosen]. If it is not as the user has seen it any more, that is a conflict. */
    fun merge(pair: PairRead.Found, chosen: Map<String, DataRow>, onDone: (WriteResult) -> Unit) = work(pair, onDone) {
        val plan = pair.plan ?: return@work WriteResult.Conflict
        // The versions tell of every change to the two themselves, but not of a Link with a third.
        if (app.pairs.read(plan.keep.id, plan.remove.id).isLike(pair)) app.bulkActions.merge(plan, chosen, session) else WriteResult.Conflict
    }

    /** Suggests all pairs again that the user has dismissed. */
    fun bringBack(keys: Set<String>) {
        viewModelScope.launch { app.settings.restorePairs(keys) }
    }

    /** The Raw contacts of what was linked or merged during this visit. */
    private val settled = mutableSetOf<Long>()

    /** Whether the Contact with the Raw contact [rawId] is not what it was because of what the user did here. */
    fun hasSettled(rawId: Long): Boolean = rawId in settled

    private fun work(pair: PairRead.Found, onDone: (WriteResult) -> Unit, change: suspend () -> WriteResult) {
        // A second tap must not write again.
        if (!mutableIsBusy.compareAndSet(expect = false, update = true)) return
        // Not in the scope of the visit: how it went has to be told even if that is over by then.
        app.scope.launch(Dispatchers.Main.immediate) {
            val result = try {
                change()
            } finally {
                mutableIsBusy.value = false
            }
            if (result is WriteResult.Done) settled += (pair.a.raws + pair.b.raws).map { it.id }
            onDone(result)
        }
    }
}

/** Whether both would be merged in the same way; the order in which they were read does not count. */
private fun PairRead.isLike(other: PairRead.Found) = this is PairRead.Found && plan == other.plan
