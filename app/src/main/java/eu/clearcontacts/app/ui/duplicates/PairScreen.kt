package eu.clearcontacts.app.ui.duplicates

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.Choice
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MergePlan
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.dismissalKeys
import eu.clearcontacts.app.core.parseBirthday
import eu.clearcontacts.app.core.shownPhoto
import eu.clearcontacts.app.core.title
import eu.clearcontacts.app.core.titleOf
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.PairRead
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.ContactPhoto
import eu.clearcontacts.app.ui.Unreadable
import eu.clearcontacts.app.ui.contact.accountLabel
import eu.clearcontacts.app.ui.contact.dateText
import eu.clearcontacts.app.ui.contact.rowLabel
import eu.clearcontacts.app.ui.contact.rowText
import eu.clearcontacts.app.ui.edit.FormCard
import eu.clearcontacts.app.ui.permission.openAppSettings
import eu.clearcontacts.app.ui.permission.rememberWriteAccess
import eu.clearcontacts.app.ui.theme.clearColors
import eu.clearcontacts.app.ui.transfer.Hint
import eu.clearcontacts.app.ui.transfer.MainButton
import eu.clearcontacts.app.ui.transfer.Notice
import eu.clearcontacts.app.ui.transfer.Progress
import eu.clearcontacts.app.ui.transfer.SideButton

/**
 * The two Contacts with the Raw contacts [rawA] and [rawB], and what can be done about them. [duplicates] does the work, so
 * that it goes on if this screen is left. [onGone] is for when they are no longer two. [onLinked] gets
 * both as they were before, [onProblem] why it has not worked if that cannot be shown here any more, [onDismiss] what to
 * remember of the pair.
 */
@Composable
fun PairScreen(
    rawA: Long,
    rawB: Long,
    duplicates: DuplicatesViewModel,
    onBack: () -> Unit,
    onGone: (isOwnDoing: Boolean) -> Unit,
    onLinked: (Contact, Contact) -> Unit,
    onMerged: () -> Unit,
    onProblem: (Int) -> Unit,
    onDismiss: (Set<String>) -> Unit,
) {
    val app = LocalContext.current.applicationContext as ClearContactsApp
    val activity = checkNotNull(LocalActivity.current)
    val viewModel: PairViewModel = viewModel { PairViewModel(app, rawA, rawB) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val isBusy by duplicates.isBusy.collectAsStateWithLifecycle()
    // Also what was changed in another app in the meantime.
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose {}
    }
    // If the screen was turned meanwhile, only this tells that the two are done with.
    LaunchedEffect(isBusy) { if (!isBusy) viewModel.refresh() }
    LaunchedEffect(state.pair) { if (state.pair == PairRead.Gone) onGone(duplicates.hasSettled(rawA, rawB)) }
    val pair = state.found
    val plan = pair?.plan
    var isMerging by rememberSaveable { mutableStateOf(false) }
    val showsMerge = isMerging && plan != null
    BackHandler(enabled = showsMerge) { isMerging = false }

    fun onResult(result: WriteResult, failure: Int, onDone: () -> Unit) {
        viewModel.onResult(result, failure)?.let(onProblem)
        if (result is WriteResult.Done) onDone()
    }
    val link = rememberWriteAccess { granted ->
        viewModel.tell(if (granted) null else R.string.save_no_access)
        if (granted && pair != null) {
            duplicates.link(pair) { result ->
                onResult(result, R.string.link_failed) { onLinked(pair.a, pair.b) }
            }
        }
    }
    val merge = rememberWriteAccess { granted ->
        viewModel.tell(if (granted) null else R.string.save_no_access)
        if (granted && pair != null) duplicates.merge(pair, state.chosen) { result -> onResult(result, mergeProblem(result), onMerged) }
    }
    val list = rememberLazyListState()
    // What there is to say stands at the top, but the buttons at the end.
    LaunchedEffect(state.problems, state.hasChanged, state.pair, showsMerge) { list.scrollToItem(0) }

    Scaffold(
        containerColor = clearColors.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            ClearTopBar(
                stringResource(if (showsMerge) R.string.merge else R.string.pair_title),
                navigationIcon = { BackButton { if (showsMerge) isMerging = false else onBack() } },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = padding) {
            if (state.pair == PairRead.Failed) item { Unreadable() }
            state.problems.forEach { problem -> item(key = "problem $problem") { Notice(stringResource(problem), isProblem = true) } }
            if (R.string.save_no_access in state.problems) {
                item(key = "settings") { SideButton(stringResource(R.string.permission_open_settings), onClick = activity::openAppSettings) }
            }
            if (state.hasChanged) item(key = "changed") { Notice(stringResource(R.string.pair_changed), isProblem = true) }
            if (pair == null) return@LazyColumn
            if (showsMerge) {
                merging(checkNotNull(plan), state, pair.accounts, viewModel::choose)
                item(key = "start") {
                    if (isBusy) Progress(stringResource(R.string.merge_working), done = null, total = 0)
                    else MainButton(stringResource(R.string.merge_start), onClick = merge)
                }
            } else {
                item(key = "a") { ContactCard(pair.a, state.displayOrder, pair.accounts) }
                item(key = "b") { ContactCard(pair.b, state.displayOrder, pair.accounts) }
                item(key = "link") { MainButton(stringResource(R.string.pair_link), enabled = !isBusy, onClick = link) }
                item(key = "link hint") { Hint(linkHint(pair).map { stringResource(it) }.joinToString(" ")) }
                pair.obstacle?.let { obstacle -> item(key = "obstacle") { Hint(stringResource(obstacleText(obstacle))) } }
                if (plan != null) item(key = "merge") { SideButton(stringResource(R.string.pair_merge), enabled = !isBusy) { isMerging = true } }
                item(key = "dismiss") {
                    TextButton(
                        { onDismiss(dismissalKeys(pair.a, pair.b)) },
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).heightIn(min = 48.dp),
                        enabled = !isBusy,
                    ) { Text(stringResource(R.string.pair_dismiss), style = MaterialTheme.typography.titleMedium, color = clearColors.mark) }
                }
            }
        }
    }
}

