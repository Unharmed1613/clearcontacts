package eu.clearcontacts.app.data

import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.OperationApplicationException
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.TransactionTooLargeException
import android.provider.ContactsContract
import android.provider.ContactsContract.AggregationExceptions
import android.provider.ContactsContract.CommonDataKinds.Photo
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.DisplayPhoto
import android.provider.ContactsContract.RawContacts
import android.provider.ContactsContract.RawContactsEntity
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.CallOptions
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.PreferredSim
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.mergedCalls
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** How a write ended. Only [Done] changed anything. */
sealed interface WriteResult {
    /**
     * [rawId] is the Raw contact written to, the first one if there were several. With [hasLighterPhoto], its photo was too
     * large for one transaction and was compressed further.
     */
    data class Done(val rawId: Long, val hasLighterPhoto: Boolean = false) : WriteResult

    /** The Contact was changed or deleted elsewhere since it was read. */
    data object Conflict : WriteResult

    /** Android takes no new Contacts on the device or SIM card while its default Account is another one. */
    data object DeviceLocked : WriteResult

    /** The Account takes no new Contacts, would not send them on, or does not exist on this phone. */
    data object Rejected : WriteResult
    data class Failed(val cause: Exception) : WriteResult
}

/** The contacts provider refuses a batch from 500 operations on unless it may be split, which would leave it half done. */
private const val MAX_OPERATIONS = 499

/** For a photo that would not fit otherwise, as a JPEG quality. */
private const val LOW_QUALITY = 60

/** For a photo with far more pixels than Android keeps. */
private const val HIGH_QUALITY = 90

/**
 * Has [given] written by [write], and if that is too much for one transaction, once more as [lighter] makes it, but only if
 * that [isAllowed]. The result tells whether that was done.
 */
internal fun <T> writeLighterIfNeeded(given: T, isAllowed: Boolean, lighter: (T) -> T, write: (T) -> WriteResult): WriteResult = try {
    write(given)
} catch (e: TransactionTooLargeException) {
    if (!isAllowed) throw e
    write(lighter(given).also { if (it == given) throw e }).let { if (it is WriteResult.Done) it.copy(hasLighterPhoto = true) else it }
}

/** The only place that changes Android's contacts. Each call is written completely or not at all. */
class ContactWriter(private val resolver: ContentResolver, private val accounts: Accounts) {

    /**
     * Creates a Raw contact in [account]. A photo row needs its blob, which becomes the display photo;
     * of several photos only the primary or else the first is kept, as a Raw contact shows just one.
     * If all of it is too much for one transaction, the photo is compressed more, once, unless [mayLightenPhoto] forbids that.
     */
    suspend fun create(account: AccountRef, rows: List<DataRow>, starred: Boolean = false, calls: CallOptions = CallOptions(), mayLightenPhoto: Boolean = true): WriteResult = write {
        // Android would accept an unknown Account and drop its Contacts the next time it checks the Accounts.
        val kind = accounts.kindOf(account) ?: return@write WriteResult.Rejected
        if (kind == AccountKind.SYNCED && !accounts.keeps(account)) return@write WriteResult.Rejected
        val (photos, others) = rows.partition { it.mimeType == MimeTypes.PHOTO }
        val photo = (photos.firstOrNull { it.isPrimary } ?: photos.firstOrNull())?.let(::withFittingPhoto)
        val kept = others + listOfNotNull(photo)
        writeLighterIfNeeded(kept, mayLightenPhoto, lighter = { it.map(::withLighterPhoto) }) { insert(account, kind, it, starred, calls) }
    }

    private fun insert(account: AccountRef, kind: AccountKind, rows: List<DataRow>, starred: Boolean, calls: CallOptions): WriteResult {
        val operations = mutableListOf(
            ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
                // Always explicit, even if null: otherwise Android picks the Account.
                .withValue(RawContacts.ACCOUNT_NAME, account.name)
                .withValue(RawContacts.ACCOUNT_TYPE, account.type)
                .withValue(RawContacts.DATA_SET, account.dataSet)
                .withValue(RawContacts.STARRED, if (starred) 1 else 0)
                .apply {
                    if (calls.ringtone != null) withValue(RawContacts.CUSTOM_RINGTONE, calls.ringtone)
                    if (calls.toVoicemail) withValue(RawContacts.SEND_TO_VOICEMAIL, 1)
                }
                .build(),
        )
        rows.forEach { addInsert(operations, it) { withValueBackReference(Data.RAW_CONTACT_ID, 0) } }
        return try {
            WriteResult.Done(ContentUris.parseId(checkNotNull(apply(operations).first().uri)))
        } catch (e: IllegalArgumentException) {
            when {
                kind == AccountKind.SYNCED -> WriteResult.Rejected
                accounts.deviceLocked() -> WriteResult.DeviceLocked
                else -> WriteResult.Failed(e)
            }
        }
    }

