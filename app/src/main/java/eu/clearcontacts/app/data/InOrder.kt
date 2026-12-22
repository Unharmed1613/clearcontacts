package eu.clearcontacts.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** Runs in [scope] what it is given, one after the other in the order of the calls. One that fails does not stop the others. */
class InOrder(scope: CoroutineScope, private val onProblem: (String, Exception) -> Unit = ::logProblem) {
    private val waiting = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (block in waiting) {
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onProblem("A change failed", e)
                }
            }
        }
    }

    fun launch(block: suspend () -> Unit) {
        waiting.trySend(block)
    }
}
