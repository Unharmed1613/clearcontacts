package eu.clearcontacts.app.ui.safety

import androidx.activity.compose.LocalActivity
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.Difference
import eu.clearcontacts.app.core.titleOf
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.BulkChangeRunningException
import eu.clearcontacts.app.data.BulkEnd
import eu.clearcontacts.app.data.BulkResult
import eu.clearcontacts.app.data.Comparison
import eu.clearcontacts.app.data.ComparisonFailedException
import eu.clearcontacts.app.data.RestoreState
import eu.clearcontacts.app.data.SafetyCopyGoneException
import eu.clearcontacts.app.data.account
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.accounts.AccountCard
import eu.clearcontacts.app.ui.accounts.AccountPicker
import eu.clearcontacts.app.ui.contact.accountLabel
import eu.clearcontacts.app.ui.contact.rememberDateText
import eu.clearcontacts.app.ui.contact.rowLabel
import eu.clearcontacts.app.ui.contact.shownText
import eu.clearcontacts.app.ui.endText
import eu.clearcontacts.app.ui.groupShape
import eu.clearcontacts.app.ui.namedContacts
import eu.clearcontacts.app.ui.permission.openAppSettings
import eu.clearcontacts.app.ui.permission.rememberWriteAccess
import eu.clearcontacts.app.ui.theme.clearColors
import eu.clearcontacts.app.ui.transfer.Hint
import eu.clearcontacts.app.ui.transfer.MainButton
import eu.clearcontacts.app.ui.transfer.Notice
import eu.clearcontacts.app.ui.transfer.Progress
import eu.clearcontacts.app.ui.transfer.SideButton

