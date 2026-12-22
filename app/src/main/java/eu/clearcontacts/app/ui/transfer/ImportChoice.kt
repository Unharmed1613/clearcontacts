package eu.clearcontacts.app.ui.transfer

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.ImportState
import eu.clearcontacts.app.ui.accounts.accountForNew
import eu.clearcontacts.app.ui.accounts.standsIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine

/** Where an import goes: the [account], one of [accounts], or null if the user has to choose. */
data class ImportTarget(
    val accounts: List<AccountInfo>,
    val account: AccountRef?,
    /** [account] is not the one the user has chosen, because that takes no new Contacts right now. */
    val standsIn: Boolean,
    val isHidden: Boolean,
)

/** What the user can decide about the file in the preview. */
sealed interface ImportStep {
    data object Loading : ImportStep

    /** Without access to the contacts Android does not tell all Accounts, so there is nothing to choose or to confirm yet. */
    data object NeedsAccess : ImportStep
    data class Ready(val target: ImportTarget) : ImportStep
}

/** [picked] is for this import only; otherwise it goes where new Contacts go, see [accountForNew]. */
fun importTarget(picked: AccountRef?, chosen: AccountRef?, default: AccountRef?, accounts: List<AccountInfo>, hidden: Set<String>): ImportTarget {
    val wanted = picked ?: chosen
    val account = accountForNew(wanted, default, accounts)?.ref
    return ImportTarget(accounts, account, standsIn(account, wanted), isHidden = account?.key in hidden)
}

/** Knows where the file of the preview would go. [accounts] gives all Accounts and Android's default one. */
class ImportChoice(
    private val hasAccess: () -> Boolean,
    private val accounts: suspend () -> Pair<List<AccountInfo>, AccountRef?>,
) {
    private sealed interface Known {
        data object Nothing : Known
        data object NoAccess : Known
        class All(val accounts: List<AccountInfo>, val default: AccountRef?) : Known
    }

    private val known = MutableStateFlow<Known>(Known.Nothing)

    /** What the user has picked, and for which file. */
    private val picked = MutableStateFlow<Pair<ImportState, AccountRef>?>(null)

    /** Reads the Accounts again; they and the access can change while the app is away. */
    suspend fun refresh() {
        if (!hasAccess()) {
            known.value = Known.NoAccess
            return
        }
        // Those read without access were not all.
        known.value.let { if (it == Known.NoAccess) known.compareAndSet(it, Known.Nothing) }
        val (all, default) = accounts()
        known.value = Known.All(all, default)
    }

    fun pick(file: ImportState, account: AccountRef) {
        picked.value = file to account
    }

    fun step(file: Flow<ImportState>, chosen: Flow<AccountRef?>, hidden: Flow<Set<String>>): Flow<ImportStep> =
        combine(file, known, picked, chosen, hidden) { shown, known, picked, chosen, hidden ->
            when (known) {
                Known.Nothing -> ImportStep.Loading
                Known.NoAccess -> ImportStep.NeedsAccess
                is Known.All -> ImportStep.Ready(
                    importTarget(picked?.takeIf { it.first === shown }?.second, chosen, known.default, known.accounts, hidden),
                )
            }
        }
}
