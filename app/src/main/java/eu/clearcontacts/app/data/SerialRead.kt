package eu.clearcontacts.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Runs [read] one at a time, so that an older result never replaces a newer one. A failure goes to
 * [onFailure] and ends nothing: whoever reads next makes up for it.
 */
internal class SerialRead(private val onFailure: (Exception) -> Unit, private val read: suspend () -> Unit) {
    private val turn = Mutex()

    /** How many reads have succeeded. */
    private val successes = MutableStateFlow(0L)

    suspend fun tryOnce() {
        attempt()
    }

    /** Returns once a read has succeeded that began after this call, if necessary one that somebody else asks for later. */
    suspend fun untilRead() {
        val before = attempt() ?: return
        successes.first { it > before }
    }

    /** Null if the read succeeded, else the number of [successes] until then. */
    private suspend fun attempt(): Long? = turn.withLock {
        try {
            read()
            successes.value++
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onFailure(e)
            successes.value
        }
    }
}
