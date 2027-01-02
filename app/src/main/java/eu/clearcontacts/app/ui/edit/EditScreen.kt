package eu.clearcontacts.app.ui.edit

import android.app.Application
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.FormField
import eu.clearcontacts.app.core.Overlap
import eu.clearcontacts.app.core.Prefill
import eu.clearcontacts.app.core.PrefillNote
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.Unreadable
import eu.clearcontacts.app.ui.accounts.AccountCard
import eu.clearcontacts.app.ui.accounts.AccountPicker
import eu.clearcontacts.app.ui.permission.openAppSettings
import eu.clearcontacts.app.ui.permission.rememberWriteAccess
import eu.clearcontacts.app.ui.photo.CropScreen
import eu.clearcontacts.app.ui.photo.PhotoInput
import eu.clearcontacts.app.ui.photo.rememberPhotoSources
import eu.clearcontacts.app.ui.theme.clearColors

/** The form for the Raw contact [rawId], or for a new contact if that is null, filled in with what is in [prefill]. */
@Composable
fun EditScreen(rawId: Long?, onBack: () -> Unit, prefill: Prefill? = null, onSaved: (SaveOutcome) -> Unit) {
    val context = LocalContext.current
    val activity = checkNotNull(LocalActivity.current)
    val app = context.applicationContext as Application
    val viewModel: EditViewModel = viewModel { EditViewModel(app, rawId, prefill = prefill) }
    val state = viewModel.state
    val c = clearColors

    LaunchedEffect(state.outcome) { state.outcome?.let(onSaved) }
    LaunchedEffect(state.missing) {
        if (state.missing) {
            // A toast, because it has to outlive this screen.
            Toast.makeText(context, R.string.contact_gone, Toast.LENGTH_LONG).show()
            onBack()
        }
    }

    val scroll = rememberScrollState()
    ScrollUpForNews(state.problemCount, state.problem != null, scroll)
    ScrollUpForNews(state.overlapCount, state.overlaps.isNotEmpty(), scroll)

    val photo = viewModel.photo
    val photoSources = rememberPhotoSources(photo)

    val save = rememberWriteAccess { granted -> if (granted) viewModel.save() else viewModel.report(SaveProblem.NO_ACCESS) }

    // Without it, Android does not tell which accounts there are.
    val pickAccount = rememberWriteAccess { granted -> if (granted) viewModel.pickAccount() else viewModel.report(SaveProblem.NO_ACCESS) }

    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val leave = {
        when (viewModel.leaving()) {
            Leaving.WAIT -> Unit
            Leaving.ASK -> confirmDiscard = true
            Leaving.GO -> onBack()
        }
    }
    BackHandler(enabled = state.isTouched || photo.input != PhotoInput.Unchanged || state.saving, onBack = leave)

    photo.cropping?.let { image ->
        CropScreen(image, photo.zoom, photo::changeZoom, enabled = !photo.isWorking, onCancel = photo::cancelCrop, onCrop = photo::crop)
        return
    }
    val canSave = state.form != null && !state.saving && !photo.isBusy

    Scaffold(
        containerColor = c.page,
        // Includes the keyboard.
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            ClearTopBar(
                stringResource(if (rawId == null) R.string.add_contact else R.string.edit),
                navigationIcon = { BackButton(leave) },
                actions = {
                    TextButton(onClick = save, enabled = canSave) {
                        Text(stringResource(R.string.save), color = c.mark)
                    }
                },
            )
        },
    ) { padding ->
        if (state.unreadable) Unreadable(Modifier.padding(padding))
        val form = state.form ?: return@Scaffold
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(scroll).padding(bottom = 24.dp)) {
            // Anew for each attempt, so that TalkBack reads the same problem again.
            key(state.problemCount) { state.problem?.let { Problem(it, onOpenSettings = activity::openAppSettings) } }
            key(state.overlapCount) { if (state.overlaps.isNotEmpty()) Overlaps(state.overlaps) }
            state.prefillNote?.let { FilledIn(it) }
            AccountCard(
                state.account, state.accounts, state.accountStandsIn,
                hiddenNote = if (rawId == null && state.account?.key in state.hiddenAccounts) stringResource(R.string.account_hidden) else null,
                onPick = pickAccount.takeIf { rawId == null },
            )
            PhotoCard(photo, form, enabled = !state.saving, photoSources)
            FormFields(form, viewModel.addressSearch, viewModel::update)
            Button(
                onClick = save,
                enabled = canSave,
                colors = ButtonDefaults.buttonColors(containerColor = c.action, contentColor = c.onAction),
                contentPadding = PaddingValues(vertical = 16.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(stringResource(R.string.save), style = MaterialTheme.typography.titleMedium)
            }
        }
    }

    if (state.pickingAccount) {
        AccountPicker(stringResource(R.string.choose_account), state.accounts, viewModel::dismissAccountPicker, viewModel::chooseAccount)
    }
    if (state.conflict) {
        AlertDialog(
            // Leaving the question without an answer loses nothing either.
            onDismissRequest = viewModel::keepEditing,
            title = { Text(stringResource(R.string.conflict_title)) },
            text = { Text(stringResource(R.string.conflict_text)) },
            confirmButton = { TextButton(onClick = viewModel::keepEditing) { Text(stringResource(R.string.keep_editing)) } },
            dismissButton = { TextButton(onClick = viewModel::reload) { Text(stringResource(R.string.conflict_reload), color = c.error) } },
        )
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(stringResource(R.string.discard_title)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    onBack()
                }) { Text(stringResource(R.string.discard), color = c.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text(stringResource(R.string.keep_editing)) } },
        )
    }
}

