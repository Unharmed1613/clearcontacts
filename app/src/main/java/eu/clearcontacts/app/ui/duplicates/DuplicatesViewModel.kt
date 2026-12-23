package eu.clearcontacts.app.ui.duplicates

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.DuplicatePair
import eu.clearcontacts.app.core.MergePlan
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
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

    /** The contacts cannot be read, and there are none from before. */
    data object Unreadable : DuplicatesState

    /**
     * [common] are values that too many share, [dismissed] the keys of pairs that the user does not want to see. If
     * [allHidden], there are Contacts, but only in hidden Accounts.
     */
    data class Found(
        val pairs: List<DuplicatePair>,
        val common: List<String>,
        val dismissed: Set<String>,
        val dismissedCount: Int,
        val displayOrder: NameOrder,
        val allHidden: Boolean = false,
    ) : DuplicatesState
}

/** One visit of the Duplicates, with the view of a single pair. Its Safety copy lasts as long as this. */
class DuplicatesViewModel(
    found: Flow<DuplicatesState>,
    /** Outlives the visit: how it went has to be told even if that is over by then. */
    private val scope: CoroutineScope,
    private val doLink: suspend (PairRead.Found) -> WriteResult,
    private val doMerge: suspend (MergePlan, chosen: Map<String, DataRow>, CleanupSession) -> WriteResult,
    private val restorePairs: suspend (Set<String>) -> Unit,
    /** Reads the contacts again. */
    val retry: () -> Unit = {},
) : ViewModel() {
    constructor(app: ClearContactsApp) : this(
        found = duplicates(app),
        scope = app.scope,
        doLink = { pair -> app.writer.link(pair.a.raws.map { it.id }, pair.b.raws.map { it.id }) },
        doMerge = app.bulkActions::merge,
        restorePairs = app.settings::restorePairs,
        retry = { app.reader.retry() },
    )

    private val session = CleanupSession()

    override fun onCleared() = session.close()

    val state: StateFlow<DuplicatesState> = found.stateIn(viewModelScope, SharingStarted.Lazily, DuplicatesState.Searching)

    private val mutableIsBusy = MutableStateFlow(false)

    /** Two Contacts are being linked or merged. */
    val isBusy: StateFlow<Boolean> = mutableIsBusy.asStateFlow()

    /** Links [pair]; [onDone] gets the result. */
    fun link(pair: PairRead.Found, onDone: (WriteResult) -> Unit) = work(pair, onDone) { doLink(pair) }

    /** Merges [pair] as its plan says, with what was [chosen]. If it is not as the user has seen it any more, that is a conflict. */
    fun merge(pair: PairRead.Found, chosen: Map<String, DataRow>, onDone: (WriteResult) -> Unit) = work(pair, onDone) {
        pair.plan?.let { doMerge(it, chosen, session) } ?: WriteResult.Conflict
    }

    /** Suggests all pairs again that the user has dismissed. */
    fun bringBack(keys: Set<String>) {
        scope.launch { restorePairs(keys) }
    }

    /** The Raw contacts of the pair that was linked or merged last, until the user opens one again. */
    private var settled = emptySet<Long>()

    /** The user looks at another pair, or at the same one again. */
    fun onOpen() {
        settled = emptySet()
    }

    /** Whether the user has just linked or merged this very pair, and has been told. */
    fun hasSettled(rawA: Long, rawB: Long): Boolean = rawA in settled && rawB in settled

    private fun work(pair: PairRead.Found, onDone: (WriteResult) -> Unit, change: suspend () -> WriteResult) {
        // A second tap must not write again.
        if (!mutableIsBusy.compareAndSet(expect = false, update = true)) return
        scope.launch(Dispatchers.Main.immediate) {
            val result = try {
                change()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                WriteResult.Failed(e)
            } finally {
                mutableIsBusy.value = false
            }
            if (result is WriteResult.Done) settled = (pair.a.raws + pair.b.raws).map { it.id }.toSet()
            onDone(result)
        }
    }
}

/** The possible Duplicates among [all] Contacts, without those that are only in the [hidden] Accounts. Which pairs are dismissed is not considered yet. */
internal fun foundIn(all: List<Contact>, hidden: Set<String>, countryCode: String): DuplicatesState.Found {
    val contacts = all.withoutAccounts(hidden)
    return DuplicatesState.Found(
        findDuplicates(contacts, emptySet(), countryCode), commonValues(contacts, countryCode), emptySet(), 0, NameOrder.FIRST_LAST,
        allHidden = contacts.isEmpty() && all.isNotEmpty(),
    )
}

/** What to suggest, whenever something about it changes. */
private fun duplicates(app: ClearContactsApp): Flow<DuplicatesState> {
    // Finding all of them takes longer than leaving some out, and only depends on the Contacts.
    val all = combine(app.contacts.distinctUntilChanged(), app.settings.hiddenAccounts.distinctUntilChanged()) { state, hidden ->
        when (state) {
            ContactsState.Loading -> DuplicatesState.Searching
            ContactsState.NoPermission -> DuplicatesState.NoPermission
            ContactsState.Unreadable -> DuplicatesState.Unreadable
            is ContactsState.Ready -> foundIn(state.contacts, hidden, deviceCountryCode(app))
        }
    }
    return combine(all, app.settings.dismissedPairs, app.settings.displayOrder.distinctUntilChanged()) { found, dismissed, displayOrder ->
        if (found !is DuplicatesState.Found) return@combine found
        val (hidden, pairs) = found.pairs.partition { pair -> dismissalKeys(pair.a, pair.b).any { it in dismissed } }
        found.copy(
            pairs = pairs,
            dismissed = hidden.flatMap { dismissalKeys(it.a, it.b) }.toSet(),
            dismissedCount = hidden.size,
            displayOrder = displayOrder,
        )
    }.flowOn(Dispatchers.Default)
}

/** The visit that belongs to [owner], the entry of the list in the back stack. */
@Composable
fun duplicatesViewModel(owner: ViewModelStoreOwner): DuplicatesViewModel {
    val app = LocalContext.current.applicationContext as ClearContactsApp
    return viewModel(owner) { DuplicatesViewModel(app) }
}
