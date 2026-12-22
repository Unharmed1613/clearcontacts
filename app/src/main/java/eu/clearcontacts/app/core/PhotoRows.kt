package eu.clearcontacts.app.core

import java.security.MessageDigest
import java.util.Locale

/** All photo rows, the one Android shows first. Some sync apps keep one without a picture. */
val RawContact.photos: List<DataRow> get() = rows.filter { it.mimeType == MimeTypes.PHOTO }.sortedByDescending { it.isPrimary }

/** The photo of this Raw contact; its blob is only a thumbnail if column 14 names a file with the whole one. */
val RawContact.shownPhoto: DataRow? get() = photos.firstOrNull { it.hasPicture }

private val DataRow.hasPicture get() = blob != null || values[14] != null

/** Whether both show the same picture, or none; ids do not count, as some sync apps write all rows anew. */
fun RawContact.hasSamePhoto(other: RawContact): Boolean {
    fun picture(raw: RawContact) = raw.shownPhoto?.let { it.blob?.toList() ?: it.values }
    return picture(this) == picture(other)
}

/**
 * This Raw contact with [full] in place of the thumbnail and without photo rows that hold no picture, so
 * that [inverse] brings back the whole photo, or none. Null if there is a photo but [full] is missing.
 */
fun RawContact.withFullPhoto(full: ByteArray?): RawContact? {
    val shown = shownPhoto
    if (shown != null && full == null) return null
    return copy(
        rows = rows.filter { it.mimeType != MimeTypes.PHOTO || it.hasPicture }.map { if (it.id == shown?.id) it.copy(blob = full) else it },
    )
}

/**
 * The largest photo a Safety copy takes. As Base64 and with the costs of its lines it needs about 11 of the 12 MB
 * that the reader allows for a card; the rest is for the other rows.
 */
private const val MAX_PHOTO = 5_800_000

/**
 * This Raw contact as a Safety copy holds it: with [full] in place of the thumbnail of the photo that is shown, or
 * still with the thumbnail if [full] is no picture or too large to be read again. Other blobs like that are left out.
 */
fun RawContact.withBestPhoto(full: ByteArray?): RawContact {
    fun usable(blob: ByteArray?) = blob?.takeIf { it.size <= MAX_PHOTO && imageType(it) != null }
    val shown = shownPhoto
    return copy(
        rows = rows.map { row ->
            if (row.mimeType != MimeTypes.PHOTO) row else row.copy(blob = usable(full.takeIf { row.id == shown?.id }) ?: usable(row.blob))
        },
    )
}

/** Tells whether two photos are the same without having both in memory. */
fun ByteArray.photoHash(): String = MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(Locale.ROOT, it) }

/** The change that makes [jpeg] the photo. */
fun RawContact.photoWrite(jpeg: ByteArray): RowChange =
    photos.firstOrNull()?.let { RowChange.Update(it.copy(blob = jpeg)) } ?: RowChange.Insert(DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = jpeg))
