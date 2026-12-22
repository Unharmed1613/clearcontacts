package eu.clearcontacts.app.reminders

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** The notification permission (Android 13+), which is only asked for when the reminder is switched on. */
object NotificationPermission {
    /** The runtime permission to request, or null below Android 13 where none is needed. */
    val name: String? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.POST_NOTIFICATIONS else null

    fun isGranted(context: Context): Boolean =
        name == null || ContextCompat.checkSelfPermission(context, name) == PackageManager.PERMISSION_GRANTED

    /** True if a reminder would actually show: permission granted, and neither all notifications nor their channel switched off. */
    fun canPost(context: Context): Boolean {
        val manager = NotificationManagerCompat.from(context)
        return isGranted(context) && manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(BirthdayNotifier.CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** Where all of that can be switched on again. */
    fun settingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
}
