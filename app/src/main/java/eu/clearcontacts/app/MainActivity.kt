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
import eu.clearcontacts.app.data.isOwnFile
import eu.clearcontacts.app.ui.ClearContactsNavHost
import eu.clearcontacts.app.ui.theme.ClearContactsTheme

class MainActivity : ComponentActivity() {
    /** A file from another app that has not been opened yet. */
    private var received by mutableStateOf<Uri?>(null)

    override fun onStart() {
        super.onStart()
        // Picks up changed permissions and whatever happened while the app was away.
        (application as ClearContactsApp).reader.refresh()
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
        if (savedInstanceState == null) received = vCardOf(intent)
        setContent {
            ClearContactsTheme {
                ClearContactsNavHost(received, onReceived = { received = null })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        vCardOf(intent)?.let { received = it }
    }
}

/**
 * The file that another app wants to have opened with [intent]. Never a path or an address of our own files: those we
 * can read ourselves, so nobody would have checked whether the other app may.
 */
private fun Context.vCardOf(intent: Intent): Uri? = intent.data?.takeIf {
    intent.action == Intent.ACTION_VIEW && it.scheme == ContentResolver.SCHEME_CONTENT && !isOwnFile(it) &&
        // Coming back from the list of recent apps repeats the intent, but not the access.
        intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0
}
