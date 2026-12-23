package eu.clearcontacts.app.ui.move

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.titleOf
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.BulkChangeRunningException
import eu.clearcontacts.app.data.MoveState
import eu.clearcontacts.app.data.Staying
import eu.clearcontacts.app.data.movePlan
import eu.clearcontacts.app.data.moveTargets
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.accounts.AccountCard
import eu.clearcontacts.app.ui.accounts.AccountPicker
import eu.clearcontacts.app.ui.contact.accountLabel
import eu.clearcontacts.app.ui.contact.partSummary
import eu.clearcontacts.app.ui.contact.rememberDateText
import eu.clearcontacts.app.ui.contact.rowLabel
import eu.clearcontacts.app.ui.edit.FormCard
import eu.clearcontacts.app.ui.endText
import eu.clearcontacts.app.ui.namedContacts
import eu.clearcontacts.app.ui.permission.openAppSettings
import eu.clearcontacts.app.ui.permission.rememberWriteAccess
import eu.clearcontacts.app.ui.theme.clearColors
import eu.clearcontacts.app.ui.transfer.Hint
import eu.clearcontacts.app.ui.transfer.MainButton
import eu.clearcontacts.app.ui.transfer.Notice
import eu.clearcontacts.app.ui.transfer.Progress
import eu.clearcontacts.app.ui.transfer.SideButton

/** From choosing an Account for the Contact with the Raw contact [rawId] to the result. */
@Composable
fun MoveScreen(rawId: Long, onBack: () -> Unit, viewModel: MoveViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val target by viewModel.target.collectAsStateWithLifecycle()
    val hiddenAccounts by viewModel.hiddenAccounts.collectAsStateWithLifecycle()
    val activity = checkNotNull(LocalActivity.current)
    LaunchedEffect(rawId) { viewModel.open(rawId) }
    LifecycleResumeEffect(state) {
        viewModel.onSeen(state, rawId)
        onPauseOrDispose {}
    }
    var pickingAccount by rememberSaveable { mutableStateOf(false) }
    var isRefused by rememberSaveable { mutableStateOf(false) }
    val preview = state as? MoveState.Preview
    val targets = remember(preview) { preview?.let { moveTargets(it.parts, it.accounts, it.gaps) }.orEmpty() }
    val start = rememberWriteAccess { granted ->
        isRefused = !granted
        if (granted) preview?.let(viewModel::start)
    }

    Scaffold(
        containerColor = clearColors.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { ClearTopBar(stringResource(R.string.move), navigationIcon = { BackButton(onBack) }) },
        bottomBar = {
            // Always in reach, however much there is to read, which must not show through.
            if (targets.isNotEmpty()) {
                Column(Modifier.background(clearColors.page).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
                    if (target == null) MainButton(stringResource(R.string.move_account)) { pickingAccount = true }
                    else MainButton(stringResource(R.string.move_start), onClick = start)
                }
            }
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            when (val now = state) {
                MoveState.Idle -> Unit
                is MoveState.Reading -> item { Progress(stringResource(R.string.move_reading), done = null, total = 0) }
                is MoveState.Unusable -> if (now.isGone) {
                    item { Notice(stringResource(R.string.contact_gone), isProblem = true) }
                } else {
                    item { Notice(stringResource(R.string.contact_unreadable), isProblem = true) }
                    item { MainButton(stringResource(R.string.try_again)) { viewModel.retry(rawId) } }
                }
                is MoveState.Preview -> {
                    if (isRefused) {
                        item { Notice(stringResource(R.string.move_refused), isProblem = true) }
                        item { SideButton(stringResource(R.string.permission_open_settings), onClick = activity::openAppSettings) }
                    }
                    preview(now, target, targets, target?.key in hiddenAccounts, onPick = { pickingAccount = true })
                }
                is MoveState.Running -> {
                    val step = if (now.tried == null) R.string.import_copying else R.string.move_writing
                    item { Progress(stringResource(step), now.tried, now.total, now.title.ifBlank { stringResource(R.string.no_name) }) }
                    item { SideButton(stringResource(if (now.stopping) R.string.stopping else R.string.stop), enabled = !now.stopping, onClick = viewModel::stop) }
                    item { Hint(stringResource(R.string.move_goes_on)) }
                }
                is MoveState.Finished -> {
                    item { Result(now) }
                    item { MainButton(stringResource(R.string.done), onClick = onBack) }
                    now.result.getOrNull()?.let { namedContacts(it) }
                }
            }
        }
    }

    if (pickingAccount && preview != null) {
        AccountPicker(
            stringResource(R.string.move_account), preview.accounts, offered = targets, isMove = true,
            onDismiss = { pickingAccount = false },
            onChoose = { account ->
                pickingAccount = false
                viewModel.choose(preview, account)
            },
        )
    }
}

