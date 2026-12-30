package eu.clearcontacts.app.ui.accounts

import android.app.Application
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.AccountKind
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.clearSwitchColors
import eu.clearcontacts.app.ui.groupShape
import eu.clearcontacts.app.ui.theme.clearColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** [icons] by the type of the Account. */
data class AccountsState(
    val accounts: List<AccountInfo> = emptyList(),
    val icons: Map<String, ImageBitmap> = emptyMap(),
    val hidden: Set<String> = emptySet(),
)

/** Large enough for 32 dp on the sharpest screens. */
private const val ICON_PIXELS = 128

class AccountsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp
    private val loaded = MutableStateFlow(AccountsState())

    val state: StateFlow<AccountsState> =
        combine(loaded, app.settings.hiddenAccounts) { state, hidden -> state.copy(hidden = hidden) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, AccountsState())

    /** Reads the Accounts again; they can change while the app is away. */
    fun refresh() {
        viewModelScope.launch {
            val accounts = app.accounts.all()
            val icons = app.accounts.icons(accounts.filter { it.kind == AccountKind.SYNCED }.mapNotNullTo(mutableSetOf()) { it.ref.type })
            loaded.value = AccountsState(accounts, withContext(Dispatchers.Default) { icons.mapValues { (_, icon) -> icon.toBitmap(ICON_PIXELS, ICON_PIXELS).asImageBitmap() } })
        }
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
    val groups = remember(state.accounts) { accountGroups(state.accounts) }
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
            section(R.string.accounts_places, null, groups.places, state, viewModel::setShown)
            section(R.string.accounts_apps, R.string.accounts_apps_hint, groups.apps, state, viewModel::setShown)
        }
    }
}

private fun LazyListScope.section(
    @StringRes title: Int,
    @StringRes hint: Int?,
    accounts: List<AccountInfo>,
    state: AccountsState,
    onShow: (AccountRef, Boolean) -> Unit,
) {
    if (accounts.isEmpty()) return
    item(key = title, contentType = "header") {
        Column(Modifier.padding(start = 32.dp, end = 32.dp, top = 16.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(title).uppercase(LocalResources.current.configuration.locales[0]),
                style = MaterialTheme.typography.labelLarge,
                color = clearColors.body,
                modifier = Modifier.semantics { heading() },
            )
            if (hint != null) Text(stringResource(hint), style = MaterialTheme.typography.bodySmall, color = clearColors.body)
        }
    }
    itemsIndexed(accounts, key = { _, it -> it.ref.key }, contentType = { _, _ -> "account" }) { index, account ->
        AccountRow(account, state.icons[account.ref.type], account.ref.key !in state.hidden, groupShape(index, accounts.size)) { onShow(account.ref, it) }
    }
}

@Composable
private fun AccountRow(account: AccountInfo, icon: ImageBitmap?, shown: Boolean, shape: Shape, onShow: (Boolean) -> Unit) {
    val c = clearColors
    // The device's word comes from the screen, which knows the current language.
    val lines = if (account.kind == AccountKind.DEVICE) {
        AccountLines(stringResource(R.string.account_device), stringResource(R.string.account_device_detail))
    } else {
        accountLines(account)
    }
    Row(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(c.raised)
            .toggleable(value = shown, role = Role.Switch, onValueChange = onShow)
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The text next to it says what it is.
        if (icon != null) {
            Image(icon, contentDescription = null, modifier = Modifier.size(32.dp))
        } else {
            Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                Icon(kindIcon(account.kind), contentDescription = null, tint = c.mark)
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(lines.title, style = MaterialTheme.typography.bodyLarge, color = c.heading)
            lines.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.body) }
        }
        Switch(checked = shown, onCheckedChange = null, colors = clearSwitchColors(isInRows = true))
    }
}

private fun kindIcon(kind: AccountKind): ImageVector = when (kind) {
    AccountKind.DEVICE -> Icons.Outlined.Smartphone
    AccountKind.SIM -> Icons.Outlined.SimCard
    AccountKind.SYNCED -> Icons.Outlined.AccountCircle
}
