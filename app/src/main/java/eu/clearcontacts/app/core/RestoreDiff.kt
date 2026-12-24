package eu.clearcontacts.app.core

import java.io.ByteArrayOutputStream

/** One Raw contact in a Safety copy: [card] without photo rows, and the [photoHash] of the [photo] that is shown, if there is one. */
data class SafetyCard(val card: Card, val photo: String?) {
    /** Whether it says which Raw contact it is; if not, the file was damaged. */
    val isWhole get() = card.meta?.account != null && card.meta.rawId != null
}

/** A photo on the phone: the [photoHash] of what is [stored], and of the photos it was made from, as far as the app has written them. */
data class PhotoHash(val stored: String, val origins: Set<String> = emptySet()) {
    fun isSame(hash: String?) = hash == stored || hash in origins
}

/** The photo as it is [now] and as it was [then], as [photoHash]; null for none, and [now] also for one that cannot be read. */
data class PhotoChange(val now: String?, val then: String?)

/**
 * What restoring does to the Links of a Raw contact, by the titles of the others. It is linked again [with] those that are
 * on the phone, and with those that are missing too [ifChosen]. The [others] were not linked with it in the copy; they
 * are now, or will be because one of [with] is linked with them; [otherIds] are their Raw contacts. No Link is ever separated.
 */
data class LinkChange(
    val with: List<String> = emptyList(),
    val ifChosen: List<String> = emptyList(),
    val others: List<String> = emptyList(),
    val otherIds: Set<Long> = emptySet(),
)

/** A Raw contact that is not as in the Safety copy, where its [card] is at the place [index]. */
sealed interface Difference {
    val index: Int
    val card: Card
    val link: LinkChange

    /** It is not on the phone; [photo] is the hash of the one it had. The Accounts [existsIn] hold the same person, though. */
    data class Missing(
        override val index: Int,
        override val card: Card,
        val photo: String?,
        override val link: LinkChange,
        val existsIn: List<AccountRef> = emptyList(),
    ) : Difference

    /**
     * It is on the phone as [current]. [changes] bring its rows back to the copy, without the [photo]; [starred] is null
     * if that is as it was. If it [isRenamed], see [CardMatches.renamed], it could also be somebody else.
     */
    data class Changed(
        override val index: Int,
        override val card: Card,
        val current: RawContact,
        val changes: List<RowChange>,
        val starred: Boolean? = null,
        val photo: PhotoChange? = null,
        override val link: LinkChange = LinkChange(),
        val isRenamed: Boolean = false,
    ) : Difference
}

/** [rawIds] are the Raw contacts that cards were found to be, by the place of the card; for [unclear] and [renamed] see [CardMatches]. */
class RestoreDiff(val differences: List<Difference>, val rawIds: Map<Int, Long>, val unclear: Set<Int>, val renamed: Set<Int> = emptySet())

/** The photos of Raw contacts by their ids, or null if one cannot be read. Those without a photo are not in here. */
typealias PhotoHashes = Map<Long, PhotoHash?>

/**
 * What is missing or different on the phone, compared with a Safety copy, in the order of the copy. What is newer than
 * the copy is not in here, and neither is anything that a card cannot hold: see [changedFrom].
 */
