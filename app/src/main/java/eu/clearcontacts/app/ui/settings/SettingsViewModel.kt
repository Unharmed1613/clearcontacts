package eu.clearcontacts.app.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.ownReminderActive
import eu.clearcontacts.app.data.Settings
import eu.clearcontacts.app.reminders.NotificationPermission
import eu.clearcontacts.app.reminders.UnusedApps
import eu.clearcontacts.app.reminders.hasClearDays
import java.time.LocalTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsState(
    val sortOrder: NameOrder,
    val isReminderOn: Boolean,
    val reminderTime: LocalTime,
    val hasClearDays: Boolean,
    /** Whether Android would show a reminder. */
    val canNotify: Boolean,
    /** Whether Android stops the reminder if the app is not opened for some months. */
    val stopsWhenUnused: Boolean,
)

class SettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp

    /** What can change while the app is away. */
    private data class Phone(val hasClearDays: Boolean, val canNotify: Boolean)

    private val phone = MutableStateFlow(readPhone())
    private val stopsWhenUnused = MutableStateFlow(false)

    /** Null until the settings are read. */
    val state: StateFlow<SettingsState?> =
        combine(app.settings.sortOrder, app.settings.birthdayReminder, app.settings.reminderTime, phone, stopsWhenUnused) { sortOrder, choice, time, phone, stops ->
            SettingsState(sortOrder, ownReminderActive(choice, phone.hasClearDays), time, phone.hasClearDays, phone.canNotify, stops)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private fun readPhone() = Phone(app.hasClearDays(), NotificationPermission.canPost(app))

    fun refresh() {
        phone.value = readPhone()
        viewModelScope.launch { stopsWhenUnused.value = UnusedApps.isRestricted(app) }
    }

    fun setSortOrder(order: NameOrder) = change { setSortOrder(order) }

    fun setReminder(isOn: Boolean) = change(ofReminder = true) { setBirthdayReminder(isOn) }

    fun setReminderTime(time: LocalTime) = change(ofReminder = true) { setReminderTime(time) }

    /** In the order of the taps, and not in the scope of the screen, which may be left at once. */
    private fun change(ofReminder: Boolean = false, set: suspend Settings.() -> Unit) {
        app.settingChanges.launch {
            app.settings.set()
            // Always goes by what is set by then, so the next change need not wait for it.
            if (ofReminder) app.scope.launch { app.birthdayReminder.rescheduleAndCatchUp() }
        }
    }
}
