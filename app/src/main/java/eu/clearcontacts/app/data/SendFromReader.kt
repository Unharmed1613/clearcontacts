package eu.clearcontacts.app.data

import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking

/**
 * Sends [value] from code that cannot suspend, such as what a reader calls for each card, and blocks until somebody takes
 * it. Throws if nobody wants any more, which ends the reading.
 *
 * trySendBlocking would not do: once this coroutine is cancelled, its channel is not told any more, and the call waits
 * for good. This one is cancelled together with the coroutine.
 */
internal fun <T> ProducerScope<T>.sendFromReader(value: T) = runBlocking(coroutineContext.job) { send(value) }
