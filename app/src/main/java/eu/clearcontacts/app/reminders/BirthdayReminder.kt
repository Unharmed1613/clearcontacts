package eu.clearcontacts.app.reminders

import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.Upcoming
import eu.clearcontacts.app.core.ownReminderActive
import eu.clearcontacts.app.core.sortedByTitle
import eu.clearcontacts.app.core.upcoming
import eu.clearcontacts.app.core.withoutAccounts
import eu.clearcontacts.app.data.Settings
import eu.clearcontacts.app.data.logProblem
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the reminder needs of the phone. */
interface ReminderPhone {
    fun now(): ZonedDateTime
    fun hasClearDays(): Boolean

    /** Sets the only alarm to [at], or takes it away if that is null. */
    fun schedule(at: ZonedDateTime?)

    /** Whether a notification would appear right now. */
    fun canNotify(): Boolean

    /** The Contacts of all Accounts. Throws if they cannot be read. */
    suspend fun contacts(): List<Contact>

    /** Shows one notification about all [birthdays], which are today. False if it does not appear. */
    suspend fun notify(birthdays: List<Upcoming>): Boolean
}

/**
 * Reminds of the birthdays of the day, once a day at the time that is set, or later on the same day if that was missed. Nothing
 * that goes wrong ends more than this one check. There may only be one object of this.
 */
class BirthdayReminder(private val settings: Settings, private val phone: ReminderPhone, private val onProblem: (String, Exception) -> Unit = ::logProblem) {
    /** One check at a time, or an alarm and a start of the app could both remind. */
    private val turn = Mutex()

    /** The alarm has fired. */
    suspend fun onAlarm() = check(isAlarm = true)

    /**
     * Sets the alarm as the settings say, and makes up for one that was missed today. To be called whenever the alarm can
     * be gone or wrong: when the app starts, after booting, and after a change of the settings or the clock.
     */
    suspend fun rescheduleAndCatchUp() = check(isAlarm = false)

    private suspend fun check(isAlarm: Boolean) = turn.withLock {
        try {
            val isActive = ownReminderActive(settings.birthdayReminder.first(), phone.hasClearDays())
            val now = phone.now()
            val time = settings.reminderTime.first()
            // First, so that no problem breaks the chain.
            phone.schedule(if (isActive) nextTriggerAt(now, time) else null)
            // An alarm can also be delayed beyond midnight; the new day has its own.
            if (isActive && isReminderTimeReached(now, time)) remind(now.toLocalDate(), isAlarm)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onProblem("Reminding of birthdays failed", e)
        }
    }

    private suspend fun remind(today: LocalDate, isAlarm: Boolean) {
        if (settings.remindedOn.first().covers(today)) return
        // The alarm looks again, because the time may have been moved to later since the last look.
        if (!isAlarm && settings.birthdaysCheckedOn.first().covers(today)) return
        if (!phone.canNotify()) return
        val contacts = phone.contacts().withoutAccounts(settings.hiddenAccounts.first())
        val birthdays = upcoming(contacts.sortedByTitle(settings.sortOrder.first(), Locale.getDefault()), today).filter { it.date == today }
        if (birthdays.isNotEmpty()) {
            if (!phone.notify(birthdays)) return
            settings.setRemindedOn(today)
        }
        settings.setBirthdaysCheckedOn(today)
    }

    /** Whether this is [today], or tomorrow: then a flight to the west has brought back a day that is over. */
    private fun LocalDate?.covers(today: LocalDate) = this == today || this == today.plusDays(1)
}
