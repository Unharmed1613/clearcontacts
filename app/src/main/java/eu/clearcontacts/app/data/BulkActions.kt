package eu.clearcontacts.app.data

import android.content.OperationApplicationException
import android.os.TransactionTooLargeException
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Card
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.Difference
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.allows
import eu.clearcontacts.app.core.photoHash
import eu.clearcontacts.app.core.photoWrite
import eu.clearcontacts.app.core.photos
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
 * that could not be linked again.
 */
data class BulkResult(
    val done: Int,
    val failed: List<Failure>,
    val withoutPhoto: List<String> = emptyList(),
    val end: BulkEnd = BulkEnd.Complete,
    val withoutLink: List<String> = emptyList(),
)

/** Nothing was changed, because another Bulk change is still running. */
class BulkChangeRunningException : IllegalStateException("Another bulk change is running")

/** Nothing was restored, because the copy could not be compared with the contacts once more. */
class ComparisonFailedException(cause: Exception) : IOException("The safety copy cannot be compared", cause)

/** The reason of a [Failure]: the Account that a Contact belongs in is not on this phone any more. */
class AccountGoneException : IOException("There is no such account")

/** So many Contacts in a row fail for the same reason until it is taken for one that concerns all of them. */
private const val SAME_IN_A_ROW = 20

/** Nobody needs more to recognize a Contact, and a file can hold a name of any length. */
private const val MAX_TITLE = 200

/**
 * The Bulk changes, each with a Safety copy first and only one at a time; so there may only be one object of this.
 * [makeCopy] keeps the copy that is given to it, [takesNew] tells whether an Account accepts new Contacts right now.
 */
