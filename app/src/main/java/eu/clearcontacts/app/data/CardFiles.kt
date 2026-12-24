package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.Card
import eu.clearcontacts.app.core.CardMeta
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.SafetyCard
import eu.clearcontacts.app.core.VCards
import eu.clearcontacts.app.core.photoHash
import eu.clearcontacts.app.core.shownPhoto
import eu.clearcontacts.app.core.withBestPhoto
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/** All of a file but the photos themselves. [broken] is only more than 0 if the file was damaged after it was made. */
data class SafetyContent(val cards: List<SafetyCard>, val broken: Int)

/**
 * Writes Contacts to files that clearcontacts reads again itself, with the lines of [CardMeta], and checks what was written.
 *
 * The photos come one Contact at a time, so that they need not fit into memory: [withThumbnails] adds the blobs of the photo
 * rows, and [fullPhoto] gives the photo of a Raw contact as large as there is one, or null if it cannot be read.
 * [through] is for tests, which damage there what is written.
 */
class CardFiles(
    private val withThumbnails: suspend (Contact) -> Contact,
    private val fullPhoto: suspend (RawContact) -> ByteArray?,
    private val onProblem: (String, Exception) -> Unit = ::logProblem,
    private val through: (OutputStream) -> OutputStream = { it },
) {
    constructor(reader: ContactReader) : this(reader::withThumbnails, reader::fullPhoto)

    /** Writes [contacts] to [file], syncs it to disk and reads it back. Throws unless it holds exactly them. */
    suspend fun write(contacts: List<Contact>, file: File) = writeChecked(file) { add ->
        for (contact in contacts) {
            currentCoroutineContext().ensureActive()
            val incomplete = mutableSetOf<Long>()
            val raws = withThumbnails(contact).raws.map { raw -> withPhoto(raw, onIncomplete = { incomplete += raw.id }) }
            // Only has a meaning within this file.
            add(raws, if (raws.size > 1) contact.id.toString() else null, incomplete)
        }
    }

    /** Writes only the cards of [from] at the places [indexes] to the new file [to], with all that they hold, and checks it like [write]. */
    suspend fun copy(from: File, indexes: Set<Int>, to: File) {
        val cards = mutableListOf<Card>()
        var index = 0
        val broken = readCards(from) { if (index++ in indexes) cards += it }
        if (broken > 0 || cards.size != indexes.size) throw IOException("${cards.size} of ${indexes.size} cards, $broken broken")
        writeChecked(to) { add ->
            for (card in cards) {
                val meta = card.meta
                val account = meta?.account
                val rawId = meta?.rawId
                if (account == null || rawId == null) throw IOException("A card does not say whose it is")
                val raw = RawContact(rawId, account, sourceId = null, version = 0, meta.starred, card.rows)
                add(listOf(raw), meta.linkGroup, if (meta.photoIncomplete) setOf(rawId) else emptySet())
            }
        }
    }

    private suspend fun writeChecked(file: File, addAll: suspend (add: (List<RawContact>, link: String?, incomplete: Set<Long>) -> Unit) -> Unit) = withContext(Dispatchers.IO) {
        val written = mutableListOf<WrittenCard>()
        val digest = sha256()
        FileOutputStream(file).use { disk ->
            DigestOutputStream(through(disk.buffered()), digest).use { out ->
                addAll { raws, link, incomplete ->
                    VCards.write(raws, out, withMeta = true, linkGroup = { link }, isPhotoIncomplete = { it.id in incomplete })
                    raws.mapTo(written) { WrittenCard(it, link, it.id in incomplete) }
                }
                out.flush()
                disk.fd.sync()
            }
        }
        verify(file, written, digest.digest())
    }

    /** [raw] with the best photo there is. One that cannot be read must not prevent every Bulk change for good. */
    private suspend fun withPhoto(raw: RawContact, onIncomplete: () -> Unit): RawContact {
        val shown = raw.shownPhoto ?: return raw
        val full = fullPhoto(raw)
        val best = raw.withBestPhoto(full)
        val blob = best.rows.first { it.id == shown.id }.blob
        if (blob == null || blob !== full) onIncomplete()
        when {
            blob == null -> onProblem("A photo cannot be read and is missing in the copy", IOException())
            blob !== full -> onProblem("A photo cannot be read or is too large; the copy has its thumbnail", IOException())
        }
        return best
    }

    /** Throws unless [file] holds exactly what was [written], with the SHA-256 [hash], and that can be read as the same cards in the same order. */
    private suspend fun verify(file: File, written: List<WrittenCard>, hash: ByteArray) {
        var count = 0
        val digest = sha256()
        val broken = readCards(file, digest) { card ->
            if (written.getOrNull(count)?.isIn(card) != true) throw IOException("Card $count is not the one that was written")
            count++
        }
        if (broken > 0 || count != written.size) throw IOException("$count of ${written.size} cards, $broken broken")
        if (!digest.digest().contentEquals(hash)) throw IOException("Other bytes than those that were written")
    }

    /** What [file] holds, without the photos; [photos] gives those. Throws an [IOException] if it cannot be read. */
    suspend fun read(file: File): SafetyContent {
        val cards = mutableListOf<SafetyCard>()
        val broken = readCards(file) { card ->
            val rows = card.rows.filter { it.mimeType != MimeTypes.PHOTO }
            cards += SafetyCard(card.copy(rows = rows), card.shownPhoto()?.photoHash())
        }
        return SafetyContent(cards, broken)
    }

    /**
     * The photos of those cards of [file] whose places in [SafetyContent.cards] are in [indexes], each with its place
     * and in that order. Only one or two are in memory at a time, so they should not be collected in a list.
     */
    fun photos(file: File, indexes: Set<Int>): Flow<Pair<Int, ByteArray>> = channelFlow {
        var index = 0
        readCards(file) { card ->
            val place = index++
            if (place in indexes) card.shownPhoto()?.let { sendFromReader(place to it) }
        }
    }.buffer(Channel.RENDEZVOUS).flowOn(Dispatchers.IO)

    /** Hands the cards of [file] to [onCard] one by one and returns the number of broken ones. */
    suspend fun readCards(file: File, digest: MessageDigest? = null, onCard: (Card) -> Unit): Int = withContext(Dispatchers.IO) {
        file.inputStream().use { input ->
            // Reads to the end of the file, so the digest covers all of it.
            VCards.read(if (digest == null) input else DigestInputStream(input, digest)) { card ->
                ensureActive()
                onCard(card)
            }
        }
    }
}

