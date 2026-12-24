package eu.clearcontacts.app.request

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.ui.request.RequestNavHost
import eu.clearcontacts.app.ui.theme.ClearContactsTheme

/**
 * Where other apps come in that want something from the contacts and an answer to it; see [Request]. It is a task of its own or
 * part of theirs, never of our own app, so leaving it always leads back to them.
 */
class RequestActivity : ComponentActivity() {
    override fun onStart() {
        super.onStart()
        // Picks up changed permissions and whatever happened while the app was away.
        (application as ClearContactsApp).reader.refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val request = requestOf(intent) ?: return close()
        setContent {
            ClearContactsTheme { RequestNavHost(request, onAnswer = ::answer, onCancel = ::close) }
        }
    }

    /**
     * Another request, while the user has left this one open. It gets a task of its own: Android would otherwise bring this one to
     * the front, with what the first request has filled in.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        startActivity(Intent(intent).setClass(this, RequestActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
    }

    private fun answer(result: Intent?) {
        setResult(RESULT_OK, result)
        close()
    }

    /** Without leaving anything in the list of recent apps, from where the same request would come once more. */
    private fun close() = if (isTaskRoot) finishAndRemoveTask() else finish()
}
