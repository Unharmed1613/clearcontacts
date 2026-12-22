package eu.clearcontacts.app.ui.edit

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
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
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.FormField
import eu.clearcontacts.app.core.Overlap
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.accounts.AccountPicker
import eu.clearcontacts.app.ui.permission.openAppSettings
import eu.clearcontacts.app.ui.theme.clearColors

/** The form for the Raw contact [rawId], or for a new contact if that is null. */
@Composable
fun EditScreen(rawId: Long?, onBack: () -> Unit, onSaved: (SaveOutcome) -> Unit) {
    val context = LocalContext.current
    val activity = checkNotNull(LocalActivity.current)
    val app = context.applicationContext as Application
    val viewModel: EditViewModel = viewModel { EditViewModel(app, rawId) }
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

    val snackbar = remember { SnackbarHostState() }
    val problem = state.problem?.let { stringResource(problemText(it)) }
    val openSettings = stringResource(R.string.permission_open_settings)
    LaunchedEffect(state.problem) {
        if (problem == null) return@LaunchedEffect
        val action = openSettings.takeIf { state.problem == SaveProblem.NO_ACCESS }
        val result = snackbar.showSnackbar(problem, action, duration = SnackbarDuration.Long)
        viewModel.problemShown()
        if (result == SnackbarResult.ActionPerformed) activity.openAppSettings()
    }

    // The right to write is only asked for once there is something to write.
    val permission = rememberLauncherForActivityResult(RequestPermission()) { granted ->
        if (granted) viewModel.save() else viewModel.report(SaveProblem.NO_ACCESS)
    }
    val save = {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED
        if (granted) viewModel.save() else permission.launch(Manifest.permission.WRITE_CONTACTS)
    }

    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val leave = {
        when (viewModel.leaving()) {
            Leaving.WAIT -> Unit
            Leaving.ASK -> confirmDiscard = true
            Leaving.GO -> onBack()
        }
    }
    BackHandler(enabled = state.isTouched || state.saving, onBack = leave)

    Scaffold(
        containerColor = c.page,
        // Includes the keyboard.
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            ClearTopBar(
                stringResource(if (rawId == null) R.string.add_contact else R.string.edit),
                navigationIcon = { BackButton(leave) },
                actions = {
                    TextButton(onClick = save, enabled = state.form != null && !state.saving) {
                        Text(stringResource(R.string.save), color = c.mark)
                    }
                },
            )
        },
    ) { padding ->
        val form = state.form ?: return@Scaffold
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            if (state.overlaps.isNotEmpty()) Overlaps(state.overlaps)
            AccountCard(state, onPick = viewModel::pickAccount.takeIf { rawId == null })
            FormFields(form, viewModel::update)
            Button(
                onClick = save,
                enabled = !state.saving,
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

private fun problemText(problem: SaveProblem): Int = when (problem) {
    SaveProblem.EMPTY -> R.string.save_empty
    SaveProblem.NO_ACCESS -> R.string.save_no_access
    SaveProblem.DEVICE_LOCKED -> R.string.account_locked
    SaveProblem.REJECTED -> R.string.save_rejected
    SaveProblem.GONE -> R.string.save_gone
    SaveProblem.FAILED -> R.string.save_failed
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
}
