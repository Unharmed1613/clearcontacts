package eu.clearcontacts.app.ui.history

import android.app.Application
import android.text.format.DateUtils
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.R
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.Cause
import eu.clearcontacts.app.data.Version
import eu.clearcontacts.app.data.VersionResult
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.contact.accountLabel
import eu.clearcontacts.app.ui.permission.openAppSettings
import eu.clearcontacts.app.ui.permission.rememberWriteAccess
import eu.clearcontacts.app.ui.safety.ChangeText
import eu.clearcontacts.app.ui.safety.Detail
import eu.clearcontacts.app.ui.safety.SettingsButton
import eu.clearcontacts.app.ui.theme.clearColors
import eu.clearcontacts.app.ui.transfer.Hint
import eu.clearcontacts.app.ui.transfer.Notice

/** How the Contact that the Raw contact [rawId] belongs to was before clearcontacts changed it. [onDone] is called after one version was brought back. */
@Composable
fun HistoryScreen(rawId: Long, onBack: () -> Unit, onDone: (VersionResult.Done) -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val viewModel: HistoryViewModel = viewModel(key = "history-$rawId") { HistoryViewModel(app, rawId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activity = checkNotNull(LocalActivity.current)
    var isRefused by rememberSaveable { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<Version?>(null) }
    val putBack = rememberWriteAccess { granted ->
        isRefused = !granted
        if (granted) chosen?.let(viewModel::putBack)
    }
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose {}
    }
    val outcome = state.outcome
    LaunchedEffect(outcome) { if (outcome != null) onDone(outcome) }
    // The contact screen says so.
    LaunchedEffect(state.isGone) { if (state.isGone) onBack() }

    Scaffold(
        containerColor = clearColors.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { ClearTopBar(stringResource(R.string.history), navigationIcon = { BackButton(onBack) }) },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            item { Hint(stringResource(R.string.history_hint)) }
            state.problem?.let { problem -> item { Notice(stringResource(problem), isProblem = true) } }
            if (isRefused) {
                item { Notice(stringResource(R.string.restore_write_refused), isProblem = true) }
                item { SettingsButton(activity::openAppSettings) }
            }
            val versions = state.versions ?: return@LazyColumn
            if (versions.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.history_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = clearColors.heading,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }
            }
            items(versions, key = { it.kept.file.name }) { version ->
                VersionCard(version, state.accounts.takeIf { state.isLinked }, isEnabled = !state.isBusy && outcome == null) {
                    chosen = version
                    putBack()
                }
            }
        }
    }
}

/** One [version] and what bringing it back would do. With [accounts], it names the one that the part is in. */
@Composable
private fun VersionCard(version: Version, accounts: List<AccountInfo>?, isEnabled: Boolean, onPutBack: () -> Unit) {
    val c = clearColors
    val date = DateUtils.formatDateTime(
        LocalContext.current,
        version.kept.at.toEpochMilli(),
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME,
    )
    val title = stringResource(version.kept.cause.label, date)
    val putBack = stringResource(R.string.history_put_back)
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(c.raised)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Column(Modifier.semantics(mergeDescendants = true) { heading() }) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = c.heading)
            if (accounts != null) Detail(stringResource(R.string.account, accountLabel(version.change.current.account, accounts, stringResource(R.string.account_device))))
        }
        ChangeText(version.change)
        TextButton(
            onPutBack,
            // Its text begins where the others do. Several of them would sound the same.
            Modifier.offset(x = (-12).dp).heightIn(min = 48.dp).semantics { contentDescription = "$putBack, $title" },
            enabled = isEnabled,
        ) { Text(putBack, color = if (isEnabled) c.mark else c.body) }
    }
}

private val Cause.label: Int
    @StringRes get() = when (this) {
        Cause.MERGE -> R.string.history_merge
        Cause.RESTORE -> R.string.history_restore
        // Whatever is deleted is in the trash instead.
        Cause.EDIT, Cause.DELETE -> R.string.history_edit
    }
