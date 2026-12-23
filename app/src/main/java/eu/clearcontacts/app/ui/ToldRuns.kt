package eu.clearcontacts.app.ui

import java.util.Collections
import java.util.WeakHashMap

/**
 * Remembers which runs, such as an import, the user knows to be over, so that none is told of twice. Lives as long as the
 * process, like the runs, each of which is an object of its own. Only for the main thread.
 */
class ToldRuns {
    // Weak, because a result names contacts and may go once the user is done with it.
    private val told = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())

    fun knows(run: Any): Boolean = run in told

    /** The user has seen the result of [run], or the message that it is over. */
    fun onTold(run: Any) {
        told += run
    }
}
