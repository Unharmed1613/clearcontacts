package eu.clearcontacts.app.ui.transfer

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.R
import eu.clearcontacts.app.data.BulkChangeRunningException
import eu.clearcontacts.app.data.ImportState
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.accounts.AccountCard
import eu.clearcontacts.app.ui.accounts.AccountPicker
import eu.clearcontacts.app.ui.endText
import eu.clearcontacts.app.ui.namedContacts
import eu.clearcontacts.app.ui.permission.openAppSettings
import eu.clearcontacts.app.ui.permission.rememberWriteAccess
import eu.clearcontacts.app.ui.theme.clearColors

/** Many apps do not know what kind of file a vCard is. */
private val FILE_TYPES = arrayOf("text/x-vcard", "text/vcard", "text/directory", "text/plain", "application/octet-stream")

/** From choosing a file to the result. [onOpenFile] gets the file that was chosen. */
@Composable
fun ImportScreen(onBack: () -> Unit, onMessage: (Int) -> Unit, onOpenFile: (Uri) -> Unit, viewModel: ImportViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val step by viewModel.step.collectAsStateWithLifecycle()
    val duplicates by viewModel.duplicates.collectAsStateWithLifecycle()
    val activity = checkNotNull(LocalActivity.current)
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose {}
    }
    LifecycleResumeEffect(state) {
        viewModel.onSeen(state)
        onPauseOrDispose {}
    }
    val picker = rememberLauncherForActivityResult(OpenDocument()) { if (it != null) onOpenFile(it) }
    val chooseFile = {
        try {
            picker.launch(FILE_TYPES)
        } catch (_: ActivityNotFoundException) {
            onMessage(R.string.no_app)
        }
    }
    var pickingAccount by rememberSaveable { mutableStateOf(false) }
    var isRefused by rememberSaveable { mutableStateOf(false) }
    val askForAccess = rememberWriteAccess { granted ->
        isRefused = !granted
        if (granted) viewModel.onAccess()
    }

    Scaffold(
        containerColor = clearColors.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { ClearTopBar(stringResource(R.string.import_contacts), navigationIcon = { BackButton(onBack) }) },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            when (val now = state) {
                ImportState.Idle -> {
                    item { Hint(stringResource(R.string.import_hint)) }
                    item { MainButton(stringResource(R.string.import_choose), onClick = chooseFile) }
                }
                is ImportState.Opening -> item { Progress(stringResource(R.string.import_reading), done = null, total = 0) }
                is ImportState.Unusable -> {
                    item {
                        val broken = now.broken
                        Notice(
                            stringResource(
                                when {
                                    now.isTooLarge -> R.string.import_no_space
                                    broken == null -> R.string.import_unreadable
                                    else -> R.string.import_empty
                                },
                            ),
                            if (broken == null || broken == 0) null else brokenText(broken),
                            isProblem = true,
                        )
                    }
                    item { MainButton(stringResource(R.string.import_choose), onClick = chooseFile) }
                }
                is ImportState.Preview -> {
                    item {
                        Notice(
                            pluralStringResource(R.plurals.import_found, now.count.contacts, now.count.contacts),
                            if (now.count.broken > 0) brokenText(now.count.broken) else null,
                            now.count.incomplete.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.import_incomplete, it, it) },
                        )
                    }
                    // No obstacle: whoever wants can import them all the same.
                    duplicates?.takeIf { it > 0 }?.let { count -> item { Hint(pluralStringResource(R.plurals.import_duplicates, count, count)) } }
                    when (val next = step) {
                        ImportStep.Loading -> Unit
                        ImportStep.NeedsAccess -> {
                            item { Notice(stringResource(R.string.import_no_access), isProblem = isRefused) }
                            item { MainButton(stringResource(R.string.permission_allow), onClick = askForAccess) }
                            if (isRefused) {
                                item {
                                    TextButton(activity::openAppSettings, Modifier.padding(horizontal = 16.dp).heightIn(min = 48.dp)) {
                                        Text(stringResource(R.string.permission_open_settings), color = clearColors.mark)
                                    }
                                }
                            }
                        }
                        is ImportStep.Ready -> {
                            val target = next.target
                            item {
                                AccountCard(
                                    target.account, target.accounts, target.standsIn,
                                    hiddenNote = if (target.isHidden) stringResource(R.string.import_hidden) else null,
                                    onPick = { pickingAccount = true },
                                    question = R.string.import_account,
                                )
                            }
                            item { Hint(stringResource(R.string.import_no_undo)) }
                            item {
                                MainButton(stringResource(R.string.import_start)) {
                                    if (target.account == null) pickingAccount = true else viewModel.start(now, target.account)
                                }
                            }
                        }
                    }
                }
                is ImportState.Running -> {
                    item {
                        Progress(stringResource(if (now.tried == null) R.string.import_copying else R.string.import_writing), now.tried, now.count.contacts)
                    }
                    item { SideButton(stringResource(if (now.stopping) R.string.stopping else R.string.stop), enabled = !now.stopping, onClick = viewModel::stop) }
                    item { Hint(stringResource(R.string.import_goes_on)) }
                }
                is ImportState.Finished -> {
                    result(now)
                    item { MainButton(stringResource(R.string.done), onClick = onBack) }
                    now.result.getOrNull()?.let(::namedContacts)
                }
            }
        }
    }

    val choosing = (step as? ImportStep.Ready)?.target
    val file = state
    if (pickingAccount && choosing != null && file is ImportState.Preview) {
        AccountPicker(
            stringResource(R.string.import_account), choosing.accounts,
            onDismiss = { pickingAccount = false },
            onChoose = {
                pickingAccount = false
                viewModel.pick(file, it)
            },
        )
    }
}

/** How [finished] went in total. */
private fun LazyListScope.result(finished: ImportState.Finished) = item {
    val broken = finished.count.broken.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.import_broken_done, it, it) }
    finished.result.fold(
        onSuccess = { result ->
            val end = endText(result.end)
            val left = finished.count.contacts - result.done - result.failed.size
            Notice(
                pluralStringResource(R.plurals.import_done, result.done, result.done),
                if (result.failed.isNotEmpty()) pluralStringResource(R.plurals.import_failed, result.failed.size, result.failed.size) else null,
                if (result.withoutPhoto.isNotEmpty()) pluralStringResource(R.plurals.import_photos_lost, result.withoutPhoto.size, result.withoutPhoto.size) else null,
                end?.let { stringResource(it) },
                if (left > 0) pluralStringResource(R.plurals.import_left, left, left) else null,
                broken,
                isProblem = result.done == 0,
            )
        },
        onFailure = {
            Notice(stringResource(if (it is BulkChangeRunningException) R.string.import_other_running else R.string.import_no_copy), isProblem = true)
        },
    )
}

@Composable
private fun brokenText(count: Int) = pluralStringResource(R.plurals.import_broken, count, count)

@Composable
internal fun Hint(text: String) = Text(
    text,
    style = MaterialTheme.typography.bodyMedium,
    color = clearColors.body,
    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
)
