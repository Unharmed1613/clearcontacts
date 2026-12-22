package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.MergePlan
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import java.io.IOException

/** Nothing was merged, because the two Contacts cannot be read right now. */
class UnreadablePairException : IOException("The two contacts cannot be read")

/** What merging two Contacts needs of the phone. */
interface MergeAccess {
    /** Null if the two of [plan] would still be merged in just this way, otherwise why they must not be. */
    suspend fun check(plan: MergePlan): WriteResult?

    /** See [ContactWriter.merge]. */
    suspend fun merge(keep: RawContact, changes: List<RowChange>, remove: RawContact): WriteResult

    /** The Raw contact [rawId] as it is now, read like those of a [MergePlan]; null if that is not possible. */
    suspend fun read(rawId: Long): RawContact?

    /** Runs [block], during which nobody can ask for deleting one of [rawIds]. */
    suspend fun protect(rawIds: Set<Long>, block: suspend () -> WriteResult): WriteResult
}

class Merging(private val pairs: Pairs, private val writer: ContactWriter, private val pendingDelete: PendingDelete) : MergeAccess {
    override suspend fun check(plan: MergePlan): WriteResult? = pairs.check(plan)
    override suspend fun merge(keep: RawContact, changes: List<RowChange>, remove: RawContact) = writer.merge(keep, changes, remove)
    override suspend fun read(rawId: Long): RawContact? = pairs.raw(rawId)
    override suspend fun protect(rawIds: Set<Long>, block: suspend () -> WriteResult) = pendingDelete.protect(rawIds, block)
}
