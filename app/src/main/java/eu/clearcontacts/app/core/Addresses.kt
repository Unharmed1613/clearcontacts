package eu.clearcontacts.app.core

import java.util.Locale

/** The region whose way of writing an address counts if the address names no country. Set when the app starts. */
@Volatile
var addressRegion: String = ""

/**
 * The text of an address as people in its country write it. Android composes it the American way, with the postcode after the
 * city, whenever a contact is saved by its parts, and Google keeps countries as codes such as "DE", which are written out
 * here in the app's language. Only what is shown changes, never the contact. Null if [row] has no text.
 */
fun addressText(row: DataRow, homeRegion: String = addressRegion): String? =
    row.values[1]?.let { withCountryName(inOrder(it, row, homeRegion), row.values[10]?.trim().orEmpty()) }

/** [text] with the name of the [country] if its last line is only the code of it. */
private fun withCountryName(text: String, country: String): String {
    val lines = text.trimEnd().lines()
    val code = country.uppercase(Locale.ROOT)
    if (lines.size < 2 || country.isEmpty() || !lines.last().trim().equals(country, ignoreCase = true) || code !in Locale.getISOCountries()) return text
    return (lines.dropLast(1) + countryName(code, Locale.getDefault())).joinToString("\n")
}

private fun countryName(code: String, language: Locale): String = Locale.Builder().setRegion(code).build().getDisplayCountry(language)

private fun inOrder(text: String, row: DataRow, homeRegion: String): String {
    val city = row.values[7]?.trim().orEmpty()
    val postcode = row.values[9]?.trim().orEmpty()
    if (city.isEmpty() || postcode.isEmpty()) return text
    if (regionNamed(row.values[10]?.trim().orEmpty(), homeRegion) !in POSTCODE_FIRST) return text
    val region = row.values[8]?.trim().orEmpty()
    fun literal(part: String) = Regex.escape(part)
    val between = if (region.isEmpty()) "" else "(?:${literal(region)}$BLANKS)?"
    val american = Regex("(?m)(?<![\\p{L}\\p{N}])${literal(city)}$BLANKS$between${literal(postcode)}(?![\\p{L}\\p{N}])")
    val found = american.findAll(text).lastOrNull() ?: return text
    val isRegionInside = region.isNotEmpty() && found.value.removePrefix(city).removeSuffix(postcode).contains(region)
    return text.replaceRange(found.range, if (isRegionInside) "$postcode $city, $region" else "$postcode $city")
}

/** The region that [country] stands for, in the app's language, English or German, or as a code; else [homeRegion]. */
private fun regionNamed(country: String, homeRegion: String): String {
    if (country.isEmpty()) return homeRegion.uppercase(Locale.ROOT)
    return Locale.getISOCountries().firstOrNull { code ->
        code.equals(country, ignoreCase = true) ||
            listOf(Locale.getDefault(), Locale.ENGLISH, Locale.GERMAN).any { countryName(code, it).equals(country, ignoreCase = true) }
    } ?: homeRegion.uppercase(Locale.ROOT)
}

private const val BLANKS = "[ \\t,]+"

/** Where the postcode stands before the city, after the formats that Google's libaddressinput knows. */
private val POSTCODE_FIRST = (
    "AD AL AR AT AX BA BE BG CH CL CR CU CY CZ DE DK DO DZ EE ES FI FO FR GE GF GL GP GR HR HT HU IS IT KW LA LI LT LU MA MC MD ME MG MK MQ MX MY " +
        "NC NE NL NO PF PH PL PM PT PY RE RO RS SE SI SJ SK SM SN TN TR UY VA WF XK YT"
    ).split(" ").toSet()
