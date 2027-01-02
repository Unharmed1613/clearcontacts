package eu.clearcontacts.app.ui.settings

import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.LATEST_REMINDER_TIME
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.reminders.NotificationPermission
import eu.clearcontacts.app.reminders.UnusedApps
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.clearSwitchColors
import eu.clearcontacts.app.ui.theme.clearColors
import eu.clearcontacts.app.ui.transfer.Hint
import eu.clearcontacts.app.ui.transfer.Notice
import eu.clearcontacts.app.ui.transfer.SideButton
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** How the list is sorted, the reminder of birthdays, and the search for addresses. */
@Composable
fun SettingsScreen(onBack: () -> Unit, viewModel: SettingsViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose {}
    }
    Scaffold(
        containerColor = clearColors.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { ClearTopBar(stringResource(R.string.settings), navigationIcon = { BackButton(onBack) }) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            state?.let {
                SortOrder(it.sortOrder, viewModel::setSortOrder)
                Reminder(it, viewModel)
                it.searchesAddresses?.let { isOn -> Addresses(isOn, viewModel::setAddressSearch) }
            }
        }
    }
}

@Composable
private fun SortOrder(current: NameOrder, onChoose: (NameOrder) -> Unit) {
    val c = clearColors
    Title(stringResource(R.string.settings_sort))
    Group(Modifier.selectableGroup()) {
        listOf(NameOrder.FIRST_LAST to R.string.settings_sort_first, NameOrder.LAST_FIRST to R.string.settings_sort_last).forEach { (order, label) ->
            Row(
                Modifier.selectable(selected = order == current, role = Role.RadioButton) { onChoose(order) }.settingsRow(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(order == current, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = c.action, unselectedColor = c.body))
                Text(stringResource(label), style = MaterialTheme.typography.bodyLarge, color = c.heading, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Reminder(state: SettingsState, viewModel: SettingsViewModel) {
    val context = LocalContext.current
    var isRefused by rememberSaveable { mutableStateOf(false) }
    var isPickingTime by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(RequestPermission()) { isGranted ->
        isRefused = !isGranted
        viewModel.refresh()
        if (isGranted) viewModel.setReminder(true)
    }
    Title(stringResource(R.string.birthdays))
    Group {
        Row(
            Modifier.toggleable(value = state.isReminderOn, role = Role.Switch) { isOn ->
                val needed = NotificationPermission.name?.takeIf { isOn && !NotificationPermission.isGranted(context) }
                if (needed == null) viewModel.setReminder(isOn) else permission.launch(needed)
            }.settingsRow(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.settings_reminder),
                style = MaterialTheme.typography.bodyLarge,
                color = clearColors.heading,
                modifier = Modifier.weight(1f).padding(end = 16.dp),
            )
            Switch(checked = state.isReminderOn, onCheckedChange = null, colors = clearSwitchColors())
        }
        if (state.isReminderOn) {
            Column(Modifier.clickable(role = Role.Button) { isPickingTime = true }.settingsRow(), verticalArrangement = Arrangement.Center) {
                Text(stringResource(R.string.settings_reminder_time), style = MaterialTheme.typography.bodyLarge, color = clearColors.heading)
                Text(timeText(state.reminderTime), style = MaterialTheme.typography.bodyMedium, color = clearColors.body)
            }
        }
    }
    val problem = when {
        state.canNotify -> null
        state.isReminderOn -> R.string.settings_reminder_blocked
        isRefused -> R.string.settings_reminder_refused
        else -> null
    }
    if (problem != null) {
        Notice(stringResource(problem), isProblem = true)
        SideButton(stringResource(R.string.permission_open_settings)) { context.startActivity(NotificationPermission.settingsIntent(context)) }
    }
    Hint(stringResource(R.string.settings_reminder_hint))
    if (state.isReminderOn && state.stopsWhenUnused) {
        // Android wants it to be started for a result; the screen looks again anyway when it comes back.
        val unusedApps = rememberLauncherForActivityResult(StartActivityForResult()) {}
        Hint(stringResource(R.string.settings_unused))
        SideButton(stringResource(R.string.settings_unused_open)) { unusedApps.launch(UnusedApps.settingsIntent(context)) }
    }
    if (isPickingTime) {
        TimeDialog(
            initial = state.reminderTime,
            onPick = {
                isPickingTime = false
                viewModel.setReminderTime(it)
            },
            onDismiss = { isPickingTime = false },
        )
    }
}

@Composable
private fun Addresses(isOn: Boolean, onChange: (Boolean) -> Unit) {
    Title(stringResource(R.string.section_addresses))
    Group {
        Row(Modifier.toggleable(value = isOn, role = Role.Switch, onValueChange = onChange).settingsRow(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.settings_addresses),
                style = MaterialTheme.typography.bodyLarge,
                color = clearColors.heading,
                modifier = Modifier.weight(1f).padding(end = 16.dp),
            )
            Switch(checked = isOn, onCheckedChange = null, colors = clearSwitchColors())
        }
    }
    Hint(stringResource(R.string.settings_addresses_hint))
}

@Composable
private fun Title(text: String) = Text(
    text.uppercase(LocalResources.current.configuration.locales[0]),
    style = MaterialTheme.typography.labelLarge,
    color = clearColors.body,
    modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 16.dp, bottom = 8.dp).semantics { heading() },
)

/** Rows that read as one card. */
@Composable
private fun Group(modifier: Modifier = Modifier, rows: @Composable ColumnScope.() -> Unit) =
    Column(modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(clearColors.raised), content = rows)

private fun Modifier.settingsRow() = fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp)

/** With 12 or 24 hours, as the phone is set. */
@Composable
private fun timeText(time: LocalTime): String {
    val locale = LocalResources.current.configuration.locales[0]
    val pattern = DateFormat.getBestDateTimePattern(locale, if (DateFormat.is24HourFormat(LocalContext.current)) "Hm" else "hm")
    return DateTimeFormatter.ofPattern(pattern, locale).format(time)
}

/** A clock face, or two fields at large font sizes, where that would not fit. Takes no time after [LATEST_REMINDER_TIME]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeDialog(initial: LocalTime, onPick: (LocalTime) -> Unit, onDismiss: () -> Unit) {
    val picker = rememberTimePickerState(initial.hour, initial.minute, DateFormat.is24HourFormat(LocalContext.current))
    val time = LocalTime.of(picker.hour, picker.minute)
    val isTooLate = time > LATEST_REMINDER_TIME
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(shape = RoundedCornerShape(28.dp), color = clearColors.raised, modifier = Modifier.padding(16.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    stringResource(R.string.settings_reminder_time),
                    style = MaterialTheme.typography.titleLarge,
                    color = clearColors.heading,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp).semantics { heading() },
                )
                if (LocalDensity.current.fontScale >= 1.5f) TimeInput(picker) else TimePicker(picker)
                if (isTooLate) {
                    Text(
                        stringResource(R.string.settings_reminder_too_late, timeText(LATEST_REMINDER_TIME)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = clearColors.error,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                    TextButton(onClick = { onPick(time) }, enabled = !isTooLate) { Text(stringResource(R.string.ok)) }
                }
            }
        }
    }
}
