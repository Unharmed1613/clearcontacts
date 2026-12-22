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
import android.os.TransactionTooLargeException
import android.provider.ContactsContract
import android.provider.ContactsContract.AggregationExceptions
import android.provider.ContactsContract.CommonDataKinds.Photo
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.DisplayPhoto
import android.provider.ContactsContract.RawContacts
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** How a write ended. Only [Done] changed anything, apart from the two exceptions named at [ContactWriter]. */
sealed interface WriteResult {
    /** [rawId] is the Raw contact written to, the first one if there were several. */
    data class Done(val rawId: Long) : WriteResult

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

/** The provider stores photos in the background; this is how long it may take. */
private const val PHOTO_TIMEOUT_MS = 10_000L
private const val PHOTO_POLL_MS = 50L

/** For a photo that would not fit otherwise, as a JPEG quality. */
private const val LOW_QUALITY = 60

/**
 * The only place that changes Android's contacts. Each call is written completely or not at all, with
 * two exceptions, both reported as [WriteResult.Failed]: if a new contact's photo cannot be stored and
 * removing the contact fails too, it stays without the photo. And a photo that Android did not store
 * in time may still arrive later.
 */
class ContactWriter(private val resolver: ContentResolver, private val accounts: Accounts) {

    /**
     * Creates a Raw contact in [account]. A photo row needs its blob, which becomes the display photo;
     * of several photos only the primary or else the first is kept, as a Raw contact shows just one.
     */
    suspend fun create(account: AccountRef, rows: List<DataRow>, starred: Boolean = false): WriteResult = write {
        // Android would accept an unknown Account and drop its Contacts the next time it checks the Accounts.
        val kind = accounts.kindOf(account) ?: return@write WriteResult.Rejected
        if (kind == AccountKind.SYNCED && !accounts.sendsBack(account)) return@write WriteResult.Rejected
        val (photos, others) = rows.partition { it.mimeType == MimeTypes.PHOTO }
        val photo = (photos.firstOrNull { it.isPrimary } ?: photos.firstOrNull())?.let(::picture)
        val operations = buildList {
            add(
                ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
                    // Always explicit, even if null: otherwise Android picks the Account.
                    .withValue(RawContacts.ACCOUNT_NAME, account.name)
                    .withValue(RawContacts.ACCOUNT_TYPE, account.type)
                    .withValue(RawContacts.DATA_SET, account.dataSet)
                    .withValue(RawContacts.STARRED, if (starred) 1 else 0)
                    .build(),
            )
            others.forEach {
                add(ContentProviderOperation.newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID, 0).withValues(insertValues(it)).build())
            }
        }
        val rawId = try {
            ContentUris.parseId(checkNotNull(apply(operations).first().uri))
        } catch (e: IllegalArgumentException) {
            return@write when {
                kind == AccountKind.SYNCED -> WriteResult.Rejected
                accounts.deviceLocked() -> WriteResult.DeviceLocked
                else -> WriteResult.Failed(e)
            }
        }
        // From here on the contact exists, so a cancelled caller must not leave it without its photo.
        if (photo != null) withContext(NonCancellable) { storePhotoOrRemove(rawId, photo) }
        WriteResult.Done(rawId)
    }

    /**
     * Applies [changes] to [raw], if it still is as it was read. Of an updated row only the columns that
     * differ from [raw] are written: Android then composes the full name or address from its changed
     * parts. If the first column differs, the row is written as given. A missing blob means
     * "not read" and never clears one. If all of it is too much for one transaction, photos are
     * compressed more, once; if that does not help either, nothing is written.
     */
    suspend fun update(raw: RawContact, changes: List<RowChange>): WriteResult = write {
        try {
            applyChanges(raw, changes)
        } catch (e: TransactionTooLargeException) {
            applyChanges(raw, changes.map(::withLighterPhoto).also { if (it == changes) throw e })
        }
    }

    private fun applyChanges(raw: RawContact, changes: List<RowChange>): WriteResult {
        val assertion = assertUnchanged(raw)
        val operations = mutableListOf(assertion)
        changes.forEach { addChange(operations, raw, it) }
        if (operations.size == 1) return WriteResult.Done(raw.id)
        return try {
            apply(operations)
            WriteResult.Done(raw.id)
        } catch (e: OperationApplicationException) {
            // Either the assertion or one of the rows failed; only the first is a conflict.
            if (isUnchanged(assertion)) WriteResult.Failed(e) else WriteResult.Conflict
        }
    }

    /** Deletes the Raw contacts [rawIds] together, at most 499 per call. Those already gone do not matter. */
    suspend fun delete(rawIds: List<Long>): WriteResult = write {
        require(rawIds.isNotEmpty()) { "Nothing to delete" }
        apply(rawIds.distinct().map { ContentProviderOperation.newDelete(rawUri(it)).build() })
        WriteResult.Done(rawIds.first())
    }

