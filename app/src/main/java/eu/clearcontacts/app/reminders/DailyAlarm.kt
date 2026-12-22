package eu.clearcontacts.app.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * [time] on [day] where [now] is. If the clocks are changed just then, a time that is left out comes an hour later, and of
 * one that comes twice the first counts.
 */
private fun reminderOn(day: LocalDate, time: LocalTime, now: ZonedDateTime): ZonedDateTime = ZonedDateTime.of(day, time, now.zone)

/** Today at [time] if that is still ahead of [now], otherwise tomorrow at [time]. */
internal fun nextTriggerAt(now: ZonedDateTime, time: LocalTime): ZonedDateTime {
    val today = now.toLocalDate()
    return reminderOn(today, time, now).takeIf { it.isAfter(now) } ?: reminderOn(today.plusDays(1), time, now)
}

/** True from today's reminder [time] on until midnight. */
internal fun isReminderTimeReached(now: ZonedDateTime, time: LocalTime): Boolean = !now.isBefore(reminderOn(now.toLocalDate(), time, now))

/**
 * The daily alarm at the reminder time, and one for another try. Inexact on purpose: [AlarmManager.setAndAllowWhileIdle]
 * needs no exact-alarm permission and still fires in Doze, but Android may bring it up to an hour late. That is why there
 * is a [eu.clearcontacts.app.core.LATEST_REMINDER_TIME].
 */
object DailyAlarm {
    internal const val EXTRA_RETRIES = "eu.clearcontacts.app.extra.RETRIES"
    private const val DAILY = 0
    private const val RETRY = 1

    /** Replaces the daily alarm by one [at] that time; without a time there is none any more, nor one for another try. */
    fun set(context: Context, at: ZonedDateTime?) {
        if (at == null) {
            cancel(context, DAILY)
            cancel(context, RETRY)
        } else {
            set(context, DAILY, at, retries = 0)
        }
    }

    /** Sets the alarm for the try with number [count]. */
    fun setRetry(context: Context, at: ZonedDateTime, count: Int) = set(context, RETRY, at, count)

    private fun set(context: Context, which: Int, at: ZonedDateTime, retries: Int) =
        alarms(context).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toInstant().toEpochMilli(), intent(context, which, retries))

    private fun cancel(context: Context, which: Int) {
        val intent = intent(context, which, retries = 0)
        alarms(context).cancel(intent)
        intent.cancel()
    }

    private fun alarms(context: Context) = context.getSystemService(AlarmManager::class.java)

    private fun intent(context: Context, which: Int, retries: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        which,
        Intent(context, AlarmReceiver::class.java).putExtra(EXTRA_RETRIES, retries),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
