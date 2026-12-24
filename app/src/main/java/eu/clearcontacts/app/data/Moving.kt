package eu.clearcontacts.app.data

import android.graphics.BitmapFactory
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.CallOptions
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.PictureSize
import eu.clearcontacts.app.core.RawContact
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** A Contact that is to be moved cannot be read right now. */
open class UnreadableContactException(message: String = "The contact cannot be read") : IOException(message)

/** There is a photo, but its file cannot be read. */
class UnreadablePhotoException : UnreadableContactException("The photo cannot be read")

/** The Account of a Contact takes no changes, so the Contact cannot be deleted there. */
class ReadOnlySourceException : IOException("The account takes no changes")

/** The new Contact was not all that the old one is, so the old one stayed. [kind] is the first difference; see [eu.clearcontacts.app.core.differenceFrom]. */
class IncompleteMoveException(val kind: String) : IOException("The new contact is not like the old one: $kind")

/** Android did not tell whether something was written, so the Contact may be there twice, or as an incomplete copy only. */
class UnclearMoveException(cause: Throwable?) : IOException("Nobody knows whether it was written", cause)

/** Why a part of a Contact cannot be read as a whole. */
enum class Gap { PHOTO, OTHER }

/** The [raws] of a Contact; those in [gaps] lack something, so that they must not be moved. */
class Parts(val raws: List<RawContact>, val gaps: Map<Long, Gap> = emptyMap())

/** What moving Contacts needs of the phone, beside what [RestoreAccess] has for Links. All of it can throw. */
interface MoveAccess {
    /**
     * All Raw contacts of the Contact that [rawId] belongs to, with whole photos and what applies to calls, but without those
     * that are about to be deleted. Null if none is left.
     */
    suspend fun parts(rawId: Long): Parts?

    /** The Raw contact [rawId], read like [parts]; null if it is gone or about to be deleted. */
    suspend fun read(rawId: Long): RawContact?

    /** The rows with a default mark, by the ids of all Raw contacts on the phone that have one. */
    suspend fun defaults(): Map<Long, List<DataRow>>

    /** The Raw contact [from] is about to be created again in [target]. Kept until [end], also if the app is killed. */
    suspend fun begin(from: Long, target: AccountRef)

    /** [to] is what was created for [from]. */
    suspend fun onCreated(from: Long, to: Long)

    /** However it ended, there is nothing left to do about [from]. */
    suspend fun end(from: Long)

    /** Whether there still is a Raw contact [rawId], whatever is about to happen to it. */
    suspend fun exists(rawId: Long): Boolean

    suspend fun accounts(): List<AccountInfo>

    /** Null if [photo] is no picture. */
    fun sizeOf(photo: ByteArray): PictureSize?

    /** See [ContactWriter.create]; but never with a photo of lower quality. */
    suspend fun create(account: AccountRef, rows: List<DataRow>, starred: Boolean, calls: CallOptions): WriteResult

    suspend fun deleteIfUnchanged(raw: RawContact): WriteResult

    /** Deletes the Raw contact [rawId], which was only just created. */
    suspend fun remove(rawId: Long): WriteResult

    /** Links the Raw contact [rawId] with each of [others], whose own Links stay as they are. */
    suspend fun link(rawId: Long, others: Set<Long>): WriteResult

    /** The Raw contact [to] stands for [from] from now on, which is deleted. */
    suspend fun onMoved(from: Long, to: Long)

    /** Runs [block], during which nobody can ask for deleting one of [rawIds]. */
    suspend fun <T> protect(rawIds: Set<Long>, block: suspend () -> T): T
}

class Moving(
    private val reader: ContactReader,
    private val writer: ContactWriter,
    private val accounts: Accounts,
    private val settings: Settings,
    private val pendingDelete: PendingDelete,
    private val unfinished: UnfinishedMoves,
    private val history: History,
) : MoveAccess {
    private val mutableNewIds = MutableStateFlow(emptyMap<Long, Long>())

    /** Which Raw contact stands for which one that was moved since the app was started. */
    val newIds: StateFlow<Map<Long, Long>> = mutableNewIds.asStateFlow()

    /** The id that the Raw contact [rawId] has by now, also after several moves. */
    fun latestId(rawId: Long): Long = generateSequence(rawId) { newIds.value[it] }.last()

    override suspend fun parts(rawId: Long): Parts? = when (val read = reader.loadByRaw(rawId)) {
        is ContactRead.Found -> {
            val gaps = mutableMapOf<Long, Gap>()
            val raws = read.contact.raws.filter { it.id !in pendingDelete.hidden.value }.map { raw ->
                try {
                    reader.complete(raw)
                } catch (e: UnreadableContactException) {
                    gaps[raw.id] = if (e is UnreadablePhotoException) Gap.PHOTO else Gap.OTHER
                    raw
                }
            }
            if (raws.isEmpty()) null else Parts(raws, gaps)
        }
        ContactRead.Gone -> null
        ContactRead.Failed -> throw UnreadableContactException()
    }

    override suspend fun read(rawId: Long): RawContact? = when (val read = reader.loadByRaw(rawId)) {
        is ContactRead.Found -> read.contact.raws.firstOrNull { it.id == rawId && it.id !in pendingDelete.hidden.value }
            ?.let { reader.complete(it) }
        ContactRead.Gone -> null
        ContactRead.Failed -> throw UnreadableContactException()
    }

    override suspend fun defaults(): Map<Long, List<DataRow>> = reader.loadDefaults()

    override suspend fun begin(from: Long, target: AccountRef) = unfinished.begin(from, target.type)

    override suspend fun onCreated(from: Long, to: Long) = unfinished.onCreated(from, to)

    override suspend fun end(from: Long) = unfinished.end(from)

    override suspend fun exists(rawId: Long): Boolean = reader.exists(rawId)

    override suspend fun accounts(): List<AccountInfo> = accounts.all()

    override fun sizeOf(photo: ByteArray): PictureSize? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(photo, 0, photo.size, bounds)
        return if (bounds.outWidth > 0 && bounds.outHeight > 0) PictureSize(bounds.outWidth, bounds.outHeight) else null
    }

    override suspend fun create(account: AccountRef, rows: List<DataRow>, starred: Boolean, calls: CallOptions) = writer.create(account, rows, starred, calls, mayLightenPhoto = false)

    override suspend fun deleteIfUnchanged(raw: RawContact) = writer.deleteIfUnchanged(raw)

    override suspend fun remove(rawId: Long) = writer.delete(listOf(rawId))

    override suspend fun link(rawId: Long, others: Set<Long>) = writer.link(listOf(rawId), others.toList())

    override suspend fun onMoved(from: Long, to: Long) {
        mutableNewIds.update { it + (from to to) }
        settings.replaceRawId(from, to)
        history.follow(from, to)
    }

    override suspend fun <T> protect(rawIds: Set<Long>, block: suspend () -> T): T = pendingDelete.protect(rawIds, block)
}
