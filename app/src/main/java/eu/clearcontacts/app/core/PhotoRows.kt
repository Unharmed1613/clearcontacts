package eu.clearcontacts.app.core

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

/** What storing [jpeg] as the photo does to the rows, for [isResultOf]. */
fun RawContact.photoWrite(jpeg: ByteArray): RowChange =
    photos.firstOrNull()?.let { RowChange.Update(it.copy(blob = jpeg)) } ?: RowChange.Insert(DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = jpeg))
