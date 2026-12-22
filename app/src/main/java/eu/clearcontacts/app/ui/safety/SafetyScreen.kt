package eu.clearcontacts.app.ui.safety

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.R
import eu.clearcontacts.app.data.Reason
import eu.clearcontacts.app.data.SafetyCopy
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.groupShape
import eu.clearcontacts.app.ui.theme.clearColors

/** The Safety copies there are, the newest first. */
@Composable
fun SafetyScreen(onBack: () -> Unit, onMessage: (Int) -> Unit, viewModel: SafetyViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose {}
    }
    LaunchedEffect(state.outcome) {
        val outcome = state.outcome ?: return@LaunchedEffect
        viewModel.outcomeSeen()
        when (outcome) {
            is ShareOutcome.Ready -> if (!context.shareContacts(outcome.uri)) onMessage(R.string.no_app)
            ShareOutcome.Failed -> onMessage(R.string.safety_share_failed)
        }
    }
    val c = clearColors
    Scaffold(
        containerColor = c.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { ClearTopBar(stringResource(R.string.safety_copies), navigationIcon = { BackButton(onBack) }) },
    ) { padding ->
        val copies = state.copies ?: return@Scaffold
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            item {
                Text(
                    stringResource(R.string.safety_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.body,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 12.dp),
                )
            }
            if (copies.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.safety_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = c.heading,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }
            }
            itemsIndexed(copies, key = { _, it -> it.file.name }) { index, copy ->
                CopyRow(copy, groupShape(index, copies.size), isPreparing = copy == state.sharing, onShare = { viewModel.share(copy) })
            }
        }
    }
}

@Composable
private fun CopyRow(copy: SafetyCopy, shape: Shape, isPreparing: Boolean, onShare: () -> Unit) {
    val c = clearColors
    val date = DateUtils.formatDateTime(
        LocalContext.current,
        copy.createdAt.toEpochMilli(),
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME,
    )
    Row(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(c.raised)
            .heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp).semantics(mergeDescendants = true) {}) {
            Text(date, style = MaterialTheme.typography.bodyLarge, color = c.heading)
            Text(stringResource(copy.reason.label), style = MaterialTheme.typography.bodyMedium, color = c.body)
            Text(pluralStringResource(R.plurals.contacts, copy.contacts, copy.contacts), style = MaterialTheme.typography.bodyMedium, color = c.body)
        }
        when {
            isPreparing -> {
                val preparing = stringResource(R.string.safety_sharing)
                Box(Modifier.size(48.dp).semantics { contentDescription = preparing }, contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp), color = c.mark, strokeWidth = 2.dp)
                }
            }
            // There is nothing to share in an empty one.
            copy.contacts > 0 -> IconButton(onClick = onShare) {
                Icon(Icons.Filled.Share, contentDescription = stringResource(R.string.safety_share, date), tint = c.heading)
            }
        }
    }
}

private val Reason.label: Int
    @StringRes get() = when (this) {
        Reason.IMPORT -> R.string.safety_import
        Reason.MERGE -> R.string.safety_merge
        Reason.MOVE -> R.string.safety_move
        Reason.RESTORE -> R.string.safety_restore
    }

/** Lets the user choose an app for the vCard file at [uri]; false if that is not possible. */
private fun Context.shareContacts(uri: Uri): Boolean {
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/x-vcard")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return try {
        startActivity(Intent.createChooser(send, null))
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}