/** What has to be found again of [raw], without keeping its photos. */
internal class WrittenCard(raw: RawContact, link: String?, isPhotoIncomplete: Boolean = false) {
    private val meta = CardMeta(raw.account, raw.starred, link, raw.id, isPhotoIncomplete)

    /** In the order of the rows, as in the file; [RawContact.photos] has another one. */
    private val photos = raw.rows.photoHashes()

    /** The other rows are not compared, because a vCard changes the form of some values. */
    fun isIn(card: Card) = card.meta == meta && card.rows.photoHashes() == photos
}

/** Makes the new names of files in this folder last through a power failure. Not every file system can do that. */
internal fun File.syncFolder() = try {
    FileChannel.open(toPath(), StandardOpenOption.READ).use { it.force(true) }
} catch (_: IOException) {
    // The files themselves are safe, and renaming has worked.
}

private fun sha256(): MessageDigest = MessageDigest.getInstance("SHA-256")

private fun List<DataRow>.photoHashes(): List<String> = filter { it.mimeType == MimeTypes.PHOTO }.mapNotNull { it.blob?.photoHash() }

/** The photo that Android showed, see [RawContact.shownPhoto]. */
private fun Card.shownPhoto(): ByteArray? =
    rows.filter { it.mimeType == MimeTypes.PHOTO && it.blob != null }.maxByOrNull { it.isPrimary }?.blob