fun restoreDiff(copy: List<SafetyCard>, current: List<Contact>, matches: CardMatches, photos: PhotoHashes): RestoreDiff {
    val contactOf = current.flatMap { contact -> contact.raws.map { it.id to contact } }.toMap()
    val groups = copy.indices.filter { copy[it].linkGroup != null }.groupBy { copy[it].linkGroup }

    // There is nothing to restore of a card that holds nothing.
    fun isMissing(index: Int) = index !in matches.raws && index !in matches.unclear &&
        copy[index].let { it.isWhole && (it.card.rows.isNotEmpty() || it.photo != null) }

    fun link(index: Int): LinkChange {
        val mates = copy[index].linkGroup?.let(groups::getValue).orEmpty() - index
        val own = matches.raws[index]?.let { contactOf[it.id] }
        val present = mates.mapNotNull { matches.raws[it] }
        val apart = present.filter { own == null || contactOf[it.id] !== own }
        val known = (present + listOfNotNull(matches.raws[index])).map { it.id }.toSet()
        val contacts = (listOfNotNull(own) + apart.mapNotNull { contactOf[it.id] }).distinctBy { it.id }
        val others = contacts.flatMap { it.raws }.filter { it.id !in known }
        return LinkChange(
            with = apart.map { it.title },
            ifChosen = if (own == null) mates.filter(::isMissing).map { titleOf(copy[it].card.rows).orEmpty() } else emptyList(),
            others = others.map { it.title },
            otherIds = others.map { it.id }.toSet(),
        )
    }

    val differences = copy.mapIndexedNotNull { index, before ->
        val raw = matches.raws[index]
        when {
            raw != null -> {
                val link = link(index)
                (changedFrom(index, before, raw, photos) ?: Difference.Changed(index, before.card, raw, emptyList()).takeIf { link.with.isNotEmpty() })
                    ?.copy(link = link, isRenamed = index in matches.renamed)
            }
            isMissing(index) -> Difference.Missing(index, before.card, before.photo, link(index), matches.elsewhere[index].orEmpty())
            else -> null
        }
    }
    return RestoreDiff(differences, matches.raws.mapValues { it.value.id }, matches.unclear, matches.renamed)
}

private val SafetyCard.linkGroup get() = card.meta?.linkGroup
private val RawContact.title get() = titleOf(rows).orEmpty()

/**
 * What brings [current] back to what the card [before] at the place [index] holds, or null if there is nothing to do;
 * Links are left out. [current] is compared as a card would hold it, so that neither the values that a vCard changes nor
 * the rows and columns that it has no place for count as a difference. Those stay as they are.
 */
fun changedFrom(index: Int, before: SafetyCard, current: RawContact, photos: PhotoHashes): Difference.Changed? {
    val changes = rowChanges(before.card.rows, current)
    val starred = before.card.meta?.starred?.takeIf { it != current.starred }
    val photo = photoChange(before, current.id, photos)
    return if (changes.isEmpty() && starred == null && photo == null) null else Difference.Changed(index, before.card, current, changes, starred, photo)
}

private fun photoChange(before: SafetyCard, rawId: Long, photos: PhotoHashes): PhotoChange? {
    if (rawId !in photos) return before.photo?.let { PhotoChange(now = null, then = it) }
    val now = photos[rawId]
    // A thumbnail is only better than nothing, and without its hash nobody knows whether the photo is another one.
    if (before.card.meta?.photoIncomplete == true || now == null || now.isSame(before.photo)) return null
    return PhotoChange(now.stored, before.photo)
}

/**
 * Whether the user, who has agreed to this, has thereby agreed to [now], the same comparison made later. There may be
 * less left to do, but nothing new, and nothing that is replaced or removed may have another value than the one shown.
 */
fun Difference.Changed.allows(now: Difference.Changed): Boolean {
    fun value(raw: RawContact, change: RowChange) = when (change) {
        is RowChange.Insert -> null
        is RowChange.Update -> raw.rows.first { it.id == change.row.id }.values
        is RowChange.Delete -> raw.rows.first { it.id == change.rowId }.values
    }
    return index == now.index && current.id == now.current.id && current.account == now.current.account &&
        now.changes.all { it in changes && value(current, it) == value(now.current, it) } &&
        (now.starred == null || now.starred == starred) && (now.photo == null || now.photo == photo)
}

// --- Rows ---

/** Whether [raw], which has the id of this card, is still what the card holds; the star and the photo do not count. */
fun SafetyCard.isStill(raw: RawContact): Boolean =
    card.meta?.account == raw.account && changedFrom(0, this, raw, emptyMap())?.changes.isNullOrEmpty()

/**
 * Whether [raw], which has the id of this card, can be the same one, perhaps changed: it is in the same Account and has the same
 * name, or a number or email address of it. The id alone proves nothing, because Android may have numbered the contacts anew.
 */
fun SafetyCard.canBe(raw: RawContact): Boolean {
    fun reach(rows: List<DataRow>) = rows.filter { it.mimeType == MimeTypes.PHONE || it.mimeType == MimeTypes.EMAIL }.mapNotNull { it.values[1] }
    val title = titleOf(card.rows)
    return isStill(raw) || card.meta?.account == raw.account &&
        (title != null && title == titleOf(raw.rows) || reach(raw.rows).any { it in reach(card.rows) })
}

