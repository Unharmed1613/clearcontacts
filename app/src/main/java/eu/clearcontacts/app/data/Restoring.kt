package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.Difference
import eu.clearcontacts.app.core.PhotoHash
import eu.clearcontacts.app.core.PhotoHashes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RestoreDiff
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.SafetyCard
import eu.clearcontacts.app.core.matchCards
import eu.clearcontacts.app.core.photoHash
import eu.clearcontacts.app.core.photos
import eu.clearcontacts.app.core.restoreDiff
import eu.clearcontacts.app.core.shownPhoto
import eu.clearcontacts.app.core.titleOf
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * A Safety copy next to what is on the phone. [broken] is the number of [cards] that are damaged, [links] are the ids of the
 * Raw contacts of each Contact on the phone.
 */
class Comparison(val cards: List<SafetyCard>, val broken: Int, val diff: RestoreDiff, val accounts: List<AccountInfo>, val links: List<Set<Long>>) {
    /** What can be restored, and missing contacts whose Account is gone: they are only shown, with that reason. */
    val offered: List<Difference>

    /** The number of differences in Accounts that take no changes. */
    val notWritable: Int

    /** The titles of those that fit several Contacts, so that nobody can tell what has become of them. */
    val unclear: List<String> = diff.unclear.sorted().map { titleOf(cards[it].card.rows).orEmpty() }

    init {
        val readOnly = accounts.filterNot { it.writable }.map { it.ref }.toSet()
        val (kept, others) = diff.differences.partition { it.account in readOnly }
        offered = others
        notWritable = kept.size
    }
}

/** The Account that the Raw contact belongs to, on the phone or in the copy. */
val Difference.account: AccountRef?
    get() = when (this) {
        is Difference.Changed -> current.account
        is Difference.Missing -> card.meta?.account
    }

/** Where a missing Raw contact can be created again. */
sealed interface Place {
    data class Ready(val account: AccountRef) : Place

    /** Its Account takes no new Contacts right now; the user has to choose another one. */
    data object Locked : Place

    /** Its Account is not on this phone any more. */
    data object Gone : Place
}

/** Where a Raw contact of [account], one of [accounts] if it still exists, can be created again. */
fun placeFor(account: AccountRef?, accounts: List<AccountInfo>): Place {
    val info = accounts.firstOrNull { it.ref == account }
        // Phones that have a name for their Device account take this for it too.
        ?: accounts.firstOrNull { it.kind == AccountKind.DEVICE && account == AccountRef(null, null) }
    return when {
        info == null -> Place.Gone
        info.acceptsNew -> Place.Ready(info.ref)
        info.kind == AccountKind.SYNCED -> Place.Gone
        else -> Place.Locked
    }
}

/** Which Contact a Raw contact belongs to, and what that is called; empty if it has no name. */
data class Head(val contactId: Long, val title: String)

/** What restoring needs of the Safety copies and the phone, apart from creating Contacts. All of it can throw. */
interface RestoreAccess {
    /** Compares [copy] with the phone's contacts. [withPhotos] can be left out, because all of them have to be read for it. */
    suspend fun compare(copy: SafetyCopy, withPhotos: Boolean): Comparison

    /** The Raw contact [rawId] as it is now, with the blobs of its photos; null if it is gone. */
    suspend fun load(rawId: Long): RawContact?

    /** The photo that [raw] shows; it comes from [load] and has one. Null if that cannot be read. */
    suspend fun photo(raw: RawContact): PhotoHash?

    /** The ids of all Raw contacts that are linked with [rawId], and itself; none if it is gone. */
    suspend fun linkedWith(rawId: Long): Set<Long>

    /** All Raw contacts on the phone, by their ids. */
    suspend fun heads(): Map<Long, Head>

    /** See [SafetyCopies.photos]. */
    fun photos(copy: SafetyCopy, indexes: Set<Int>): Flow<Pair<Int, ByteArray>>

