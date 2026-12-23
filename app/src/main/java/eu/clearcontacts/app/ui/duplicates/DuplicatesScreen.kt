package eu.clearcontacts.app.ui.duplicates

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.DuplicatePair
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.title
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.groupShape
import eu.clearcontacts.app.ui.safety.excerpt
import eu.clearcontacts.app.ui.theme.clearColors
import eu.clearcontacts.app.ui.transfer.ContactsUnreadable
import eu.clearcontacts.app.ui.transfer.Hint
import eu.clearcontacts.app.ui.transfer.Notice
import eu.clearcontacts.app.ui.transfer.Progress

/** All possible Duplicates; [onOpenPair] gets the one that the user wants to look at. */
@Composable
fun DuplicatesScreen(onBack: () -> Unit, onOpenPair: (DuplicatePair) -> Unit, viewModel: DuplicatesViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    Scaffold(
        containerColor = clearColors.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { ClearTopBar(stringResource(R.string.duplicates), navigationIcon = { BackButton(onBack) }) },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            when (val now = state) {
                DuplicatesState.Searching -> item { Progress(stringResource(R.string.duplicates_searching), done = null, total = 0) }
                DuplicatesState.NoPermission -> item { Notice(stringResource(R.string.failure_no_access), isProblem = true) }
                DuplicatesState.Unreadable -> item { ContactsUnreadable(viewModel.retry) }
                is DuplicatesState.Found -> {
                    val pairs = now.pairs
                    if (pairs.isEmpty()) {
                        item(key = "none") { Notice(stringResource(if (now.allHidden) R.string.empty_hidden else R.string.duplicates_none)) }
                    } else {
                        item(key = "hint") { Hint(stringResource(R.string.duplicates_hint)) }
                        item(key = "count") {
                            Text(
                                pluralStringResource(R.plurals.duplicates_found, pairs.size, pairs.size),
                                style = MaterialTheme.typography.titleMedium,
                                color = clearColors.heading,
                                modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 8.dp, bottom = 8.dp).semantics { heading() },
                            )
                        }
                        itemsIndexed(pairs, key = { _, it -> "${it.a.id}-${it.b.id}" }, contentType = { _, _ -> "pair" }) { index, pair ->
                            PairRow(pair, now.displayOrder, index, pairs.size, onClick = {
                                viewModel.onOpen()
                                onOpenPair(pair)
                            })
                        }
                    }
                    if (now.common.isNotEmpty()) {
                        item(key = "common") { Hint(stringResource(R.string.duplicates_common, excerpt(now.common.joinToString(), null))) }
                    }
                    if (now.dismissedCount > 0) {
                        item(key = "dismissed") {
                            TextButton({ viewModel.bringBack(now.dismissed) }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 48.dp)) {
                                Text(pluralStringResource(R.plurals.duplicates_bring_back, now.dismissedCount, now.dismissedCount), color = clearColors.mark)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Both names and what they have in common; TalkBack reads it as one button. */
@Composable
private fun PairRow(pair: DuplicatePair, displayOrder: NameOrder, index: Int, count: Int, onClick: () -> Unit) {
    val c = clearColors
    Column(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(groupShape(index, count))
            .background(c.raised)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 72.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        listOf(pair.a, pair.b).forEach {
            Text(
                it.title(displayOrder) ?: stringResource(R.string.no_name),
                style = MaterialTheme.typography.bodyLarge,
                color = c.heading,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(pair.reasons.sorted().map { stringResource(reasonText(it)) }.joinToString(), style = MaterialTheme.typography.bodyMedium, color = c.body)
    }
}