/** One of the two with all that the contact screen would show. */
@Composable
private fun ContactCard(contact: Contact, displayOrder: NameOrder, accounts: List<AccountInfo>) {
    val c = clearColors
    val title = contact.title(displayOrder)
    val device = stringResource(R.string.account_device)
    FormCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ContactPhoto(contact, title, size = 56.dp)
            Text(title ?: stringResource(R.string.no_name), style = MaterialTheme.typography.titleLarge, color = c.heading, modifier = Modifier.weight(1f).semantics { heading() })
        }
        contact.raws.forEach { raw ->
            Text(stringResource(R.string.account, accountLabel(raw.account, accounts, device)), style = MaterialTheme.typography.bodySmall, color = c.body)
            previewLines(raw).forEach { Line(labelOf(it), valueOf(it.row, it.value)) }
        }
    }
}

/** The preview of merging: who goes, what to choose, what comes out, and what gets lost. */
private fun LazyListScope.merging(plan: MergePlan, state: PairState, accounts: List<AccountInfo>, onChoose: (String, Boolean) -> Unit) {
    item(key = "removed") {
        val account = accountLabel(plan.remove.account, accounts, stringResource(R.string.account_device))
        val name = titleOf(plan.remove.rows) ?: stringResource(R.string.no_name)
        Notice(stringResource(R.string.merge_removed, name, account), stringResource(R.string.merge_removed_hint), isProblem = true)
    }
    plan.choices.forEach { choice ->
        item(key = "choice ${choice.mimeType}") { ChoiceCard(choice, isOther = choice.mimeType in state.takenFromOther, onChoose = { onChoose(choice.mimeType, it) }) }
    }
    item(key = "result") {
        val preview = remember(plan, state.chosen) { mergePreview(plan, state.chosen) }
        MergedCard(plan, preview)
        if (preview.notTaken.isNotEmpty() || plan.losesSettings) NotTakenCard(preview.notTaken, plan)
    }
    if (!plan.knowsLocks) item(key = "locks") { Hint(stringResource(R.string.locks_unknown)) }
}

