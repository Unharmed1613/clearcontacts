package eu.clearcontacts.app.core

import java.util.Locale

/**
 * Which Raw contact on the phone each card of a Safety copy is, by the place of the card; no Raw contact stands for two
 * cards. The [unclear] cards fit several, or share the only one with others: none of these may be written to, and
 * they are not missing either.
 */
class CardMatches(val raws: Map<Int, RawContact>, val unclear: Set<Int>)

/**
 * Finds out who is who. Ids alone prove nothing, because after the phone's contacts were reset they can belong to other
 * people. A card is, always within its Account,
 * 1. the Raw contact with its id and its name, or with its id and all of its content if there is nothing to call it by,
 * 2. the one with its id and one of its numbers or email addresses, unless the name of either leads to somebody else,
 * 3. the one with its name and one of its numbers or email addresses; of several the one that has the most of them.
 *
 * If that does not tell, those that hold exactly the same stand for each other, and all others are [CardMatches.unclear].
 * [countryCode] is the one that a leading 0 stands for.
 */
fun matchCards(copy: List<SafetyCard>, current: List<RawContact>, countryCode: String): CardMatches =
    Matching(copy, current, countryCode).run()

private class Matching(copy: List<SafetyCard>, current: List<RawContact>, private val countryCode: String) {
    /** What identifies a Raw contact: its [name] and its numbers and email addresses. */
    private inner class Identity(val account: AccountRef?, rows: List<DataRow>) {
        val name = nameKey(rows)
        val reach: Set<String> = rows.mapNotNullTo(mutableSetOf()) { row ->
            val value = row.values[1]?.takeIf { it.isNotBlank() } ?: return@mapNotNullTo null
            when (row.mimeType) {
                MimeTypes.PHONE -> phoneKey(value, countryCode).takeIf { it.isNotEmpty() }?.let { "tel:$it" }
                MimeTypes.EMAIL -> "mail:${value.trim().lowercase(Locale.ROOT)}"
                else -> null
            }
        }

        val isEmpty get() = name == null && reach.isEmpty()

        /** Where those with the same Account and name are, once for each way to reach them. */
        val places get() = reach.map { Triple(account, name, it) }
    }

    private inner class Known(val index: Int, val card: SafetyCard) {
        val identity = Identity(card.card.meta?.account, card.card.rows)
        val content by lazy { contentOf(card.card.rows) }
    }

    private inner class Present(val raw: RawContact) {
        val identity = Identity(raw.account, raw.rows)
        val content by lazy { contentOf(raw.asCardRows()) }
    }

    private val cards = copy.mapIndexed(::Known)
    private val presents = current.map(::Present)
    private val freeCards = cards.toMutableSet()
    private val freeRaws = presents.toMutableSet()
    private val cardsByPlace = cards.flatMap { card -> card.identity.places.map { it to card } }.groupBy({ it.first }, { it.second })
    private val rawsByPlace = presents.flatMap { raw -> raw.identity.places.map { it to raw } }.groupBy({ it.first }, { it.second })

    private val raws = mutableMapOf<Int, RawContact>()
    private val unclear = mutableSetOf<Int>()

    fun run(): CardMatches {
        byId()
        byNameAndReach()
        return CardMatches(raws, unclear)
    }

    private fun match(card: Known, raw: Present) {
        raws[card.index] = raw.raw
        freeCards -= card
        freeRaws -= raw
    }

    private fun giveUp(card: Known) {
        unclear += card.index
        freeCards -= card
    }

    private fun byId() {
        val byId = presents.associateBy { it.raw.id }
        fun sameId(card: Known) = byId[card.card.card.meta?.rawId]?.takeIf { it in freeRaws && it.raw.account == card.identity.account }
        for (card in cards) {
            val raw = sameId(card) ?: continue
            val hasSameName = card.identity.name != null && card.identity.name == raw.identity.name
            // Some have neither a name nor a number, but then they are easily compared as a whole.
            if (hasSameName || card.identity.isEmpty && raw.identity.isEmpty && card.content == raw.content) match(card, raw)
        }
        for (card in freeCards.toList()) {
            val raw = sameId(card) ?: continue
            if (card.identity.reach.none { it in raw.identity.reach }) continue
            when {
                card.identity.name == raw.identity.name -> match(card, raw)
                // Somebody else in the copy fits better; the number is one that several people share.
                candidates(raw).isNotEmpty() -> Unit
                candidates(card).isNotEmpty() -> giveUp(card)
                else -> match(card, raw)
            }
        }
    }

    /** Those still free with the name of [card], and how many ways to reach them they share with it. */
    private fun candidates(card: Known): Map<Present, Int> =
        card.identity.places.flatMap { rawsByPlace[it].orEmpty() }.filter { it in freeRaws }.groupingBy { it }.eachCount()

    private fun candidates(raw: Present): Map<Known, Int> =
        raw.identity.places.flatMap { cardsByPlace[it].orEmpty() }.filter { it in freeCards }.groupingBy { it }.eachCount()

    private fun byNameAndReach() {
        // Each match can make another one clear.
        do {
            val before = freeCards.size
            for (card in freeCards.toList()) {
                val raw = candidates(card).best() ?: continue
                if (candidates(raw).best() === card) match(card, raw)
            }
            if (freeCards.size == before) for (card in freeCards.toList()) if (card in freeCards) matchTwins(card)
        } while (freeCards.size < before)
        for (card in freeCards.toList()) if (candidates(card).isNotEmpty()) giveUp(card)
    }

    /** The only one with the highest number, if there is one. */
    private fun <T> Map<T, Int>.best(): T? {
        val most = values.maxOrNull() ?: return null
        return entries.singleOrNull { it.value == most }?.key
    }

    /** Matches [card] and all others that hold the same, as long as it makes no difference which of them is which. */
    private fun matchTwins(card: Known) {
        val sameRaws = candidates(card).keys.filter { it.content == card.content && it.raw.starred == card.card.card.meta?.starred }
        val sameCards = sameRaws.firstOrNull()?.let(::candidates).orEmpty().keys
            .filter { it.content == card.content && it.card.card.meta?.starred == card.card.card.meta?.starred }
        val isOnly = sameRaws.size == 1 && sameCards.size == 1
        val areAlike = sameRaws.none { it.raw.photos.isNotEmpty() } &&
            sameCards.none { it.card.photo != null || it.card.card.meta?.linkGroup != null || it.card.card.meta?.photoIncomplete == true }
        if (isOnly || areAlike) sameCards.zip(sameRaws).forEach { (card, raw) -> match(card, raw) }
    }
}

/** The name in the form in which it is compared; that of the company or the nickname if there is none, or else null. */
private fun nameKey(rows: List<DataRow>): String? = listOf(MimeTypes.NAME, MimeTypes.ORGANIZATION, MimeTypes.NICKNAME).firstNotNullOfOrNull { kind ->
    val named = rows.filter { it.mimeType == kind }.firstNotNullOfOrNull { titleOf(listOf(it)) } ?: return@firstNotNullOfOrNull null
    // The kind belongs to it: a person who is called like a company is not the company.
    kind + ":" + named.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)
}
