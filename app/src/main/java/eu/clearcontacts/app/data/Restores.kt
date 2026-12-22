package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where a restore stands. Those that are no data class are compared by reference: each comparison is its own. */
sealed interface RestoreState {
    data object Idle : RestoreState

    /** [copy] is being compared with the phone's contacts. */
    class Comparing(val copy: SafetyCopy, internal val job: Job) : RestoreState

    /** [copy] could not be compared, because there [isNoAccess] to the contacts or for another reason. */
    class Unusable(val copy: SafetyCopy, val isNoAccess: Boolean) : RestoreState

    /** Waits for the user to choose. */
    class Preview(val copy: SafetyCopy, val comparison: Comparison) : RestoreState

    /** [total] Contacts are being restored; [tried] is null while the new Safety copy is being made and, once it [isComparing], while all is compared again. */
    data class Running(
        val copy: SafetyCopy, val total: Int, val tried: Int? = null, val stopping: Boolean = false, val isComparing: Boolean = false,
    ) : RestoreState

    /** Stays until the user has seen it. A failure has the meaning that it has for [BulkActions.restore]. */
    class Finished(val copy: SafetyCopy, val total: Int, val result: Result<BulkResult>) : RestoreState
}

/**
 * The one restore there can be at a time, from the comparison to the result. It outlives the screens in [scope].
 * [settle] waits until the contacts are as the user sees them, without any that are still about to be deleted.
 */
class Restores(
    private val scope: CoroutineScope,
    private val phone: RestoreAccess,
    private val bulk: BulkActions,
    private val settle: suspend () -> Unit = {},
    private val onProblem: (String, Exception) -> Unit = ::logProblem,
) {
    private val mutableState = MutableStateFlow<RestoreState>(RestoreState.Idle)
    val state: StateFlow<RestoreState> = mutableState.asStateFlow()

    private val stop = MutableStateFlow(false)

    /** Compares [copy] with the contacts. False if a restore is running or its result has not been [close]d. */
    fun open(copy: SafetyCopy): Boolean {
        lateinit var comparing: RestoreState.Comparing
        comparing = RestoreState.Comparing(copy, scope.launch(start = CoroutineStart.LAZY) { mutableState.compareAndSet(comparing, compare(copy)) })
        val before = mutableState.getAndUpdate { if (it.isReplaceable) comparing else it }
        if (!before.isReplaceable) {
            comparing.job.cancel()
            return false
        }
        (before as? RestoreState.Comparing)?.job?.cancel()
        comparing.job.start()
        return true
    }

    private suspend fun compare(copy: SafetyCopy): RestoreState = try {
        settle()
        RestoreState.Preview(copy, phone.compare(copy, withPhotos = true))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onProblem("Comparing a safety copy failed", e)
        RestoreState.Unusable(copy, isNoAccess = e is SecurityException)
    }

    /**
     * Restores those differences of [preview] whose places in the copy are in [chosen]; for [missingDeviceTarget] see
     * [BulkActions.restore]. False if that is not what is waiting any more, such as after a second tap.
     */
    fun start(preview: RestoreState.Preview, chosen: Set<Int>, missingDeviceTarget: AccountRef?): Boolean {
        val differences = preview.comparison.offered.filter { it.index in chosen }
        if (differences.isEmpty() || !mutableState.compareAndSet(preview, RestoreState.Running(preview.copy, differences.size))) return false
        stop.value = false
        scope.launch {
            val result = bulk.restore(
                differences, preview.copy, missingDeviceTarget, stop,
                onComparing = { updateRunning { it.copy(isComparing = true) } },
                onProgress = { tried -> updateRunning { it.copy(tried = tried) } },
            )
            mutableState.value = RestoreState.Finished(preview.copy, differences.size, result)
        }
        return true
    }

    /** Ends a running restore before the next Contact. */
    fun stop() {
        updateRunning { it.copy(stopping = true) }
        if (mutableState.value is RestoreState.Running) stop.value = true
    }

    private fun updateRunning(change: (RestoreState.Running) -> RestoreState.Running) =
        mutableState.update { if (it is RestoreState.Running) change(it) else it }

    /** The user is done with [seen]. A running restore goes on. */
    fun close(seen: RestoreState) {
        if (seen is RestoreState.Running || !mutableState.compareAndSet(seen, RestoreState.Idle)) return
        (seen as? RestoreState.Comparing)?.job?.cancel()
    }
}

private val RestoreState.isReplaceable get() = this !is RestoreState.Running && this !is RestoreState.Finished