/** From comparing the Safety copy in the file [fileName] to the result. Nothing is chosen beforehand. */
@Composable
fun RestoreScreen(fileName: String, onBack: () -> Unit, viewModel: RestoreViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val isGone by viewModel.isGone.collectAsStateWithLifecycle()
    val choice by viewModel.choice.collectAsStateWithLifecycle()
    val hiddenAccounts by viewModel.hiddenAccounts.collectAsStateWithLifecycle()
    val activity = checkNotNull(LocalActivity.current)
    LaunchedEffect(fileName) { viewModel.open(fileName) }
    LifecycleResumeEffect(state) {
        viewModel.onSeen(state)
        onPauseOrDispose {}
    }
    var pickingAccount by rememberSaveable { mutableStateOf(false) }
    var isRefused by rememberSaveable { mutableStateOf(false) }
    val askToCompare = rememberWriteAccess { granted ->
        isRefused = !granted
        if (granted) {
            viewModel.onAccess()
            viewModel.compare()
        }
    }
    val preview = state as? RestoreState.Preview
    val lists = remember(preview) { restoreLists(preview?.comparison?.offered.orEmpty()) }
    val allPlaces = remember(preview) { selectedByAll(preview?.comparison?.offered.orEmpty(), preview?.comparison?.accounts.orEmpty()) }
    val accounts = preview?.comparison?.accounts.orEmpty()
    val canChoose = remember(preview) { preview?.comparison?.offered.orEmpty().any { canBeRestored(it, accounts) } }
    val chosen = remember(preview, choice) { preview?.comparison?.offered.orEmpty().filter { it.index in choice.chosen } }
    val needsTarget = remember(chosen) { needsTarget(chosen, accounts) }
    val askToStart = rememberWriteAccess { granted ->
        isRefused = !granted
        if (granted) preview?.let(viewModel::start)
    }

    Scaffold(
        containerColor = clearColors.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { ClearTopBar(stringResource(R.string.restore), navigationIcon = { BackButton(onBack) }) },
        bottomBar = {
            // Always in reach, however long the list is, which must not show through.
            if (canChoose) {
                Column(Modifier.background(clearColors.page).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
                    val text = if (chosen.isEmpty()) stringResource(R.string.restore_start_none) else pluralStringResource(R.plurals.restore_start, chosen.size, chosen.size)
                    MainButton(text, enabled = chosen.isNotEmpty()) { if (needsTarget && choice.target == null) pickingAccount = true else askToStart() }
                }
            }
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            when (val now = state) {
                RestoreState.Idle -> if (isGone) item { Notice(stringResource(R.string.restore_gone), isProblem = true) }
                is RestoreState.Comparing -> item { Progress(stringResource(R.string.restore_comparing), done = null, total = 0) }
                is RestoreState.Unusable -> if (now.isNoAccess) {
                    item { Notice(stringResource(R.string.restore_no_access), isProblem = isRefused) }
                    item { MainButton(stringResource(R.string.permission_allow), onClick = askToCompare) }
                    if (isRefused) item { SettingsButton(activity::openAppSettings) }
                } else {
                    item { Notice(stringResource(R.string.restore_unreadable), isProblem = true) }
                    item { MainButton(stringResource(R.string.restore_retry), onClick = viewModel::compare) }
                }
                is RestoreState.Preview -> {
                    val comparison = now.comparison
                    item { Summary(comparison) }
                    if (isRefused) {
                        item { Notice(stringResource(R.string.restore_write_refused), isProblem = true) }
                        item { SettingsButton(activity::openAppSettings) }
                    }
                    if (comparison.offered.isNotEmpty()) {
                        if (canChoose) item { Hint(stringResource(R.string.restore_hint)) }
                        item { Hint(stringResource(R.string.safety_leaves_out)) }
                        if (needsTarget) {
                            item { Hint(stringResource(R.string.restore_locked)) }
                            item {
                                AccountCard(
                                    choice.target, accounts, standsIn = false,
                                    hiddenNote = if (choice.target?.key in hiddenAccounts) stringResource(R.string.import_hidden) else null,
                                    onPick = { pickingAccount = true },
                                    question = R.string.restore_account,
                                )
                            }
                        }
                        if (allPlaces.isNotEmpty()) item {
                            CheckRow(choice.chosen.containsAll(allPlaces), groupShape(0, 1), onChange = { all ->
                                viewModel.choose(now) { it.copy(chosen = chooseAll(it.chosen, allPlaces, all)) }
                            }) { Text(stringResource(R.string.restore_select_all), style = MaterialTheme.typography.titleMedium, color = clearColors.heading) }
                        }
                        val onChoose = { difference: Difference, isChosen: Boolean ->
                            viewModel.choose(now) { it.copy(chosen = if (isChosen) it.chosen + difference.index else it.chosen - difference.index) }
                        }
                        differences(R.string.restore_missing, lists.missing, accounts, choice.chosen, onChoose)
                        differences(R.string.restore_changed, lists.changed, accounts, choice.chosen, onChoose)
                    }
                    namedContacts(R.string.restore_unclear_names, comparison.unclear.map { it to null })
                }
                is RestoreState.Running -> {
                    val step = when {
                        now.tried != null -> R.string.restore_writing
                        now.isComparing -> R.string.restore_comparing_again
                        else -> R.string.import_copying
                    }
                    item { Progress(stringResource(step), now.tried, now.total) }
                    item { SideButton(stringResource(if (now.stopping) R.string.stopping else R.string.stop), enabled = !now.stopping, onClick = viewModel::stop) }
                    item { Hint(stringResource(R.string.restore_goes_on)) }
                }
                is RestoreState.Finished -> finished(now.total, now.result, onBack)
            }
        }
    }

    if (pickingAccount && preview != null) {
        AccountPicker(
            stringResource(R.string.restore_account), accounts,
            onDismiss = { pickingAccount = false },
            onChoose = { account ->
                pickingAccount = false
                viewModel.choose(preview) { it.copy(target = account) }
            },
        )
    }
}

@Composable
internal fun SettingsButton(onClick: () -> Unit) = TextButton(onClick, Modifier.padding(horizontal = 16.dp).heightIn(min = 48.dp)) {
    Text(stringResource(R.string.permission_open_settings), color = clearColors.mark)
}

