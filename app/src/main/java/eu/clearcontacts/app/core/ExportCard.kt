package eu.clearcontacts.app.core

/** The part of this Contact whose photo Android shows for all of it, or else the first with one; null if there is none. */
val Contact.photoPart: RawContact?
    get() {
        val parts = raws.filter { it.shownPhoto != null }
        // The address of a large photo ends with the number of its file, which its row has as well.
        val file = photoUri?.substringAfterLast('/')
        return parts.firstOrNull { it.shownPhoto?.values?.get(14) == file && file != null }
            ?: parts.firstOrNull { it.shownPhoto?.isSuperPrimary == true }
            ?: parts.firstOrNull()
    }

/**
 * This Contact as one card for other apps: the rows of all its parts, equal values only once, one name, which is the
 * one that is shown, and [photo] as the only one. Nothing in it tells the Accounts. A phone number may be written in
 * different ways and still be the same; [countryCode] is the one that a leading 0 stands for.
 */
fun Contact.united(photo: DataRow?, countryCode: String): RawContact {
    val rows = raws.flatMap { it.rows }
    val others = rows.filter { it.mimeType != MimeTypes.NAME && it.mimeType != MimeTypes.PHOTO }
        .groupBy { it.mimeType to it.meaning(countryCode) }
        .values.map { same -> same.first().copy(isPrimary = same.any { it.isPrimary }, isSuperPrimary = same.any { it.isSuperPrimary }) }
    return RawContact(
        id = 0,
        account = AccountRef(null, null),
        sourceId = null,
        version = 0,
        starred = false,
        rows = listOfNotNull(shownName(rows)) + others.withOnePrimary() + listOfNotNull(photo),
    )
}

/** Of several rows with the shown name the one that knows most of its parts. */
private fun Contact.shownName(rows: List<DataRow>): DataRow? {
    val names = rows.filter { row -> row.mimeType == MimeTypes.NAME && row.values.values.any { it.isNotBlank() } }
    return names.filter { it.values[1]?.trim() == displayName?.trim() }.maxByOrNull { row -> (2..9).count { !row.values[it].isNullOrBlank() } }
        ?: names.firstOrNull()
}

/** What two rows of the same kind have in common if they say the same. The type of a number or an address does not count. */
internal fun DataRow.meaning(countryCode: String): Any {
    fun text(column: Int) = values[column].orEmpty().trim()
    fun texts(vararg columns: Int) = columns.map(::text)
    return when (mimeType) {
        MimeTypes.PHONE -> phoneKey(text(1), countryCode).ifEmpty { text(1) }
        MimeTypes.EMAIL -> text(1).lowercase()
        MimeTypes.WEBSITE, MimeTypes.NICKNAME, MimeTypes.SIP -> text(1)
        MimeTypes.NOTE -> text(1).lines()
        MimeTypes.ORGANIZATION -> texts(1, 4, 5, 6, 8)
        MimeTypes.ADDRESS -> texts(4, 5, 6, 7, 8, 9, 10).takeIf { parts -> parts.any { it.isNotEmpty() } } ?: text(1).lines()
        MimeTypes.EVENT -> listOf(eventDate(text(1))) + texts(2, 3)
        MimeTypes.RELATION -> texts(1, 2, 3)
        MimeTypes.MESSENGER -> texts(1, 5, 6)
        else -> values
    }
}

/** Each part had a primary row of its own; of all of them only the default one of the Contact stays, or else the first. */
private fun List<DataRow>.withOnePrimary(): List<DataRow> {
    val primary = filter { it.isPrimary || it.isSuperPrimary }.groupBy { it.mimeType }.mapValues { (_, rows) -> rows.firstOrNull { it.isSuperPrimary } ?: rows.first() }
    return map { if (it === primary[it.mimeType]) it else it.copy(isPrimary = false, isSuperPrimary = false) }
}

/** A name for a file about the Contact called [title], without characters that a file system could take amiss. */
fun fileName(title: String?): String {
    val safe = title.orEmpty().map { if (it.isLetterOrDigit() || it.isSurrogate() || it in " -_") it else ' ' }.joinToString("")
        .replace(Regex(" +"), " ").trim()
    val short = safe.take(60).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }.trim()
    return short.ifEmpty { "contact" } + ".vcf"
}
