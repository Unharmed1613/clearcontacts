package eu.clearcontacts.app.data

import android.content.OperationApplicationException
import android.os.TransactionTooLargeException
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Card
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.titleOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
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

/** What came of a Bulk change. [withoutPhoto] names those of [done] whose photo could not be used. */
data class BulkResult(
    val done: Int,
    val failed: List<Failure>,
    val withoutPhoto: List<String> = emptyList(),
    val end: BulkEnd = BulkEnd.Complete,
)

/** Nothing was changed, because another Bulk change is still running. */
class BulkChangeRunningException : IllegalStateException("Another bulk change is running")

/** So many Contacts in a row fail for the same reason until it is taken for one that concerns all of them. */
private const val SAME_IN_A_ROW = 20

/** Nobody needs more to recognize a Contact, and a file can hold a name of any length. */
private const val MAX_TITLE = 200

/**
 * The Bulk changes, each with a Safety copy first and only one at a time; so there may only be one object of this.
 * [takesNew] tells whether an Account accepts new Contacts right now.
 */
class BulkActions(
    private val makeCopy: suspend (Reason) -> Result<SafetyCopy>,
    private val create: suspend (AccountRef, List<DataRow>) -> WriteResult,
    private val takesNew: suspend (AccountRef) -> Boolean,
    private val onProblem: (String, Exception) -> Unit = ::logProblem,
) {
    constructor(copies: SafetyCopies, writer: ContactWriter, accounts: Accounts) : this(
        makeCopy = { copies.create(it) },
        create = { account, rows -> writer.create(account, rows) },
        takesNew = { account -> accounts.all().any { it.ref == account && it.acceptsNew } },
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
    ): Result<BulkResult> {
        if (!turn.tryLock()) return Result.failure(BulkChangeRunningException())
        try {
            val copy = copyUnlessStopped(stop) ?: return Result.success(BulkResult(0, emptyList(), end = BulkEnd.Stopped))
            copy.onFailure { return Result.failure(it) }
            onProgress(0)
            return Result.success(createAll(cards, target, stop, onProgress))
        } finally {
            turn.unlock()
        }
    }

    /** Null if [stop] came first. */
    private suspend fun copyUnlessStopped(stop: StateFlow<Boolean>): Result<SafetyCopy>? = coroutineScope {
        val copy = async { makeCopy(Reason.IMPORT) }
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

    private suspend fun createAll(cards: Flow<Card>, target: AccountRef, stop: StateFlow<Boolean>, onProgress: (Int) -> Unit): BulkResult {
        var done = 0
        val failed = mutableListOf<Failure>()
        val withoutPhoto = mutableListOf<String>()
        var end: BulkEnd = BulkEnd.Complete
        /** How many failed one after the other for the reason of [last], apart from those that only concern themselves. */
        var inARow = 0
        var last: WriteResult? = null

        /** Whether to go on. */
        suspend fun add(card: Card): Boolean {
            if (stop.value) {
                end = BulkEnd.Stopped
                return false
            }
            val title = titleOf(card.rows).orEmpty().take(MAX_TITLE)
            val (result, hasLostPhoto) = createOne(card, target)
            if (result is WriteResult.Done) {
                done++
                inARow = 0
                last = null
                if (hasLostPhoto) withoutPhoto += title
            } else {
                if (concernsAll(result, target)) {
                    end = BulkEnd.Refused(result)
                    return false
                }
                // Until something has worked, a refusal may well be meant for all.
                if (!result.concernsOne() || result == WriteResult.Rejected && done == 0) {
                    inARow = if (last?.isLike(result) == true) inARow + 1 else 1
                    last = result
                }
                failed += Failure(title, result)
                (result as? WriteResult.Failed)?.let { onProblem("Creating a contact failed", it.cause) }
                if (inARow == SAME_IN_A_ROW) end = BulkEnd.Refused(result)
            }
            onProgress(done + failed.size)
            return end == BulkEnd.Complete
        }

        // Only what comes from the file: a problem with writing is none of reading.
        cards.catch {
            if (it !is Exception) throw it
            onProblem("Reading the file to import failed", it)
            end = BulkEnd.Unreadable
        }.transformWhile<Card, Unit> { add(it) }.collect {}
        return BulkResult(done, failed, withoutPhoto, end)
    }

    /** Creates a Contact from [card], if necessary without its photo; also tells whether one was lost. */
    private suspend fun createOne(card: Card, target: AccountRef): Pair<WriteResult, Boolean> {
        val withoutPhoto = card.rows.filter { it.mimeType != MimeTypes.PHOTO }
        val hasPhoto = withoutPhoto.size < card.rows.size
        val result = tryToCreate(target, card.rows)
        if (!hasPhoto || withoutPhoto.isEmpty() || !result.canBeDueToPhoto()) return result to (card.photoDropped && !hasPhoto)
        return tryToCreate(target, withoutPhoto) to true
    }

    private suspend fun tryToCreate(target: AccountRef, rows: List<DataRow>): WriteResult = try {
        create(target, rows)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        WriteResult.Failed(e)
    }

    /** Only for what surely left nothing behind, so that a second attempt cannot create the Contact twice. */
    private fun WriteResult.canBeDueToPhoto() = this is WriteResult.Failed &&
        (cause is IllegalArgumentException || cause is OperationApplicationException || cause is TransactionTooLargeException)

    private suspend fun concernsAll(result: WriteResult, target: AccountRef): Boolean = when (result) {
        WriteResult.DeviceLocked -> true
        // Android gives the same answer for a single Contact that it does not like.
        WriteResult.Rejected -> !stillTakesNew(target)
        is WriteResult.Failed -> result.cause is SecurityException
        else -> false
    }

    /** True as well if that cannot be found out: then only the Contacts that fail are left out. */
    private suspend fun stillTakesNew(target: AccountRef): Boolean = try {
        takesNew(target)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onProblem("Reading the accounts failed", e)
        true
    }

    /** Whether the others can succeed all the same; see also [concernsAll], which comes first. */
    private fun WriteResult.concernsOne() = this == WriteResult.Rejected || this is WriteResult.Failed && cause is TransactionTooLargeException

    private fun WriteResult.isLike(other: WriteResult) =
        if (this is WriteResult.Failed && other is WriteResult.Failed) cause.javaClass == other.cause.javaClass else this == other
}
