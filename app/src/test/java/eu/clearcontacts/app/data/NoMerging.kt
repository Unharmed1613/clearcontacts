package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.MergePlan
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange

/** For the tests of everything but merging. */
object NoMerging : MergeAccess {
    override suspend fun check(plan: MergePlan) = error("not used")
    override suspend fun merge(keep: RawContact, changes: List<RowChange>, remove: RawContact) = error("not used")
    override suspend fun read(rawId: Long) = error("not used")
    override suspend fun protect(rawIds: Set<Long>, block: suspend () -> WriteResult) = error("not used")
}
