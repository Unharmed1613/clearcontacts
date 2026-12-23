package eu.clearcontacts.app.reminders

import android.content.Context
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.Upcoming
import java.time.ZonedDateTime

/** The real one. [load] reads the Contacts, [displayOrder] tells how names are written. */
class AndroidReminderPhone(
    private val context: Context,
    private val load: suspend () -> List<Contact>,
    private val displayOrder: suspend () -> NameOrder,
) : ReminderPhone {
    override fun now(): ZonedDateTime = ZonedDateTime.now()

    override fun schedule(at: ZonedDateTime?) {
        // From now on Android's settings show it.
        if (at != null) BirthdayNotifier.createChannel(context)
        DailyAlarm.set(context, at)
    }

    override fun scheduleRetry(at: ZonedDateTime, count: Int) = DailyAlarm.setRetry(context, at, count)

    override fun canNotify() = NotificationPermission.canPost(context)

    override suspend fun contacts() = load()

    override suspend fun notify(birthdays: List<Upcoming>) = BirthdayNotifier(context).post(birthdays, displayOrder(), now())
}
