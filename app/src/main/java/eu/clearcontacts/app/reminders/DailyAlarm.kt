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
 * The one daily alarm at the reminder time. Inexact on purpose: [AlarmManager.setAndAllowWhileIdle]
 * needs no exact-alarm permission and still fires in Doze, possibly some minutes late.
 */
object DailyAlarm {
    /** Replaces the alarm by one [at] that time; without a time there is none any more. */
    fun set(context: Context, at: ZonedDateTime?) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val intent = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, AlarmReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (at == null) {
            alarms.cancel(intent)
            intent.cancel()
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toInstant().toEpochMilli(), intent)
        }
    }
}
