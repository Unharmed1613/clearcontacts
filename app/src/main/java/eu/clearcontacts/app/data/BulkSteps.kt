package eu.clearcontacts.app.data

import android.content.OperationApplicationException
import android.os.TransactionTooLargeException
import kotlinx.coroutines.CancellationException

/** How writing one Contact ended, and what it had to do without. */
internal data class Written(
    val result: WriteResult,
    val hasLostPhoto: Boolean = false,
    val hasLostLink: Boolean = false,
    val hasNewPhoto: Boolean = false,
    val isLinkedToo: Boolean = false,
    val isMaybeLinked: Boolean = false,
    val hasLostDefault: Boolean = false,
    val isTwice: Boolean = false,
    val isMaybeTwice: Boolean = false,
    /** The titles of the namesakes and linked parts that have lost a default mark, or may have. */
    val othersWithoutDefault: List<String> = emptyList(),
    /** Whether nobody knows if somebody who has nothing to do with this has lost a default mark. */
    val hasUncheckedDefaults: Boolean = false,
    /** See [BulkSteps.Namesakes.stillJoined]. */
    val stillJoined: List<String> = emptyList(),
    /** Whether the phone's contacts may be other ones than before, also if nobody knows. */
    val mayHaveWritten: Boolean = !result.hasSurelyWrittenNothing(),
)

/** Only true for what Android refuses as a whole. After any other problem, such as a dead provider, nobody knows. */
internal fun WriteResult.hasSurelyWrittenNothing(): Boolean = when (this) {
    is WriteResult.Done -> false
    WriteResult.Conflict, WriteResult.DeviceLocked, WriteResult.Rejected -> true
    is WriteResult.Failed -> when (cause) {
        is SecurityException, is IllegalArgumentException, is OperationApplicationException, is TransactionTooLargeException, is AccountGoneException, is NoTrashException -> true
        else -> false
    }
}

/** What several kinds of Bulk changes have in common when they write one Contact. */
internal class BulkSteps(private val phone: RestoreAccess, private val onProblem: (String, Exception) -> Unit) {
    suspend fun attempt(write: suspend () -> WriteResult): WriteResult = try {
        write()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        WriteResult.Failed(e)
    }

    /** What [block] gives, or null after a problem that is not worth more than being logged as [problem]. */
    suspend fun <T : Any> carefully(problem: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onProblem(problem, e)
        null
    }

    /**
     * Android links a new Raw contact by itself with those of the same name and number, who can be somebody else, and thereby
     * those with each other. This undoes that; [before] are all Raw contacts, read right before the new one was created.
     */
    inner class Namesakes(private val before: Map<Long, Head>) {
        /** All whom the new one, or the one that it is a copy of, was linked with at some time. */
        private val involved = mutableSetOf<Long>()

        /** The titles of those who may still be linked with each other, although they were not [before]. */
        var stillJoined = emptyList<String>()
            private set

        /**
         * Separates [own] from those that [pick] chooses among all it is linked with, and then all others from each other who
         * were not linked before; the Contacts of [together] count as one. True if one of those chosen may still be linked with [own].
         */
        suspend fun separate(own: Long, together: Set<Long> = emptySet(), pick: suspend (with: Set<Long>) -> Set<Long>): Boolean {
            var isLinked = false
            val result = attempt {
                val with = phone.linkedWith(own) - own
                involved += with + own
                val apart = pick(with)
                isLinked = apart.isNotEmpty()
                if (!isLinked) return@attempt WriteResult.Done(own)
                val separated = phone.separate(own, apart)
                if (separated is WriteResult.Done && phone.linkedWith(own).none { it in apart }) isLinked = false
                separated
            }
            if (result is WriteResult.Failed) onProblem("Separating a contact from a namesake failed", result.cause)
            separateOthers(together, own)
            // Without an answer, nobody knows.
            return isLinked || result !is WriteResult.Done
        }

        /** Separates all of [others] from each other who were not linked before. */
        suspend fun separateOthers(others: Set<Long>) {
            involved += others
            separateOthers(together = emptySet(), told = null)
        }

        /** Whoever is still linked with [told] is reported there. */
        private suspend fun separateOthers(together: Set<Long>, told: Long?) {
            val own = together.mapNotNull { before[it]?.contactId }.toSet()
            // Whoever has come since then is none of this.
            val contacts = involved.filter { it in before }.groupBy { id -> before.getValue(id).contactId.takeIf { it !in own } }.values.toList()
            if (contacts.size < 2) {
                stillJoined = emptyList()
                return
            }

            /** Each with those of the Contacts after its own that it is linked with now. */
            suspend fun joined(): Map<Long, Set<Long>> {
                val now = phone.heads()
                return contacts.flatMapIndexed { index, contact ->
                    val others = contacts.drop(index + 1).flatten()
                    contact.filter { it in now }.map { id -> id to others.filter { now[it]?.contactId == now.getValue(id).contactId }.toSet() }
                }.filter { (_, others) -> others.isNotEmpty() }.toMap()
            }
            val left = carefully("Separating contacts that a new one has joined failed") {
                joined().forEach { (id, others) ->
                    val result = attempt { phone.separate(id, others) }
                    if (result is WriteResult.Failed) onProblem("Separating two contacts that a new one has joined failed", result.cause)
                }
                joined().filterKeys { it != told }.flatMap { (id, others) -> (others - setOfNotNull(told)).let { if (it.isEmpty()) it else it + id } }
            }
            stillJoined = (left ?: (contacts.flatten() - setOfNotNull(told))).distinct().map { before.getValue(it).title }
        }
    }

    /** The photo of the Raw contact [rawId] was made from the one with [hash]. */
    suspend fun remember(rawId: Long, hash: String) {
        carefully("Reading a photo that was just written failed") { phone.photoWritten(rawId, hash) }
    }
}

/** Whether it may work without the photo. Only for what surely left nothing behind, so that a second attempt cannot create the Contact twice. */
internal fun WriteResult.canBeDueToPhoto() = this is WriteResult.Failed &&
    (cause is IllegalArgumentException || cause is OperationApplicationException || cause is TransactionTooLargeException)
