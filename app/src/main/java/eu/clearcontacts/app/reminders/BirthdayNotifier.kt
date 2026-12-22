package eu.clearcontacts.app.reminders

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.icu.text.ListFormatter
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import eu.clearcontacts.app.MainActivity
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.Upcoming
import eu.clearcontacts.app.core.title
import java.time.Duration
import java.time.ZonedDateTime

/** Shows the one notification of a day, in a channel of its own. */
class BirthdayNotifier(private val context: Context) {
    /** Names those of [birthdays], which are on the day of [now]; false if notifications are not allowed, so nothing was shown. */
    @SuppressLint("MissingPermission") // checked by NotificationPermission.canPost
    fun post(birthdays: List<Upcoming>, order: NameOrder, now: ZonedDateTime): Boolean {
        createChannel(context)
        if (!NotificationPermission.canPost(context)) return false
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, build(birthdays, order, now))
        return true
    }

    internal fun build(birthdays: List<Upcoming>, order: NameOrder, now: ZonedDateTime): Notification {
        val text = names(birthdays, order)
        return builder()
            .setContentTitle(context.resources.getQuantityString(R.plurals.birthdays_today, birthdays.size, birthdays.size))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open(birthdays))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            // On a locked screen nobody else needs to read whose birthday it is.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(builder().setContentTitle(context.getString(R.string.reminder_channel)).build())
            // It says "today", which is wrong from midnight on.
            .setTimeoutAfter(Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay(now.zone)).toMillis())
            .build()
    }

    private fun builder() = NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification)
        .setCategory(NotificationCompat.CATEGORY_REMINDER)

    /** "Anna Beispiel (41), Bert Muster and Carla (30)", as the language joins them. */
    private fun names(birthdays: List<Upcoming>, order: NameOrder): String {
        val names = birthdays.map { birthday ->
            val name = birthday.contact.title(order) ?: context.getString(R.string.no_name)
            if (birthday.turns == null) name else context.getString(R.string.name_with_age, name, birthday.turns)
        }
        return ListFormatter.getInstance(context.resources.configuration.locales[0]).format(names)
    }

    /** One person leads to the Contact, several to the list. */
    private fun open(birthdays: List<Upcoming>): PendingIntent {
        val intent = MainActivity.birthdayIntent(context, birthdays.singleOrNull()?.contact)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    companion object {
        const val CHANNEL_ID = "birthdays"
        internal const val NOTIFICATION_ID = 1

        /** Creates the channel, or renames it after a language change. */
        fun createChannel(context: Context) {
            val name = context.getString(R.string.reminder_channel)
            context.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(CHANNEL_ID, name, NotificationManager.IMPORTANCE_DEFAULT))
        }
    }
}
