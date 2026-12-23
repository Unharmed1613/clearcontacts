package eu.clearcontacts.app.ui.transfer

import android.app.Application
import android.content.ActivityNotFoundException
import androidx.annotation.StringRes
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.R
import eu.clearcontacts.app.data.ExportProblem
import eu.clearcontacts.app.data.ExportScope
import eu.clearcontacts.app.data.ExportState
import eu.clearcontacts.app.data.Leftover
import eu.clearcontacts.app.data.shareUri
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.Unreadable
import eu.clearcontacts.app.ui.namedContacts
import eu.clearcontacts.app.ui.shareContacts
import eu.clearcontacts.app.ui.theme.clearColors
import java.io.File

/** Saves or shares the Contact with [contactId], or all visible ones if that is null. */
@Composable
fun ExportScreen(contactId: Long?, lookupKey: String, onBack: () -> Unit, onMessage: (Int) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val viewModel: ExportViewModel = viewModel { ExportViewModel(app, contactId, lookupKey) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val content by viewModel.content.collectAsStateWithLifecycle()
    val offer: (File) -> Unit = { file ->
        viewModel.onShared()
        if (!context.shareContacts(shareUri(context, file))) onMessage(R.string.no_app)
    }
    LifecycleResumeEffect(state) {
        viewModel.onSeen(state)
        // Only while the screen is in front: Android would not let the chooser open otherwise.
        viewModel.fileToOffer(state)?.let(offer)
        onPauseOrDispose {}
    }
    // The list asks for access again.
    LaunchedEffect(content) { if (content == ExportContent.NoPermission) onBack() }
    // Tells a new document from one that was there before, also if Android ends the app meanwhile.
    var askedAt by rememberSaveable { mutableLongStateOf(0) }
    val creator = rememberLauncherForActivityResult(CreateDocument("text/x-vcard")) {
        if (it != null && !viewModel.save(it, askedAt)) onMessage(R.string.export_other_running)
    }

    Scaffold(
        containerColor = clearColors.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { ClearTopBar(stringResource(R.string.export), navigationIcon = { BackButton(onBack) }) },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            when (val now = state) {
                is ExportState.Running -> {
                    item { Progress(stringResource(R.string.export_writing), now.done.takeIf { now.total != null }, now.total ?: 0, detail = scopeText(now.request.scope)) }
                    item { SideButton(stringResource(R.string.stop), onClick = viewModel::stop) }
                    return@LazyColumn
                }
                is ExportState.Done -> item {
                    Notice(
                        pluralStringResource(R.plurals.export_done, now.contacts, now.contacts),
                        scopeText(now.request.scope),
                        leftOutText(now.leftOut),
                        if (now.photosLost > 0) pluralStringResource(R.plurals.export_photos_lost, now.photosLost, now.photosLost) else null,
                    )
                }
                is ExportState.Failed -> item {
                    Notice(
                        stringResource(problemText(now.problem)),
                        scopeText(now.request.scope),
                        leftOutText(now.leftOut),
                        leftoverText(now.leftover)?.let { stringResource(it) },
                        isProblem = true,
                    )
                }
                ExportState.Idle -> Unit
            }
            // Which file the buttons below would share must not be in doubt, so this one comes first.
            val waiting = (state as? ExportState.Done)?.toShare
            if (waiting != null) {
                item { MainButton(stringResource(R.string.share)) { offer(waiting) } }
                item { SideButton(stringResource(R.string.done), onClick = viewModel::close) }
                leftOut(state)
                return@LazyColumn
            }
            when (val what = content) {
                ExportContent.Loading, ExportContent.NoPermission -> Unit
                ExportContent.Unreadable -> item { Unreadable() }
                ExportContent.AllUnreadable -> item { ContactsUnreadable(viewModel::retry) }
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
                            // Whose data it is must not be in doubt before it is handed on.
                            (what.title?.let { stringResource(R.string.export_one, it) } ?: pluralStringResource(R.plurals.export_count, what.contacts.size, what.contacts.size)) +
                                if (what.leavesOut) " " + stringResource(R.string.export_leaves_out) else "",
                        )
                    }
                    item { Hint(stringResource(R.string.export_not_written)) }
                    item {
                        MainButton(stringResource(R.string.save)) {
                            askedAt = System.currentTimeMillis()
                            try {
                                creator.launch(what.fileName)
                            } catch (_: ActivityNotFoundException) {
                                onMessage(R.string.no_app)
                            }
                        }
                    }
                    item { SideButton(stringResource(R.string.share)) { if (!viewModel.share()) onMessage(R.string.export_other_running) } }
                }
            }
            leftOut(state)
        }
    }
}

private fun LazyListScope.leftOut(state: ExportState) {
    val names = when (state) {
        is ExportState.Done -> state.leftOut
        is ExportState.Failed -> state.leftOut
        else -> emptyList()
    }
    namedContacts(R.string.export_left_out_names, names.map { it to null })
}

@Composable
private fun scopeText(scope: ExportScope): String = when (scope) {
    ExportScope.All -> stringResource(R.string.export_scope_all)
    is ExportScope.One -> if (scope.title.isEmpty()) stringResource(R.string.export_scope_one) else stringResource(R.string.export_scope_name, scope.title)
}

@Composable
private fun leftOutText(names: List<String>): String? =
    if (names.isEmpty()) null else pluralStringResource(R.plurals.export_left_out, names.size, names.size)

@StringRes
internal fun problemText(problem: ExportProblem): Int = when (problem) {
    ExportProblem.STOPPED -> R.string.export_stopped
    ExportProblem.NOT_WRITTEN -> R.string.export_failed
    ExportProblem.CONTACT_GONE -> R.string.export_gone
    ExportProblem.UNREADABLE -> R.string.export_unreadable
    ExportProblem.NO_ACCESS -> R.string.export_no_access
    ExportProblem.NOTHING_WRITTEN -> R.string.export_empty
}

@StringRes
internal fun leftoverText(leftover: Leftover): Int? = when (leftover) {
    Leftover.NOTHING -> null
    Leftover.INCOMPLETE -> R.string.export_leftover
    Leftover.PERHAPS_EMPTY -> R.string.export_perhaps_empty
    Leftover.OVERWRITTEN -> R.string.export_overwritten
}
