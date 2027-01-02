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
    /** Whether Android would show a reminder. */
    val canNotify: Boolean,
    /** Whether Android stops the reminder if the app is not opened for some months. */
    val stopsWhenUnused: Boolean,
    /** Whether addresses may be looked for online; null if the phone has no service for it. */
    val searchesAddresses: Boolean? = null,
)

class SettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp

    /** Can change while the app is away. */
    private val canNotify = MutableStateFlow(NotificationPermission.canPost(app))
    private val stopsWhenUnused = MutableStateFlow(false)

    /** Null until the settings are read. */
    val state: StateFlow<SettingsState?> =
        combine(app.settings.sortOrder, app.settings.birthdayReminder, app.settings.reminderTime, canNotify, stopsWhenUnused) { sortOrder, choice, time, canNotify, stops ->
            SettingsState(sortOrder, ownReminderActive(choice), time, canNotify, stops)
        }.combine(app.settings.addressSearch) { state, choice ->
            state.copy(searchesAddresses = if (app.addressLookup.isAvailable) choice == true else null)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun refresh() {
        canNotify.value = NotificationPermission.canPost(app)
        viewModelScope.launch { stopsWhenUnused.value = UnusedApps.isRestricted(app) }
    }

    fun setSortOrder(order: NameOrder) = change { setSortOrder(order) }

    fun setReminder(isOn: Boolean) = change(ofReminder = true) { setBirthdayReminder(isOn) }

    fun setReminderTime(time: LocalTime) = change(ofReminder = true) { setReminderTime(time) }

    fun setAddressSearch(isOn: Boolean) = change { setAddressSearch(isOn) }

    /** In the order of the taps, and not in the scope of the screen, which may be left at once. */
    private fun change(ofReminder: Boolean = false, set: suspend Settings.() -> Unit) {
        app.settingChanges.launch {
            app.settings.set()
            // Always goes by what is set by then, so the next change need not wait for it.
            if (ofReminder) app.scope.launch { app.birthdayReminder.rescheduleAndCatchUp() }
        }
    }
}
