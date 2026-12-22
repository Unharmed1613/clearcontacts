package eu.clearcontacts.app.ui.transfer

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.ImportState
import eu.clearcontacts.app.ui.accounts.accountForNew
import eu.clearcontacts.app.ui.accounts.standsIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Where an import goes: the [account], one of [accounts], or null if the user has to choose. */
data class ImportTarget(
    val accounts: List<AccountInfo>,
    val account: AccountRef?,
    /** [account] is not the one the user has chosen, because that takes no new Contacts right now. */
    val standsIn: Boolean,
    val isHidden: Boolean,
)

/** [picked] is for this import only; otherwise it goes where new Contacts go, see [accountForNew]. */
fun importTarget(picked: AccountRef?, chosen: AccountRef?, default: AccountRef?, accounts: List<AccountInfo>, hidden: Set<String>): ImportTarget {
    val wanted = picked ?: chosen
    val account = accountForNew(wanted, default, accounts)?.ref
    return ImportTarget(accounts, account, standsIn(account, wanted), isHidden = account?.key in hidden)
}

/** Knows where the import goes; the import itself outlives the screen, see [eu.clearcontacts.app.data.Imports]. */
class ImportViewModel(application: Application) : AndroidViewModel(application) {
    private class Known(val accounts: List<AccountInfo>, val default: AccountRef?)

    private val app = application as ClearContactsApp
    private val known = MutableStateFlow<Known?>(null)
    private val picked = MutableStateFlow<AccountRef?>(null)

    /** What the user has seen last. */
    private var seen: ImportState = ImportState.Idle

    private var agreed: Pair<ImportState.Preview, AccountRef>? = null

    val state: StateFlow<ImportState> = app.imports.state

    /** Null until the Accounts are known. */
    val target: StateFlow<ImportTarget?> = combine(
        known.filterNotNull(), picked, app.settings.newContactAccount, app.settings.hiddenAccounts,
    ) { known, picked, chosen, hidden ->
        importTarget(picked, chosen, known.default, known.accounts, hidden)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Reads the Accounts again; they can change while the app is away. */
    fun refresh() {
        viewModelScope.launch { known.value = Known(app.accounts.all(), app.accounts.defaultForNew()) }
    }

    fun pick(account: AccountRef) {
        picked.value = account
    }

    /** The user agrees to import [preview] into [target]; [onAccess] then starts it. */
    fun agree(preview: ImportState.Preview, target: AccountRef) {
        agreed = preview to target
    }

    /** The contacts may be changed. Starts what the user has agreed to, and nothing if another file has arrived since. */
    fun onAccess() {
        // Android tells nobody else that the permission is new.
        app.reader.refresh()
        agreed?.let { (preview, target) -> app.imports.start(preview, target) }
        agreed = null
    }

    fun stop() = app.imports.stop()

    fun onSeen(state: ImportState) {
        seen = state
    }

    /** The screen is left for good. What came after [seen] stays for whoever opens it next. */
    override fun onCleared() = app.imports.close(seen)
}
