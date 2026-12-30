package eu.clearcontacts.app.core

import java.text.Collator
import java.util.Locale

/** A country whose [code] can be chosen for a number; [region] is its ISO 3166 code. */
data class Country(val region: String, val name: String, val code: String)

/** All countries, named in the language of [locale] and sorted by it. */
fun countries(locale: Locale): List<Country> {
    val collator = Collator.getInstance(locale)
    return codeByRegion
        .map { (region, code) -> Country(region, Locale.Builder().setRegion(region).build().getDisplayCountry(locale), code) }
        .sortedWith { a, b -> collator.compare(a.name, b.name) }
}

/** Those with a word that starts with [query], or whose code does (49, +49, 0049). */
fun List<Country>.matching(query: String): List<Country> {
    val text = fold(query.trim())
    val code = text.removePrefix("+").removePrefix("00")
    return filter { country ->
        val name = fold(country.name)
        name.startsWith(text) || WORD_START.findAll(name).any { name.startsWith(text, it.range.last + 1) } ||
            code.isNotEmpty() && country.code.startsWith(code)
    }
}

/** The country code that [raw] is written with (+49, 0049), or null if there is none, or none that is known. */
fun writtenCountryCode(raw: String): String? {
    val key = phoneKey(raw, countryCode = "")
    if (!key.startsWith("+")) return null
    // No country code is the beginning of another one.
    return codeByRegion.values.firstOrNull { key.startsWith(it, startIndex = 1) }
}

/**
 * [raw] with [code] in front, in place of the country code it has, or of what is only dialled inside the country, such as a
 * leading 0. The rest stays as it is written. Codes for services (*100#) stay as they are.
 */
fun withCountryCode(raw: String, code: String): String {
    val written = raw.trim()
    if (written.startsWith("*") || written.startsWith("#")) return raw
    val digits = written.filter(Char::isDigit)
    val isInternational = phoneKey(written, countryCode = "").startsWith("+")
    val prefix = when {
        isInternational -> (if (digits.startsWith("00") && '+' !in written) 2 else 0) + writtenCountryCode(written).orEmpty().length
        code == "36" && digits.startsWith("06") -> 2
        // Without it, these numbers have ten digits.
        code == "7" && digits.length == 11 && digits.startsWith("8") -> 1
        code == "1" && digits.length == 11 && digits.startsWith("1") -> 1
        else -> 0
    }
    var number = if (isInternational || prefix > 0) written.afterDigits(prefix).trimStart(*SEPARATORS, ')') else written
    if (code !in KEEPING_ZERO) {
        number = number.removePrefix("(0)").trimStart(*SEPARATORS)
        val first = number.indexOfFirst(Char::isDigit)
        if (first >= 0 && number[first].digitToInt() == 0) number = number.removeRange(first, first + 1)
    }
    return "+$code $number"
}

/** What follows the first [count] digits; a + goes in any case. */
private fun String.afterDigits(count: Int): String {
    var left = count
    var index = 0
    while (index < length && (left > 0 || this[index] == '+')) {
        if (this[index].isDigit()) left--
        index++
    }
    return substring(index)
}

private val WORD_START = Regex("[^\\p{L}\\p{N}]+")
private val SEPARATORS = charArrayOf(' ', '\u00A0', '-', '/', '.')

/** Where a leading 0 is part of the number: Italy, San Marino, Ivory Coast, Benin, Congo. */
private val KEEPING_ZERO = setOf("39", "378", "225", "229", "242")