    /** Makes the Contact a Favorite or not, with all its Raw contacts. */
    suspend fun setStarred(contactId: Long, starred: Boolean): WriteResult = write {
        val rawId = firstRawId(contactId) ?: return@write WriteResult.Conflict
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
        val operations = ids.mapTo(mutableListOf(), ::assertExists)
        ids.forEachIndexed { index, first ->
            ids.drop(index + 1).forEach { second ->
                operations += ContentProviderOperation.newUpdate(AggregationExceptions.CONTENT_URI)
                    .withValue(AggregationExceptions.TYPE, type)
                    .withValue(AggregationExceptions.RAW_CONTACT_ID1, first)
                    .withValue(AggregationExceptions.RAW_CONTACT_ID2, second)
                    .build()
            }
        }
        applyIfExisting(operations, ids.first())
    }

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
        // Not an IllegalArgumentException: that is how Android refuses an Account.
        check(operations.size <= MAX_OPERATIONS) { "Too many operations for one transaction: ${operations.size}" }
        return resolver.applyBatch(ContactsContract.AUTHORITY, ArrayList(operations))
    }

    /** [apply] for operations of which only the [assertExists] can fail. */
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

    private fun isUnchanged(assertion: ContentProviderOperation): Boolean = try {
        apply(listOf(assertion))
        true
    } catch (_: OperationApplicationException) {
        false
    }

    private fun addChange(operations: MutableList<ContentProviderOperation>, raw: RawContact, change: RowChange) {
        when (change) {
            is RowChange.Insert -> {
                val photo = if (change.row.mimeType == MimeTypes.PHOTO) picture(change.row) else null
                operations += ContentProviderOperation.newInsert(Data.CONTENT_URI)
                    .withValue(Data.RAW_CONTACT_ID, raw.id)
                    .withValues(insertValues(change.row))
                    .build()
                // The provider skips a photo it cannot decode without an error.
                if (photo != null) operations += assertStored(photo, arrayOf("")) { withSelectionBackReference(0, operations.lastIndex) }
            }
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

    /** Fails if the row with the id [rowId] does not hold [photo], or only its thumbnail because the file could not be written. */
    private fun assertStored(
        photo: ByteArray,
        rowId: Array<String>,
        refer: ContentProviderOperation.Builder.() -> Unit = {},
    ): ContentProviderOperation {
        val whole = if (longerSide(photo) > thumbnailSize()) " AND ${Photo.PHOTO_FILE_ID} IS NOT NULL" else ""
        return ContentProviderOperation.newAssertQuery(Data.CONTENT_URI)
            .withSelection("${Data._ID}=? AND ${Data.DATA15} IS NOT NULL$whole", rowId)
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
    private fun thumbnailSize(): Int = checkNotNull(
        resolver.query(DisplayPhoto.CONTENT_MAX_DIMENSIONS_URI, arrayOf(DisplayPhoto.THUMBNAIL_MAX_DIM), null, null, null),
    ).use {
        check(it.moveToFirst())
        it.getInt(0)
    }

    private suspend fun storePhotoOrRemove(rawId: Long, jpeg: ByteArray) {
        try {
            storePhoto(rawId, jpeg)
        } catch (e: Exception) {
            try {
                apply(listOf(ContentProviderOperation.newDelete(rawUri(rawId)).build()))
            } catch (removal: Exception) {
                e.addSuppressed(removal)
            }
            throw e
        }
    }

    /** Hands [jpeg] to the provider as the first photo of a new contact and waits until it is stored; throws if that does not happen. */
    private suspend fun storePhoto(rawId: Long, jpeg: ByteArray) {
        val uri = Uri.withAppendedPath(rawUri(rawId), RawContacts.DisplayPhoto.CONTENT_DIRECTORY)
        val file = checkNotNull(resolver.openAssetFileDescriptor(uri, "rw"))
        val problem = try {
            file.createOutputStream().use { it.write(jpeg) }
            null
        } catch (e: IOException) {
            // Also happens if the picture ends before the data does, as in motion photos. So only the result counts.
            e
        }
        withTimeoutOrNull(PHOTO_TIMEOUT_MS) {
            while (!hasPhoto(rawId)) delay(PHOTO_POLL_MS)
        } ?: throw IOException("The photo was not stored", problem)
    }

    private fun hasPhoto(rawId: Long): Boolean = checkNotNull(
        resolver.query(
            Data.CONTENT_URI,
            arrayOf(Data._ID),
            "${Data.RAW_CONTACT_ID}=? AND ${Data.MIMETYPE}=?",
            arrayOf(rawId.toString(), MimeTypes.PHOTO),
            null,
        ),
    ).use { it.count > 0 }

    private fun firstRawId(contactId: Long): Long? = checkNotNull(
        resolver.query(
            RawContacts.CONTENT_URI,
            arrayOf(RawContacts._ID),
            "${RawContacts.CONTACT_ID}=? AND ${RawContacts.DELETED}=0",
            arrayOf(contactId.toString()),
            RawContacts._ID,
        ),
    ).use { if (it.moveToFirst()) it.getLong(0) else null }

    private fun rawUri(rawId: Long): Uri = ContentUris.withAppendedId(RawContacts.CONTENT_URI, rawId)
}
