package eu.clearcontacts.app.core

import java.util.Locale

/**
 * Which Raw contact on the phone each card of a Safety copy is, by the place of the card; no Raw contact stands for two
 * cards. The [unclear] cards fit several, or share the only one with others: none of these may be written to, and
 * they are not missing either.
 */
class CardMatches(
    val raws: Map<Int, RawContact>,
    val unclear: Set<Int>,
    /** Those of [raws] that have another name now, and only their id and a number tell that they are the same. */
    val renamed: Set<Int> = emptySet(),
    /** For cards without a match: other Accounts that hold the same person in a Raw contact that no card stands for. */
    val elsewhere: Map<Int, List<AccountRef>> = emptyMap(),
)

/**
 * Finds out who is who, always within one Account. Ids alone prove nothing, because after the phone's contacts were reset
 * they can belong to other people. The rules, the strongest first; a weaker one only gets what the stronger ones have
 * left over of all cards. A "number" is a number or an email address, "all content" everything but photo and Favorite.
 *
 * | | What the card and the Raw contact share | |
 * |---|---|---|
 * | 0 | all content, so the name too, whatever the id; of several first the one with the id, then any without a difference | the same |
 * | a | id, name and a number, and nobody shares more or has all content of one of the two | the same |
 * | b | name and a number; of several the one with the most of them | the same |
 * | | name and a number, but several fit equally well | unclear |
 * | | name and all content, but of several with a photo or a Link nobody knows whose it is | unclear |
 * | c | id and name | the same |
 * | d | id and a number, and neither the names nor the numbers they share occur elsewhere | the same, but [CardMatches.renamed] |
 * | | id and a number, but one of those occurs elsewhere | unclear |
 * | | name, and at least one of the two has no number | unclear |
 * | | nothing of these | missing; [CardMatches.elsewhere] if another Account has it by the rules of b, and more often than in the copy |
 *
 * [countryCode] is the one that a leading 0 stands for.
 */
fun matchCards(copy: List<SafetyCard>, current: List<RawContact>, countryCode: String): CardMatches =
    Matching(copy, current, countryCode).run()

private class Matching(copy: List<SafetyCard>, current: List<RawContact>, private val countryCode: String) {
    /** What identifies a Raw contact: its [name], its numbers and email addresses, and all of its [content]. */
    private inner class Identity(val account: AccountRef?, rows: List<DataRow>, content: () -> Map<Any, Int>) {
        val name = nameKey(rows)
        val reach: Set<String> = rows.mapNotNullTo(mutableSetOf()) { row ->
            val value = row.values[1]?.takeIf { it.isNotBlank() } ?: return@mapNotNullTo null
            when (row.mimeType) {
                MimeTypes.PHONE -> phoneKey(value, countryCode).takeIf { it.isNotEmpty() }?.let { "tel:$it" }
                MimeTypes.EMAIL -> "mail:${value.trim().lowercase(Locale.ROOT)}"
                else -> null
            }
        }
        val content by lazy(content)

        /** What makes others the same person: the name with each number, or without any number with all content. */
        val traits: List<Any> by lazy {
            when {
                reach.isNotEmpty() -> reach.map { name to it }
                this.content.isNotEmpty() -> listOf(name to this.content)
                else -> emptyList()
            }
        }
    }

    private inner class Known(val index: Int, val card: SafetyCard) {
        val identity = Identity(card.card.meta?.account, card.card.rows) { contentOf(card.card.rows) }
        val isStarred get() = card.card.meta?.starred == true
        val hasPhoto get() = card.photo != null || card.card.meta?.photoIncomplete == true
        val hasLink get() = card.card.meta?.linkGroup != null
    }

    private inner class Present(val raw: RawContact) {
        val identity = Identity(raw.account, raw.rows) { contentOf(raw.asCardRows()) }
        val hasPhoto get() = raw.photos.isNotEmpty()
    }

    private val cards = copy.mapIndexed(::Known)
    private val presents = current.map(::Present)
    private val rawsById = presents.associateBy { it.raw.id }
    private val cardsByTrait = cards.flatMap { card -> card.identity.traits.map { (card.identity.account to it) to card } }.groupBy({ it.first }, { it.second })
    private val rawsByTrait = presents.flatMap { raw -> raw.identity.traits.map { (raw.identity.account to it) to raw } }.groupBy({ it.first }, { it.second })