/** Two values of which one can stay. */
@Composable
private fun ChoiceCard(choice: Choice, isOther: Boolean, onChoose: (isOther: Boolean) -> Unit) {
    val c = clearColors
    val label = labelOf(choice.a)
    FormCard {
        Text(stringResource(R.string.merge_choose, label), style = MaterialTheme.typography.titleMedium, color = c.heading, modifier = Modifier.semantics { heading() })
        Column(Modifier.selectableGroup()) {
            listOf(choice.a to false, choice.b to true).forEach { (row, other) ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(selected = isOther == other, role = Role.RadioButton, onClick = { onChoose(other) })
                        .heightIn(min = 56.dp)
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RadioButton(isOther == other, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = c.action, unselectedColor = c.body))
                    if (row.mimeType == MimeTypes.PHOTO) ContactPhoto(rememberPicture(row), null, size = 72.dp)
                    Column(Modifier.weight(1f)) {
                        Text(valueOf(row, rowText(row)), style = MaterialTheme.typography.bodyLarge, color = c.heading)
                        Text(
                            stringResource(if (other) R.string.merge_other_value else R.string.merge_keep_value),
                            style = MaterialTheme.typography.bodyMedium,
                            color = c.body,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MergedCard(plan: MergePlan, preview: MergePreview) {
    val c = clearColors
    val merged = preview.merged
    val title = titleOf(merged.rows)
    val new = stringResource(R.string.merge_new)
    FormCard {
        Text(stringResource(R.string.merge_result), style = MaterialTheme.typography.titleMedium, color = c.heading, modifier = Modifier.semantics { heading() })
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ContactPhoto(merged.shownPhoto?.let { rememberPicture(it) }, title, size = 56.dp)
            Text(title ?: stringResource(R.string.no_name), style = MaterialTheme.typography.titleLarge, color = c.heading, modifier = Modifier.weight(1f))
        }
        if (merged.starred) Text(stringResource(R.string.merge_favorite), style = MaterialTheme.typography.bodyMedium, color = c.body)
        preview.lines.forEach { line ->
            val label = labelOf(line)
            // In words as well, not only by its colour.
            Line(if (line.isNew) "$label · $new" else label, valueOf(line.row, line.value), isEmphasized = line.isNew)
        }
        if (preview.newGroups > 0) Text(pluralStringResource(R.plurals.merge_groups, preview.newGroups, preview.newGroups), style = MaterialTheme.typography.bodyMedium, color = c.body)
        if (preview.newOther > 0) Text(pluralStringResource(R.plurals.merge_other_rows, preview.newOther, preview.newOther), style = MaterialTheme.typography.bodyMedium, color = c.body)
        if (plan.keep.calls.ringtone == null && merged.calls.ringtone != null) Line("${stringResource(R.string.merge_ringtone)} · $new", stringResource(R.string.merge_other_value), isEmphasized = true)
    }
}

/** The [setting] that [row] loses, though its value may stay. */
@Composable
private fun SettingLine(row: DataRow, @StringRes setting: Int) {
    val value = if (row.mimeType == MimeTypes.PHOTO) "" else valueOf(row, rowText(row))
    Line(ownLabel(row) ?: labelOf(row), listOf(value, stringResource(setting)).filter { it.isNotBlank() }.joinToString("\n"))
}

/** The values that are gone afterwards. */
@Composable
private fun NotTakenCard(rows: List<DataRow>, plan: MergePlan) {
    FormCard {
        Text(stringResource(R.string.merge_not_taken), style = MaterialTheme.typography.titleMedium, color = clearColors.error, modifier = Modifier.semantics { heading() })
        rows.forEach { row ->
            val others = otherTexts(row).map { stringResource(R.string.merge_other_text, it) }
            if (row.mimeType == MimeTypes.PHOTO && row.blob != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ContactPhoto(rememberPicture(row), null, size = 56.dp)
                    Text((listOf(labelOf(row)) + others).joinToString("\n"), style = MaterialTheme.typography.bodyLarge, color = clearColors.heading)
                }
            } else {
                val value = if (row.mimeType == MimeTypes.PHOTO) "" else valueOf(row, rowText(row))
                Line(ownLabel(row) ?: labelOf(row), (listOf(value) + others).filter { it.isNotBlank() }.joinToString("\n"))
            }
        }
        if (plan.losesRingtone) Line(stringResource(R.string.merge_ringtone), stringResource(R.string.merge_ringtone_lost))
        if (plan.losesVoicemail) {
            Line(stringResource(R.string.merge_voicemail), stringResource(if (plan.remove.calls.toVoicemail) R.string.merge_voicemail_on else R.string.merge_voicemail_off))
        }
        plan.withoutSim.forEach { SettingLine(it, R.string.merge_sim_lost) }
        plan.withoutLock.forEach { SettingLine(it, R.string.merge_lock_lost) }
        if (plan.losesSettings) {
            Text(stringResource(R.string.merge_calls_not_in_copy), style = MaterialTheme.typography.bodyMedium, color = clearColors.error)
        }
    }
}

/** Label above, value below, so that long values wrap. */
@Composable
private fun Line(label: String, value: String, isEmphasized: Boolean = false) {
    val c = clearColors
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = if (isEmphasized) c.mark else c.body)
        Text(value, style = MaterialTheme.typography.bodyLarge, color = c.heading)
    }
}

@Composable
private fun labelOf(line: PreviewLine): String = line.label ?: line.labelText?.let { stringResource(it) } ?: labelOf(line.row)

@Composable
private fun labelOf(row: DataRow): String =
    if (row.mimeType == MimeTypes.PHOTO) stringResource(R.string.field_photo) else rowLabel(LocalResources.current, row)

/** [text] of [row] as the user would write it. */
@Composable
private fun valueOf(row: DataRow, text: String): String = when (row.mimeType) {
    MimeTypes.NAME -> nameText(row)
    MimeTypes.PHOTO -> stringResource(R.string.field_photo)
    MimeTypes.EVENT -> parseBirthday(text)?.let { dateText(it, LocalResources.current.configuration.locales[0]) } ?: text
    else -> text
}

/** The photo in [row], scaled down for a small circle; null if it is damaged. */
@Composable
private fun rememberPicture(row: DataRow): Bitmap? = remember(row) {
    val blob = row.blob ?: return@remember null
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(blob, 0, blob.size, options)
    options.inSampleSize = Integer.highestOneBit((minOf(options.outWidth, options.outHeight) / PICTURE).coerceAtLeast(1))
    options.inJustDecodeBounds = false
    BitmapFactory.decodeByteArray(blob, 0, blob.size, options)
}

/** At least so many pixels are decoded of a photo. */
private const val PICTURE = 240
