package eu.clearcontacts.app.core

/** What a Raw contact can have in any Account. All other kinds belong to one Account, such as groups, or to another app. */
private val CARRIED = setOf(
    MimeTypes.NAME, MimeTypes.PHONE, MimeTypes.EMAIL, MimeTypes.ADDRESS, MimeTypes.ORGANIZATION, MimeTypes.WEBSITE, MimeTypes.NOTE,
    MimeTypes.EVENT, MimeTypes.NICKNAME, MimeTypes.RELATION, MimeTypes.MESSENGER, MimeTypes.SIP, MimeTypes.PHOTO,
)

/** In pixels. */
data class PictureSize(val width: Int, val height: Int)

/** The rows that come along when this Raw contact is moved: of photos only the one that is shown. */
val RawContact.rowsToMove: List<DataRow>
    get() {
        val shown = shownPhoto
        return rows.filter { it.mimeType in CARRIED && (it.mimeType != MimeTypes.PHOTO || it.id == shown?.id) }
    }

/**
 * What stays behind when [raw] is moved, as the kind (MIME type) of each row that this concerns: groups, rows of other
 * apps, rows in which another app keeps something that is no text, and whatever a photo has beside the picture shown.
 */
fun notCarried(raw: RawContact): List<String> {
    val shown = raw.shownPhoto
    return raw.rows.filter { row ->
        when {
            row.mimeType !in CARRIED || row.isPartial -> true
            row.mimeType != MimeTypes.PHOTO -> false
            row.id == shown?.id -> row.meaningfulColumns.isNotEmpty()
            else -> row.blob != null || row.values.values.any { it.isNotBlank() }
        }
    }.map { it.mimeType }
}

/** The rows that come along when this is moved, but can be changed by everybody then: see [DataRow.isReadOnly]. */
val RawContact.lostLocks: List<DataRow> get() = rowsToMove.filter { it.isReadOnly }

/**
 * Whether this is still what [before] was, so that whoever has seen that knows this. What a sync remembers of it does not
 * count, and neither do the bare primary marks, which Android moves by itself.
 */
fun RawContact.isSameAs(before: RawContact): Boolean {
    fun content(raw: RawContact) = raw.rows.groupingBy { row ->
        // Column 14 of a photo is the number of its file.
        val values = row.values.filter { (column, value) -> value.isNotEmpty() && !(row.mimeType == MimeTypes.PHOTO && column == 14) }
        listOf(row.mimeType, values, row.blob?.toList(), row.isSuperPrimary, row.isPartial, row.isReadOnly, row.preferredSim)
    }.eachCount()
    return id == before.id && account == before.account && starred == before.starred && calls == before.calls && knowsLocks == before.knowsLocks &&
        content(this) == content(before)
}

/** Whether nothing has happened to this since it was [before], but that default marks were cleared, as Android does by joining. */
fun RawContact.hasOnlyLostDefaults(before: RawContact): Boolean {
    // Android also moves the bare primary marks by itself.
    fun plain(raw: RawContact) = raw.copy(version = 0, rows = raw.rows.map { it.copy(isPrimary = false, isSuperPrimary = false) }.sortedBy { it.id })
    fun defaults(raw: RawContact) = raw.rows.filter { it.isSuperPrimary }.map { it.id }.toSet()
    val (now, then) = defaults(this) to defaults(before)
    return now != then && then.containsAll(now) && plain(this) == plain(before)
}

/**
 * Columns that only Android itself uses: in which order a name or its phonetic form is written, and the international form
 * of a phone number. It works them out anew, perhaps in another way than the version of Android that did so before.
 */
private val TECHNICAL = mapOf(MimeTypes.NAME to setOf(10, 11), MimeTypes.PHONE to setOf(4), MimeTypes.ORGANIZATION to setOf(10))

/** A Raw contact and its copy, row by row; see [copiedTo]. */
class Copied(private val rows: List<Pair<DataRow, DataRow>>) {
    /** Whether the rows that are the default ones of the whole Contact are that in the copy as well. */
    val hasDefaults: Boolean get() = defaults.isEmpty()

    /** What makes the same rows the default ones. */
    val defaults: List<RowChange>
        get() = rows.filter { (original, copy) -> original.isSuperPrimary && !copy.isSuperPrimary }
            .map { (_, copy) -> RowChange.Update(copy.copy(isPrimary = true, isSuperPrimary = true)) }
}

/**
 * The rows of this Raw contact with those that Android has made of them in [copy]; null if anything is different of what
 * comes along when it is moved.
 *
 * Every text has to be exactly the same, except for what Android derives: [TECHNICAL] columns never count, and a part of a
 * name or address may be filled where there was none. Whatever was there must not have changed. Android encodes each photo
 * anew, so of that only the size of the picture can be compared, which [sizeOf] tells. The default marks do not count,
 * because they can only be given once the original is gone; see [Copied.defaults]. Neither do locks; see [lostLocks].
 */
fun RawContact.copiedTo(copy: RawContact, sizeOf: (ByteArray) -> PictureSize?): Copied? = compare(copy, sizeOf).first

/** The kind of the first thing that [copiedTo] finds to be different in [copy]: a MIME type, [STAR] or [CALLS]. Null if nothing is. */
fun RawContact.differenceFrom(copy: RawContact, sizeOf: (ByteArray) -> PictureSize?): String? = compare(copy, sizeOf).second

/** What [differenceFrom] calls the star, and what applies to calls. */
const val STAR = "star"
const val CALLS = "calls"

/** Either what is copied or the kind of the first difference. */
private fun RawContact.compare(copy: RawContact, sizeOf: (ByteArray) -> PictureSize?): Pair<Copied?, String?> {
    if (starred != copy.starred) return null to STAR
    if (calls != copy.calls) return null to CALLS
    val left = copy.rowsToMove.toMutableList()
    val pairs = mutableListOf<Pair<DataRow, DataRow>>()
    fun match(rows: List<DataRow>, isCopy: (DataRow, DataRow) -> Boolean) = rows.filter { row ->
        val found = left.firstOrNull { isCopy(row, it) } ?: return@filter true
        left -= found
        pairs += row to found
        false
    }
    // Those that fit exactly come first, or a row that something was added to could take the place of another one.
    val rest = match(rowsToMove) { row, other -> row.isCopiedTo(other, sizeOf, mayBeFilled = false) }
    val missing = match(rest) { row, other -> row.isCopiedTo(other, sizeOf, mayBeFilled = true) }
    val different = missing.firstOrNull() ?: left.firstOrNull()
    return if (different == null) Copied(pairs) to null else null to different.mimeType
}

private fun DataRow.isCopiedTo(copy: DataRow, sizeOf: (ByteArray) -> PictureSize?, mayBeFilled: Boolean): Boolean {
    if (mimeType != copy.mimeType || preferredSim != copy.preferredSim) return false
    if (mimeType == MimeTypes.PHOTO) return blob?.let(sizeOf).let { it != null && it == copy.blob?.let(sizeOf) }
    val technical = TECHNICAL[mimeType].orEmpty()
    val derived = if (mayBeFilled) DERIVED[mimeType].orEmpty() else emptySet()
    return blob.contentEquals(copy.blob) && (1..14).all { column ->
        val value = values[column].orEmpty()
        column in technical || value == copy.values[column].orEmpty() || column in derived && value.isEmpty()
    }
}