private fun LazyListScope.preview(now: MoveState.Preview, target: AccountRef?, targets: List<AccountInfo>, isHidden: Boolean, onPick: () -> Unit) {
    val plan = movePlan(now.parts, target, now.accounts, now.gaps)
    item {
        Notice(
            titleOf(now.parts.first().rows)?.ifBlank { null } ?: stringResource(R.string.no_name),
            stringResource(
                when {
                    plan.going.isEmpty() -> R.string.move_impossible
                    targets.isEmpty() -> R.string.move_nowhere
                    else -> R.string.move_hint
                },
            ),
        )
    }
    if (targets.isNotEmpty()) item {
        AccountCard(
            target, now.accounts, standsIn = false,
            hiddenNote = if (isHidden) stringResource(R.string.account_hidden) else null,
            onPick = onPick,
            question = R.string.move_account,
        )
    }
    items(now.parts, key = { it.id }) { raw ->
        Part(raw, now.accounts, target, plan.staying.firstOrNull { it.first.id == raw.id }?.second, isOneOfSeveral = now.parts.size > 1)
    }
    if (plan.going.any { !it.knowsLocks }) item { Hint(stringResource(R.string.locks_unknown)) }
    if (now.parts.size > 1 && plan.going.isNotEmpty()) item { Hint(stringResource(R.string.move_stays_linked)) }
}

/** What becomes of [raw]: it moves to [target], unless it is [staying]. */
@Composable
private fun Part(raw: RawContact, accounts: List<AccountInfo>, target: AccountRef?, staying: Staying?, isOneOfSeveral: Boolean) {
    val c = clearColors
    val device = stringResource(R.string.account_device)
    FormCard(Modifier.semantics(mergeDescendants = true) {}) {
        Text(stringResource(R.string.move_from, accountLabel(raw.account, accounts, device)), style = MaterialTheme.typography.titleMedium, color = c.heading)
        val summary = partSummary(raw, rememberDateText())
        if (isOneOfSeveral && summary.isNotEmpty()) Line(summary)
        when (staying) {
            Staying.THERE_ALREADY -> Line(stringResource(R.string.move_there_already))
            Staying.READ_ONLY -> Line(stringResource(R.string.move_read_only))
            Staying.NOTHING_TO_MOVE -> Line(stringResource(R.string.move_only_other_apps))
            Staying.PHOTO_UNREADABLE -> Line(stringResource(R.string.move_photo_unreadable))
            Staying.UNREADABLE -> Line(stringResource(R.string.move_unreadable))
            null -> {
                if (target != null) Line(stringResource(R.string.move_to, accountLabel(target, accounts, device)))
                LeftBehindLines(leftBehind(raw))
            }
        }
    }
}

@Composable
private fun LeftBehindLines(left: LeftBehind) {
    if (left.isEmpty) return Line(stringResource(R.string.move_everything))
    val resources = LocalResources.current
    Line(stringResource(R.string.move_lost), isEmphasized = true)
    if (left.groups > 0) Line(pluralStringResource(R.plurals.move_lost_groups, left.groups, left.groups))
    if (left.otherApps > 0) Line(pluralStringResource(R.plurals.move_lost_other, left.otherApps, left.otherApps))
    if (left.hasMorePhotos) Line(stringResource(R.string.move_lost_photos))
    if (left.withExtras.isNotEmpty()) Line(stringResource(R.string.move_lost_extras, left.withExtras.map { rowLabel(resources, it) }.distinct().joinToString()))
    if (left.withoutLock.isNotEmpty()) {
        val photo = stringResource(R.string.field_photo)
        Line(stringResource(R.string.move_lost_lock, left.withoutLock.map { if (it.mimeType == MimeTypes.PHOTO) photo else rowLabel(resources, it) }.distinct().joinToString()))
    }
}

@Composable
private fun Line(text: String, isEmphasized: Boolean = false) =
    Text(text, style = MaterialTheme.typography.bodyLarge, color = if (isEmphasized) clearColors.error else clearColors.body)

/** How [finished] went in total. */
@Composable
private fun Result(finished: MoveState.Finished) = finished.result.fold(
    onSuccess = { result ->
        val left = finished.total - result.done - result.failed.size
        // It is always one Contact that moves, whose linked parts are counted.
        val isParts = finished.total > 1
        Notice(
            pluralStringResource(if (isParts) R.plurals.move_done_parts else R.plurals.move_done, result.done, result.done),
            finished.title.ifBlank { stringResource(R.string.no_name) },
            // What the user has to look after comes first.
            if (result.twice.isNotEmpty()) stringResource(R.string.move_twice, stringResource(R.string.unlink)) else null,
            if (result.maybeTwice.isNotEmpty()) stringResource(R.string.move_maybe_twice, stringResource(R.string.unlink)) else null,
            if (result.failed.isNotEmpty()) pluralStringResource(if (isParts) R.plurals.move_failed_parts else R.plurals.import_failed, result.failed.size, result.failed.size) else null,
            if (result.hasUncheckedDefaults) stringResource(R.string.move_defaults_unchecked) else null,
            endText(result.end)?.let { stringResource(it) },
            if (left > 0) pluralStringResource(if (isParts) R.plurals.move_left_parts else R.plurals.move_left, left, left) else null,
            isProblem = result.done == 0 || result.twice.isNotEmpty() || result.maybeTwice.isNotEmpty(),
        )
    },
    onFailure = { Notice(stringResource(if (it is BulkChangeRunningException) R.string.move_other_running else R.string.move_no_copy), isProblem = true) },
)