    /**
     * Applies [changes] to [raw], if it still is as it was read. Of an updated row only the columns that
     * differ from [raw] are written: Android then composes the full name or address from its changed
     * parts. If the first column differs, the row is written as given. A missing blob means
     * "not read" and never clears one. If all of it is too much for one transaction, photos are
     * compressed more, once; if that does not help either, nothing is written. [starred] marks this
     * Raw contact alone, unlike [setStarred]; null leaves that as it is.
     */
    suspend fun update(raw: RawContact, changes: List<RowChange>, starred: Boolean? = null): WriteResult = write {
        val options = ContentValues().apply { if (starred != null) put(RawContacts.STARRED, if (starred) 1 else 0) }
        writeLighterIfNeeded(changes, isAllowed = true, lighter = { it.map(::withLighterPhoto) }) { applyChanges(raw, it, options) }
    }

    /**
     * Applies [changes] to [keep] and deletes [remove], a Raw contact of the same Account, if both still are as they were
     * read. [keep] also becomes a Favorite if [remove] is one, and takes over its ringtone if it has none; see
     * [mergedCalls]. Nothing is written if all of it is too much for one transaction: nobody would know that a photo got worse.
     * For the rest see [update].
     */
    suspend fun merge(keep: RawContact, changes: List<RowChange>, remove: RawContact): WriteResult = write {
        require(keep.id != remove.id && keep.account == remove.account) { "Only two contacts of one account can be merged" }
        val calls = mergedCalls(keep, remove)
        val options = ContentValues().apply {
            if (remove.starred && !keep.starred) put(RawContacts.STARRED, 1)
            if (calls.ringtone != keep.calls.ringtone) put(RawContacts.CUSTOM_RINGTONE, calls.ringtone)
        }
        applyChanges(keep, changes, options, remove)
    }

    /** [options] are columns of [raw] itself. [remove] is deleted along with that, if there is one. */
    private fun applyChanges(raw: RawContact, changes: List<RowChange>, options: ContentValues, remove: RawContact? = null): WriteResult {
        val assertions = listOfNotNull(raw, remove).map(::assertUnchanged)
        val operations = assertions.toMutableList()
        if (options.size() > 0) operations += ContentProviderOperation.newUpdate(rawUri(raw.id)).withValues(options).build()
        changes.forEach { addChange(operations, raw, it) }
        if (remove != null) operations += ContentProviderOperation.newDelete(rawUri(remove.id)).build()
        if (operations.size == assertions.size) return WriteResult.Done(raw.id)
        return try {
            apply(operations)
            WriteResult.Done(raw.id)
        } catch (e: OperationApplicationException) {
            // Either an assertion or one of the rows failed; only the first is a conflict.
            if (areUnchanged(assertions)) WriteResult.Failed(e) else WriteResult.Conflict
        }
    }

    /** Deletes the Raw contacts [rawIds] together, at most 499 per call. Those already gone do not matter. */
    suspend fun delete(rawIds: List<Long>): WriteResult = write {
        require(rawIds.isNotEmpty()) { "Nothing to delete" }
        apply(rawIds.distinct().map { ContentProviderOperation.newDelete(rawUri(it)).build() })
        WriteResult.Done(rawIds.first())
    }

    /** Deletes [raw] if it still is as it was read. */
    suspend fun deleteIfUnchanged(raw: RawContact): WriteResult = deleteIfUnchanged(listOf(raw))

    /** Deletes [raws] together, at most 249, if each of them still is as it was read. */
    suspend fun deleteIfUnchanged(raws: List<RawContact>): WriteResult = write {
        require(raws.isNotEmpty()) { "Nothing to delete" }
        applyIfExisting(raws.map(::assertUnchanged) + raws.map { ContentProviderOperation.newDelete(rawUri(it.id)).build() }, raws.first().id)
    }

