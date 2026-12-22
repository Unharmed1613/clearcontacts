package eu.clearcontacts.app.core

import java.text.Normalizer
import java.util.Locale

/** A found Contact; [foundIn] is the text that matched, or null if the name did. */
data class SearchHit(val contact: Contact, val foundIn: String?)

/** Columns that hold what the user wrote; the others are types, ids and parts of these. */
private val TEXT_COLUMNS = mapOf(
    // The whole name and its phonetic parts.
    MimeTypes.NAME to listOf(1, 7, 8, 9),
    MimeTypes.NICKNAME to listOf(1),
    MimeTypes.PHONE to listOf(1),
    MimeTypes.EMAIL to listOf(1),
    MimeTypes.ADDRESS to listOf(1),
    // Company, title, department, job description, phonetic name, office.
    MimeTypes.ORGANIZATION to listOf(1, 4, 5, 6, 8, 9),
    MimeTypes.WEBSITE to listOf(1),
    MimeTypes.NOTE to listOf(1),
    MimeTypes.EVENT to listOf(1),
    MimeTypes.RELATION to listOf(1),
    MimeTypes.MESSENGER to listOf(1),
    MimeTypes.SIP to listOf(1),
)

private const val PHONE_SEPARATORS = "+()-./"

/** How much of a long text is shown around a hit. */
private const val EXCERPT_LENGTH = 80
private const val EXCERPT_LEAD = 30

private val MARKS = Regex("\\p{M}+")
private val SPACES = Regex("\\s+")

/** Text in the form in which it is compared: lower case, without accents. */
private fun fold(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT).replace("ß", "ss")

/**
 * Finds [contacts] by any text in them. [countryCode] is the one that a leading 0 in phone numbers
 * stands for. Building this takes longer than searching, so keep it while the contacts stay the same.
 */
class SearchIndex(
    contacts: List<Contact>,
    private val countryCode: String = countryCodeOf(Locale.getDefault().country),
) {
    /** One line of text; [number] is its [phoneKey] if it is a phone number. */
    private class Field(val text: String, val number: String?) {
        val folded = fold(text)
    }

    private class Entry(val contact: Contact, val title: String?, val names: List<String>, val fields: List<Field>)

    /** A word of the query; [number] is its [phoneKey] if it may be part of a phone number. */
    private class Word(val folded: String, val number: String?) {
        fun isIn(field: Field) = folded in field.folded || number != null && field.number != null && number in field.number
    }

    private val entries = contacts.map { contact ->
        val title = contact.title(NameOrder.FIRST_LAST)
        Entry(
            contact,
            title,
            names = listOfNotNull(title, contact.displayNameAlt).distinct().map(::fold),
            fields = contact.raws.flatMap { raw -> raw.rows.flatMap(::fields) },
        )
    }

    private fun fields(row: DataRow): List<Field> =
        TEXT_COLUMNS[row.mimeType].orEmpty().mapNotNull { row.values[it] }.flatMap { value ->
            if (row.mimeType == MimeTypes.PHONE) {
                listOf(Field(value, phoneKey(value, countryCode)))
            } else {
                value.lines().filter { it.isNotBlank() }.map { Field(it.trim(), number = null) }
            }
        }

    /**
     * The Contacts that contain every word of [query], in the order given to the index. If the whole
     * query is a phone number with spaces, those with that number are found instead, if there are any.
     */
    fun find(query: String): List<SearchHit> {
        val words = query.split(SPACES).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        if (words.size > 1) {
            numberIn(query)?.let { number ->
                val hits = entries.mapNotNull { it.match(listOf(Word(fold(query.trim()), number))) }
                if (hits.isNotEmpty()) return hits
            }
        }
        val parsed = words.map { Word(fold(it), numberIn(it)) }
        return entries.mapNotNull { it.match(parsed) }
    }

    /** The key of [text] if it consists of digits and what people write between them. */
    private fun numberIn(text: String): String? =
        text.takeIf { it.any(Char::isDigit) && it.all { c -> c.isDigit() || c.isWhitespace() || c in PHONE_SEPARATORS } }
            ?.let { phoneKey(it, countryCode) }

    private fun Entry.match(words: List<Word>): SearchHit? {
        var foundIn: String? = null
        for (word in words) {
            if (names.any { word.folded in it }) continue
            val field = fields.firstOrNull(word::isIn) ?: return null
            // The title is on screen anyway.
            if (foundIn == null && field.text != title) foundIn = excerpt(field.text, word)
        }
        return SearchHit(contact, foundIn)
    }

    /** [text], or the part around [word] if it is long. */
    private fun excerpt(text: String, word: Word): String {
        if (text.length <= EXCERPT_LENGTH) return text
        // Folding changes lengths, so the place is looked up by the original words.
        var hit = 0
        for (part in text.splitToSequence(' ')) {
            if (word.folded in fold(part)) break
            hit += part.length + 1
        }
        if (hit >= text.length) hit = 0
        val start = if (hit <= EXCERPT_LEAD) 0 else text.indexOf(' ', hit - EXCERPT_LEAD) + 1
        val end = minOf(text.length, start + EXCERPT_LENGTH)
        return (if (start > 0) "…" else "") + text.substring(start, end).trim() + (if (end < text.length) "…" else "")
    }
}