/** What counts of a row. Android moves the primary mark by itself, for example when that row is deleted; the default one is the user's choice. */
private data class RowContent(val mimeType: String, val values: Map<Int, String>, val isDefault: Boolean)

private val DataRow.content get() = RowContent(mimeType, values, isSuperPrimary)

/** What [rows] hold apart from photos, in any order: the content and how often it is there. */
internal fun contentOf(rows: List<DataRow>): Map<Any, Int> = rows.filter { it.mimeType != MimeTypes.PHOTO }.groupingBy { it.content as Any }.eachCount()

/** The rows of this Raw contact, or only [rows], as a card would hold them; without photos. */
internal fun RawContact.asCardRows(rows: List<DataRow> = this.rows): List<DataRow> {
    val out = ByteArrayOutputStream()
    // With the meta lines a card without rows is not a broken one.
    VCards.write(listOf(copy(rows = rows.filter { it.mimeType != MimeTypes.PHOTO })), out, withMeta = true)
    return VCards.read(out.toByteArray().inputStream()).cards.singleOrNull()?.rows.orEmpty()
}

/** Kinds of which a Contact has just one, as a rule, so that another value has taken the place of the old one. */
private val SINGLE = setOf(MimeTypes.NAME, MimeTypes.NOTE, MimeTypes.ORGANIZATION)

/** A row of the Raw contact and what a card holds of it. */
private class Held(val row: DataRow, val asCard: DataRow)

private fun rowChanges(before: List<DataRow>, current: RawContact): List<RowChange> {
    if (contentOf(before) == contentOf(current.asCardRows())) return emptyList()
    // Row by row, to know which one is which. A card holds only one name.
    val name = writtenName(current.rows)
    val now = current.rows.filter { it.mimeType != MimeTypes.PHOTO && (it.mimeType != MimeTypes.NAME || it === name) }
        .mapNotNullTo(mutableListOf()) { row -> current.asCardRows(listOf(row)).firstOrNull { it.mimeType == row.mimeType }?.let { Held(row, it) } }
    val then = before.filterTo(mutableListOf()) { it.mimeType != MimeTypes.PHOTO }
    val updates = mutableListOf<RowChange>()

    fun pair(isSame: (DataRow, DataRow) -> Boolean) = then.removeAll { old ->
        val held = now.firstOrNull { it.asCard.mimeType == old.mimeType && isSame(it.asCard, old) } ?: return@removeAll false
        now -= held
        if (held.asCard.content != old.content) updates += RowChange.Update(held.backTo(old))
        true
    }
    fun type(row: DataRow) = row.values[2] to row.values[3]
    pair { now, old -> now.content == old.content }
    pair { now, old -> now.mainValue == old.mainValue && type(now) == type(old) }
    pair { now, old -> now.mainValue == old.mainValue }
    pair { now, old -> type(now) == type(old) || now.mimeType in SINGLE }
    // Inserts last, because a new default row takes that mark from the others.
    // Without the first name a card would hold the next one, which would then be there instead of none.
    val isNameGone = now.any { it.row === name }
    val gone = now.map { it.row } + current.rows.filter { isNameGone && it !== name && writtenName(listOf(it)) != null }
    return gone.map { RowChange.Delete(it.id) } + updates + then.map { RowChange.Insert(it) }
}

/** The value itself, whatever it is called. An address may have no text but only parts. */
private val DataRow.mainValue: Any? get() = values[1] ?: if (mimeType == MimeTypes.ADDRESS) (4..10).map { values[it] } else null

/** The row with the values of [old] wherever a card holds others now; all other columns stay. */
private fun Held.backTo(old: DataRow): DataRow {
    val values = row.values.toMutableMap()
    for (column in asCard.values.keys + old.values.keys) {
        val value = old.values[column]
        if (value != asCard.values[column]) if (value == null) values -= column else values[column] = value
    }
    return if (asCard.isSuperPrimary == old.isSuperPrimary) row.copy(values = values)
    else row.copy(values = values, isPrimary = old.isPrimary, isSuperPrimary = old.isSuperPrimary)
}
