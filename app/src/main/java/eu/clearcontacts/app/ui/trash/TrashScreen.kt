package eu.clearcontacts.app.ui.trash

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.R
import eu.clearcontacts.app.data.Cause
import eu.clearcontacts.app.data.Kept
import eu.clearcontacts.app.data.TrashEntry
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.MenuEntry
import eu.clearcontacts.app.ui.OverflowMenu
import eu.clearcontacts.app.ui.groupShape
import eu.clearcontacts.app.ui.theme.clearColors
import eu.clearcontacts.app.ui.transfer.Hint
import java.time.Instant

/** The Contacts that clearcontacts has deleted, the latest first. [onOpen] opens one of them. */
@Composable
fun TrashScreen(onBack: () -> Unit, onOpen: (TrashEntry) -> Unit, viewModel: TrashViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose {}
    }
    var isAsking by rememberSaveable { mutableStateOf(false) }
    val entries = state.entries
    Scaffold(
        containerColor = clearColors.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            ClearTopBar(
                stringResource(R.string.trash),
                navigationIcon = { BackButton(onBack) },
                actions = { if (!entries.isNullOrEmpty() && !state.isClearing) OverflowMenu(listOf(MenuEntry(R.string.trash_clear) { isAsking = true })) },
            )
        },
    ) { padding ->
        if (entries == null) return@Scaffold
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            item { Hint(stringResource(R.string.trash_hint)) }
            if (entries.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.trash_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = clearColors.heading,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }
            }
            itemsIndexed(entries, key = { _, it -> it.kept.file.name }) { index, entry ->
                EntryRow(entry, groupShape(index, entries.size), isEnabled = !state.isClearing) { onOpen(entry) }
            }
        }
    }
    if (isAsking && !entries.isNullOrEmpty()) {
        DeleteForGoodDialog(
            stringResource(R.string.trash_clear),
            pluralStringResource(R.plurals.trash_clear_ask, entries.size, entries.size),
            onDismiss = { isAsking = false },
            onConfirm = {
                isAsking = false
                viewModel.clear(entries)
            },
        )
    }
}

@Composable
private fun EntryRow(entry: TrashEntry, shape: Shape, isEnabled: Boolean, onClick: () -> Unit) {
    val c = clearColors
    Column(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(c.raised)
            .clickable(enabled = isEnabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(
            entry.title.ifBlank { stringResource(R.string.no_name) },
            style = MaterialTheme.typography.bodyLarge,
            color = c.heading,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        KeptText(entry.kept)
        if (!entry.isReadable) Text(stringResource(R.string.trash_unreadable), style = MaterialTheme.typography.bodyMedium, color = c.error)
    }
}

/** Why and when it was deleted, and how long it stays. */
@Composable
internal fun KeptText(kept: Kept) {
    val c = clearColors
    val date = dayText(LocalContext.current, kept.at)
    val days = daysLeft(kept.at, Instant.now())
    Text(
        stringResource(if (kept.cause == Cause.MERGE) R.string.trash_merged else R.string.trash_deleted, date),
        style = MaterialTheme.typography.bodyMedium,
        color = c.body,
    )
    Text(pluralStringResource(R.plurals.trash_days, days, days), style = MaterialTheme.typography.bodyMedium, color = c.body)
}

private fun dayText(context: Context, at: Instant): String =
    DateUtils.formatDateTime(context, at.toEpochMilli(), DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR)

/** There is no way back from this, so the user has to agree to it. */
@Composable
internal fun DeleteForGoodDialog(title: String, text: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text, Modifier.verticalScroll(rememberScrollState())) },
    confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.trash_delete), color = clearColors.error) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
)
