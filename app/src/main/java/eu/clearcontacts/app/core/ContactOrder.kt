package eu.clearcontacts.app.core

import java.text.Collator
import java.text.Normalizer
import java.util.Locale

/** How a name is written, and by which part Contacts are sorted. */
enum class NameOrder { FIRST_LAST, LAST_FIRST }

/** Contacts under one letter; [label] is "#" for those without a letter. */
data class Section(val label: String, val contacts: List<Contact>)

private const val NO_LETTER = "#"

/** The name in [order], else organization, phone or email; null if the Contact has none of them. */
fun Contact.title(order: NameOrder): String? {
    val name = if (order == NameOrder.FIRST_LAST) displayName else displayNameAlt
    return name?.takeIf { it.isNotBlank() }
        ?: firstValue(organizations)
        ?: firstValue(phones)
        ?: firstValue(emails)
}

private fun firstValue(rows: List<DataRow>): String? = rows.firstNotNullOfOrNull { row -> row.values[1]?.takeIf { it.isNotBlank() } }

/**
 * Position and company, as they stand below the [title] of the Contact, from the first of its parts that has one of them;
 * null if there is nothing to say. What is the title already is left out: Android
 * calls a Contact without a name after its company, or else its position.
 */
fun Contact.positionAndCompany(title: String?): String? {
    val (position, company) = organizations.map { row -> listOf(4, 1).map { row.values[it]?.trim().orEmpty() } }.firstOrNull { it != listOf("", "") } ?: return null
    return listOf(position, company).filterNot { it.isEmpty() || it == title?.trim() }.joinToString().ifEmpty { null }
}

/** What the user would call a Contact made of [rows]: its name, else organization, nickname, email or phone; null if there is none of them. */
fun titleOf(rows: List<DataRow>): String? = nameOf(rows) ?: standIns(rows).firstOrNull()

/** The name in [rows] and nothing that stands in for it; null if there is none. */
private fun nameOf(rows: List<DataRow>): String? {
    val name = rows.firstOrNull { it.mimeType == MimeTypes.NAME }?.values.orEmpty()
    return name[1]?.takeIf { it.isNotBlank() }
        ?: listOf(4, 2, 5, 3, 6).mapNotNull { name[it] }.filter { it.isNotBlank() }.joinToString(" ").ifEmpty { null }
}

/** Whether the part that gives the name has the same one here and in [other], apart from case. Without a name nobody is the same. */
fun Contact.isNamedLike(other: Contact): Boolean {
    val name = nameOf(namedAfter.rows)?.trim() ?: return false
    return name.equals(nameOf(other.namedAfter.rows)?.trim(), ignoreCase = true)
}

/** Sorted by title in [sort] order as [locale] does; Contacts without a title come last. */
fun List<Contact>.sortedByTitle(sort: NameOrder, locale: Locale): List<Contact> {
    // PRIMARY ignores case and accents.
    val collator = Collator.getInstance(locale).apply { strength = Collator.PRIMARY }
    return map { it to it.title(sort)?.trim() }
        .sortedWith(compareBy<Pair<Contact, String?>, String?>(nullsLast(Comparator(collator::compare))) { it.second })
        .map { it.first }
}

/**
 * All Contacts that are not Favorites, sorted by their title in [sort] order as [locale] does and
 * grouped by first letter. "#" comes last, with the untitled Contacts at its end.
 */
fun sections(contacts: List<Contact>, sort: NameOrder, locale: Locale): List<Section> {
    val byLabel = contacts.filterNot { it.isStarred }
        .sortedByTitle(sort, locale)
        .groupBy { sectionLabel(it.title(sort)?.trim(), locale) }
    return byLabel.keys.sortedBy { it == NO_LETTER }.map { Section(it, byLabel.getValue(it)) }
}

/** The first letter of [title] without its accents, in upper case. */
private fun sectionLabel(title: String?, locale: Locale): String {
    if (title.isNullOrEmpty()) return NO_LETTER
    val first = String(Character.toChars(title.codePointAt(0)))
    val base = Normalizer.normalize(first, Normalizer.Form.NFD).codePointAt(0)
    return if (Character.isLetter(base)) String(Character.toChars(base)).uppercase(locale) else NO_LETTER
}
