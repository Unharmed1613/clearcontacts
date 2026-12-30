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
internal fun fold(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT).replace("ß", "ss")

/** Where the character at [foldedIndex] of the folded text stands in [text] itself. */
private fun originalIndex(text: String, foldedIndex: Int): Int {
    var index = 0
    var folded = 0
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        // ASCII keeps its length; the rest may lose accents or grow, as ß does.
        folded += if (codePoint < 0x80) 1 else fold(String(Character.toChars(codePoint))).length
        if (folded > foldedIndex) break
        index += Character.charCount(codePoint)
    }
    return index
}

/** A phone number, or part of one, in both forms in which it is compared. */
private class Number(text: String, countryCode: String) {
    private val key = phoneKey(text, countryCode)
    private val digits = text.filter { it.isDigit() }.map { it.digitToInt() }.joinToString("")

    /** The key matches across notations; the digits match a part that starts with 0, which the key takes for a prefix. */
    fun isIn(other: Number) = key in other.key || digits in other.digits
}

/**
 * Finds [contacts] by any text in them. [countryCode] is the one that a leading 0 in phone numbers
 * stands for ([countryCodeOf]). Building this takes longer than searching, so keep it while the contacts stay the same.
 */
class SearchIndex(
    contacts: List<Contact>,
    private val countryCode: String,
) {
    /** One line of text; [number] is null if it is no phone number. */
    private class Field(val text: String, val number: Number?) {
        val folded = fold(text)
    }

    private class Entry(val contact: Contact, val title: String?, val names: List<String>, val fields: List<Field>)

    /** A word of the query; [number] is null if it cannot be part of a phone number. */
    private class Word(val folded: String, val number: Number?) {
        fun isIn(field: Field) = folded in field.folded || number != null && field.number != null && number.isIn(field.number)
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
        TEXT_COLUMNS[row.mimeType].orEmpty().mapNotNull { if (row.mimeType == MimeTypes.ADDRESS) addressText(row) else row.values[it] }.flatMap { value ->
            if (row.mimeType == MimeTypes.PHONE) {
                listOf(Field(value, Number(value, countryCode)))
            } else {
                value.lines()
                    // The marker of the Custom fields is nothing the user wrote.
                    .filter { it.isNotBlank() && !(row.mimeType == MimeTypes.NOTE && NoteBlock.isMarker(it)) }
                    .map { Field(it.trim(), number = null) }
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

    /** [text] as a number if it consists of digits and what people write between them. */
    private fun numberIn(text: String): Number? =
        text.takeIf { it.any(Char::isDigit) && it.all { c -> c.isDigit() || c.isWhitespace() || c in PHONE_SEPARATORS } }
            ?.let { Number(it, countryCode) }

    private fun Entry.match(words: List<Word>): SearchHit? {
        var foundIn: String? = null
        for (word in words) {
            if (names.any { word.folded in it }) continue
            val field = fields.firstOrNull(word::isIn) ?: return null
            // The title is on screen anyway.
            if (foundIn == null && field.text != title) foundIn = excerpt(field, word)
        }
        return SearchHit(contact, foundIn)
    }

    /** The text of [field], or the part around [word] if it is long. */
    private fun excerpt(field: Field, word: Word): String {
        val text = field.text
        if (text.length <= EXCERPT_LENGTH) return text
        // Not in the text itself if only the number matched; then the beginning is shown.
        val foldedHit = field.folded.indexOf(word.folded).coerceAtLeast(0)
        val hit = originalIndex(text, foldedHit)
        var start = 0
        if (hit > EXCERPT_LEAD) {
            // At the start of a word, unless the hit is inside a long one.
            val space = text.indexOf(' ', hit - EXCERPT_LEAD)
            start = if (space in 0 until hit) space + 1 else hit - EXCERPT_LEAD
        }
        var end = minOf(text.length, start + EXCERPT_LENGTH)
        // Never cut an emoji in half.
        if (text[start].isLowSurrogate()) start++
        if (end < text.length && text[end].isLowSurrogate()) end--
        return (if (start > 0) "…" else "") + text.substring(start, end).trim() + (if (end < text.length) "…" else "")
    }
}
