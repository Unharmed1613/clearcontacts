package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.SafetyCard
import eu.clearcontacts.app.core.isStill
import eu.clearcontacts.app.core.titleOf
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Nothing was deleted, because it could not be put into the Trash. */
class NoTrashException(cause: Throwable) : IOException("The contact cannot be put into the trash", cause)

/** One deleted Contact. [cards] are its parts, without the photos. [isReadable] is false if the file was damaged. */
data class TrashEntry(val kept: Kept, val cards: List<SafetyCard>, val isReadable: Boolean) {
    /** Empty if there is none. */
    val title: String get() = cards.firstNotNullOfOrNull { titleOf(it.card.rows) }.orEmpty()
    val rawIds: List<Long> get() = cards.mapNotNull { it.card.meta?.rawId }
}

/** A Contact that changes all the time is not deleted. */
private const val ATTEMPTS = 3

/** Keeps Contacts that clearcontacts deletes, for [KEPT_FOR]. Nothing is deleted before its entry in [store] is complete. */
class Trash(
    private val store: CardStore,
    private val load: suspend (Long) -> ContactRead,
    private val deleteUnchanged: suspend (List<RawContact>) -> WriteResult,
    private val onProblem: (String, Exception) -> Unit = ::logProblem,
) {
    /** While something is being deleted, its entry looks like one that was left over, and must not be tidied up. */
    private val turn = Mutex()

    /** Deletes the Raw contacts [rawIds] together, as one entry, and as they are right now. Those already gone do not matter. */
    suspend fun delete(rawIds: List<Long>): WriteResult {
        var result: WriteResult = WriteResult.Conflict
        repeat(ATTEMPTS) {
            val raws = linkedMapOf<Long, RawContact>()
            for (rawId in rawIds) {
                // They are one Contact, as a rule, unless somebody has separated them since the user has seen them.
                if (rawId in raws) continue
                when (val read = load(rawId)) {
                    is ContactRead.Found -> read.contact.raws.filter { it.id in rawIds }.associateByTo(raws) { it.id }
                    ContactRead.Gone -> {}
                    ContactRead.Failed -> return WriteResult.Failed(UnreadableContactException())
                }
            }
            if (raws.isEmpty()) return WriteResult.Done(rawIds.first())
            val present = raws.values.toList()
            result = keeping(Cause.DELETE, present) { deleteUnchanged(present) }
            val hasChanged = result == WriteResult.Conflict || ((result as? WriteResult.Failed)?.cause as? NoTrashException)?.cause is ContactsChangedException
            if (!hasChanged) return result
        }
        return result
    }

    /** Runs [write], which deletes [raws], with these in the Trash; they leave it if [write] has surely written nothing. */
    suspend fun keeping(cause: Cause, raws: List<RawContact>, write: suspend () -> WriteResult): WriteResult = turn.withLock {
        val contact = Contact(raws.first().id, displayName = null, displayNameAlt = null, photoUri = null, raws)
        val kept = store.add(cause, contact).getOrElse { return@withLock WriteResult.Failed(NoTrashException(it)) }
        val result = try {
            write()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            WriteResult.Failed(e)
        }
        if (result.hasSurelyWrittenNothing()) store.remove(listOf(kept))
        result
    }

    /** What is in the Trash, the latest first. Whatever has expired or was not deleted after all leaves it. */
    suspend fun entries(): List<TrashEntry> = turn.withLock {
        store.tidyUp()
        val (left, entries) = store.list().map { read(it) }.partition { it.isLeftOver() }
        store.remove(left.map { it.kept })
        entries
    }

    /** The entry in the file [fileName], if there still is one. */
    suspend fun entry(fileName: String): TrashEntry? = store.list().firstOrNull { it.file.name == fileName }?.let { read(it) }

    private suspend fun read(kept: Kept): TrashEntry = try {
        val content = store.files.read(kept.file)
        TrashEntry(kept, content.cards, isReadable = content.broken == 0 && content.cards.isNotEmpty() && content.cards.all { it.isWhole })
    } catch (e: IOException) {
        onProblem("Reading the trash failed", e)
        TrashEntry(kept, emptyList(), isReadable = false)
    }

    /** Whether all of it is still on the phone, because the app was killed before it could delete that. */
    private suspend fun TrashEntry.isLeftOver(): Boolean = isReadable && cards.all { card ->
        try {
            // If in doubt, the entry stays: it can be the only one left of the Contact.
            val raws = (load(card.card.meta?.rawId ?: return@all false) as? ContactRead.Found)?.contact?.raws.orEmpty()
            raws.any { it.id == card.card.meta.rawId && card.isStill(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onProblem("Looking for a deleted contact failed", e)
            false
        }
    }
}
