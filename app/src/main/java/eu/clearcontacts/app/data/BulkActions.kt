package eu.clearcontacts.app.data

import android.content.OperationApplicationException
import android.os.RemoteException
import android.os.TransactionTooLargeException
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.CallOptions
import eu.clearcontacts.app.core.Card
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.Difference
import eu.clearcontacts.app.core.MergePlan
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.allows
import eu.clearcontacts.app.core.changedFrom
import eu.clearcontacts.app.core.copiedTo
import eu.clearcontacts.app.core.isSameAs
import eu.clearcontacts.app.core.notCarried
import eu.clearcontacts.app.core.photoHash
import eu.clearcontacts.app.core.photoWrite
import eu.clearcontacts.app.core.photos
import eu.clearcontacts.app.core.rowsToMove
import eu.clearcontacts.app.core.shownPhoto
import eu.clearcontacts.app.core.titleOf
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/** One Contact that a Bulk change left out; [title] is empty if it has none. */
data class Failure(val title: String, val reason: WriteResult)

/** Why a Bulk change came to its end. */
sealed interface BulkEnd {
    /** Everything was tried. */
    data object Complete : BulkEnd

    /** The user stopped it. */
    data object Stopped : BulkEnd

    /** All others would fail for the same [reason]. */
    data class Refused(val reason: WriteResult) : BulkEnd

    /** The file could not be read any further. */
    data object Unreadable : BulkEnd
}

/**
 * What came of a Bulk change. [withoutPhoto] names those of [done] whose photo could not be used, [withoutLink] those
 * that could not be linked again. Android has linked those of [linkedToo] with somebody else as well, and perhaps those of
 * [maybeLinked] with a namesake. Those of [twice] could not be moved, and what was created for that could not be removed again.
 * Those of [withoutDefault] have lost the mark for their default number or address.
 */
data class BulkResult(
    val done: Int,
    val failed: List<Failure>,
    val withoutPhoto: List<String> = emptyList(),
    val end: BulkEnd = BulkEnd.Complete,
    val withoutLink: List<String> = emptyList(),
    val linkedToo: List<String> = emptyList(),
    val maybeLinked: List<String> = emptyList(),
    val twice: List<String> = emptyList(),
    val withoutDefault: List<String> = emptyList(),
)

/** Nothing was changed, because another Bulk change is still running. */
class BulkChangeRunningException : IllegalStateException("Another bulk change is running")

/** Nothing was restored, because the copy could not be compared with the contacts once more. */
class ComparisonFailedException(cause: Exception) : IOException("The safety copy cannot be compared", cause)

/** Nothing was merged, because the Safety copy could not be made. */
class NoSafetyCopyException(cause: Throwable) : IOException("The safety copy cannot be made", cause)

/**
 * One round of merging, from opening the screen with the Duplicates until it is left. It has one Safety copy, made before
 * the first merge, and further ones only if somebody else changes the contacts in the meantime. All of them stay until
 * [close], also if others are made in the meantime.
 */
class CleanupSession {
    private val made = mutableListOf<SafetyCopy>()

    @Volatile
    private var isOver = false

    /** What the latest copy holds, and what became of that by merging. */
    private val covered = mutableMapOf<Long, RawContact>()

    /** What must not be deleted for a new copy. */
    internal val keep: List<SafetyCopy> get() = if (isOver) emptyList() else made

    /** The visit is over, and its copies may go like all others. */
    fun close() {
        isOver = true
    }

    /** Whether each of [raws], as it was read, could be brought back from the copy. */
    internal fun covers(vararg raws: RawContact) = made.lastOrNull()?.file?.exists() == true && raws.all { covered[it.id] == it.asCopied() }

    /** [copy] was made of [contacts], which were read before it was written. */
    internal fun onCopied(copy: SafetyCopy, contacts: List<Contact>) {
        made += copy
        covered.clear()
        contacts.flatMap { it.raws }.associateByTo(covered, { it.id }) { it.asCopied() }
    }

    /** [plan] was carried out. [after], read later, only counts as covered if nobody else can have changed it by then. */
    internal fun onMerged(plan: MergePlan, chosen: Map<String, DataRow>, after: RawContact?) {
        covered -= setOf(plan.keep.id, plan.remove.id)
        if (after != null && plan.isResult(chosen, after)) covered[after.id] = after.asCopied()
    }