class BulkActions(
    private val makeCopy: suspend (Reason, keep: SafetyCopy?) -> Result<SafetyCopy>,
    private val create: suspend (AccountRef, List<DataRow>, starred: Boolean) -> WriteResult,
    private val takesNew: suspend (AccountRef) -> Boolean,
    private val phone: RestoreAccess,
    private val onProblem: (String, Exception) -> Unit = ::logProblem,
) {
    constructor(copies: SafetyCopies, writer: ContactWriter, accounts: Accounts, phone: RestoreAccess) : this(
        makeCopy = copies::create,
        create = writer::create,
        takesNew = { account -> accounts.all().any { it.ref == account && it.acceptsNew } },
        phone = phone,
    )

    private val turn = Mutex()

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
    ): Result<BulkResult> = afterCopy(Reason.IMPORT, keep = null, stop, onProgress) {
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
     * as it is and fails with [WriteResult.Conflict]. For the rest see [import]; a failure can also be a
     * [ComparisonFailedException].
     */
    suspend fun restore(
        chosen: List<Difference>,
        using: SafetyCopy,
        missingDeviceTarget: AccountRef?,
        stop: StateFlow<Boolean> = MutableStateFlow(false),
        onProgress: (Int) -> Unit = {},
    ): Result<BulkResult> = afterCopy(Reason.RESTORE, keep = using, stop, onProgress) {
        try {
            Result.success(phone.compare(using, withPhotos = false))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onProblem("Comparing a safety copy once more failed", e)
            Result.failure(ComparisonFailedException(e))
        }.map { now ->
            // Each has its own Account and its own state, so a refusal says nothing about the others.
            val round = Round(stop, onProgress, concernsAll = { false }, concernsOne = { result, _ -> result !is WriteResult.Failed || result.cause is AccountGoneException })
            restoreAll(chosen.sortedBy { it.index }, using, now, missingDeviceTarget, round)
            round.result()
        }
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
        private val groups = now.cards.indices.filter { now.cards[it].card.meta?.linkGroup != null }.groupBy { now.cards[it].card.meta?.linkGroup }

        suspend fun one(difference: Difference): Written {
            val hash = difference.photoThen
            val photo = if (hash == null) null else photo(difference.index, hash)
            val written = when (difference) {
                is Difference.Missing -> create(difference, photo)
                is Difference.Changed -> change(difference, photo)
            }
            val result = written.result as? WriteResult.Done ?: return written
            rawIds[difference.index] = result.rawId
            if (photo != null && hash != null && !written.hasLostPhoto) remember(result.rawId, hash)
            val needsLink = difference is Difference.Missing || difference.link.with.isNotEmpty()
            return Written(result, written.hasLostPhoto, hasLostLink = needsLink && !link(difference.index))
        }

        /** The photo of the card at [index]; null if the copy holds another one there. */
        private suspend fun photo(index: Int, hash: String): ByteArray? {
            while (true) {
                val (place, photo) = (photos.receiveCatching().getOrNull() ?: return null).getOrElse { throw UnreadableCopyException(it) }
                if (place == index) return photo.takeIf { it.photoHash() == hash }
            }
        }

        private suspend fun create(difference: Difference.Missing, photo: ByteArray?): Written {
            // Perhaps a sync has brought it back in the meantime.
            if (missing[difference.index]?.card != difference.card) return Written(WriteResult.Conflict)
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
            return Written(written.result, written.hasLostPhoto || difference.photo != null && photo == null)
        }

        private suspend fun change(difference: Difference.Changed, photo: ByteArray?): Written {
            // Not whom the user has seen if it is somebody else's card by now.
            if (rawIds[difference.index] != difference.current.id || now.cards[difference.index].card != difference.card) return Written(WriteResult.Conflict)
            var raw: RawContact? = null
            var left: Difference.Changed? = null
            val reading = attempt {
                raw = phone.load(difference.current.id)
                left = raw?.let { phone.changed(difference.index, now.cards[difference.index], it) }
                WriteResult.Done(difference.current.id)
            }
            if (reading !is WriteResult.Done) return Written(reading)
            val current = raw?.takeIf { it.account == difference.current.account } ?: return Written(WriteResult.Conflict)
            // Nothing is left to do, except for a Link perhaps.
            val change = left ?: return Written(WriteResult.Done(current.id))
            if (!difference.allows(change)) return Written(WriteResult.Conflict)

            val photoChanges = change.photo?.let { wanted ->
                when {
                    wanted.then == null -> current.photos.map { RowChange.Delete(it.id) }
                    photo == null -> emptyList()
                    else -> listOf(current.photoWrite(photo))
                }
            }.orEmpty()
            val isPhotoMissing = change.photo?.then != null && photo == null
            val hasMore = change.changes.isNotEmpty() || change.starred != null
            if (isPhotoMissing && !hasMore) return Written(WriteResult.Failed(IOException("Only a photo, which cannot be used")))
            val written = writeWithPhoto(change.photo?.then != null && photo != null, hasMore) {
                phone.update(current, change.changes + if (it || change.photo?.then == null) photoChanges else emptyList(), change.starred)
            }
            return Written(written.result, written.hasLostPhoto || isPhotoMissing)
        }

        /** Links the parts of the card at [index] that are on the phone by now. False if that failed. */
        private suspend fun link(index: Int): Boolean {
            val parts = groups[now.cards[index].card.meta?.linkGroup].orEmpty().mapNotNull { rawIds[it] }
            if (parts.size < 2) return true
            val result = attempt { phone.link(parts) }
            (result as? WriteResult.Failed)?.let { onProblem("Linking restored contacts failed", it.cause) }
            return result is WriteResult.Done
        }

        private suspend fun remember(rawId: Long, hash: String) = try {
            phone.photoWritten(rawId, hash)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onProblem("Reading a restored photo failed", e)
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
        keep: SafetyCopy?,
        stop: StateFlow<Boolean>,
        onProgress: (Int) -> Unit,
        change: suspend () -> Result<BulkResult>,
    ): Result<BulkResult> {
        if (!turn.tryLock()) return Result.failure(BulkChangeRunningException())
        try {
            val copy = copyUnlessStopped(stop) { makeCopy(reason, keep) } ?: return Result.success(BulkResult(0, emptyList(), end = BulkEnd.Stopped))
            copy.onFailure { return Result.failure(it) }
            onProgress(0)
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
    private class Written(val result: WriteResult, val hasLostPhoto: Boolean = false, val hasLostLink: Boolean = false)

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
            if (result is WriteResult.Done) {
                done++
                inARow = 0
                last = null
                if (written.hasLostPhoto) withoutPhoto += title
                if (written.hasLostLink) withoutLink += title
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

        fun result() = BulkResult(done, failed, withoutPhoto, end, withoutLink)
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
