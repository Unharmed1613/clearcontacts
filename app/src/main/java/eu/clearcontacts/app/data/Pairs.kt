package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.MergeObstacle
import eu.clearcontacts.app.core.MergePlan
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.mergeObstacle
import eu.clearcontacts.app.core.mergePlan
import eu.clearcontacts.app.core.withoutRawContacts
import kotlinx.coroutines.CancellationException

/** Two Contacts as they are now, with what can be done about them. */
sealed interface PairRead {
    /** Either [plan] tells how they would be merged, or [obstacle] why they cannot be. [accounts] are all there are. */
    data class Found(val a: Contact, val b: Contact, val plan: MergePlan?, val obstacle: MergeObstacle?, val accounts: List<AccountInfo>) : PairRead

    /** One of them was deleted or hidden, or both are one Contact by now. */
    data object Gone : PairRead

    /** One of them cannot be read right now. */
    data object Failed : PairRead
}

/**
 * Reads pairs with all their parts, also those in hidden Accounts. [load] gives a Contact by one of its Raw contacts,
 * [forMerging] adds what merging needs or gives null if that cannot be read, [hidden] are about to be deleted. A Contact
 * that is only in [hiddenAccounts] counts as gone, like everywhere else in the app.
 */
class Pairs(
    private val load: suspend (rawId: Long) -> ContactRead,
    private val forMerging: suspend (RawContact) -> RawContact?,
    private val accounts: suspend () -> List<AccountInfo>,
    private val hidden: () -> Set<Long>,
    private val countryCode: () -> String,
    private val hiddenAccounts: suspend () -> Set<String> = { emptySet() },
    private val onProblem: (String, Exception) -> Unit = ::logProblem,
) {
    suspend fun read(rawA: Long, rawB: Long): PairRead = try {
        readBoth(rawA, rawB)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onProblem("Reading two contacts failed", e)
        PairRead.Failed
    }

    private suspend fun readBoth(rawA: Long, rawB: Long): PairRead {
        val hiddenAccounts = hiddenAccounts()
        val (a, b) = listOf(rawA, rawB).map {
            when (val read = load(it)) {
                is ContactRead.Found -> visible(read.contact, it, hiddenAccounts) ?: return PairRead.Gone
                ContactRead.Gone -> return PairRead.Gone
                ContactRead.Failed -> return PairRead.Failed
            }
        }
        if (a.id == b.id) return PairRead.Gone
        val accounts = accounts()
        fun obstacle(a: Contact, b: Contact) = mergeObstacle(a, b) { account -> accounts.any { it.ref == account && it.writable } }
        val (first, second) = listOf(a, b).map { contact -> contact.raws.singleOrNull()?.let { forMerging(it) } }
        if (first == null || second == null) {
            // Which of the two would stay, and so what its rows mean, is only known with all of them.
            val obstacle = obstacle(a, b).takeIf { it != MergeObstacle.UNKNOWN_DATA } ?: MergeObstacle.UNREADABLE
            return PairRead.Found(a, b, null, obstacle, accounts)
        }
        val obstacle = obstacle(a.copy(raws = listOf(first)), b.copy(raws = listOf(second)))
        val plan = if (obstacle == null) mergePlan(first, second, countryCode()) else null
        if (plan?.changesLockedRow == true) return PairRead.Found(a, b, null, MergeObstacle.LOCKED, accounts)
        return PairRead.Found(a, b, plan, obstacle, accounts)
    }

    /** Null if the two of [plan] would still be merged in just this way, otherwise why they must not be. */
    suspend fun check(plan: MergePlan): WriteResult? = when (val now = read(plan.keep.id, plan.remove.id)) {
        is PairRead.Found -> if (now.plan == plan) null else WriteResult.Conflict
        PairRead.Gone -> WriteResult.Conflict
        PairRead.Failed -> WriteResult.Failed(UnreadablePairException())
    }

    /** The Raw contact [rawId], read like those of a [MergePlan]; null if it is gone or cannot be read. */
    suspend fun raw(rawId: Long): RawContact? = try {
        (load(rawId) as? ContactRead.Found)?.contact?.raws?.firstOrNull { it.id == rawId }?.let { forMerging(it) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onProblem("Reading a contact failed", e)
        null
    }

    /** [contact] without what is about to be deleted; null if the Raw contact [rawId] is, or if nothing of the rest is shown. */
    private fun visible(contact: Contact, rawId: Long, hiddenAccounts: Set<String>): Contact? =
        listOf(contact).withoutRawContacts(hidden()).firstOrNull()
            ?.takeIf { left -> left.raws.any { it.id == rawId } && left.raws.any { it.account.key !in hiddenAccounts } }
}
