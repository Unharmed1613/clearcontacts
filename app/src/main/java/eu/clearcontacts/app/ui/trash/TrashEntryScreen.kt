package eu.clearcontacts.app.ui.trash

import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.SafetyCard
import eu.clearcontacts.app.data.BulkChangeRunningException
import eu.clearcontacts.app.data.PutBack
import eu.clearcontacts.app.data.SafetyCopyGoneException
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.accounts.AccountPicker
import eu.clearcontacts.app.ui.contact.Part
import eu.clearcontacts.app.ui.permission.openAppSettings
import eu.clearcontacts.app.ui.permission.rememberWriteAccess
import eu.clearcontacts.app.ui.safety.SettingsButton
import eu.clearcontacts.app.ui.safety.finished
import eu.clearcontacts.app.ui.theme.clearColors
import eu.clearcontacts.app.ui.transfer.Hint
import eu.clearcontacts.app.ui.transfer.MainButton
import eu.clearcontacts.app.ui.transfer.Notice
import eu.clearcontacts.app.ui.transfer.SideButton

/**
 * What the entry of the Trash in the file [fileName] holds. [onRestored] gets the new Raw contact if everything has worked; if
 * not, the screen says what has not.
 */
@Composable
fun TrashEntryScreen(fileName: String, onBack: () -> Unit, onRestored: (Long) -> Unit, viewModel: TrashEntryViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activity = checkNotNull(LocalActivity.current)
    var isAsking by rememberSaveable { mutableStateOf(false) }
    var isRefused by rememberSaveable { mutableStateOf(false) }
    val restore = rememberWriteAccess { granted ->
        isRefused = !granted
        if (granted) viewModel.putBack()
    }
    LaunchedEffect(fileName) { viewModel.open(fileName) }
    val outcome = state.outcome
    val restoredId = outcome?.getOrNull()?.takeIf { isClean(it.result) }?.firstRawId
    LaunchedEffect(restoredId) { if (restoredId != null) onRestored(restoredId) }
    LaunchedEffect(state.isDeleted) { if (state.isDeleted) onBack() }

    val entry = state.entry
    val title = entry?.title?.ifBlank { null } ?: stringResource(R.string.no_name)
    Scaffold(
        containerColor = clearColors.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { ClearTopBar(stringResource(R.string.trash), navigationIcon = { BackButton(onBack) }) },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            when {
                state.isGone -> item { Notice(stringResource(R.string.trash_gone), isProblem = true) }
                // Whoever has it back is on the way to it.
                entry == null || restoredId != null || state.isDeleted -> Unit
                outcome?.isSuccess == true -> {
                    if (outcome.getOrNull()?.result?.withoutPhoto?.isNotEmpty() == true) item { Notice(stringResource(R.string.trash_photo_stays)) }
                    finished(entry.cards.size, outcome.map(PutBack::result), onBack)
                }
                outcome != null -> {
                    item { Notice(stringResource(failureText(outcome.exceptionOrNull())), isProblem = true) }
                    item { MainButton(stringResource(R.string.done), onClick = viewModel::outcomeSeen) }
                }
                else -> {
                    item {
                        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                            Text(title, Modifier.semantics { heading() }, color = clearColors.heading, style = MaterialTheme.typography.headlineSmall)
                            KeptText(entry.kept)
                        }
                    }
                    if (!entry.isReadable) item { Notice(stringResource(R.string.trash_unreadable), isProblem = true) }
                    if (isRefused) {
                        item { Notice(stringResource(R.string.restore_write_refused), isProblem = true) }
                        item { SettingsButton(activity::openAppSettings) }
                    }
                    items(entry.cards.mapNotNull { card -> card.asRaw()?.let { card to it } }) { (card, raw) ->
                        Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                            Part(raw, state.accounts, linkedTitle = title.takeIf { entry.cards.size > 1 }, onCopy = null)
                        }
                        if (card.card.meta?.photoIncomplete == true) Hint(stringResource(R.string.trash_small_photo))
                    }
                    if (entry.isReadable) item { MainButton(stringResource(R.string.restore), enabled = !state.isBusy, onClick = restore) }
                    item { SideButton(stringResource(R.string.trash_delete), enabled = !state.isBusy) { isAsking = true } }
                }
            }
        }
    }

    if (state.isChoosing) {
        AccountPicker(stringResource(R.string.trash_choose_account), state.accounts, onDismiss = viewModel::stopChoosing, onChoose = viewModel::putBack)
    }
    if (isAsking && entry != null) {
        DeleteForGoodDialog(
            stringResource(R.string.trash_delete),
            stringResource(R.string.trash_delete_ask, title),
            onDismiss = { isAsking = false },
            onConfirm = {
                isAsking = false
                viewModel.deleteForGood()
            },
        )
    }
}

/** Why nothing at all was restored. */
@StringRes
private fun failureText(problem: Throwable?): Int = when (problem) {
    is BulkChangeRunningException -> R.string.restore_other_running
    is SafetyCopyGoneException -> R.string.trash_gone
    else -> R.string.trash_failed
}

/** For showing it like a Contact on the phone; null if the card does not say whose it is. */
private fun SafetyCard.asRaw(): RawContact? {
    val meta = card.meta
    return RawContact(meta?.rawId ?: return null, meta.account ?: return null, sourceId = null, version = 0, meta.starred, card.rows)
}
