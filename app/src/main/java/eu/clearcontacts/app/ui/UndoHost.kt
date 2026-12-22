package eu.clearcontacts.app.ui

import android.app.Application
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.data.logProblem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/** For TalkBack before Android 10, which cannot tell how much time the user needs. */
private const val TOUCH_EXPLORATION_MS = 60_000L

/**
 * Messages that outlive the screen they come from, with "Undo" if there is something to take back.
 * Belongs to the activity; [MessageArea] shows [snackbar] below every screen.
 */
class UndoHost(application: Application) : AndroidViewModel(application) {
    val snackbar = SnackbarHostState()

    private val pendingDelete = (application as ClearContactsApp).pendingDelete

    /**
     * Tells of deletions that did not work, for as long as it is collected. Only to be called while the app
     * is visible: a message also times out unseen, and until then the failures wait.
     */
    suspend fun tellFailures() {
        pendingDelete.failures.collect {
            if (it is WriteResult.Failed) logProblem("Deleting failed", it.cause)
            tell(R.string.delete_failed, SnackbarDuration.Long)
        }
    }

    /** Shows [message] and runs [undo] if the user asks for it; [undo] returns the message that tells how it went. */
    fun offer(@StringRes message: Int, undo: suspend () -> Int) = replace {
        val result = snackbar.showSnackbar(text(message), actionLabel = text(R.string.undo), duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed) snackbar.showSnackbar(text(undo()))
    }

    fun tell(@StringRes message: Int, duration: SnackbarDuration = SnackbarDuration.Short) =
        replace { snackbar.showSnackbar(text(message), duration = duration) }

    /** Deletes the Raw contacts [rawIds] unless the user takes it back, which is offered for exactly as long as it is possible. */
    fun delete(rawIds: List<Long>) {
        pendingDelete.request(rawIds, timeToReact(pendingDelete.delayMs))
        replace {
            val undo = merge(
                flow {
                    val result = snackbar.showSnackbar(text(R.string.deleting), text(R.string.undo), duration = SnackbarDuration.Indefinite)
                    emit(result == SnackbarResult.ActionPerformed)
                },
                flow {
                    pendingDelete.awaitDecision()
                    emit(false)
                },
            ).first()
            // Says nothing if the deletion was faster.
            if (undo && pendingDelete.undo()) snackbar.showSnackbar(text(R.string.contact_kept))
        }
    }

    /** [millis], or longer if the user needs more time for messages with a button. */
    private fun timeToReact(millis: Long): Long {
        val manager = getApplication<Application>().getSystemService(AccessibilityManager::class.java)
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> manager.getRecommendedTimeoutMillis(
                millis.toInt(),
                AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS,
            ).toLong()
            manager.isTouchExplorationEnabled -> TOUCH_EXPLORATION_MS
            else -> millis
        }
    }

    /** The latest message counts; an older one would only be in the way. */
    private fun replace(show: suspend () -> Unit) {
        snackbar.currentSnackbarData?.dismiss()
        viewModelScope.launch { show() }
    }

    private fun text(@StringRes id: Int): String = getApplication<Application>().getString(id)
}