    /** Makes the Contact that the Raw contact [rawId] belongs to right now a Favorite or not, with all its Raw contacts. */
    suspend fun setStarred(rawId: Long, starred: Boolean): WriteResult = write {
        val contactId = contactId(rawId) ?: return@write WriteResult.Conflict
        val values = ContentValues().apply { put(Contacts.STARRED, if (starred) 1 else 0) }
        val count = resolver.update(ContentUris.withAppendedId(Contacts.CONTENT_URI, contactId), values, null, null)
        if (count == 0) WriteResult.Conflict else WriteResult.Done(rawId)
    }

    /** Links the Raw contacts [rawIds] to one Contact, or separates each from the others for good. */
    suspend fun setLinked(rawIds: List<Long>, linked: Boolean): WriteResult = write {
        val ids = rawIds.distinct()
        require(ids.size > 1) { "A Link needs two Raw contacts" }
        // Not TYPE_AUTOMATIC for separating: Android would link equal names again.
        val type = if (linked) AggregationExceptions.TYPE_KEEP_TOGETHER else AggregationExceptions.TYPE_KEEP_SEPARATE
        val pairs = ids.flatMapIndexed { index, first -> ids.drop(index + 1).map { second -> mark(type, first, second) } }
        applyIfExisting(ids.map(::assertExists) + pairs, ids.first())
    }

    /** Links each of the Raw contacts [rawIds] to each of [others]. What Android has linked by itself among [rawIds] or [others] stays as loose as it is. */
    suspend fun link(rawIds: List<Long>, others: List<Long>): WriteResult = markAcross(AggregationExceptions.TYPE_KEEP_TOGETHER, rawIds, others)

    /** Separates each of the Raw contacts [rawIds] from each of [others] for good. The Links among [rawIds] and among [others] stay. */
    suspend fun separate(rawIds: List<Long>, others: List<Long>): WriteResult = markAcross(AggregationExceptions.TYPE_KEEP_SEPARATE, rawIds, others)

    private suspend fun markAcross(type: Int, rawIds: List<Long>, others: List<Long>): WriteResult = write {
        require(rawIds.isNotEmpty() && others.isNotEmpty() && rawIds.none { it in others }) { "Two contacts are needed" }
        val pairs = rawIds.flatMap { first -> others.map { second -> mark(type, first, second) } }
        applyIfExisting((rawIds + others).map(::assertExists) + pairs, rawIds.first())
    }

    private fun mark(type: Int, first: Long, second: Long): ContentProviderOperation =
        ContentProviderOperation.newUpdate(AggregationExceptions.CONTENT_URI)
            .withValue(AggregationExceptions.TYPE, type)
            .withValue(AggregationExceptions.RAW_CONTACT_ID1, first)
            .withValue(AggregationExceptions.RAW_CONTACT_ID2, second)
            .build()

