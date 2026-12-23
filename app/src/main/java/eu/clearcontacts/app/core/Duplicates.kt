package eu.clearcontacts.app.core

/** Why two Contacts may be the same person. */
enum class MatchReason { PHONE, EMAIL, NAME }

/** Two Contacts that are possible Duplicates; [reasons] is never empty. */
data class DuplicatePair(val a: Contact, val b: Contact, val reasons: Set<MatchReason>)

/** A value in the form in which Contacts are compared for [reason]. */
data class MatchKey(val reason: MatchReason, val text: String)

/** Shorter numbers are extensions or services, which many people have. */
private const val MIN_DIGITS = 6

/** A value that more Contacts share, such as the number of an office, says nothing about who they are. */
private const val MAX_SHARED = 20

private val SPACES = Regex("\\s+")

/** What [rows] can have in common with those of others, each with the value as it is written. */
fun matchKeys(rows: List<DataRow>, countryCode: String): Map<MatchKey, String> = buildMap {
    for (row in rows) {
        val written = (if (row.mimeType == MimeTypes.NAME) titleOf(listOf(row)) else row.values[1])?.trim().orEmpty()
        val key = when (row.mimeType) {
            MimeTypes.PHONE -> if (written.count(Char::isDigit) < MIN_DIGITS) null else MatchKey(MatchReason.PHONE, phoneValue(written, countryCode))
            MimeTypes.EMAIL -> if (written.isEmpty()) null else MatchKey(MatchReason.EMAIL, written.lowercase())
            MimeTypes.NAME -> if (written.none(Char::isLetterOrDigit)) null else MatchKey(MatchReason.NAME, fold(written).replace(SPACES, " "))
            else -> null
        }
        if (key != null) putIfAbsent(key, written)
    }
}

private fun Contact.matchKeys(countryCode: String) = matchKeys(raws.flatMap { it.rows }, countryCode)

/** For each of [keys] who has it, by their places. */
private fun holders(keys: List<Set<MatchKey>>): Map<MatchKey, List<Int>> {
    val holders = HashMap<MatchKey, MutableList<Int>>()
    keys.forEachIndexed { index, own -> own.forEach { holders.getOrPut(it) { mutableListOf() } += index } }
    return holders
}

/**
 * The pairs of [contacts] with the same number, email address or name, in the order of [contacts] and without those that
 * are [dismissed] (see [dismissalKeys]). [countryCode] is the one that a leading 0 in a number stands for. A value that
 * too many share is no reason by itself; [commonValues] names it.
 */
fun findDuplicates(contacts: List<Contact>, dismissed: Set<String>, countryCode: String): List<DuplicatePair> {
    val keys = contacts.map { it.matchKeys(countryCode).keys }
    val pairs = holders(keys).values.filter { it.size in 2..MAX_SHARED }
        .flatMap { places -> places.flatMapIndexed { index, a -> places.drop(index + 1).map { b -> a to b } } }
    return pairs.distinct().sortedWith(compareBy({ it.first }, { it.second })).map { (a, b) ->
        DuplicatePair(contacts[a], contacts[b], keys[a].filter { it in keys[b] }.map { it.reason }.toSet())
    }.filter { pair -> dismissed.isEmpty() || dismissalKeys(pair.a, pair.b).none { it in dismissed } }
}

/** The values that so many of [contacts] share that they are no reason to suggest a pair, as somebody has written them. */
fun commonValues(contacts: List<Contact>, countryCode: String): List<String> {
    val keys = contacts.map { it.matchKeys(countryCode) }
    return holders(keys.map { it.keys }).filterValues { it.size > MAX_SHARED }.map { (key, places) -> keys[places.first()].getValue(key) }.sorted()
}

/** How many of [cards], given by their [matchKeys], are possible Duplicates of one of [contacts], by the rules of [findDuplicates]. */
fun duplicatesOnPhone(cards: List<Set<MatchKey>>, contacts: List<Contact>, countryCode: String): Int {
    val present = contacts.map { it.matchKeys(countryCode).keys }
    val holders = holders(present + cards)
    // The phone's Contacts come first.
    return cards.count { card -> card.any { key -> holders.getValue(key).let { it.size <= MAX_SHARED && it.first() < present.size } } }
}

/**
 * How the settings remember that [a] and [b] are not the same person: by the ids of their Raw contacts, each of one with
 * each of the other. So it also holds after one of them was linked with a third.
 */
fun dismissalKeys(a: Contact, b: Contact): Set<String> =
    a.raws.flatMap { first -> b.raws.map { second -> dismissalKey(first.id, second.id) } }.toSet()

private fun dismissalKey(a: Long, b: Long) = "${minOf(a, b)}-${maxOf(a, b)}"

/** [keys] after the Raw contact [new] has taken the place of [old]. */
fun dismissalKeysWith(keys: Set<String>, old: Long, new: Long): Set<String> = keys.mapNotNullTo(mutableSetOf()) { key ->
    val ids = key.split("-").map { it.toLongOrNull() }
    if (old !in ids) return@mapNotNullTo key
    val other = ids.firstOrNull { it != old }
    if (other == null || other == new) null else dismissalKey(other, new)
}
