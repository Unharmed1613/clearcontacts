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
import eu.clearcontacts.app.data.NoTrashException
import eu.clearcontacts.app.data.Unlinked
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.data.logProblem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** For TalkBack before Android 10, which cannot tell how much time the user needs. */
private const val TOUCH_EXPLORATION_MS = 60_000L

/** The message that tells how undoing went. */
@StringRes
fun undoText(result: WriteResult): Int = when (result) {
    is WriteResult.Done -> if (result.hasLighterPhoto) R.string.undone_lighter_photo else R.string.undone
    WriteResult.Conflict -> R.string.undo_conflict
    else -> R.string.undo_failed
}

/** Like the other [undoText], for a Link that was taken back. */
@StringRes
fun undoText(unlinked: Unlinked): Int = if (unlinked.hasLostDefault) R.string.undone_without_default else undoText(unlinked.result)

/** One message, with "Undo" if there is [undo]. */
internal class Message(
    @param:StringRes val text: Int,
    val duration: SnackbarDuration = SnackbarDuration.Short,
    /** What it tells of, so that this is not told twice at the same time. */
    val about: Any? = null,
    /** Called once it was there for as long as it should be, or the user has wiped it away. */
    val onTold: () -> Unit = {},
    val undo: (suspend () -> Unit)? = null,
)

/** What there is to say. Only [first] is shown; the others wait, and one that is pushed aside comes again. */
internal data class Messages(
    /** Offers to undo the pending deletion, for as long as that is possible. */
    val deletion: Message? = null,
    val failure: Message? = null,
    /** Of everything else the latest counts; an older one would only be in the way. */
    val latest: Message? = null,
    /** That something has ended, which nothing else tells. Each of them has its turn once there is nothing else. */
    val notices: List<Message> = emptyList(),
) {
    val first: Message? get() = deletion ?: failure ?: latest ?: notices.firstOrNull()

    /** The [first] one, but no notice unless the app [isVisible]: its time would pass unseen. */
    fun toShow(isVisible: Boolean): Message? = first.takeIf { isVisible || it !in notices }

    /** A deletion has just been asked for. An older message may be about the very contact that goes now, but no notice is. */
    fun deleting(offer: Message) = copy(deletion = offer, latest = null)

    /** [notice] has its turn as well, unless one [Message.about] the same is still waiting. */
    fun telling(notice: Message) = if (notices.any { it.about != null && it.about === notice.about }) this else copy(notices = notices + notice)

    fun without(message: Message) = Messages(
        deletion.takeIf { it !== message },
        failure.takeIf { it !== message },
        latest.takeIf { it !== message },
        notices.filter { it !== message },
    )
}

/**
 * Messages that outlive the screen they come from, with "Undo" if there is something to take back.
 * Belongs to the activity; [MessageArea] shows [snackbar] below every screen.
 */
class UndoHost(application: Application) : AndroidViewModel(application) {
    val snackbar = SnackbarHostState()

    private val pendingDelete = (application as ClearContactsApp).pendingDelete
    private val messages = MutableStateFlow(Messages())

    /** How many run [whileVisible]: after turning the phone the next one may begin before the last one has ended. */
    private val viewers = MutableStateFlow(0)

    init {
        viewModelScope.launch {
            combine(messages, viewers) { now, viewers -> now.toShow(isVisible = viewers > 0) }.distinctUntilChanged().collectLatest { if (it != null) show(it) }
        }
    }

    /**
     * To be called for as long as the app is visible. Only then it tells of deletions that did not work and of what has ended,
     * see [tellInTurn]: a message also times out unseen, and until then these wait.
     */
    suspend fun whileVisible() {
        viewers.update { it + 1 }
        try {
            pendingDelete.failures.collect { result ->
                if (result is WriteResult.Failed) logProblem("Deleting failed", result.cause)
                val text = if ((result as? WriteResult.Failed)?.cause is NoTrashException) R.string.delete_no_trash else R.string.delete_failed
                messages.update { it.copy(failure = Message(text, SnackbarDuration.Long)) }
            }
        } finally {
            viewers.update { it - 1 }
        }
    }

    /** Shows [message] and runs [undo] if the user asks for it; [undo] returns the message that tells how it went. */
    fun offer(@StringRes message: Int, undo: suspend () -> Int) = say(Message(message, SnackbarDuration.Long) { tell(undo()) })

    /** [isLong] is for more than a few words. */
    fun tell(@StringRes message: Int, isLong: Boolean = false) = say(Message(message, if (isLong) SnackbarDuration.Long else SnackbarDuration.Short))

    /**
     * For what the user can learn nowhere else: unlike with [tell], nothing takes the place of [message]. If the app is left
     * before it was shown to its end, [onTold] is not called, and it is shown anew as soon as the app is back. While it waits, telling [about] the
     * same again changes nothing.
     */
    fun tellInTurn(@StringRes message: Int, about: Any, isLong: Boolean = false, onTold: () -> Unit) {
        val notice = Message(message, if (isLong) SnackbarDuration.Long else SnackbarDuration.Short, about = about, onTold = onTold)
        messages.update { it.telling(notice) }
    }

    private fun say(message: Message) = messages.update { it.copy(latest = message) }

    /** Deletes the Raw contacts [rawIds] unless the user takes it back, which is offered for exactly as long as it is possible. */
    fun delete(rawIds: List<Long>) {
        if (!pendingDelete.request(rawIds, timeToReact(pendingDelete.delayMs))) return refuse(R.string.delete_merging)
        val offer = Message(R.string.deleting, SnackbarDuration.Indefinite) {
            // Says nothing if the deletion was faster. What has waited so long is more important than this.
            if (pendingDelete.undo()) messages.update { it.copy(latest = it.latest ?: Message(R.string.contact_kept)) }
        }
        messages.update { it.deleting(offer) }
        viewModelScope.launch {
            pendingDelete.awaitDecision()
            messages.update { it.without(offer) }
        }
    }

    /** Nothing that comes after [message], such as what has become of the contact instead, may replace it. */
    private fun refuse(@StringRes message: Int) = messages.update { it.copy(failure = Message(message, SnackbarDuration.Long)) }

    /** Shows [message] until it is over or cancelled for a more important one. */
    private suspend fun show(message: Message) {
        // One that a screen shows by itself.
        snackbar.currentSnackbarData?.dismiss()
        val result = snackbar.showSnackbar(text(message.text), message.undo?.let { text(R.string.undo) }, duration = message.duration)
        // Not in here: the next message would cancel it.
        if (result == SnackbarResult.ActionPerformed) message.undo?.let { viewModelScope.launch { it() } }
        // First, or it could be told once more in between.
        message.onTold()
        messages.update { it.without(message) }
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

    private fun text(@StringRes id: Int): String = getApplication<Application>().getString(id)
}
