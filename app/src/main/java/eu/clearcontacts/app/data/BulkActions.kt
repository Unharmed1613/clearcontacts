package eu.clearcontacts.app.data

import android.content.OperationApplicationException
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
import eu.clearcontacts.app.core.notCarried
import eu.clearcontacts.app.core.photoHash
import eu.clearcontacts.app.core.photoWrite
import eu.clearcontacts.app.core.photos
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
 * [maybeLinked] with a namesake, also if they could not be moved or have only been joined through a new one. Those of [twice]
 * could not be moved, and what was created for that could not be removed again.
 * Those of [maybeTwice] could not be moved either, and what was created is not to be found any more, such as after a sync.
 * Those of [withoutDefault], who can also be namesakes, have lost the mark for their default number or address; with
 * [hasUncheckedDefaults], nobody knows whether others have as well. The photos of [withLighterPhoto] had to be compressed further.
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
    val maybeTwice: List<String> = emptyList(),
    val hasUncheckedDefaults: Boolean = false,
    val withLighterPhoto: List<String> = emptyList(),
)

/** Nothing was changed, because another Bulk change is still running. */
class BulkChangeRunningException : IllegalStateException("Another bulk change is running")

/** Nothing was restored, because the copy could not be compared with the contacts once more. */
class ComparisonFailedException(cause: Exception) : IOException("The safety copy cannot be compared", cause)

/** Nothing was restored, because the copy is not there any more. */
class SafetyCopyGoneException : IOException("There is no such safety copy")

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
    private var covered = mapOf<Long, RawContact>()

    /** What the copy before the latest one covers. */
    private var coveredBefore = covered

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
        coveredBefore = covered
        covered = contacts.flatMap { it.raws }.associateBy({ it.id }) { it.asCopied() }
    }

    /** Nothing was merged after [copy], the latest one, was made, and it is deleted again: the one before it counts as before. */
    internal fun forget(copy: SafetyCopy) {
        made -= copy
        covered = coveredBefore
    }

    /** [plan] was carried out. [after], read later, only counts as covered if nobody else can have changed it by then. */
    internal fun onMerged(plan: MergePlan, chosen: Map<String, DataRow>, after: RawContact?) {
        covered -= setOf(plan.keep.id, plan.remove.id)
        if (after != null && plan.isResult(chosen, after)) covered += after.id to after.asCopied()
    }

    /** What can be compared: blobs and locks are not read for all, and a change of theirs raises the version. The copy has no options for calls. */
    private fun RawContact.asCopied() = copy(sourceId = null, rows = rows.map { it.copy(blob = null, isReadOnly = false) }, calls = CallOptions(), knowsLocks = true)
}

/** The reason of a [Failure]: the Account that a Contact belongs in is not on this phone any more. */
class AccountGoneException : IOException("There is no such account")

/** So many Contacts in a row fail for the same reason until it is taken for one that concerns all of them. */
private const val SAME_IN_A_ROW = 20

/** Nobody needs more to recognize a Contact, and a file can hold a name of any length. */
private const val MAX_TITLE = 200

/**
 * The Bulk changes, each with a Safety copy first and only one at a time; so there may only be one object of this.
 * [makeCopy] deletes no other copy. [tidyUp] does that as soon as the change is over, except for those it is given to keep, and
 * deletes the new one, too, if nobody needs it. [takesNew] tells whether an Account accepts new Contacts right now,
 * [openCopy] is the copy that the user is looking at to restore from it, and [cutOffCopy] the one of a restore that was cut
 * off, as long as the user has not been told to open it again. [keepVersion] runs a change of an existing Raw contact and keeps
 * it as it was before; see [History.keeping].
 */
