package eu.clearcontacts.app.reminders

import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DEFAULT_REMINDER_TIME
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
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** What the reminder needs of the phone. */
interface ReminderPhone {
    fun now(): ZonedDateTime
    fun hasClearDays(): Boolean

    /** Sets the daily alarm to [at], or takes away every alarm if that is null. */
    fun schedule(at: ZonedDateTime?)

    /** Sets the other alarm, for the try with number [count] after one that failed. The daily one stays. */
    fun scheduleRetry(at: ZonedDateTime, count: Int)

    /** Whether a notification would appear right now. */
    fun canNotify(): Boolean

    /** The Contacts of all Accounts. Throws if they cannot be read. */
    suspend fun contacts(): List<Contact>

    /** Shows one notification about all [birthdays], which are today. False if it does not appear. */
    suspend fun notify(birthdays: List<Upcoming>): Boolean
}

/** How often a day another try is planned after one that failed. */
private const val MAX_RETRIES = 3
private const val RETRY_MINUTES = 15L

/** Android gives a broadcast 10 seconds, from which planning another try has to be left over. */
private val BROADCAST_LIMIT = 8.seconds

/** While the app is open there is more time, but nobody may lock out the others forever. */
private val APP_LIMIT = 60.seconds

/** To note something down is not worth more time than this. */
private val NOTE_LIMIT = 1.seconds

/**
 * Reminds of the birthdays of the day, once a day at the time that is set, or later on the same day if that was missed. What
 * goes wrong ends only this one check: tomorrow's alarm is set by then, and another one tries again soon. There may only be
 * one object of this. In [scope] the contacts are read, which can take longer than anybody waits for it.
 */
class BirthdayReminder(
    private val settings: Settings,
    private val phone: ReminderPhone,
    private val scope: CoroutineScope,
    private val onProblem: (String, Exception) -> Unit = ::logProblem,
) {
    /** One check at a time, or an alarm and a start of the app could both remind. */
    private val turn = Mutex()

    /** Like [Settings.remindedOn], but also if noting that down did not work or was not in time. */
    @Volatile
    private var shownOn: LocalDate? = null

    /** The alarm has fired: the daily one, or that of the try with number [retries] after one that failed. */
    suspend fun onAlarm(retries: Int = 0) = check(isAlarm = true, retries, BROADCAST_LIMIT)

    /** The same as [rescheduleAndCatchUp] in the short time that a broadcast has. */
    suspend fun onBroadcast() = check(isAlarm = false, retries = 0, BROADCAST_LIMIT)

    /**
     * Sets the alarm as the settings say, and makes up for one that was missed today. To be called whenever the alarm can
     * be gone or wrong: when the app starts, after booting, and after a change of the settings or the clock.
     */
    suspend fun rescheduleAndCatchUp() = check(isAlarm = false, retries = 0, APP_LIMIT)

    private suspend fun check(isAlarm: Boolean, retries: Int, limit: Duration) {
        /** Today and its tries so far, as soon as the daily alarm is set. */
        var planned: Pair<LocalDate, Int>? = null
        try {
            withTimeout(limit) {
                turn.withLock {
                    val isActive = ownReminderActive(settings.birthdayReminder.first(), phone.hasClearDays())
                    val now = phone.now()
                    val today = now.toLocalDate()
                    val time = settings.reminderTime.first()
                    val retriesToday = maxOf(retries, settings.reminderRetriesOn(today).first())
                    // Before the contacts are read, so that no problem with them breaks the chain.
                    phone.schedule(if (isActive) nextTriggerAt(now, time) else null)
                    planned = today to retriesToday
                    // An alarm can also be delayed beyond midnight; the new day has its own.
                    if (isActive && isReminderTimeReached(now, time)) remind(today, isAlarm)
                }
            }
        } catch (e: CancellationException) {
            if (e !is TimeoutCancellationException) throw e
            tryAgain(e, planned, retries)
        } catch (e: Exception) {
            tryAgain(e, planned, retries)
        }
    }

    /**
     * Plans another try after [problem]. If the daily alarm is [planned], only on the same day; otherwise nobody knows
     * what the settings say, and it goes on tomorrow at the latest.
     */
    private suspend fun tryAgain(problem: Exception, planned: Pair<LocalDate, Int>?, retries: Int) {
        onProblem("Reminding of birthdays failed", problem)
        try {
            val now = phone.now()
            val soon = now.plusMinutes(RETRY_MINUTES)
            if (planned == null) {
                if (retries < MAX_RETRIES) phone.scheduleRetry(soon, retries + 1) else phone.scheduleRetry(nextTriggerAt(now, DEFAULT_REMINDER_TIME), 0)
                return
            }
            val (today, retriesToday) = planned
            // Only noting it down failed. If the app is restarted before the next try, that would show it a second time.
            if (shownOn.covers(today)) return
            // Without access the next try would fail as well; opening the app after granting it makes up for today.
            if (problem is SecurityException || retriesToday >= MAX_RETRIES || soon.toLocalDate() != today) return
            phone.scheduleRetry(soon, retriesToday + 1)
            withTimeoutOrNull(NOTE_LIMIT) { settings.setReminderRetries(today, retriesToday + 1) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onProblem("Planning another try to remind failed", e)
        }
    }

    private suspend fun remind(today: LocalDate, isAlarm: Boolean) {
        if (shownOn.covers(today) || settings.remindedOn.first().covers(today)) return
        // The alarm looks again, because the time may have been moved to later since the last look.
        if (!isAlarm && settings.birthdaysCheckedOn.first().covers(today)) return
        if (!phone.canNotify()) return
        val contacts = readContacts().withoutAccounts(settings.hiddenAccounts.first())
        val birthdays = upcoming(contacts.sortedByTitle(settings.sortOrder.first(), Locale.getDefault()), today).filter { it.date == today }
        if (birthdays.isNotEmpty()) {
            if (!phone.notify(birthdays)) return
            shownOn = today
            // Also if the time is up just now, or it would come again.
            withContext(NonCancellable) { withTimeout(NOTE_LIMIT) { settings.setRemindedOn(today) } }
        }
        settings.setBirthdaysCheckedOn(today)
    }

    /** Apart from the caller: a query that hangs cannot be interrupted, only left behind. */
    private suspend fun readContacts(): List<Contact> {
        val reading = scope.async { phone.contacts() }
        try {
            return reading.await()
        } finally {
            reading.cancel()
        }
    }

    /**
     * Whether nothing is left to do [today] if it was done for this day last. That is so for the same day, and also if this
     * day is tomorrow: whoever flies over the date line, from Tokyo to Honolulu for example, lives through a
     * day again whose birthdays were already named in Tokyo. Neither that day nor the one after it is named twice.
     */
    private fun LocalDate?.covers(today: LocalDate) = this == today || this == today.plusDays(1)
}
