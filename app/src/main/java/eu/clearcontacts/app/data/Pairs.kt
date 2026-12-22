package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.MergeObstacle
import eu.clearcontacts.app.core.MergePlan
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.mergeObstacle
import eu.clearcontacts.app.core.mergePlan
import eu.clearcontacts.app.core.withoutRawContacts

/** Two Contacts as they are now, with what can be done about them. */
sealed interface PairRead {
    /** Either [plan] tells how they would be merged, or [obstacle] why they cannot be. [accounts] are all there are. */
    data class Found(val a: Contact, val b: Contact, val plan: MergePlan?, val obstacle: MergeObstacle?, val accounts: List<AccountInfo>) : PairRead

    /** One of them was deleted, or both are one Contact by now. */
    data object Gone : PairRead

    /** One of them cannot be read right now. */
    data object Failed : PairRead
}

/**
 * Reads pairs with all their parts, also those in hidden Accounts. [load] gives a Contact by one of its Raw contacts,
 * [forMerging] adds what merging needs or gives null if that cannot be read, [hidden] are about to be deleted.
 */
class Pairs(
    private val load: suspend (rawId: Long) -> ContactRead,
    private val forMerging: suspend (RawContact) -> RawContact?,
    private val accounts: suspend () -> List<AccountInfo>,
    private val hidden: () -> Set<Long>,
    private val countryCode: () -> String,
) {
    suspend fun read(rawA: Long, rawB: Long): PairRead {
        val (a, b) = listOf(rawA, rawB).map {
            when (val read = load(it)) {
                is ContactRead.Found -> visible(read.contact, it) ?: return PairRead.Gone
                ContactRead.Gone -> return PairRead.Gone
                ContactRead.Failed -> return PairRead.Failed
            }
        }
        if (a.id == b.id) return PairRead.Gone
        val accounts = accounts()
        val obstacle = mergeObstacle(a, b) { account -> accounts.any { it.ref == account && it.writable } }
        if (obstacle != null) return PairRead.Found(a, b, null, obstacle, accounts)
        val first = forMerging(a.raws.single())
        val second = forMerging(b.raws.single())
        if (first == null || second == null) return PairRead.Found(a, b, null, MergeObstacle.UNREADABLE, accounts)
        return PairRead.Found(a, b, mergePlan(first, second, countryCode()), null, accounts)
    }

    /** [contact] without what is about to be deleted; null if the Raw contact [rawId] is. */
    private fun visible(contact: Contact, rawId: Long): Contact? =
        listOf(contact).withoutRawContacts(hidden()).firstOrNull()?.takeIf { left -> left.raws.any { it.id == rawId } }
}