@Composable
private fun Summary(comparison: Comparison) {
    val count = comparison.offered.size
    val broken = comparison.broken
    val unclear = comparison.unclear.size
    val readOnly = comparison.notWritable
    Notice(
        when {
            count > 0 -> pluralStringResource(R.plurals.restore_found, count, count)
            broken + unclear + readOnly > 0 -> stringResource(R.string.restore_nothing_offered)
            else -> stringResource(R.string.restore_nothing)
        },
        if (readOnly > 0) pluralStringResource(R.plurals.restore_read_only, readOnly, readOnly) else null,
        if (unclear > 0) pluralStringResource(R.plurals.restore_unclear, unclear, unclear) else null,
        if (broken > 0) pluralStringResource(R.plurals.restore_broken, broken, broken) else null,
    )
}

private fun LazyListScope.differences(
    @StringRes title: Int, all: List<Difference>, accounts: List<AccountInfo>, chosen: Set<Int>, onChoose: (Difference, Boolean) -> Unit,
) {
    if (all.isEmpty()) return
    item(key = title, contentType = "header") {
        Text(
            stringResource(title, all.size),
            style = MaterialTheme.typography.titleMedium,
            color = clearColors.heading,
            modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 16.dp, bottom = 8.dp).semantics { heading() },
        )
    }
    itemsIndexed(all, key = { _, it -> it.index }, contentType = { _, _ -> "difference" }) { index, difference ->
        CheckRow(
            difference.index in chosen, groupShape(index, all.size),
            isEnabled = canBeRestored(difference, accounts),
            onChange = { onChoose(difference, it) },
        ) { DifferenceText(difference, accounts) }
    }
}

/** A row that is chosen as a whole; TalkBack reads all of [content] and whether it is chosen, or that it cannot be if not [isEnabled]. */
@Composable
private fun CheckRow(isChosen: Boolean, shape: Shape, isEnabled: Boolean = true, onChange: (Boolean) -> Unit, content: @Composable () -> Unit) {
    val c = clearColors
    Row(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(c.raised)
            .toggleable(isChosen, enabled = isEnabled, role = Role.Checkbox, onValueChange = onChange)
            .heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            isChosen,
            onCheckedChange = null,
            enabled = isEnabled,
            colors = CheckboxDefaults.colors(checkedColor = c.action, uncheckedColor = c.body, checkmarkColor = c.onAction),
            modifier = Modifier.padding(end = 16.dp),
        )
        Column(Modifier.weight(1f)) { content() }
    }
}

/** Who it is, and all that restoring would do. */
@Composable
private fun DifferenceText(difference: Difference, accounts: List<AccountInfo>) {
    val c = clearColors
    Text(
        difference.title.ifBlank { stringResource(R.string.no_name) },
        style = MaterialTheme.typography.bodyLarge,
        color = c.heading,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
    val account = difference.account
    if (account != null) Detail(stringResource(R.string.account, accountLabel(account, accounts, stringResource(R.string.account_device))))
    when (difference) {
        is Difference.Missing -> {
            if (!canBeRestored(difference, accounts)) Detail(stringResource(R.string.restore_account_gone), isEmphasized = true)
            val device = stringResource(R.string.account_device)
            if (difference.existsIn.isNotEmpty()) {
                Detail(stringResource(R.string.restore_exists_in, difference.existsIn.joinToString { accountLabel(it, accounts, device) }), isEmphasized = true)
            }
            // Tells apart those with the same name.
            val date = rememberDateText()
            difference.card.rows.map { shownText(it, date) }.filter { it.isNotBlank() && it != difference.title }.take(2).forEach { Detail(excerpt(it, null)) }
        }
        is Difference.Changed -> {
            if (difference.isRenamed) {
                val then = titleOf(difference.card.rows).orEmpty()
                Detail(stringResource(R.string.restore_renamed, names(listOf(difference.title)), names(listOf(then))), isEmphasized = true)
            }
            ChangeText(difference)
        }
    }
    val link = difference.link
    if (link.with.isNotEmpty()) Detail(stringResource(R.string.restore_link_with, names(link.with)))
    if (link.ifChosen.isNotEmpty()) Detail(stringResource(R.string.restore_link_if_chosen, names(link.ifChosen)))
    if (link.others.isNotEmpty()) Detail(stringResource(R.string.restore_link_others, names(link.others)))
}

@Composable
private fun ChangeText(changed: Difference.Changed) {
    val resources = LocalResources.current
    val default = stringResource(R.string.restore_default)
    // Their identity changes with the language, on which the names of the kinds depend.
    val date = rememberDateText()
    val lines = remember(changed, resources, date) { changeLines(changed, date, { rowLabel(resources, it) }, default) }
    lines.forEach { line ->
        val now = line.now
        val then = line.then
        Text(line.label, style = MaterialTheme.typography.labelLarge, color = clearColors.mark, modifier = Modifier.padding(top = 6.dp))
        when {
            now == null -> Detail(stringResource(R.string.restore_added, excerpt(then.orEmpty(), null)))
            then == null -> Detail(stringResource(R.string.restore_removed, excerpt(now, null)), isEmphasized = true)
            else -> {
                Detail(stringResource(R.string.restore_now, excerpt(now, then)))
                Detail(stringResource(R.string.restore_then, excerpt(then, now)))
            }
        }
    }
    changed.starred?.let { Detail(stringResource(if (it) R.string.restore_starred else R.string.restore_unstarred)) }
    changed.photo?.let { photo ->
        when {
            photo.then == null -> Detail(stringResource(R.string.restore_photo_removed), isEmphasized = true)
            photo.now == null -> Detail(stringResource(R.string.restore_photo_back))
            else -> Detail(stringResource(R.string.restore_photo_replaced))
        }
    }
}

@Composable
private fun Detail(text: String, isEmphasized: Boolean = false) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = if (isEmphasized) clearColors.error else clearColors.body)

