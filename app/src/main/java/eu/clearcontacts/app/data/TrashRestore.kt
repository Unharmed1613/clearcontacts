package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Difference
import eu.clearcontacts.app.core.LinkChange
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RestoreDiff
import eu.clearcontacts.app.core.canBe
import java.io.IOException

/**
 * All parts of [entry] that are not on the phone any more, as missing ones. Only those of [present], by the place of the
 * card, are: they have the very id that was deleted. Somebody with the same name and numbers is somebody else and must not be
 * changed. A part whose Account takes no new Contacts goes to [target]. [links] are the Raw contacts of each Contact on the phone.
 */
fun trashComparison(entry: TrashEntry, present: Map<Int, RawContact>, accounts: List<AccountInfo>, links: List<Set<Long>>, target: AccountRef?): Comparison {
    val cards = entry.cards.mapIndexed { index, card ->
        val meta = card.card.meta
        if (index in present || target == null || meta == null || placeFor(meta.account, accounts) is Place.Ready) card
        else card.copy(card = card.card.copy(meta = meta.copy(account = target)))
    }
    val rawIds = present.mapValues { it.value.id }
    val linkedToo = links.filter { contact -> contact.any { it in rawIds.values } }.flatten().toSet() - rawIds.values.toSet()
    val missing = cards.withIndex().filter { (index, card) -> index !in present && (card.card.rows.isNotEmpty() || card.photo != null) }
        .map { (index, card) -> Difference.Missing(index, card.card, card.photo, LinkChange(otherIds = linkedToo)) }
    return Comparison(cards, broken = 0, RestoreDiff(missing, rawIds, unclear = emptySet()), accounts, links)
}

/** Whether an Account has to be chosen first, because that of a part that is not [present] is gone, locked or read-only. */
fun needsTarget(entry: TrashEntry, present: Set<Int>, accounts: List<AccountInfo>): Boolean =
    entry.cards.withIndex().any { (index, card) -> index !in present && placeFor(card.card.meta?.account, accounts) !is Place.Ready }

/** What came of restoring an entry. [firstRawId] is the first Raw contact that was created, or null if there is none. */
class PutBack(val result: BulkResult, val firstRawId: Long?)

/** Takes Contacts out of the Trash again, or deletes them for good. They are always created anew and never take the place of others. */
class TrashRestore(
    private val store: CardStore,
    private val phone: RestoreAccess,
    private val accounts: suspend () -> List<AccountInfo>,
    private val bulk: BulkActions,
    private val history: History,
    private val onProblem: (String, Exception) -> Unit = ::logProblem,
) {
    /** See the other [needsTarget]. Throws if the phone's contacts cannot be read. */
    suspend fun needsTarget(entry: TrashEntry): Boolean = needsTarget(entry, present(entry).keys, accounts())

    private suspend fun present(entry: TrashEntry): Map<Int, RawContact> =
        entry.cards.mapIndexedNotNull { index, card -> card.card.meta?.rawId?.let { phone.load(it) }?.takeIf(card::canBe)?.let { index to it } }.toMap()

    /**
     * Creates the parts of [entry] again. What has worked leaves the Trash, the rest stays there, and
     * so does what came back without its photo, which is nowhere else. It fails, and nothing is
     * changed, if another Bulk change is running, the phone's contacts cannot be read, or the entry is gone or damaged.
     */
    suspend fun putBack(entry: TrashEntry, target: AccountRef?): Result<PutBack> {
        if (!entry.isReadable) return Result.failure(IOException("The entry is damaged"))
        val from = SafetyCopy(entry.kept.file, entry.kept.at, Reason.RESTORE, contacts = 1)
        var present = emptySet<Int>()
        val restored = sortedMapOf<Int, Long>()
        val withoutPhoto = mutableSetOf<Int>()
        val result = bulk.putBack(
            from,
            compare = {
                val raws = present(entry).also { present = it.keys }
                val links = phone.heads().entries.groupBy({ it.value.contactId }, { it.key }).values.map { it.toSet() }
                trashComparison(entry, raws, accounts(), links, target)
            },
            onRestored = { index, rawId, hasLostPhoto ->
                restored[index] = rawId
                if (hasLostPhoto) withoutPhoto += index
            },
        ).getOrElse { return Result.failure(it) }
        for ((index, rawId) in restored) entry.cards[index].card.meta?.rawId?.let { history.follow(it, rawId) }
        if (restored.isNotEmpty()) tidyUp(entry, done = present + restored.keys - withoutPhoto)
        return Result.success(PutBack(result, restored.values.firstOrNull()))
    }

    private suspend fun tidyUp(entry: TrashEntry, done: Set<Int>) {
        // There is nothing to restore of a part that holds nothing.
        val left = entry.cards.indices.filter { it !in done && entry.cards[it].run { card.rows.isNotEmpty() || photo != null } }.toSet()
        if (left.isEmpty()) return store.remove(listOf(entry.kept))
        store.keepOnly(entry.kept, left).onFailure { if (it is Exception) onProblem("Leaving a part in the trash failed", it) }
    }

    /** There is no way back from this. What the history has of these Contacts goes as well. */
    suspend fun deleteForGood(entries: Collection<TrashEntry>) {
        store.remove(entries.map { it.kept })
        history.forget(entries.flatMap { it.rawIds + it.kept.key }.toSet())
    }
}
