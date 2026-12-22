package eu.clearcontacts.app.data

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How long a deletion and reading the contacts after it may take. */
private const val SETTLE_MS = 30_000L

/** Contacts are still being deleted, and it takes unusually long. */
class DeletionPendingException : IOException("Contacts are still being deleted")

/**
 * Deletes Raw contacts with a delay in which nothing has happened yet, so undoing restores nothing.
 * If the app is killed in that time, they stay. Runs in [scope], which has to outlive the screens.
 *
 * After [delete] has worked, [awaitReload] returns once the contacts were read again: until then the
 * deleted ones stay [hidden]. It waits for as long as reading fails, and does not throw itself.
 */
class PendingDelete(
    private val scope: CoroutineScope,
    val delayMs: Long = 8_000,
    private val awaitReload: suspend () -> Unit = {},
    private val delete: suspend (List<Long>) -> WriteResult,
) {
    // Compared by reference: each request is its own, even for the same ids.
    private class Request(val rawIds: Set<Long>)

    /** The request that can still be undone. Whoever takes it out of here decides about it, and only one can. */
    private val pending = MutableStateFlow<Request?>(null)

    private val mutableHidden = MutableStateFlow<Set<Long>>(emptySet())

    /** Raw contacts that are not to be shown, because they are about to be deleted. */
    val hidden: StateFlow<Set<Long>> = mutableHidden.asStateFlow()

    private val mutableFailures = MutableSharedFlow<WriteResult>()

    /**
     * Deletions that did not work; the contacts are shown again. Kept until there is somebody to tell and
     * nothing is pending, because telling would push away the offer to undo that.
     */
    val failures: SharedFlow<WriteResult> = mutableFailures.asSharedFlow()

    /** Raw contacts that are being changed in a way after which they are not what the user wanted to delete. */
    private val protected = MutableStateFlow<Set<Long>>(emptySet())

    /**
     * Hides [rawIds] and deletes them after [delayMs]. An earlier request is carried out now. False if nothing of this
     * happens, because one of them is protected; see [protect].
     */
    fun request(rawIds: List<Long>, delayMs: Long = this.delayMs): Boolean {
        // A second tap must not carry out the first one early.
        val request = Request(rawIds.toSet() - hidden.value)
        if (request.rawIds.isEmpty()) return true
        mutableHidden.update { it + request.rawIds }
        // Only now: whoever protects them looks at the hidden ones after that, so one of the two always sees the other.
        if (protected.value.any { it in request.rawIds }) {
            mutableHidden.update { it - request.rawIds }
            return false
        }
        pending.getAndUpdate { request }?.let(::carryOut)
        scope.launch {
            withTimeoutOrNull(delayMs) { pending.first { it !== request } }
            if (pending.compareAndSet(request, null)) carryOut(request)
        }
        return true
    }

    /** Runs [block], during which nobody can ask for deleting one of [rawIds]. Those already asked for are [hidden]. */
    suspend fun <T> protect(rawIds: Set<Long>, block: suspend () -> T): T {
        protected.update { it + rawIds }
        try {
            return block()
        } finally {
            protected.update { it - rawIds }
        }
    }

    /** Takes the latest request back. False if it is too late, or if there is none. */
    fun undo(): Boolean {
        val request = pending.getAndUpdate { null } ?: return false
        mutableHidden.update { it - request.rawIds }
        return true
    }

    /** Deletes now what is still pending. */
    fun commitNow() {
        pending.getAndUpdate { null }?.let(::carryOut)
    }

    /** Waits until the latest request can no longer be undone, for whatever reason. */
    suspend fun awaitDecision() {
        val request = pending.value ?: return
        pending.first { it !== request }
    }

    /**
     * Waits until nothing is about to be deleted any more, however long the user has for undoing it. Throws a
     * [DeletionPendingException] if a deletion that is decided does not come to its end.
     */
    suspend fun settle() {
        while (hidden.value.isNotEmpty()) {
            awaitDecision()
            // Another one may be asked for in the meantime, which has its own time.
            withTimeoutOrNull(SETTLE_MS) { combine(pending, hidden) { pending, hidden -> pending != null || hidden.isEmpty() }.first { it } }
                ?: throw DeletionPendingException()
        }
    }

    private fun carryOut(request: Request) {
        scope.launch {
            val result = try {
                delete(request.rawIds.toList())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                WriteResult.Failed(e)
            }
            if (result is WriteResult.Done) awaitReload()
            mutableHidden.update { it - request.rawIds }
            if (result !is WriteResult.Done) {
                combine(pending, mutableFailures.subscriptionCount) { pending, listeners -> pending == null && listeners > 0 }.first { it }
                mutableFailures.emit(result)
            }
        }
    }
}
