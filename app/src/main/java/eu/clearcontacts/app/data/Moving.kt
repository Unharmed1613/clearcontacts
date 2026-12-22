package eu.clearcontacts.app.data

import android.graphics.BitmapFactory
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.CallOptions
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.PictureSize
import eu.clearcontacts.app.core.RawContact
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** A Contact that is to be moved cannot be read right now. */
class UnreadableContactException : IOException("The contact cannot be read")

/** The Account of a Contact takes no changes, so the Contact cannot be deleted there. */
class ReadOnlySourceException : IOException("The account takes no changes")

/** The new Contact was not all that the old one is, so the old one stayed. */
class IncompleteMoveException : IOException("The new contact is not like the old one")

/** Android did not tell whether something was written, so the Contact may be there twice, or as an incomplete copy only. */
class UnclearMoveException(cause: Throwable?) : IOException("Nobody knows whether it was written", cause)

/** What moving Contacts needs of the phone, beside what [RestoreAccess] has for Links. All of it can throw. */
interface MoveAccess {
    /**
     * All Raw contacts of the Contact that [rawId] belongs to, with whole photos and what applies to calls, but without those
     * that are about to be deleted. Null if none is left.
     */
    suspend fun parts(rawId: Long): List<RawContact>?

    /** The Raw contact [rawId], read like [parts]; null if it is gone or about to be deleted. */
    suspend fun read(rawId: Long): RawContact?

    /** Whether there still is a Raw contact [rawId], whatever is about to happen to it. */
    suspend fun exists(rawId: Long): Boolean

    suspend fun accounts(): List<AccountInfo>

    /** Null if [photo] is no picture. */
    fun sizeOf(photo: ByteArray): PictureSize?

    /** See [ContactWriter.create]. */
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
) : MoveAccess {
    private val mutableNewIds = ConcurrentHashMap<Long, Long>()

    /** Which Raw contact stands for which one that was moved since the app was started. */
    val newIds: Map<Long, Long> get() = mutableNewIds

    override suspend fun parts(rawId: Long): List<RawContact>? = when (val read = reader.loadByRaw(rawId)) {
        is ContactRead.Found -> read.contact.raws.filter { it.id !in pendingDelete.hidden.value }
            .map { reader.forMerging(it) ?: throw UnreadableContactException() }.ifEmpty { null }
        ContactRead.Gone -> null
        ContactRead.Failed -> throw UnreadableContactException()
    }

    override suspend fun read(rawId: Long): RawContact? = when (val read = reader.loadByRaw(rawId)) {
        is ContactRead.Found -> read.contact.raws.firstOrNull { it.id == rawId && it.id !in pendingDelete.hidden.value }
            ?.let { reader.forMerging(it) ?: throw UnreadableContactException() }
        ContactRead.Gone -> null
        ContactRead.Failed -> throw UnreadableContactException()
    }

    override suspend fun exists(rawId: Long): Boolean = reader.exists(rawId)

    override suspend fun accounts(): List<AccountInfo> = accounts.all()

    override fun sizeOf(photo: ByteArray): PictureSize? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(photo, 0, photo.size, bounds)
        return if (bounds.outWidth > 0 && bounds.outHeight > 0) PictureSize(bounds.outWidth, bounds.outHeight) else null
    }

    override suspend fun create(account: AccountRef, rows: List<DataRow>, starred: Boolean, calls: CallOptions) = writer.create(account, rows, starred, calls)

    override suspend fun deleteIfUnchanged(raw: RawContact) = writer.deleteIfUnchanged(raw)

    override suspend fun remove(rawId: Long) = writer.delete(listOf(rawId))

    override suspend fun link(rawId: Long, others: Set<Long>) = writer.link(listOf(rawId), others.toList())

    override suspend fun onMoved(from: Long, to: Long) {
        mutableNewIds[from] = to
        settings.replaceRawId(from, to)
    }

    override suspend fun <T> protect(rawIds: Set<Long>, block: suspend () -> T): T = pendingDelete.protect(rawIds, block)
}