/** Shows the top, where the news stand, each time that [count] has grown: the user may have saved from the lower end. */
@Composable
private fun ScrollUpForNews(count: Int, isThere: Boolean, scroll: ScrollState) {
    // Kept, so that turning the phone does not scroll away from where the user is by now.
    var seen by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(count) {
        if (count == seen) return@LaunchedEffect
        seen = count
        if (isThere) scroll.animateScrollTo(0)
    }
}

private fun problemText(problem: SaveProblem): Int = when (problem) {
    SaveProblem.EMPTY -> R.string.save_empty
    SaveProblem.EMPTIED -> R.string.save_emptied
    SaveProblem.EMPTIED_PART -> R.string.save_emptied_part
    SaveProblem.NO_ACCESS -> R.string.save_no_access
    SaveProblem.DEVICE_LOCKED -> R.string.account_locked
    SaveProblem.REJECTED -> R.string.save_rejected
    SaveProblem.GONE -> R.string.save_gone
    SaveProblem.UNREADABLE -> R.string.save_unreadable
    SaveProblem.FAILED -> R.string.save_failed
}

/** Says why nothing was saved. */
@Composable
private fun Problem(problem: SaveProblem, onOpenSettings: () -> Unit) {
    val c = clearColors
    FormCard {
        Text(
            stringResource(problemText(problem)),
            style = MaterialTheme.typography.titleMedium,
            color = c.error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (problem == SaveProblem.NO_ACCESS) {
            TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.permission_open_settings), color = c.mark) }
        }
    }
}

/** Says what became of that which another app has sent. */
@Composable
private fun FilledIn(note: PrefillNote) {
    val text = when (note) {
        PrefillNote.PARTIAL -> R.string.prefill_partial
        PrefillNote.KNOWN -> R.string.prefill_known
    }
    FormCard {
        Text(stringResource(text), color = clearColors.body, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

/** Names what was changed elsewhere and would be replaced by saving. */
@Composable
private fun Overlaps(overlaps: List<Overlap>) {
    val c = clearColors
    FormCard(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
        Text(stringResource(R.string.overlaps_title), style = MaterialTheme.typography.titleMedium, color = c.heading)
        overlaps.forEach { overlap ->
            Text(
                stringResource(R.string.overlap, stringResource(fieldLabel(overlap.field)), overlap.theirs.ifEmpty { stringResource(R.string.overlap_removed) }),
                color = c.body,
                maxLines = 6,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(stringResource(R.string.overlaps_hint), style = MaterialTheme.typography.bodySmall, color = c.body)
    }
}

private fun fieldLabel(field: FormField): Int = when (field) {
    FormField.NAME -> R.string.field_name
    FormField.COMPANY -> R.string.field_organization
    FormField.JOB_TITLE -> R.string.field_job_title
    FormField.NUMBER -> R.string.field_number
    FormField.EMAIL -> R.string.field_email
    FormField.ADDRESS -> R.string.field_address
    FormField.WEBSITE -> R.string.field_website
    FormField.BIRTHDAY -> R.string.field_birthday
    FormField.NOTE -> R.string.field_note
    FormField.CUSTOM_FIELDS -> R.string.section_fields
    FormField.PHOTO -> R.string.field_photo
}
