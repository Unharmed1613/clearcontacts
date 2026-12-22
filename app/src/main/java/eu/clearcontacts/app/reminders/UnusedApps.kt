package eu.clearcontacts.app.reminders

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.content.PackageManagerCompat
import androidx.core.content.UnusedAppRestrictionsConstants
import eu.clearcontacts.app.data.logProblem
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Android withdraws the permissions of apps that are not opened for some months, and newer versions stop their alarms as
 * well. The user can switch that off for each app.
 */
object UnusedApps {
    /** Whether that applies to this app; false if Android does not tell. */
    suspend fun isRestricted(context: Context): Boolean = suspendCancellableCoroutine { continuation ->
        val status = PackageManagerCompat.getUnusedAppRestrictionsStatus(context)
        status.addListener({
            val isRestricted = try {
                when (status.get()) {
                    UnusedAppRestrictionsConstants.API_30_BACKPORT, UnusedAppRestrictionsConstants.API_30, UnusedAppRestrictionsConstants.API_31 -> true
                    else -> false
                }
            } catch (e: Exception) {
                logProblem("Asking for the restrictions of unused apps failed", e)
                false
            }
            continuation.resume(isRestricted)
        }, ContextCompat.getMainExecutor(context))
    }

    /** Where it can be switched off, to be started for a result. Only if [isRestricted]. */
    fun settingsIntent(context: Context): Intent = IntentCompat.createManageUnusedAppRestrictionsIntent(context, context.packageName)
}
