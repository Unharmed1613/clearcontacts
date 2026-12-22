package eu.clearcontacts.app.ui.transfer

import android.app.Application
import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.R
import eu.clearcontacts.app.data.ExportState
import eu.clearcontacts.app.data.shareUri
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.Unreadable
import eu.clearcontacts.app.ui.shareContacts
import eu.clearcontacts.app.ui.theme.clearColors

/** Saves or shares the Contact with [contactId], or all visible ones if that is null. */
@Composable
fun ExportScreen(contactId: Long?, lookupKey: String, onBack: () -> Unit, onMessage: (Int) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val viewModel: ExportViewModel = viewModel { ExportViewModel(app, contactId, lookupKey) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val content by viewModel.content.collectAsStateWithLifecycle()
    LifecycleResumeEffect(state) {
        viewModel.onSeen(state)
        // Only while the screen is in front: Android would not let the chooser open otherwise.
        (state as? ExportState.Done)?.toShare?.let { file ->
            viewModel.onShared()
            if (!context.shareContacts(shareUri(context, file))) onMessage(R.string.no_app)
        }
        onPauseOrDispose {}
    }
    // The list asks for access again.
    LaunchedEffect(content) { if (content == ExportContent.NoPermission) onBack() }
    val creator = rememberLauncherForActivityResult(CreateDocument("text/x-vcard")) { if (it != null) viewModel.save(it) }

    Scaffold(
        containerColor = clearColors.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { ClearTopBar(stringResource(R.string.export), navigationIcon = { BackButton(onBack) }) },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            when (val now = state) {
                is ExportState.Running -> {
                    item { Progress(stringResource(R.string.export_writing), now.done, now.total) }
                    item { SideButton(stringResource(R.string.stop), onClick = viewModel::stop) }
                    return@LazyColumn
                }
                is ExportState.Done -> item {
                    Notice(
                        pluralStringResource(R.plurals.export_done, now.contacts, now.contacts),
                        if (now.photosLost > 0) pluralStringResource(R.plurals.export_photos_lost, now.photosLost, now.photosLost) else null,
                    )
                }
                is ExportState.Failed -> item {
                    Notice(
                        stringResource(if (now.stopped) R.string.export_stopped else R.string.export_failed),
                        if (now.leftover) stringResource(R.string.export_leftover) else null,
                        isProblem = true,
                    )
                }
                ExportState.Idle -> Unit
            }
            when (val what = content) {
                ExportContent.Loading, ExportContent.NoPermission -> Unit
                ExportContent.Unreadable -> item { Unreadable() }
                is ExportContent.Ready -> if (what.contacts.isEmpty()) {
                    item {
                        Notice(
                            stringResource(
                                when {
                                    contactId != null -> R.string.contact_gone
                                    what.leavesOut -> R.string.empty_hidden
                                    else -> R.string.empty_contacts
                                },
                            ),
                            stringResource(R.string.export_nothing),
                        )
                    }
                } else {
                    item {
                        Hint(
                            pluralStringResource(R.plurals.export_count, what.contacts.size, what.contacts.size) +
                                if (what.leavesOut) " " + stringResource(R.string.export_leaves_out) else "",
                        )
                    }
                    item {
                        MainButton(stringResource(R.string.save)) {
                            try {
                                creator.launch(what.fileName)
                            } catch (_: ActivityNotFoundException) {
                                onMessage(R.string.no_app)
                            }
                        }
                    }
                    item { SideButton(stringResource(R.string.share), onClick = viewModel::share) }
                }
            }
        }
    }
}
