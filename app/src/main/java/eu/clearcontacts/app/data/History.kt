package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.RawContact
import kotlinx.coroutines.CancellationException

/** Keeps Raw contacts as they were before clearcontacts changed them, for [KEPT_FOR]. What other apps change is not in here. */
class History(private val store: CardStore, private val onProblem: (String, Exception) -> Unit = ::logProblem) {
    /**
     * Runs [write], which changes [raw], and keeps [raw] as it is before that, unless [write] has surely written nothing.
     * If it cannot be kept, [write] runs all the same after [onNotKept]; otherwise [onKept] gets what was kept.
     */
    suspend fun keeping(cause: Cause, raw: RawContact, onNotKept: () -> Unit = {}, onKept: (Kept) -> Unit = {}, write: suspend () -> WriteResult): WriteResult {
        val contact = Contact(raw.id, displayName = null, displayNameAlt = null, photoUri = null, listOf(raw))
        val kept = store.add(cause, contact).getOrElse {
            if (it is Exception) onProblem("Keeping the previous version failed", it)
            onNotKept()
            null
        }
        kept?.let(onKept)
        val result = write()
        if (kept != null && result.hasSurelyWrittenNothing()) store.remove(listOf(kept))
        return result
    }

    /** The Raw contact [to] stands for [from] from now on. */
    suspend fun follow(from: Long, to: Long) = carefully { store.follow(from, to) }

    /** Deletes what was kept of [rawIds]. */
    suspend fun forget(rawIds: Collection<Long>) = carefully { store.remove(store.list().filter { it.key in rawIds }) }

    /** The contacts themselves are not affected by a problem here. */
    private suspend fun carefully(block: suspend () -> Unit) = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onProblem("Changing the history failed", e)
    }
}