    private val freeCards = cards.toMutableSet()
    private val freeRaws = presents.toMutableSet()

    /** Neither free nor matched, because several cards fit. */
    private val contested = mutableSetOf<Present>()

    private val raws = mutableMapOf<Int, RawContact>()
    private val unclear = mutableSetOf<Int>()
    private val renamed = mutableSetOf<Int>()

    fun run(): CardMatches {
        byContent()
        byIdAndMore()
        byTraits()
        byIdAndName()
        byIdAndNumber()
        namesakes()
        return CardMatches(raws, unclear, renamed, elsewhere())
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

    private fun sameId(card: Known): Present? = rawsById[card.card.card.meta?.rawId]?.takeIf { it.identity.account == card.identity.account }

    /** Those still free that share traits with [card], and how many. */
    private fun candidates(card: Known): Map<Present, Int> =
        card.identity.traits.flatMap { rawsByTrait[card.identity.account to it].orEmpty() }.filter { it in freeRaws }.groupingBy { it }.eachCount()

    private fun candidates(raw: Present): Map<Known, Int> =
        raw.identity.traits.flatMap { cardsByTrait[raw.identity.account to it].orEmpty() }.filter { it in freeCards }.groupingBy { it }.eachCount()

    /** Rule 0. */
    private fun byContent() {
        val rawsByContent = presents.groupBy { it.identity.account to it.identity.content }
        for ((key, sameCards) in cards.groupBy { it.identity.account to it.identity.content }) {
            val sameRaws = rawsByContent[key] ?: continue
            for (card in sameCards) sameId(card)?.takeIf { it in freeRaws && it.identity.content == card.identity.content }?.let { match(card, it) }
            // They hold nothing, or nothing but a photo.
            if (key.second.isEmpty()) continue
            // First those that also agree in the rest, so that as little as possible is different.
            pairAlike(sameCards, sameRaws, { it.isStarred to it.hasPhoto }, { it.raw.starred to it.hasPhoto })
            pairAlike(sameCards, sameRaws, { it.isStarred }, { it.raw.starred })
            pairAlike(sameCards, sameRaws, { }, { })
        }
    }

    /** Matches those of [cards] and [raws] with the same key that are still free, as long as it makes no difference which of them is which. */
    private fun <K> pairAlike(cards: List<Known>, raws: List<Present>, keyOfCard: (Known) -> K, keyOfRaw: (Present) -> K) {
        val rawsByKey = raws.filter { it in freeRaws }.groupBy(keyOfRaw)
        for ((key, some) in cards.filter { it in freeCards }.groupBy(keyOfCard)) {
            val others = rawsByKey[key] ?: continue
            val isOnly = some.size == 1 && others.size == 1
            val areAlike = some.none { it.hasPhoto || it.hasLink } && others.none { it.hasPhoto } && some.distinctBy { it.isStarred }.size < 2
            if (isOnly || areAlike) some.zip(others).forEach { (card, raw) -> match(card, raw) }
        }
    }

    /** Rule a. */
    private fun byIdAndMore() {
        // Found out for all before any is matched, or the order would decide.
        freeCards.mapNotNull { card ->
            val raw = sameId(card)?.takeIf { it in freeRaws } ?: return@mapNotNull null
            val rivals = candidates(card)
            val others = candidates(raw)
            val shared = rivals[raw] ?: return@mapNotNull null
            // Rule 0 has left over who is exactly like several: the id must not give one of those to somebody else.
            val isTaken = rivals.keys.any { it.identity.content == card.identity.content } || others.keys.any { it.identity.content == raw.identity.content }
            if (isTaken || rivals.values.any { it > shared } || others.values.any { it > shared }) null else card to raw
        }.forEach { (card, raw) -> if (raw in freeRaws) match(card, raw) }
    }

    /** Rule b. */
    private fun byTraits() {
        // Each match can make another one clear.
        do {
            val before = freeCards.size
            for (card in freeCards.toList()) {
                val raw = candidates(card).best() ?: continue
                if (candidates(raw).best() === card) match(card, raw)
            }
        } while (freeCards.size < before)
        val left = freeCards.associateWith { candidates(it).keys }.filterValues { it.isNotEmpty() }
        left.keys.forEach(::giveUp)
        // Nor may a weaker rule give them to somebody else.
        left.values.flatten().let {
            contested += it
            freeRaws -= it.toSet()
        }
    }

    /** The only one with the highest number, if there is one. */
    private fun <T> Map<T, Int>.best(): T? {
        val most = values.maxOrNull() ?: return null
        return entries.singleOrNull { it.value == most }?.key
    }

    /** Rule c. */
    private fun byIdAndName() {
        for (card in freeCards.toList()) {
            val raw = sameId(card) ?: continue
            if (card.identity.name == null || card.identity.name != raw.identity.name) continue
            if (raw in freeRaws) match(card, raw) else if (raw in contested) giveUp(card)
        }
    }

    /** Rule d. */
    private fun byIdAndNumber() {
        fun count(all: List<Identity>, keys: (Identity) -> Collection<String>) =
            all.flatMap { one -> keys(one).map { one.account to it } }.groupingBy { it }.eachCount()
        val cardNames = count(cards.map { it.identity }) { listOfNotNull(it.name) }
        val rawNames = count(presents.map { it.identity }) { listOfNotNull(it.name) }
        val cardNumbers = count(cards.map { it.identity }) { it.reach }
        val rawNumbers = count(presents.map { it.identity }) { it.reach }
        for (card in freeCards.toList()) {
            val own = card.identity
            // One that has been matched is somebody else for sure.
            val raw = sameId(card)?.takeIf { it in freeRaws || it in contested } ?: continue
            val shared = own.reach intersect raw.identity.reach
            if (shared.isEmpty()) continue
            val isNameElsewhere = own.name != null && (own.account to own.name) in rawNames || raw.identity.name?.let { (own.account to it) in cardNames } == true
            val isOnlyOne = raw in freeRaws && !isNameElsewhere && shared.all { cardNumbers[own.account to it] == 1 && rawNumbers[own.account to it] == 1 }
            if (isOnlyOne) {
                match(card, raw)
                renamed += card.index
            } else {
                giveUp(card)
            }
        }
    }

    /** Those whom a namesake on the phone could be, although there is no number to tell. */
    private fun namesakes() {
        fun key(identity: Identity) = identity.name?.let { identity.account to it }
        val left = freeRaws + contested
        val names = left.mapNotNull { key(it.identity) }.toSet()
        val namesWithoutNumber = left.filter { it.identity.reach.isEmpty() }.mapNotNull { key(it.identity) }.toSet()
        // They have nothing but a photo.
        val nameless = left.filter { it.identity.content.isEmpty() && it.hasPhoto }.map { it.identity.account }.toSet()
        for (card in freeCards.toList()) {
            val own = card.identity
            val isNamesake = key(own) in if (own.reach.isEmpty()) names else namesWithoutNumber
            if (isNamesake || own.content.isEmpty() && own.account in nameless) giveUp(card)
        }
    }

    private fun elsewhere(): Map<Int, List<AccountRef>> {
        // One that another card stands for was there already when the copy was made.
        val matched = raws.values.map { it.id }.toSet()
        val accounts: Map<Any, List<AccountRef>> = presents.filter { it.raw.id !in matched }
            .flatMap { raw -> raw.identity.traits.map { it to raw.raw.account } }.groupBy({ it.first }, { it.second })
        return freeCards.associate { card -> card.index to card.identity.traits.flatMap { accounts[it].orEmpty() }.distinct().minus(setOfNotNull(card.identity.account)) }
            .filterValues { it.isNotEmpty() }
    }
}

/** The name in the form in which it is compared; that of the company or the nickname if there is none, or else null. */
private fun nameKey(rows: List<DataRow>): String? = listOf(MimeTypes.NAME, MimeTypes.ORGANIZATION, MimeTypes.NICKNAME).firstNotNullOfOrNull { kind ->
    val named = rows.filter { it.mimeType == kind }.firstNotNullOfOrNull { titleOf(listOf(it)) } ?: return@firstNotNullOfOrNull null
    // The kind belongs to it: a person who is called like a company is not the company.
    kind + ":" + named.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)
}
