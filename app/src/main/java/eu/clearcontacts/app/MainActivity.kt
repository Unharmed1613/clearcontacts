package eu.clearcontacts.app

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.os.BundleCompat
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.data.isOwnFile
import eu.clearcontacts.app.request.Shown
import eu.clearcontacts.app.request.contactUriOf
import eu.clearcontacts.app.ui.ClearContactsNavHost
import eu.clearcontacts.app.ui.Route
import eu.clearcontacts.app.ui.theme.ClearContactsTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    /** A file from another app that has not been opened yet. */
    private var received by mutableStateOf<Uri?>(null)

    /** Where a tapped reminder leads, until that is open. */
    private var reminded by mutableStateOf<Route?>(null)

    /** A Contact that another app wants to have shown, until it is. */
    private var shown by mutableStateOf<Shown?>(null)

    override fun onStart() {
        super.onStart()
        // Picks up changed permissions and whatever happened while the app was away.
        val app = application as ClearContactsApp
        app.reader.refresh()
        // Android drops the alarm of an app that was stopped by force.
        app.scope.launch { app.birthdayReminder.rescheduleAndCatchUp() }
    }

    override fun onStop() {
        super.onStop()
        // Whoever leaves the app cannot undo any more. Turning the phone is not leaving.
        if (!isChangingConfigurations) (application as ClearContactsApp).pendingDelete.commitNow()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Otherwise it is the same intent as before, after turning the phone for example.
        if (savedInstanceState == null) {
            received = vCardOf(intent)
            reminded = remindedOf(intent)
            shown = shownOf(intent, isOnly = true)
        } else {
            // The user may still be about to allow reading the contacts.
            shown = BundleCompat.getParcelable(savedInstanceState, STATE_SHOWN, Uri::class.java)
                ?.let { Shown(it, savedInstanceState.getBoolean(STATE_SHOWN_ONLY)) }
        }
        setContent {
            ClearContactsTheme {
                ClearContactsNavHost(received, onReceived = { received = null }, reminded, onReminded = { reminded = null }, shown, onShown = { shown = null })
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        shown?.let {
            outState.putParcelable(STATE_SHOWN, it.uri)
            outState.putBoolean(STATE_SHOWN_ONLY, it.isOnly)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        vCardOf(intent)?.let { received = it }
        remindedOf(intent)?.let { reminded = it }
        shownOf(intent, isOnly = false)?.let { shown = it }
    }

    companion object {
        private const val STATE_SHOWN = "shown"
        private const val STATE_SHOWN_ONLY = "shownOnly"
        private const val EXTRA_BIRTHDAYS = "eu.clearcontacts.app.extra.BIRTHDAYS"
        private const val EXTRA_RAW_ID = "eu.clearcontacts.app.extra.RAW_ID"

        /** Opens [contact], or the list of the birthdays without one. */
        fun birthdayIntent(context: Context, contact: Contact?): Intent = Intent(context, MainActivity::class.java).apply {
            putExtra(EXTRA_BIRTHDAYS, true)
            if (contact != null) putExtra(EXTRA_RAW_ID, contact.namedAfter.id)
        }

        /** What [intent] is to open if it is a [birthdayIntent]. */
        internal fun remindedOf(intent: Intent): Route? {
            if (!intent.getBooleanExtra(EXTRA_BIRTHDAYS, false) || intent.isRepeated) return null
            return if (intent.hasExtra(EXTRA_RAW_ID)) Route.Contact(intent.getLongExtra(EXTRA_RAW_ID, 0)) else Route.Birthdays
        }
    }
}

/** Whether this comes from the list of recent apps, which hands out the intent of the last start once more. */
private val Intent.isRepeated get() = flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0

/**
 * The file that another app wants to have opened with [intent]. Never a path or an address of our own files: those we
 * can read ourselves, so nobody would have checked whether the other app may.
 */
private fun Context.vCardOf(intent: Intent): Uri? = intent.data?.takeIf {
    intent.action == Intent.ACTION_VIEW && it.scheme == ContentResolver.SCHEME_CONTENT && !isOwnFile(it) &&
        // The access is not repeated.
        !intent.isRepeated && contactUriOf(intent) == null
}

/** The Contact that another app wants to have shown with [intent]. */
private fun Context.shownOf(intent: Intent, isOnly: Boolean): Shown? =
    if (intent.action != Intent.ACTION_VIEW || intent.isRepeated) null else contactUriOf(intent)?.let { Shown(it, isOnly) }