    private suspend fun write(block: suspend () -> WriteResult): WriteResult = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            WriteResult.Failed(e)
        }
    }

    /** Runs [operations] in one transaction. */
    private fun apply(operations: List<ContentProviderOperation>): Array<ContentProviderResult> {
        if (operations.size > MAX_OPERATIONS) throw TransactionTooLargeException("${operations.size} operations")
        return resolver.applyBatch(ContactsContract.AUTHORITY, ArrayList(operations))
    }

    /** [apply] for operations of which only an [assertExists] or [assertUnchanged] can fail. */
    private fun applyIfExisting(operations: List<ContentProviderOperation>, rawId: Long): WriteResult = try {
        apply(operations)
        WriteResult.Done(rawId)
    } catch (_: OperationApplicationException) {
        WriteResult.Conflict
    }

    private fun assertExists(rawId: Long): ContentProviderOperation =
        ContentProviderOperation.newAssertQuery(rawUri(rawId)).withValue(RawContacts.DELETED, 0).withExpectedCount(1).build()

    /** Fails if [raw] was changed or deleted since it was read. */
    private fun assertUnchanged(raw: RawContact): ContentProviderOperation = ContentProviderOperation.newAssertQuery(rawUri(raw.id))
        .withValue(RawContacts.VERSION, raw.version)
        .withValue(RawContacts.DELETED, 0)
        .withExpectedCount(1)
        .build()

    private fun areUnchanged(assertions: List<ContentProviderOperation>): Boolean = try {
        apply(assertions)
        true
    } catch (_: OperationApplicationException) {
        false
    }

    private fun addChange(operations: MutableList<ContentProviderOperation>, raw: RawContact, change: RowChange) {
        when (change) {
            is RowChange.Insert -> addInsert(operations, change.row) { withValue(Data.RAW_CONTACT_ID, raw.id) }
            is RowChange.Update -> {
                val values = updateValues(raw.row(change.row.id), change.row)
                if (values.size() > 0) operations += ofRow(ContentProviderOperation.newUpdate(Data.CONTENT_URI), raw, change.row.id).withValues(values).build()
                // A photo it cannot decode leaves the row as it is, which then does not count as updated and fails above.
                val photo = if (change.row.mimeType == MimeTypes.PHOTO) values.getAsByteArray(Data.DATA15) else null
                if (photo != null) operations += assertStored(photo, arrayOf(change.row.id.toString()))
            }
            is RowChange.Delete ->
                operations += ofRow(ContentProviderOperation.newDelete(Data.CONTENT_URI), raw, raw.row(change.rowId).id).build()
        }
    }

    /** Adds a new row; [ofRaw] tells which Raw contact it belongs to. */
    private fun addInsert(
        operations: MutableList<ContentProviderOperation>,
        row: DataRow,
        ofRaw: ContentProviderOperation.Builder.() -> ContentProviderOperation.Builder,
    ) {
        val photo = if (row.mimeType == MimeTypes.PHOTO) picture(row) else null
        operations += ContentProviderOperation.newInsert(Data.CONTENT_URI).ofRaw().withValues(insertValues(row)).build()
        // The provider skips a photo it cannot decode without an error.
        if (photo != null) operations += assertStored(photo, arrayOf("")) { withSelectionBackReference(0, operations.lastIndex) }
    }

    /** Fails if the row with the id [rowId] does not hold [photo], or only its thumbnail because the file could not be written. */
    private fun assertStored(
        photo: ByteArray,
        rowId: Array<String>,
        refer: ContentProviderOperation.Builder.() -> Unit = {},
    ): ContentProviderOperation {
        val whole = if (longerSide(photo) > thumbnailSize()) " AND ${Photo.PHOTO_FILE_ID} IS NOT NULL" else ""
        // Not Data: it leaves out the rows of a new Raw contact until Android has given that a Contact, after the transaction.
        return ContentProviderOperation.newAssertQuery(RawContactsEntity.CONTENT_URI)
            .withSelection("${RawContactsEntity.DATA_ID}=? AND ${Data.DATA15} IS NOT NULL$whole", rowId)
            .apply(refer)
            .withExpectedCount(1)
            .build()
    }

    private fun withLighterPhoto(change: RowChange): RowChange = when (change) {
        is RowChange.Insert -> change.copy(row = withLighterPhoto(change.row))
        is RowChange.Update -> change.copy(row = withLighterPhoto(change.row))
        is RowChange.Delete -> change
    }

    private fun withLighterPhoto(row: DataRow): DataRow {
        if (row.mimeType != MimeTypes.PHOTO || row.blob == null) return row
        val picture = BitmapFactory.decodeByteArray(row.blob, 0, row.blob.size) ?: return row
        val lighter = ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, LOW_QUALITY, it) }.toByteArray()
        return if (lighter.isNotEmpty() && lighter.size < row.blob.size) row.copy(blob = lighter) else row
    }

    /**
     * Android decodes a photo whole before it scales it down, so one with a huge number of pixels, which may come from any
     * file, could be too much for its memory. Such a photo becomes a smaller one here, still at least as large as Android keeps it.
     */
    private fun withFittingPhoto(row: DataRow): DataRow {
        val blob = picture(row)
        val scale = Integer.highestOneBit(longerSide(blob) / photoSize(DisplayPhoto.DISPLAY_MAX_DIM))
        if (scale < 2) return row
        val options = BitmapFactory.Options().apply { inSampleSize = scale }
        val picture = requireNotNull(BitmapFactory.decodeByteArray(blob, 0, blob.size, options)) { "Not a picture" }
        return row.copy(blob = ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, HIGH_QUALITY, it) }.toByteArray())
    }

    private fun RawContact.row(rowId: Long): DataRow =
        requireNotNull(rows.firstOrNull { it.id == rowId }) { "Row does not belong to this Raw contact" }

    /** Narrows [builder] to exactly the row [rowId] of [raw]. */
    private fun ofRow(builder: ContentProviderOperation.Builder, raw: RawContact, rowId: Long): ContentProviderOperation.Builder =
        builder.withSelection("${Data._ID}=? AND ${Data.RAW_CONTACT_ID}=?", arrayOf(rowId.toString(), raw.id.toString())).withExpectedCount(1)

    private fun insertValues(row: DataRow) = ContentValues().apply {
        put(Data.MIMETYPE, row.mimeType)
        if (row.isPrimary) put(Data.IS_PRIMARY, 1)
        if (row.isSuperPrimary) put(Data.IS_SUPER_PRIMARY, 1)
        // The other columns of a photo point to a file of the provider.
        if (row.mimeType != MimeTypes.PHOTO) row.values.forEach { (number, value) -> put(column(number), value) }
        row.blob?.let { put(Data.DATA15, it) }
        if (row.preferredSim != null) putSim(row.preferredSim)
    }

    /** Android 8 knows none, so there is none to be written either. */
    private fun ContentValues.putSim(sim: PreferredSim?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        put(Data.PREFERRED_PHONE_ACCOUNT_COMPONENT_NAME, sim?.component)
        put(Data.PREFERRED_PHONE_ACCOUNT_ID, sim?.id)
    }

    /** What has to be written to turn [before] into [after]; empty if nothing. */
    private fun updateValues(before: DataRow, after: DataRow) = ContentValues().apply {
        require(before.mimeType == after.mimeType) { "A row keeps its kind" }
        if (after.mimeType != MimeTypes.PHOTO) {
            val changed = (before.values.keys + after.values.keys).filterTo(mutableSetOf()) { before.values[it] != after.values[it] }
            // Column 1 alone would make Android split a name anew, or put a whole address into its street.
            val written = if (1 in changed) before.values.keys + after.values.keys else changed
            // Column 4 of a phone number is its international form; Android derives it unless it is given.
            val stale = if (after.mimeType == MimeTypes.PHONE && 4 !in changed) setOf(4) else emptySet()
            (written - stale).forEach { put(column(it), after.values[it]) }
        }
        if (before.isPrimary != after.isPrimary) put(Data.IS_PRIMARY, if (after.isPrimary) 1 else 0)
        if (before.isSuperPrimary != after.isSuperPrimary) put(Data.IS_SUPER_PRIMARY, if (after.isSuperPrimary) 1 else 0)
        if (before.preferredSim != after.preferredSim) putSim(after.preferredSim)
        if (after.blob != null && !after.blob.contentEquals(before.blob)) {
            if (after.mimeType == MimeTypes.PHOTO) requirePicture(after.blob)
            put(Data.DATA15, after.blob)
        }
    }

    private fun column(number: Int): String {
        require(number in 1..14) { "No such column: $number" }
        return "data$number"
    }

    private fun picture(photo: DataRow): ByteArray = requireNotNull(photo.blob) { "Photo without its data" }.also(::requirePicture)

    private fun requirePicture(data: ByteArray) = require(longerSide(data) > 0) { "Not a picture" }

    /** In pixels; not positive if [data] is no picture. */
    private fun longerSide(data: ByteArray): Int {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        return maxOf(bounds.outWidth, bounds.outHeight)
    }

    /** Up to this size Android keeps a photo only as the thumbnail in its row, without a file. */
    private fun thumbnailSize(): Int = photoSize(DisplayPhoto.THUMBNAIL_MAX_DIM)

    private fun photoSize(column: String): Int = checkNotNull(
        resolver.query(DisplayPhoto.CONTENT_MAX_DIMENSIONS_URI, arrayOf(column), null, null, null),
    ).use {
        check(it.moveToFirst())
        it.getInt(0)
    }

    private fun contactId(rawId: Long): Long? = checkNotNull(
        resolver.query(
            RawContacts.CONTENT_URI,
            arrayOf(RawContacts.CONTACT_ID),
            "${RawContacts._ID}=? AND ${RawContacts.DELETED}=0",
            arrayOf(rawId.toString()),
            null,
        ),
    ).use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }

    private fun rawUri(rawId: Long): Uri = ContentUris.withAppendedId(RawContacts.CONTENT_URI, rawId)
}
