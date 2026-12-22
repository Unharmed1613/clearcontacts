package eu.clearcontacts.app.ui.accounts

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.clearSwitchColors
import eu.clearcontacts.app.ui.contact.accountLabel
import eu.clearcontacts.app.ui.groupShape
import eu.clearcontacts.app.ui.theme.clearColors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class AccountsState(val accounts: List<AccountInfo> = emptyList(), val hidden: Set<String> = emptySet())

class AccountsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp
    private val accounts = MutableStateFlow(emptyList<AccountInfo>())

    val state: StateFlow<AccountsState> =
        combine(accounts, app.settings.hiddenAccounts, ::AccountsState).stateIn(viewModelScope, SharingStarted.Eagerly, AccountsState())

    /** Reads the Accounts again; they can change while the app is away. */
    fun refresh() {
        viewModelScope.launch { accounts.value = app.accounts.all() }
    }

    fun setShown(account: AccountRef, shown: Boolean) {
        viewModelScope.launch { app.settings.setAccountHidden(account.key, hidden = !shown) }
    }
}

/** Which Accounts the list and the search cover. */
@Composable
fun AccountsScreen(onBack: () -> Unit, viewModel: AccountsViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose {}
    }
    val c = clearColors
    val device = stringResource(R.string.account_device)
    Scaffold(
        containerColor = c.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { ClearTopBar(stringResource(R.string.accounts), navigationIcon = { BackButton(onBack) }) },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            item {
                Text(
                    stringResource(R.string.accounts_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.body,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 12.dp),
                )
            }
            itemsIndexed(state.accounts, key = { _, it -> it.ref.key }) { index, account ->
                val shown = account.ref.key !in state.hidden
                Row(
                    Modifier
                        .padding(horizontal = 16.dp)
                        .fillMaxWidth()
                        .clip(groupShape(index, state.accounts.size))
                        .background(c.raised)
                        .toggleable(value = shown, role = Role.Switch) { viewModel.setShown(account.ref, it) }
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        accountLabel(account.ref, state.accounts, device),
                        style = MaterialTheme.typography.bodyLarge,
                        color = c.heading,
                        modifier = Modifier.weight(1f).padding(end = 16.dp),
                    )
                    Switch(checked = shown, onCheckedChange = null, colors = clearSwitchColors())
                }
            }
        }
    }
}