    suspend fun update(raw: RawContact, changes: List<RowChange>, starred: Boolean?): WriteResult

    suspend fun link(rawIds: List<Long>): WriteResult

    /** Separates the Raw contact [rawId] from the [others], whose own Links stay. */
    suspend fun separate(rawId: Long, others: Set<Long>): WriteResult

    /** The photo with the hash [hash] was written to the Raw contact [rawId]. */
    suspend fun photoWritten(rawId: Long, hash: String)
}

/** The real one. [origins] tells which photos on the phone come from a copy. */
class Restoring(
    private val copies: SafetyCopies,
    private val reader: ContactReader,
    private val writer: ContactWriter,
    private val accounts: Accounts,
    private val origins: PhotoOrigins,
    private val countryCode: () -> String,
) : RestoreAccess {
    override suspend fun compare(copy: SafetyCopy, withPhotos: Boolean): Comparison = withContext(Dispatchers.Default) {
        val content = copies.read(copy)
        try {
            compare(content, withPhotos)
        } catch (_: ContactsChangedException) {
            // A sync, perhaps, which is over by now.
            compare(content, withPhotos)
        }
    }

    private suspend fun compare(content: SafetyContent, withPhotos: Boolean): Comparison {
        val contacts = reader.loadAll()
        val matches = matchCards(content.cards, contacts.flatMap { it.raws }, countryCode())
        val matched = matches.raws.values.map { it.id }.toSet()
        val photos = contacts.fold(mutableMapOf<Long, PhotoHash?>()) { photos, contact ->
            val parts = contact.raws.filter { it.id in matched && it.photos.isNotEmpty() }
            if (parts.isNotEmpty()) photos += if (withPhotos) photosOf(contact.copy(raws = parts)) else parts.associate { it.id to null }
            photos
        }
        val broken = content.broken + content.cards.count { !it.isWhole }
        val links = contacts.map { contact -> contact.raws.map { it.id }.toSet() }
        return Comparison(content.cards, broken, restoreDiff(content.cards, contacts, matches, photos), accounts.all(), links)
    }

    private suspend fun photosOf(contact: Contact): PhotoHashes {
        currentCoroutineContext().ensureActive()
        return reader.withThumbnails(contact).raws.filter { it.shownPhoto != null }.associate { it.id to photo(it) }
    }

    override suspend fun photo(raw: RawContact): PhotoHash? = reader.fullPhoto(raw)?.photoHash()?.let { PhotoHash(it, origins.of(it)) }

    override suspend fun load(rawId: Long): RawContact? = parts(rawId).firstOrNull { it.id == rawId }

    override suspend fun linkedWith(rawId: Long): Set<Long> = parts(rawId).map { it.id }.toSet()

    private suspend fun parts(rawId: Long): List<RawContact> = when (val read = reader.loadByRaw(rawId)) {
        is ContactRead.Found -> read.contact.raws
        ContactRead.Gone -> emptyList()
        ContactRead.Failed -> throw IOException("A contact cannot be read")
    }

    override suspend fun heads() = reader.loadHeads()

    override fun photos(copy: SafetyCopy, indexes: Set<Int>) = copies.photos(copy, indexes)

    override suspend fun update(raw: RawContact, changes: List<RowChange>, starred: Boolean?) = writer.update(raw, changes, starred)

    override suspend fun link(rawIds: List<Long>) = writer.setLinked(rawIds, linked = true)

    override suspend fun separate(rawId: Long, others: Set<Long>): WriteResult {
        // One by one: all at once would also separate them from each other.
        for (other in others) writer.setLinked(listOf(rawId, other), linked = false).let { if (it !is WriteResult.Done) return it }
        return WriteResult.Done(rawId)
    }

    override suspend fun photoWritten(rawId: Long, hash: String) {
        val stored = load(rawId)?.let { reader.fullPhoto(it) }?.photoHash() ?: return
        origins.remember(stored, hash)
    }
}