class BulkActions(
    private val makeCopy: suspend (Reason, onRead: (List<Contact>) -> Unit) -> Result<SafetyCopy>,
    private val create: suspend (AccountRef, List<DataRow>, starred: Boolean) -> WriteResult,
    private val takesNew: suspend (AccountRef) -> Boolean,
    private val phone: RestoreAccess,
    private val merging: MergeAccess,
    moving: MoveAccess,
    private val onProblem: (String, Exception) -> Unit = ::logProblem,
    private val tidyUp: suspend (unneeded: SafetyCopy?, keep: Collection<SafetyCopy>) -> Unit = { _, _ -> },
    private val openCopy: () -> SafetyCopy? = { null },
    private val cutOffCopy: () -> SafetyCopy? = { null },
    private val keepVersion: suspend (RawContact, write: suspend () -> WriteResult) -> WriteResult = { _, write -> write() },
) {
    constructor(
        copies: SafetyCopies, writer: ContactWriter, accounts: Accounts, phone: RestoreAccess, merging: MergeAccess, moving: MoveAccess,
        openCopy: () -> SafetyCopy? = { null }, cutOffCopy: () -> SafetyCopy? = { null },
        keepVersion: suspend (RawContact, write: suspend () -> WriteResult) -> WriteResult = { _, write -> write() },
    ) : this(
        makeCopy = copies::add,
        tidyUp = copies::tidyUp,
        openCopy = openCopy,
        cutOffCopy = cutOffCopy,
        create = writer::create,
        takesNew = { account -> accounts.all().any { it.ref == account && it.acceptsNew } },
        phone = phone,
        merging = merging,
        moving = moving,
        keepVersion = keepVersion,
    )

    private val turn = Mutex()
    private val steps = BulkSteps(phone, onProblem)
    private val mover = Mover(phone, moving, steps, onProblem)

    /** Those that have made Safety copies. Only to be used by whoever has the [turn]. */
    private val sessions = mutableSetOf<CleanupSession>()

    /** What no new copy may push out: [using], the one that is open, that of a restore that was cut off, and those of a [CleanupSession]. */
    private fun needed(using: SafetyCopy? = null): List<SafetyCopy> {
        sessions.removeAll { it.keep.isEmpty() }
        return listOfNotNull(using, openCopy(), cutOffCopy()) + sessions.flatMap { it.keep }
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
        round.outcome()
    }

    /**
     * Brings the [chosen] differences back to what the copy [using] holds, each in its own Account. Contacts that are missing
     * on the device while it takes no new ones go to [missingDeviceTarget]; without one they fail with
     * [WriteResult.DeviceLocked]. [using] outlasts the new Safety copy.
     *
     * Everything is compared once more right before it is written: what is not as it was when the user chose it is left
     * as it is and fails with [WriteResult.Conflict]. That comparison takes a while, so [onComparing] tells when it
     * begins; [onProgress] starts after it. For the rest see [import]; a failure can also be a
     * [ComparisonFailedException], or a [SafetyCopyGoneException] if [using] was deleted.
     */
    suspend fun restore(
        chosen: List<Difference>,
        using: SafetyCopy,
        missingDeviceTarget: AccountRef?,
        stop: StateFlow<Boolean> = MutableStateFlow(false),
        onComparing: () -> Unit = {},
        onProgress: (Int) -> Unit = {},
    ): Result<BulkResult> = afterCopy(Reason.RESTORE, using, stop, onCopied = onComparing) {
        val now = try {
            phone.compare(using, withPhotos = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onProblem("Comparing a safety copy once more failed", e)
            return@afterCopy Outcome(Result.failure(ComparisonFailedException(e)), mayHaveChanged = false)
        }
        onProgress(0)
        // Each has its own Account and its own state, so a refusal says nothing about the others.
        val round = Round(stop, onProgress, concernsAll = { false }, concernsOne = { result, _ -> result !is WriteResult.Failed || result.cause is AccountGoneException })
        restoreAll(chosen.sortedBy { it.index }, using, now, missingDeviceTarget, round)
        round.outcome()
    }

    /**
     * Merges two Contacts as [plan] tells, with the values that were [chosen]; see [MergePlan.changesWith]. A Safety copy is
     * made first unless one of [session] holds both as they are now.
     *
     * Either all of it is done or nothing. Without the copy it fails with a [NoSafetyCopyException]. If the two would not be
     * merged in the same way any more, before or after the copy was made, it is a [WriteResult.Conflict]. If surely nothing
     * was changed, all copies are as before.
     */
    suspend fun merge(plan: MergePlan, chosen: Map<String, DataRow>, session: CleanupSession): WriteResult {
        if (!turn.tryLock()) return WriteResult.Failed(BulkChangeRunningException())
        try {
            var made: SafetyCopy? = null
            var hasBegun = false
            val result = steps.attempt {
                val changes = plan.changesWith(chosen)
                merging.check(plan)?.let { return@attempt it }
                if (!session.covers(plan.keep, plan.remove)) {
                    var read = emptyList<Contact>()
                    val copy = makeCopy(Reason.MERGE) { read = it }.getOrElse { return@attempt WriteResult.Failed(NoSafetyCopyException(it)) }
                    made = copy
                    session.onCopied(copy, read)
                    sessions += session
                }
                merging.protect(setOf(plan.keep.id, plan.remove.id)) {
                    // Making the copy takes a while.
                    val problem = merging.check(plan) ?: WriteResult.Conflict.takeUnless { session.covers(plan.keep, plan.remove) }
                    if (problem != null) return@protect problem
                    hasBegun = true
                    merging.merge(plan.keep, changes, plan.remove).also {
                        if (it is WriteResult.Done) session.onMerged(plan, chosen, merging.read(plan.keep.id))
                    }
                }
            }
            if (result is WriteResult.Failed) onProblem("Merging two contacts failed", result.cause)
            made?.let { copy ->
                val unneeded = copy.takeIf { (!hasBegun || result.hasSurelyWrittenNothing()) && it != openCopy() }
                if (unneeded != null) session.forget(unneeded)
                tidyUp(unneeded, needed())
            }
            return result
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
        for (raw in raws) if (!round.add(raw.rows) { mover.move(raw, target) }) break
        round.outcome()
    }

    /**
     * Creates all that [compare] finds missing, with the photos in [from], and hands the id of each new Raw contact to
     * [onRestored], with the place of its card. No Safety copy is made, because no Contact that is there is changed; but it is
     * one of the Bulk changes, of which only one runs at a time. A failure can also be a [ComparisonFailedException] or a
     * [SafetyCopyGoneException].
     */
    suspend fun putBack(from: SafetyCopy, compare: suspend () -> Comparison, onRestored: suspend (index: Int, rawId: Long) -> Unit): Result<BulkResult> {
        if (!turn.tryLock()) return Result.failure(BulkChangeRunningException())
        try {
            if (!from.file.exists()) return Result.failure(SafetyCopyGoneException())
            val now = try {
                compare()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onProblem("Comparing an entry of the trash failed", e)
                return Result.failure(ComparisonFailedException(e))
            }
            val round = Round(MutableStateFlow(false), onProgress = {}, concernsAll = { false }, concernsOne = { _, _ -> true })
            restoreAll(now.diff.differences, from, now, missingDeviceTarget = null, round, onRestored)
            return round.outcome().result
        } finally {
            turn.unlock()
        }
    }

    private suspend fun restoreAll(
        chosen: List<Difference>, using: SafetyCopy, now: Comparison, missingDeviceTarget: AccountRef?, round: Round,
        onRestored: suspend (index: Int, rawId: Long) -> Unit = { _, _ -> },
    ) = coroutineScope {
        val withPhoto = chosen.filter { it.photoThen != null }.map { it.index }.toSet()
        // The Result is there because a problem would otherwise end more than the reading.
        val photos = phone.photos(using, withPhoto).map { Result.success(it) }.catch { emit(Result.failure(it)) }.produceIn(this)
        val restore = Restore(now, missingDeviceTarget, photos, onRestored)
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
    private inner class Restore(
        private val now: Comparison,
        private val missingDeviceTarget: AccountRef?,
        private val photos: ReceiveChannel<Result<Pair<Int, ByteArray>>>,
        private val onRestored: suspend (index: Int, rawId: Long) -> Unit,
    ) {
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
            if (isNew) steps.attempt { rememberLinks(partsOf(difference)) }
            var heads = emptyMap<Long, Head>()
            if (isNew) {
                val reading = steps.attempt { WriteResult.Done(0).also { heads = phone.heads() } }
                if (reading !is WriteResult.Done) return Written(reading, mayHaveWritten = false)
            }
            val written = when (difference) {
                is Difference.Missing -> create(difference, photo)
                is Difference.Changed -> change(difference, photo)
            }
            val result = written.result as? WriteResult.Done ?: return written
            rawIds[difference.index] = result.rawId
            if (isNew) onRestored(difference.index, result.rawId)
            if (written.hasNewPhoto && hash != null) steps.remember(result.rawId, hash)
            val joined = if (isNew) sortOut(difference, result.rawId, steps.Namesakes(heads)) else Joined()
            val pulledIn = if (isNew || difference.link.with.isNotEmpty()) link(difference) else emptyList()
            steps.attempt { rememberLinks(listOf(result.rawId)) }
            return Written(
                result, written.hasLostPhoto, hasLostLink = pulledIn == null, isLinkedToo = joined.withOthers, isMaybeLinked = joined.withNamesake,
                stillJoined = joined.others + pulledIn.orEmpty(),
            )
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
            if (rows.isEmpty() && photoRow == null) return Written(WriteResult.Failed(IOException("Only a photo, which cannot be used")), mayHaveWritten = false)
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
            val reading = steps.attempt {
                raw = phone.load(difference.current.id)?.also { raw ->
                    val shown = if (raw.shownPhoto == null) emptyMap() else mapOf(raw.id to phone.photo(raw))
                    isUnreadable = shown.containsValue(null)
                    left = changedFrom(difference.index, now.cards[difference.index], raw, shown)
                }
                WriteResult.Done(difference.current.id)
            }
            if (reading !is WriteResult.Done) return Written(reading, mayHaveWritten = false)
            val current = raw?.takeIf { it.account == difference.current.account } ?: return Written(WriteResult.Conflict)
            val change = left
            if (change != null && !difference.allows(change)) return Written(WriteResult.Conflict)

            // Without knowing what is there now, it is left alone.
            val isPhotoLost = difference.photo != null && isUnreadable || change?.photo?.then != null && photo == null
            val hasMore = change != null && (change.changes.isNotEmpty() || change.starred != null) || difference.link.with.isNotEmpty()
            if (isPhotoLost && !hasMore) return Written(WriteResult.Failed(IOException("Only a photo, which cannot be used")), mayHaveWritten = false)
            // Nothing is left to do, except for a Link perhaps.
            if (change == null) return Written(WriteResult.Done(current.id), hasLostPhoto = isPhotoLost)

            val photoWrite = if (change.photo?.then == null) null else photo?.let(current::photoWrite)
            val photoDeletes = if (change.photo != null && change.photo.then == null) current.photos.map { RowChange.Delete(it.id) } else emptyList()
            val written = writeWithPhoto(photoWrite != null, hasMore) { withPhoto ->
                keepVersion(current) { phone.update(current, change.changes + photoDeletes + listOfNotNull(photoWrite.takeIf { withPhoto }), change.starred) }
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
         * stays, because separating leaves a lasting mark, and so does whoever was linked with one of its parts before. Only if
         * Android has joined several of them who were not linked, they are separated from each other; [own] stays with one.
         */
        private suspend fun sortOut(difference: Difference, own: Long, namesakes: BulkSteps.Namesakes): Joined {
            val parts = partsOf(difference).toSet()
            var apart = emptySet<Long>()
            var strangers = emptySet<Long>()
            var with = emptySet<Long>()
            val isWithNamesake = namesakes.separate(own, together = parts) { all ->
                with = all
                val contacts = with.map { linked[it] ?: setOf(it) }.distinct().filter { contact -> contact.none { it in parts } }
                val inCopy = if (contacts.isEmpty()) emptySet() else rawIds.values.toSet()
                val (others, unknown) = contacts.partition { contact -> contact.any { it in inCopy } }
                strangers = unknown.flatten().toSet()
                apart = others.flatten().toSet() intersect with
                apart
            }
            // Some may be gone by now, because they were separated from each other.
            if (strangers.isNotEmpty()) with = steps.carefully("Reading whom a restored contact is linked with failed") { phone.linkedWith(own) } ?: with
            accepted += strangers intersect with
            return Joined(!(parts + own + difference.link.otherIds + apart).containsAll(with), isWithNamesake, namesakes.stillJoined)
        }

        /**
         * Links the parts of the Contact of [difference] that are on the phone by now. Null if that failed, or if it would
         * pull in somebody whom the user has not seen in the preview, other than by Android itself. If Android has linked
         * several parts with different others, those are separated from each other; gives the titles of whom that failed for.
         */
        private suspend fun link(difference: Difference): List<String>? {
            val parts = partsOf(difference)
            if (parts.size < 2) return emptyList()
            var stillJoined = emptyList<String>()
            val result = steps.attempt {
                val linked = parts.map { phone.linkedWith(it) }
                when {
                    linked.first().containsAll(parts) -> WriteResult.Done(parts.first())
                    linked.any { it.isEmpty() } || !(parts + difference.link.otherIds + accepted).containsAll(linked.flatten()) -> WriteResult.Conflict
                    else -> {
                        val others = linked.map { it - parts.toSet() - difference.link.otherIds }.filter { it.isNotEmpty() }.distinct()
                        val namesakes = if (others.size > 1) steps.Namesakes(phone.heads()) else null
                        phone.link(parts).also {
                            if (it is WriteResult.Done) namesakes?.separateOthers(others.flatten().toSet())
                            stillJoined = namesakes?.stillJoined.orEmpty()
                        }
                    }
                }
            }
            (result as? WriteResult.Failed)?.let { onProblem("Linking restored contacts failed", it.cause) }
            return stillJoined.takeIf { result is WriteResult.Done }
        }
    }

    /** The photo to write, as its hash. */
    private val Difference.photoThen
        get() = when (this) {
            is Difference.Missing -> photo
            is Difference.Changed -> photo?.then
        }

    /** What came of a Bulk change, and whether the phone's contacts may be other ones than before, also if nobody knows. */
    private class Outcome(val result: Result<BulkResult>, val mayHaveChanged: Boolean)

    /**
     * Runs [change] after the Safety copy is made, unless another Bulk change is running or [stop] comes first. If it has
     * surely changed nothing, all copies are as before.
     */
    private suspend fun afterCopy(
        reason: Reason,
        using: SafetyCopy?,
        stop: StateFlow<Boolean>,
        onCopied: () -> Unit,
        change: suspend () -> Outcome,
    ): Result<BulkResult> {
        if (!turn.tryLock()) return Result.failure(BulkChangeRunningException())
        try {
            if (using?.file?.exists() == false) return Result.failure(SafetyCopyGoneException())
            val made = copyUnlessStopped(stop) { makeCopy(reason) {} } ?: return Result.success(BulkResult(0, emptyList(), end = BulkEnd.Stopped))
            val copy = made.getOrElse { return Result.failure(it) }
            onCopied()
            val outcome = change()
            tidyUp(copy.takeUnless { outcome.mayHaveChanged || it == openCopy() }, needed(using))
            return outcome.result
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

    /**
     * Whom Android has linked a new Contact with by itself, and could not or should not be separated from it: see
     * [BulkResult]. [others] are those of [BulkSteps.Namesakes.stillJoined].
     */
    private data class Joined(val withOthers: Boolean = false, val withNamesake: Boolean = false, val others: List<String> = emptyList())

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
        private val maybeTwice = mutableListOf<String>()
        private var hasUncheckedDefaults = false
        private val withLighterPhoto = mutableListOf<String>()
        var end: BulkEnd = BulkEnd.Complete
        private var mayHaveChanged = false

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
            mayHaveChanged = mayHaveChanged || written.mayHaveWritten
            // All this can happen before it fails.
            if (written.isTwice) twice += title
            if (written.isMaybeTwice) maybeTwice += title
            if (written.isMaybeLinked) maybeLinked += title
            maybeLinked += written.stillJoined.map { it.take(MAX_TITLE) }
            hasUncheckedDefaults = hasUncheckedDefaults || written.hasUncheckedDefaults
            if (written.hasLostDefault) withoutDefault += title
            withoutDefault += written.othersWithoutDefault.map { it.take(MAX_TITLE) }
            if (result is WriteResult.Done) {
                done++
                inARow = 0
                last = null
                if (written.hasLostPhoto) withoutPhoto += title
                if (result.hasLighterPhoto) withLighterPhoto += title
                if (written.hasLostLink) withoutLink += title
                if (written.isLinkedToo) linkedToo += title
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

        fun outcome() = Outcome(
            Result.success(BulkResult(done, failed, withoutPhoto, end, withoutLink, linkedToo, maybeLinked, twice, withoutDefault, maybeTwice, hasUncheckedDefaults, withLighterPhoto)),
            mayHaveChanged,
        )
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
        val result = steps.attempt { write(hasPhoto) }
        if (!hasPhoto || !hasMore || !result.canBeDueToPhoto()) return Written(result)
        return Written(steps.attempt { write(false) }, hasLostPhoto = true)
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
