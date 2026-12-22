package eu.clearcontacts.app.data

import android.os.RemoteException
import android.os.TransactionTooLargeException
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.copiedTo
import eu.clearcontacts.app.core.differenceFrom
import eu.clearcontacts.app.core.isSameAs
import eu.clearcontacts.app.core.photoHash
import eu.clearcontacts.app.core.rowsToMove
import eu.clearcontacts.app.core.shownPhoto
import eu.clearcontacts.app.core.titleOf

/** Moves one Raw contact for [BulkActions.move], which makes the Safety copy and sees to it that only one Bulk change runs. */
internal class Mover(
    private val phone: RestoreAccess,
    private val moving: MoveAccess,
    private val steps: BulkSteps,
    private val onProblem: (String, Exception) -> Unit,
) {
    /** Moves [seen], and nobody can ask for deleting it meanwhile. */
    suspend fun move(seen: RawContact, target: AccountRef): Written = moving.protect(setOf(seen.id)) { moveOne(seen, target) }

    private suspend fun moveOne(seen: RawContact, target: AccountRef): Written {
        var original = seen
        var linked = emptySet<Long>()
        var defaults = emptyMap<Long, List<DataRow>>()
        val preparing = steps.attempt {
            require(seen.account != target) { "It is there already" }
            require(seen.rowsToMove.isNotEmpty()) { "Nothing to move" }
            val accounts = moving.accounts()
            // Android tells what it has stored itself, but not what the card has.
            require(accounts.none { it.ref == target && it.kind == AccountKind.SIM }) { "A SIM card cannot be checked" }
            if (accounts.none { it.ref == seen.account && it.writable }) return@attempt WriteResult.Failed(ReadOnlySourceException())
            original = moving.read(seen.id)?.takeIf { it.isSameAs(seen) } ?: return@attempt WriteResult.Conflict
            linked = phone.linkedWith(seen.id) - seen.id
            // Of all: nobody knows yet whom Android will take for the same person.
            defaults = moving.defaults()
            moving.begin(seen.id, target)
            WriteResult.Done(seen.id)
        }
        if (preparing !is WriteResult.Done) return Written(preparing)
        val written = createAndReplace(original, target, linked, defaults)
        steps.carefully("Noting the end of a move failed") { moving.end(original.id) }
        return written
    }

    /** [linked] are those that [original] is linked with, [defaults] the default marks on the phone before. */
    private suspend fun createAndReplace(original: RawContact, target: AccountRef, linked: Set<Long>, defaults: Map<Long, List<DataRow>>): Written {
        // Two default marks of the same kind would cancel each other out if Android links the new one with the original.
        val rows = original.rowsToMove.map { it.copy(isSuperPrimary = false) }
        val created = steps.attempt { moving.create(target, rows, original.starred, original.calls) }
        if (created.isUnclear()) {
            return Written(WriteResult.Failed(UnclearMoveException((created as WriteResult.Failed).cause)), othersWithoutDefault = giveBackDefaults(defaults))
        }
        if (created !is WriteResult.Done) return Written(created)
        val new = created.rawId
        steps.carefully("Noting what was created for a move failed") { moving.onCreated(original.id, new) }
        return moving.protect(setOf(new)) {
            val joined = steps.carefully("Reading whom Android has linked a new contact with failed") { phone.linkedWith(new) }
            val concerned = if (joined == null) defaults else defaults.filterKeys { it in joined || it in linked || it == original.id }
            val written = replace(original, new, linked)
            written.copy(othersWithoutDefault = giveBackDefaults(concerned))
        }
    }

    /**
     * Android joins a new Raw contact with those it takes for the same person, and clears default marks of the same kind that
     * several of them have. Sets those of [defaults] that are gone again, once everybody is separated. Gives the titles of
     * those for whom that failed. Where another row has the mark by now, somebody has chosen that.
     */
    private suspend fun giveBackDefaults(defaults: Map<Long, List<DataRow>>): List<String> = defaults.mapNotNull { (rawId, marked) ->
        var title = ""
        val isBack = steps.carefully("Giving back a default mark failed") {
            fun lost(raw: RawContact) = marked.mapNotNull { row ->
                // A sync can have written it anew.
                raw.rows.firstOrNull { it.id == row.id } ?: raw.rows.firstOrNull { it.mimeType == row.mimeType && it.values == row.values }
            }.filter { row -> raw.rows.none { it.mimeType == row.mimeType && it.isSuperPrimary } }

            // Moved or deleted.
            val raw = phone.load(rawId) ?: return@carefully true
            title = titleOf(raw.rows).orEmpty()
            val lost = lost(raw)
            if (lost.isEmpty()) return@carefully true
            // There can only be one in a Contact.
            val linked = phone.linkedWith(rawId) - rawId
            val taken = moving.defaults().filterKeys { it in linked }.values.flatten().map { it.mimeType }
            val free = lost.filter { it.mimeType !in taken }
            if (free.isNotEmpty()) phone.update(raw, free.map { RowChange.Update(it.copy(isPrimary = true, isSuperPrimary = true)) }, starred = null)
            phone.load(rawId)?.let { lost(it).isEmpty() } ?: true
        }
        title.takeIf { isBack != true }
    }

    /** Has the Raw contact [new], just created as a copy of [original], take its place, also among those it is [linked] with. */
    private suspend fun replace(original: RawContact, new: Long, linked: Set<Long>): Written {
        // Before anything can fail, or a namesake could stay linked with the original through the new one.
        val isWithNamesake = steps.separateFromNamesakes(new) { with -> with - linked - original.id }
        val check = steps.attempt {
            val copy = moving.read(new)
            // A sync can have replaced it, so nobody knows whether it is there.
            if (copy == null) return@attempt WriteResult.Failed(UnclearMoveException(null))
            original.differenceFrom(copy, moving::sizeOf)?.let { WriteResult.Failed(IncompleteMoveException(it)) } ?: WriteResult.Done(new)
        }
        if (check !is WriteResult.Done) return takeBack(original, new, linked, isWithNamesake, check)
        val deleted = steps.attempt { moving.deleteIfUnchanged(original) }
        // Somebody else can have deleted it as well. The new one is the only one then.
        if (deleted !is WriteResult.Done && isThere(original.id) != false) return takeBack(original, new, linked, isWithNamesake, deleted)

        steps.carefully("Remembering whom a moved contact replaces failed") { moving.onMoved(original.id, new) }
        original.shownPhoto?.blob?.let { steps.remember(new, it.photoHash()) }
        val hasLostLink = linked.isNotEmpty() && !takeOverLinks(new, linked)
        val isMaybeLinked = steps.separateFromNamesakes(new) { with -> with - linked }
        val hasLostDefault = original.rows.any { it.isSuperPrimary } && !takeOverDefaults(original, new)
        return Written(WriteResult.Done(new), hasLostLink = hasLostLink, isMaybeLinked = isMaybeLinked, hasLostDefault = hasLostDefault)
    }

    /**
     * Removes the Raw contact [new] because of [reason], but only if [original] surely is still there. That one is separated
     * from whom Android has joined it with through the new one. [isWithNamesake] tells whether the new one still may be.
     */
    private suspend fun takeBack(original: RawContact, new: Long, linked: Set<Long>, isWithNamesake: Boolean, reason: WriteResult): Written {
        val isOriginalThere = isThere(original.id)
        if (isOriginalThere != true) {
            return Written(WriteResult.Failed(UnclearMoveException((reason as? WriteResult.Failed)?.cause)), isMaybeLinked = isWithNamesake, isTwice = isOriginalThere == null)
        }
        // Removing one that is not there any more counts as done.
        val isNewThere = isThere(new)
        val removed = steps.attempt { moving.remove(new) }
        (removed as? WriteResult.Failed)?.let { onProblem("Removing the copy of a contact that was not moved failed", it.cause) }
        val isTwice = removed !is WriteResult.Done && isThere(new) != false
        val isMaybeLinked = steps.separateFromNamesakes(original.id) { with -> with - linked - new }
        return Written(reason, isMaybeLinked = isMaybeLinked, isTwice = isTwice, isMaybeTwice = !isTwice && isNewThere != true)
    }

    /** Null if that cannot be found out. */
    private suspend fun isThere(rawId: Long): Boolean? = steps.carefully("Looking for a contact failed") { moving.exists(rawId) }

    /** Links the Raw contact [new] with each of [linked]. False if they do not belong together after that. */
    private suspend fun takeOverLinks(new: Long, linked: Set<Long>): Boolean {
        val result = steps.attempt { moving.link(new, linked) }
        (result as? WriteResult.Failed)?.let { onProblem("Linking a moved contact failed", it.cause) }
        return steps.carefully("Reading the links of a moved contact failed") { phone.linkedWith(new).containsAll(linked) } == true
    }

    /** Makes the same numbers and addresses the default ones in the Raw contact [new] as in [original]. False if that failed. */
    private suspend fun takeOverDefaults(original: RawContact, new: Long): Boolean = steps.carefully("Setting the default number of a moved contact failed") {
        suspend fun copied() = moving.read(new)?.let { copy -> original.copiedTo(copy, moving::sizeOf)?.let { copy to it } }
        val (copy, rows) = copied() ?: return@carefully false
        if (rows.hasDefaults) return@carefully true
        phone.update(copy, rows.defaults, starred = null) is WriteResult.Done && copied()?.second?.hasDefaults == true
    } == true

    /** Whether something may have been written, because the connection to Android's contacts broke down in the middle. */
    private fun WriteResult.isUnclear() = this is WriteResult.Failed && cause is RemoteException && cause !is TransactionTooLargeException
}