    /** What can be compared: blobs are not read for all, and a change of theirs raises the version. The copy has no options for calls. */
    private fun RawContact.asCopied() = copy(sourceId = null, rows = rows.map { it.copy(blob = null) }, calls = CallOptions())
}

/** The reason of a [Failure]: the Account that a Contact belongs in is not on this phone any more. */
class AccountGoneException : IOException("There is no such account")

/** So many Contacts in a row fail for the same reason until it is taken for one that concerns all of them. */
private const val SAME_IN_A_ROW = 20

/** Nobody needs more to recognize a Contact, and a file can hold a name of any length. */
private const val MAX_TITLE = 200

/**
 * The Bulk changes, each with a Safety copy first and only one at a time; so there may only be one object of this.
 * [makeCopy] keeps the copies that are given to it, [takesNew] tells whether an Account accepts new Contacts right now.
 */
class BulkActions(
    private val makeCopy: suspend (Reason, keep: Collection<SafetyCopy>, onRead: (List<Contact>) -> Unit) -> Result<SafetyCopy>,
    private val create: suspend (AccountRef, List<DataRow>, starred: Boolean) -> WriteResult,
    private val takesNew: suspend (AccountRef) -> Boolean,
    private val phone: RestoreAccess,
    private val merging: MergeAccess,
    private val moving: MoveAccess,
    private val onProblem: (String, Exception) -> Unit = ::logProblem,
) {
    constructor(copies: SafetyCopies, writer: ContactWriter, accounts: Accounts, phone: RestoreAccess, merging: MergeAccess, moving: MoveAccess) : this(
        makeCopy = copies::create,
        create = writer::create,
        takesNew = { account -> accounts.all().any { it.ref == account && it.acceptsNew } },
        phone = phone,
        merging = merging,
        moving = moving,
    )

    private val turn = Mutex()

    /** Those that have made Safety copies. Only to be used by whoever has the [turn]. */
    private val sessions = mutableSetOf<CleanupSession>()

    /** Every Safety copy is made here, so that none pushes out one that is still needed: [using], or one of a [CleanupSession]. */
    private suspend fun copy(reason: Reason, using: SafetyCopy? = null, onRead: (List<Contact>) -> Unit = {}): Result<SafetyCopy> {
        sessions.removeAll { it.keep.isEmpty() }
        return makeCopy(reason, listOfNotNull(using) + sessions.flatMap { it.keep }, onRead)
    }

    /**
     * Creates a Contact in [target] for each of [cards], of which only the rows count: what a card claims about its
     * Account, Favorite or Link is not to be trusted. [onProgress] gets the number of cards that were tried, and 0 as soon as
     * the Safety copy is made. Once [stop] is true, it ends before the next Contact.
     *
     * A failure means that the Safety copy could not be made, or a [BulkChangeRunningException]; nothing was changed then.
     */
    suspend fun import(
        cards: Flow<Card>,
        target: AccountRef,
        stop: StateFlow<Boolean> = MutableStateFlow(false),
        onProgress: (Int) -> Unit,
    ): Result<BulkResult> = afterCopy(Reason.IMPORT, using = null, stop, onCopied = { onProgress(0) }) {
        val round = Round(
            stop, onProgress,
            // Android gives the same answer for a single Contact that it does not like.
            concernsAll = { it == WriteResult.DeviceLocked || it == WriteResult.Rejected && !stillTakesNew(target) },
            // Until something has worked, a refusal may well be meant for all.
            concernsOne = { result, done -> result == WriteResult.Rejected && done > 0 },
        )
        // Only what comes from the file: a problem with writing is none of reading.
        cards.catch {
            if (it !is Exception) throw it
            onProblem("Reading the file to import failed", it)
            round.end = BulkEnd.Unreadable
        }.transformWhile<Card, Unit> { round.add(it.rows) { createOne(it, target) } }.collect {}
        Result.success(round.result())
    }

    /**
     * Brings the [chosen] differences back to what the copy [using] holds, each in its own Account. Contacts that are missing
     * on the device while it takes no new ones go to [missingDeviceTarget]; without one they fail with
     * [WriteResult.DeviceLocked]. [using] outlasts the new Safety copy.
     *
     * Everything is compared once more right before it is written: what is not as it was when the user chose it is left
     * as it is and fails with [WriteResult.Conflict]. That comparison takes a while, so [onComparing] tells when it
     * begins; [onProgress] starts after it. For the rest see [import]; a failure can also be a [ComparisonFailedException].
     */
    suspend fun restore(
        chosen: List<Difference>,
        using: SafetyCopy,
        missingDeviceTarget: AccountRef?,
        stop: StateFlow<Boolean> = MutableStateFlow(false),
        onComparing: () -> Unit = {},
        onProgress: (Int) -> Unit = {},
    ): Result<BulkResult> = afterCopy(Reason.RESTORE, using, stop, onCopied = onComparing) {
        try {
            Result.success(phone.compare(using, withPhotos = false))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onProblem("Comparing a safety copy once more failed", e)
            Result.failure(ComparisonFailedException(e))
        }.map { now ->
            onProgress(0)
            // Each has its own Account and its own state, so a refusal says nothing about the others.
            val round = Round(stop, onProgress, concernsAll = { false }, concernsOne = { result, _ -> result !is WriteResult.Failed || result.cause is AccountGoneException })
            restoreAll(chosen.sortedBy { it.index }, using, now, missingDeviceTarget, round)
            round.result()
        }
    }

    /**
     * Merges two Contacts as [plan] tells, with the values that were [chosen]; see [MergePlan.changesWith]. A Safety copy is
     * made first unless one of [session] holds both as they are now.
     *
     * Either all of it is done or nothing. Without the copy it fails with a [NoSafetyCopyException]. If the two would not be
     * merged in the same way any more, before or after the copy was made, it is a [WriteResult.Conflict].
     */
    suspend fun merge(plan: MergePlan, chosen: Map<String, DataRow>, session: CleanupSession): WriteResult {
        if (!turn.tryLock()) return WriteResult.Failed(BulkChangeRunningException())
        try {
            return attempt {
                val changes = plan.changesWith(chosen)
                merging.check(plan)?.let { return@attempt it }
                if (!session.covers(plan.keep, plan.remove)) {
                    var read = emptyList<Contact>()
                    val copy = copy(Reason.MERGE) { read = it }.getOrElse { return@attempt WriteResult.Failed(NoSafetyCopyException(it)) }
                    session.onCopied(copy, read)
                    sessions += session
                }
                merging.protect(setOf(plan.keep.id, plan.remove.id)) {
                    // Making the copy takes a while.
                    val problem = merging.check(plan) ?: WriteResult.Conflict.takeUnless { session.covers(plan.keep, plan.remove) }
                    problem ?: merging.merge(plan.keep, changes, plan.remove).also {
                        if (it is WriteResult.Done) session.onMerged(plan, chosen, merging.read(plan.keep.id))
                    }
                }
            }.also { if (it is WriteResult.Failed) onProblem("Merging two contacts failed", it.cause) }
        } finally {
            turn.unlock()
        }
    }

    /**
     * Moves [raws], as the user has seen them, to [target]: creates each one there, reads that back and compares it, and only
     * then deletes the original. What stays behind is told by [notCarried]. Whatever goes wrong before the original is gone
     * leaves it as it is, and the new one is removed again; if that fails, [BulkResult.twice] names it. The new one takes
     * over the Links of the old one. For the rest see [import].
     */
    suspend fun move(
        raws: List<RawContact>,
        target: AccountRef,
        stop: StateFlow<Boolean> = MutableStateFlow(false),
        onProgress: (Int) -> Unit = {},
    ): Result<BulkResult> = afterCopy(Reason.MOVE, using = null, stop, onCopied = { onProgress(0) }) {
        val round = Round(
            stop, onProgress,
            concernsAll = { it == WriteResult.DeviceLocked || it == WriteResult.Rejected && !stillTakesNew(target) },
            concernsOne = { result, _ -> result == WriteResult.Conflict },
        )
        for (raw in raws) if (!round.add(raw.rows) { moving.protect(setOf(raw.id)) { moveOne(raw, target) } }) break
        Result.success(round.result())
    }

    /** Moves [seen] while nobody can ask for deleting it. */
    private suspend fun moveOne(seen: RawContact, target: AccountRef): Written {
        var original = seen
        var linked = emptySet<Long>()
        val reading = attempt {
            require(seen.account != target) { "It is there already" }
            require(seen.rowsToMove.isNotEmpty()) { "Nothing to move" }
            if (moving.accounts().none { it.ref == seen.account && it.writable }) return@attempt WriteResult.Failed(ReadOnlySourceException())
            original = moving.read(seen.id)?.takeIf { it.isSameAs(seen) } ?: return@attempt WriteResult.Conflict
            linked = phone.linkedWith(seen.id) - seen.id
            WriteResult.Done(seen.id)
        }
        if (reading !is WriteResult.Done) return Written(reading)
        // Two default marks of the same kind would cancel each other out if Android links the new one with the original.
        val rows = original.rowsToMove.map { it.copy(isSuperPrimary = false) }
        val created = attempt { moving.create(target, rows, original.starred, original.calls) }
        if (created !is WriteResult.Done) return Written(if (created.isUnclear()) WriteResult.Failed(UnclearMoveException((created as WriteResult.Failed).cause)) else created)
        return moving.protect(setOf(created.rawId)) { replace(original, created.rawId, linked) }
    }

    /** Has the Raw contact [new], just created as a copy of [original], take its place, also among those it is [linked] with. */
    private suspend fun replace(original: RawContact, new: Long, linked: Set<Long>): Written {
        // Before anything can fail, or a namesake could stay linked with the original through the new one.
        separateFromNamesakes(new) { with -> with - linked - original.id }
        val check = attempt {
            val copy = moving.read(new)
            if (copy == null || original.copiedTo(copy, moving::sizeOf) == null) WriteResult.Failed(IncompleteMoveException()) else WriteResult.Done(new)
        }
        if (check !is WriteResult.Done) return takeBack(original, new, check)
        val deleted = attempt { moving.deleteIfUnchanged(original) }
        // Somebody else can have deleted it as well. The new one is the only one then.
        if (deleted !is WriteResult.Done && isThere(original.id) != false) return takeBack(original, new, deleted)

        carefully("Remembering whom a moved contact replaces failed") { moving.onMoved(original.id, new) }
        original.shownPhoto?.blob?.let { remember(new, it.photoHash()) }
        val hasLostLink = linked.isNotEmpty() && !takeOverLinks(new, linked)
        val isMaybeLinked = separateFromNamesakes(new) { with -> with - linked }
        val hasLostDefault = original.rows.any { it.isSuperPrimary } && !takeOverDefaults(original, new)
        return Written(WriteResult.Done(new), hasLostLink = hasLostLink, isMaybeLinked = isMaybeLinked, hasLostDefault = hasLostDefault)
    }

    /** Removes the Raw contact [new] because of [reason], but only if [original] surely is still there. */
    private suspend fun takeBack(original: RawContact, new: Long, reason: WriteResult): Written {
        val isOriginalThere = isThere(original.id)
        if (isOriginalThere != true) {
            return Written(WriteResult.Failed(UnclearMoveException((reason as? WriteResult.Failed)?.cause)), isTwice = isOriginalThere == null)
        }
        val removed = attempt { moving.remove(new) }
        (removed as? WriteResult.Failed)?.let { onProblem("Removing the copy of a contact that was not moved failed", it.cause) }
        return Written(reason, isTwice = removed !is WriteResult.Done && isThere(new) != false)
    }

    /** Null if that cannot be found out. */
    private suspend fun isThere(rawId: Long): Boolean? = carefully("Looking for a contact failed") { moving.exists(rawId) }

    /** Links the Raw contact [new] with each of [linked]. False if they do not belong together after that. */
    private suspend fun takeOverLinks(new: Long, linked: Set<Long>): Boolean {
        val result = attempt { moving.link(new, linked) }
        (result as? WriteResult.Failed)?.let { onProblem("Linking a moved contact failed", it.cause) }
        return carefully("Reading the links of a moved contact failed") { phone.linkedWith(new).containsAll(linked) } == true
    }

    /** Makes the same numbers and addresses the default ones in the Raw contact [new] as in [original]. False if that failed. */
    private suspend fun takeOverDefaults(original: RawContact, new: Long): Boolean = carefully("Setting the default number of a moved contact failed") {
        suspend fun copied() = moving.read(new)?.let { copy -> original.copiedTo(copy, moving::sizeOf)?.let { copy to it } }
        val (copy, rows) = copied() ?: return@carefully false
        if (rows.hasDefaults) return@carefully true
        phone.update(copy, rows.defaults, starred = null) is WriteResult.Done && copied()?.second?.hasDefaults == true
    } == true

    /** What [block] gives, or null after a problem that is not worth more than being logged as [problem]. */
    private suspend fun <T : Any> carefully(problem: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onProblem(problem, e)
        null
    }

    /** Whether something may have been written, because the connection to Android's contacts broke down in the middle. */
    private fun WriteResult.isUnclear() = this is WriteResult.Failed && cause is RemoteException && cause !is TransactionTooLargeException

    /**
     * Android links a new Raw contact by itself with one of the same name and number, who can be somebody else. Separates
     * [own] from those that [pick] chooses among all it is linked with. True if one of them may still be linked with it.
     */
    private suspend fun separateFromNamesakes(own: Long, pick: suspend (with: Set<Long>) -> Set<Long>): Boolean {
        var isLinked = false
        val result = attempt {
            val apart = pick(phone.linkedWith(own) - own)
            isLinked = apart.isNotEmpty()
            if (!isLinked) return@attempt WriteResult.Done(own)
            val separated = phone.separate(own, apart)
            if (separated is WriteResult.Done && phone.linkedWith(own).none { it in apart }) isLinked = false
            separated
        }
        if (result is WriteResult.Failed) onProblem("Separating a contact from a namesake failed", result.cause)
        // Without an answer, nobody knows.
        return isLinked || result !is WriteResult.Done
    }

    /** The photo of the Raw contact [rawId] was made from the one with [hash]. */
    private suspend fun remember(rawId: Long, hash: String) {
        carefully("Reading a photo that was just written failed") { phone.photoWritten(rawId, hash) }
    }

    private suspend fun restoreAll(chosen: List<Difference>, using: SafetyCopy, now: Comparison, missingDeviceTarget: AccountRef?, round: Round) = coroutineScope {
        val withPhoto = chosen.filter { it.photoThen != null }.map { it.index }.toSet()
        // The Result is there because a problem would otherwise end more than the reading.
        val photos = phone.photos(using, withPhoto).map { Result.success(it) }.catch { emit(Result.failure(it)) }.produceIn(this)
        val restore = Restore(now, missingDeviceTarget, photos)
        try {
            for (difference in chosen) if (!round.add(difference.card.rows) { restore.one(difference) }) break
        } catch (e: UnreadableCopyException) {
            onProblem("Reading the photos of a safety copy failed", e)
            round.end = BulkEnd.Unreadable
        } finally {
            photos.cancel()
        }
    }

    private class UnreadableCopyException(cause: Throwable) : Exception(cause)

    /** Restores one Contact at a time, in the order of the copy, in which [photos] come as well. [now] is the comparison made last. */
    private inner class Restore(private val now: Comparison, private val missingDeviceTarget: AccountRef?, private val photos: ReceiveChannel<Result<Pair<Int, ByteArray>>>) {
        /** Which Raw contact each card is, also those that were created again. */
        private val rawIds = now.diff.rawIds.toMutableMap()
        private val missing = now.diff.differences.filterIsInstance<Difference.Missing>().associateBy { it.index }
        /** The Raw contacts of each Contact, by each of them, as far as the user or an earlier step has linked them. */
        private val linked = now.links.flatMap { contact -> contact.map { it to contact } }.toMap().toMutableMap()

        /** Whom the copy does not know, but Android has linked with somebody who was restored. */
        private val accepted = mutableSetOf<Long>()
        private val groups = now.cards.indices.filter { now.cards[it].card.meta?.linkGroup != null }.groupBy { now.cards[it].card.meta?.linkGroup }

        suspend fun one(difference: Difference): Written {
            val hash = difference.photoThen
            val photo = if (hash == null) null else photo(difference.index, hash)
            val isNew = difference is Difference.Missing
            // The user can have linked one of them with somebody in the meantime.
            if (isNew) attempt { rememberLinks(partsOf(difference)) }
            val written = when (difference) {
                is Difference.Missing -> create(difference, photo)
                is Difference.Changed -> change(difference, photo)
            }
            val result = written.result as? WriteResult.Done ?: return written
            rawIds[difference.index] = result.rawId
            if (written.hasNewPhoto && hash != null) remember(result.rawId, hash)
            val joined = if (isNew) sortOut(difference, result.rawId) else Joined()
            val hasLostLink = (isNew || difference.link.with.isNotEmpty()) && !link(difference)
            attempt { rememberLinks(listOf(result.rawId)) }
            return Written(result, written.hasLostPhoto, hasLostLink, isLinkedToo = joined.withOthers, isMaybeLinked = joined.withNamesake)
        }

        /** The photo of the card at [index]; null if the copy holds another one there. */
        private suspend fun photo(index: Int, hash: String): ByteArray? {
            while (true) {
                val (place, photo) = (photos.receiveCatching().getOrNull() ?: return null).getOrElse { throw UnreadableCopyException(it) }
                if (place == index) return photo.takeIf { it.photoHash() == hash }
            }
        }

        private suspend fun create(difference: Difference.Missing, photo: ByteArray?): Written {
            // Perhaps a sync has brought it back in the meantime, here or in another Account.
            val fresh = missing[difference.index]
            if (fresh?.card != difference.card || !difference.existsIn.containsAll(fresh.existsIn)) return Written(WriteResult.Conflict)
            val account = when (val place = placeFor(difference.account, now.accounts)) {
                is Place.Ready -> place.account
                Place.Locked -> missingDeviceTarget ?: return Written(WriteResult.DeviceLocked)
                Place.Gone -> return Written(WriteResult.Failed(AccountGoneException()))
            }
            val rows = difference.card.rows
            val photoRow = photo?.let { DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = it) }
            if (rows.isEmpty() && photoRow == null) return Written(WriteResult.Failed(IOException("Only a photo, which cannot be used")))
            val written = writeWithPhoto(photoRow != null, hasMore = rows.isNotEmpty()) {
                create(account, if (it) rows + listOfNotNull(photoRow) else rows, difference.card.meta?.starred == true)
            }
            val hasLostPhoto = written.hasLostPhoto || difference.photo != null && photo == null
            return Written(written.result, hasLostPhoto, hasNewPhoto = photo != null && !hasLostPhoto)
        }

        private suspend fun change(difference: Difference.Changed, photo: ByteArray?): Written {
            // Not whom the user has seen if it is somebody else's card by now.
            if (rawIds[difference.index] != difference.current.id || now.cards[difference.index].card != difference.card) return Written(WriteResult.Conflict)
            if (difference.index in now.diff.renamed && !difference.isRenamed) return Written(WriteResult.Conflict)
            var raw: RawContact? = null
            var left: Difference.Changed? = null
            var isUnreadable = false
            val reading = attempt {
                raw = phone.load(difference.current.id)?.also { raw ->
                    val shown = if (raw.shownPhoto == null) emptyMap() else mapOf(raw.id to phone.photo(raw))
                    isUnreadable = shown.containsValue(null)
                    left = changedFrom(difference.index, now.cards[difference.index], raw, shown)
                }
                WriteResult.Done(difference.current.id)
            }
            if (reading !is WriteResult.Done) return Written(reading)
            val current = raw?.takeIf { it.account == difference.current.account } ?: return Written(WriteResult.Conflict)
            val change = left
            if (change != null && !difference.allows(change)) return Written(WriteResult.Conflict)

            // Without knowing what is there now, it is left alone.
            val isPhotoLost = difference.photo != null && isUnreadable || change?.photo?.then != null && photo == null
            val hasMore = change != null && (change.changes.isNotEmpty() || change.starred != null) || difference.link.with.isNotEmpty()
            if (isPhotoLost && !hasMore) return Written(WriteResult.Failed(IOException("Only a photo, which cannot be used")))
            // Nothing is left to do, except for a Link perhaps.
            if (change == null) return Written(WriteResult.Done(current.id), hasLostPhoto = isPhotoLost)

            val photoWrite = if (change.photo?.then == null) null else photo?.let(current::photoWrite)
            val photoDeletes = if (change.photo != null && change.photo.then == null) current.photos.map { RowChange.Delete(it.id) } else emptyList()
            val written = writeWithPhoto(photoWrite != null, hasMore) { withPhoto ->
                phone.update(current, change.changes + photoDeletes + listOfNotNull(photoWrite.takeIf { withPhoto }), change.starred)
            }
            val hasLostPhoto = written.hasLostPhoto || isPhotoLost
            return Written(written.result, hasLostPhoto, hasNewPhoto = photoWrite != null && !hasLostPhoto)
        }

        /** The Raw contacts on the phone that were linked with [difference] in the copy. */
        private fun partsOf(difference: Difference): List<Long> = groups[now.cards[difference.index].card.meta?.linkGroup].orEmpty().mapNotNull { rawIds[it] }

        private suspend fun rememberLinks(rawIds: List<Long>): WriteResult {
            for (rawId in rawIds) phone.linkedWith(rawId).let { all -> all.forEach { linked[it] = all } }
            return WriteResult.Done(0)
        }

        /**
         * The copy decides who belongs together: [own], just created for [difference], is separated from whoever stands for a
         * card outside its Link, together with all who were linked with that one already. Whoever the copy does not know
         * stays, because separating leaves a lasting mark, and so does whoever was linked with one of its parts before.
         */
        private suspend fun sortOut(difference: Difference, own: Long): Joined {
            var isWithOthers = false
            val isWithNamesake = separateFromNamesakes(own) { with ->
                val parts = partsOf(difference).toSet()
                val strangers = with.map { linked[it] ?: setOf(it) }.distinct().filter { contact -> contact.none { it in parts } }
                val inCopy = if (strangers.isEmpty()) emptySet() else rawIds.values.toSet()
                val (others, unknown) = strangers.partition { contact -> contact.any { it in inCopy } }
                accepted += unknown.flatten()
                val apart = others.flatten().toSet() intersect with
                isWithOthers = !(parts + difference.link.otherIds + apart).containsAll(with)
                apart
            }
            return Joined(isWithOthers, isWithNamesake)
        }

        /**
         * Links the parts of the Contact of [difference] that are on the phone by now. False if that failed, or if it would
         * pull in somebody whom the user has not seen in the preview, other than by Android itself.
         */
        private suspend fun link(difference: Difference): Boolean {
            val parts = partsOf(difference)
            if (parts.size < 2) return true
            val result = attempt {
                val linked = parts.map { phone.linkedWith(it) }
                when {
                    linked.first().containsAll(parts) -> WriteResult.Done(parts.first())
                    linked.any { it.isEmpty() } || !(parts + difference.link.otherIds + accepted).containsAll(linked.flatten()) -> WriteResult.Conflict
                    else -> phone.link(parts)
                }
            }
            (result as? WriteResult.Failed)?.let { onProblem("Linking restored contacts failed", it.cause) }
            return result is WriteResult.Done
        }
    }

    /** The photo to write, as its hash. */
    private val Difference.photoThen
        get() = when (this) {
            is Difference.Missing -> photo
            is Difference.Changed -> photo?.then
        }

    /** Runs [change] after the Safety copy is made, unless another Bulk change is running or [stop] comes first. */
    private suspend fun afterCopy(
        reason: Reason,
        using: SafetyCopy?,
        stop: StateFlow<Boolean>,
        onCopied: () -> Unit,
        change: suspend () -> Result<BulkResult>,
    ): Result<BulkResult> {
        if (!turn.tryLock()) return Result.failure(BulkChangeRunningException())
        try {
            val copy = copyUnlessStopped(stop) { copy(reason, using) } ?: return Result.success(BulkResult(0, emptyList(), end = BulkEnd.Stopped))
            copy.onFailure { return Result.failure(it) }
            onCopied()
            return change()
        } finally {
            turn.unlock()
        }
    }

    /** Null if [stop] came first. */
    private suspend fun copyUnlessStopped(stop: StateFlow<Boolean>, make: suspend () -> Result<SafetyCopy>): Result<SafetyCopy>? = coroutineScope {
        val copy = async { make() }
        val watch = launch {
            stop.first { it }
            copy.cancel()
        }
        try {
            copy.await()
        } catch (_: CancellationException) {
            // Unless it is the caller who was cancelled.
            currentCoroutineContext().ensureActive()
            null
        } finally {
            watch.cancel()
        }
    }

    /** How writing one Contact ended, and what it had to do without. */
    private class Written(
        val result: WriteResult,
        val hasLostPhoto: Boolean = false,
        val hasLostLink: Boolean = false,
        val hasNewPhoto: Boolean = false,
        val isLinkedToo: Boolean = false,
        val isMaybeLinked: Boolean = false,
        val hasLostDefault: Boolean = false,
        val isTwice: Boolean = false,
    )

    /** Whom Android has linked a new Contact with by itself, and could not or should not be separated from it: see [BulkResult]. */
    private data class Joined(val withOthers: Boolean = false, val withNamesake: Boolean = false)

    /**
     * One Contact after the other, and what came of them. After a failure that [concernsAll] nothing more is tried, and
     * neither after many in a row for the same reason, apart from those that only [concernsOne]; that one also gets the
     * number of Contacts that have worked.
     */
    private inner class Round(
        private val stop: StateFlow<Boolean>,
        private val onProgress: (Int) -> Unit,
        private val concernsAll: suspend (WriteResult) -> Boolean,
        private val concernsOne: (WriteResult, done: Int) -> Boolean,
    ) {
        private var done = 0
        private val failed = mutableListOf<Failure>()
        private val withoutPhoto = mutableListOf<String>()
        private val withoutLink = mutableListOf<String>()
        private val linkedToo = mutableListOf<String>()
        private val maybeLinked = mutableListOf<String>()
        private val twice = mutableListOf<String>()
        private val withoutDefault = mutableListOf<String>()
        var end: BulkEnd = BulkEnd.Complete

        /** How many failed one after the other for the reason of [last]. */
        private var inARow = 0
        private var last: WriteResult? = null

        /** Has the Contact with [rows] written by [write], and tells whether to go on. */
        suspend fun add(rows: List<DataRow>, write: suspend () -> Written): Boolean {
            if (stop.value) {
                end = BulkEnd.Stopped
                return false
            }
            val title = titleOf(rows).orEmpty().take(MAX_TITLE)
            val written = write()
            val result = written.result
            if (written.isTwice) twice += title
            if (result is WriteResult.Done) {
                done++
                inARow = 0
                last = null
                if (written.hasLostPhoto) withoutPhoto += title
                if (written.hasLostLink) withoutLink += title
                if (written.isLinkedToo) linkedToo += title
                if (written.isMaybeLinked) maybeLinked += title
                if (written.hasLostDefault) withoutDefault += title
            } else {
                if (result is WriteResult.Failed && result.cause is SecurityException || concernsAll(result)) {
                    end = BulkEnd.Refused(result)
                    return false
                }
                if (!(result is WriteResult.Failed && result.cause is TransactionTooLargeException || concernsOne(result, done))) {
                    inARow = if (last?.isLike(result) == true) inARow + 1 else 1
                    last = result
                }
                failed += Failure(title, result)
                (result as? WriteResult.Failed)?.let { onProblem("Writing a contact failed", it.cause) }
                if (inARow == SAME_IN_A_ROW) end = BulkEnd.Refused(result)
            }
            onProgress(done + failed.size)
            return end == BulkEnd.Complete
        }

        fun result() = BulkResult(done, failed, withoutPhoto, end, withoutLink, linkedToo, maybeLinked, twice, withoutDefault)
    }

    /** Creates a Contact from [card], if necessary without its photo. */
    private suspend fun createOne(card: Card, target: AccountRef): Written {
        val withoutPhoto = card.rows.filter { it.mimeType != MimeTypes.PHOTO }
        val hasPhoto = withoutPhoto.size < card.rows.size
        val written = writeWithPhoto(hasPhoto, hasMore = withoutPhoto.isNotEmpty()) { create(target, if (it) card.rows else withoutPhoto, false) }
        return if (hasPhoto) written else Written(written.result, hasLostPhoto = card.photoDropped)
    }

    /** Has something written with its photo if it [hasPhoto], and without if that can be why it failed and it [hasMore]. */
    private suspend fun writeWithPhoto(hasPhoto: Boolean, hasMore: Boolean, write: suspend (withPhoto: Boolean) -> WriteResult): Written {
        val result = attempt { write(hasPhoto) }
        if (!hasPhoto || !hasMore || !result.canBeDueToPhoto()) return Written(result)
        return Written(attempt { write(false) }, hasLostPhoto = true)
    }

    private suspend fun attempt(write: suspend () -> WriteResult): WriteResult = try {
        write()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        WriteResult.Failed(e)
    }

    /** Only for what surely left nothing behind, so that a second attempt cannot create the Contact twice. */
    private fun WriteResult.canBeDueToPhoto() = this is WriteResult.Failed &&
        (cause is IllegalArgumentException || cause is OperationApplicationException || cause is TransactionTooLargeException)

    /** True as well if that cannot be found out: then only the Contacts that fail are left out. */
    private suspend fun stillTakesNew(target: AccountRef): Boolean = try {
        takesNew(target)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onProblem("Reading the accounts failed", e)
        true
    }

    private fun WriteResult.isLike(other: WriteResult) =
        if (this is WriteResult.Failed && other is WriteResult.Failed) cause.javaClass == other.cause.javaClass else this == other
}
