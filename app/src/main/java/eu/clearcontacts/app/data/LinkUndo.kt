package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.conflictingDefaults
import eu.clearcontacts.app.core.lostDefaults
import java.io.IOException
import kotlinx.coroutines.CancellationException

/** How taking back a Link ended; [hasLostDefault] tells that a default mark could not be set again. */
data class Unlinked(val result: WriteResult, val hasLostDefault: Boolean = false)

/** Takes back the Link between [a] and [b], which are as they were right before it. */
class LinkUndo(a: Contact, b: Contact, private val onProblem: (String, Exception) -> Unit = ::logProblem) {
    private val own = a.raws.map { it.id }
    private val others = b.raws.map { it.id }

    /** The rows by their Raw contacts whose default marks Android has cleared. */
    private val marked = conflictingDefaults(a, b).let { kinds ->
        (a.raws + b.raws).associate { raw -> raw.id to raw.rows.filter { it.isSuperPrimary && it.mimeType in kinds } }.filterValues { it.isNotEmpty() }
    }

    /** Separates the two by [separate], see [ContactWriter.separate], and then sets the default marks again that Android has cleared. */
    suspend fun run(phone: RestoreAccess, separate: suspend (List<Long>, List<Long>) -> WriteResult): Unlinked {
        val result = separate(own, others)
        if (result !is WriteResult.Done) return Unlinked(result)
        // Each on its own, so that one that fails does not cost the other.
        return Unlinked(result, hasLostDefault = marked.keys.map { giveBack(it, phone) }.any { !it })
    }

    /** False if the Raw contact [rawId] is there but lacks one of its marks. */
    private suspend fun giveBack(rawId: Long, phone: RestoreAccess): Boolean = try {
        val raw = phone.load(rawId)
        val lost = raw?.lostDefaults(marked.getValue(rawId)).orEmpty()
        // There can only be one in a Contact, and that somebody has chosen meanwhile counts.
        val linked = if (lost.isEmpty()) emptyList() else (phone.linkedWith(rawId) - rawId).mapNotNull { phone.load(it) }
        val free = lost.filter { row -> linked.none { other -> other.rows.any { it.mimeType == row.mimeType && it.isSuperPrimary } } }
        if (raw == null || free.isEmpty()) {
            true
        } else {
            val result = phone.update(raw, free.map { RowChange.Update(it.copy(isPrimary = true, isSuperPrimary = true)) }, starred = null)
            if (result !is WriteResult.Done) onProblem("Setting a default mark again failed", (result as? WriteResult.Failed)?.cause ?: IOException())
            result is WriteResult.Done
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onProblem("Setting a default mark again failed", e)
        false
    }
}