@Composable
private fun names(titles: List<String>): String {
    val unnamed = stringResource(R.string.no_name)
    return titles.joinToString { it.ifBlank { unnamed } }
}

/** What came of restoring [total] Contacts, until the user is [onDone]. */
internal fun LazyListScope.finished(total: Int, outcome: Result<BulkResult>, onDone: () -> Unit) {
    item { Outcome(total, outcome) }
    item { MainButton(stringResource(R.string.done), onClick = onDone) }
    outcome.getOrNull()?.let(::namedContacts)
}

/** Names the only one of [titles], or tells how many there are; null for none. */
@Composable
private fun linkSentence(@PluralsRes text: Int, titles: List<String>): String? =
    if (titles.isEmpty()) null else pluralStringResource(text, titles.size, titles.size, names(titles.take(1)))

/** How restoring [total] Contacts went. */
@Composable
private fun Outcome(total: Int, outcome: Result<BulkResult>) = outcome.fold(
    onSuccess = { result ->
        val end = if (result.end == BulkEnd.Unreadable) R.string.restore_end_unreadable else endText(result.end)
        val left = total - result.done - result.failed.size
        Notice(
            pluralStringResource(R.plurals.restore_done, result.done, result.done),
            if (result.failed.isNotEmpty()) pluralStringResource(R.plurals.import_failed, result.failed.size, result.failed.size) else null,
            if (result.withoutPhoto.isNotEmpty()) pluralStringResource(R.plurals.restore_photos_lost, result.withoutPhoto.size, result.withoutPhoto.size) else null,
            if (result.withoutLink.isNotEmpty()) pluralStringResource(R.plurals.restore_links_lost, result.withoutLink.size, result.withoutLink.size) else null,
            linkSentence(R.plurals.restore_linked_too, result.linkedToo),
            linkSentence(R.plurals.restore_maybe_linked, result.maybeLinked),
            end?.let { stringResource(it) },
            if (left > 0) pluralStringResource(R.plurals.restore_left, left, left) else null,
            isProblem = result.done == 0,
        )
    },
    onFailure = {
        val text = when (it) {
            is BulkChangeRunningException -> R.string.restore_other_running
            is ComparisonFailedException -> R.string.restore_not_compared
            is SafetyCopyGoneException -> R.string.restore_gone_meanwhile
            else -> R.string.restore_no_copy
        }
        Notice(stringResource(text), isProblem = true)
    },
)
