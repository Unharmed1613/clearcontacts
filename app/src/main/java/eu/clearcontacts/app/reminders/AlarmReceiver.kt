package eu.clearcontacts.app.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import eu.clearcontacts.app.ClearContactsApp
import kotlinx.coroutines.launch

/** Fires once a day at the reminder time, and again soon after if something went wrong. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = remind(context) { onAlarm(intent.getIntExtra(DailyAlarm.EXTRA_RETRIES, 0)) }
}

/** Runs [block], which has to be over before Android's limit for broadcasts, and keeps the process alive for it. */
internal fun BroadcastReceiver.remind(context: Context, block: suspend BirthdayReminder.() -> Unit) {
    val app = context.applicationContext as ClearContactsApp
    // Null if a test calls the receiver itself.
    val pending: BroadcastReceiver.PendingResult? = goAsync()
    app.scope.launch {
        try {
            app.birthdayReminder.block()
        } finally {
            pending?.finish()
        }
    }
}
