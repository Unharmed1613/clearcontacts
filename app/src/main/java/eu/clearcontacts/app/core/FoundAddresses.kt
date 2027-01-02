package eu.clearcontacts.app.core

/** An address that the address service of the phone has found. Empty is what it does not know. */
data class FoundAddress(
    val street: String = "",
    val houseNumber: String = "",
    val postcode: String = "",
    val city: String = "",
    val region: String = "",
    val country: String = "",
    /** The whole address as the service writes it. */
    val text: String = "",
)

/** The town that stands right before the [postcode] in [text]. In Great Britain the service names it only there. */
fun townBefore(postcode: String, text: String): String? {
    if (postcode.isEmpty()) return null
    return Regex("(?:^|[,\n])[ ]*([^,\n\\d]+?)[ ]+${Regex.escape(postcode)}(?![\\p{L}\\p{N}])").find(text)?.groupValues?.get(1)
}

/** What is sent to look for this address. */
val AddressParts.query: String get() = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ")

/** This input, completed by [found]. What [found] does not know stays as it was typed. */
fun AddressParts.with(found: FoundAddress): AddressParts = AddressParts(
    street = streetWith(found),
    postcode = found.postcode.ifEmpty { postcode },
    city = found.city.ifEmpty { city },
    // In a city state it would only repeat the city.
    region = if (found.region.equals(found.city, ignoreCase = true)) region else found.region.ifEmpty { region },
    country = found.country.ifEmpty { country },
)

private fun AddressParts.streetWith(found: FoundAddress): String {
    if (found.street.isEmpty()) return street
    if (found.houseNumber.isNotEmpty()) {
        // The text may write the street in another way, such as "Ave NW" for "Avenue Northwest".
        val isNumberFirst = Regex("(?<![\\p{L}\\p{N}])${Regex.escape(found.houseNumber)} +\\p{L}").containsMatchIn(found.text)
        return if (isNumberFirst) "${found.houseNumber} ${found.street}" else "${found.street} ${found.houseNumber}"
    }
    val known = HOUSE_NUMBER.findAll(found.street).map { it.value } + found.postcode + postcode.trim()
    val typed = HOUSE_NUMBER.findAll(street).map { it.value }.toList()
    val number = (typed - known.toSet()).singleOrNull()
    return when {
        number == null -> if (typed.all { it in known } && HOUSE_NUMBER.replace(street, "").none { it.isDigit() }) found.street else street
        street.trim().startsWith(number) -> "$number ${found.street}"
        else -> "${found.street} $number"
    }
}

/** Such as 5, 5a, 5 a, 5-7 and 5/2. */
private val HOUSE_NUMBER = Regex("(?<![\\p{L}\\p{N}])\\d+(?: ?[a-zA-Z](?![\\p{L}\\p{N}]))?(?: ?[-/–] ?\\d+[a-zA-Z]?)*(?![\\p{L}\\p{N}])")
