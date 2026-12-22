package eu.clearcontacts.app.core

/**
 * The kinds of data for which both [a] and [b] have a default mark. Android clears both marks of such a kind once the two
 * are one Contact, and does not bring them back when they are separated.
 */
fun conflictingDefaults(a: Contact, b: Contact): Set<String> {
    fun kinds(contact: Contact) = contact.raws.flatMap { it.rows }.filter { it.isSuperPrimary }.map { it.mimeType }.toSet()
    return kinds(a) intersect kinds(b)
}

/**
 * Those of the [marked] rows, as this Raw contact had them, that are still there but have lost their default mark. Where
 * another row of the kind has it by now, somebody has chosen that.
 */
fun RawContact.lostDefaults(marked: List<DataRow>): List<DataRow> = marked.mapNotNull { row ->
    // A sync can have written it anew.
    rows.firstOrNull { it.id == row.id } ?: rows.firstOrNull { it.mimeType == row.mimeType && it.values == row.values }
}.filter { row -> rows.none { it.mimeType == row.mimeType && it.isSuperPrimary } }
