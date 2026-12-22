package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Card
import eu.clearcontacts.app.core.CardMeta
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.VCards
import eu.clearcontacts.app.core.photoHash
import eu.clearcontacts.app.core.photos
import eu.clearcontacts.app.core.shownPhoto
import eu.clearcontacts.app.core.withBestPhoto
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The Bulk change that a Safety copy was made for. The names are part of the file names. */
enum class Reason { IMPORT, MERGE, MOVE, RESTORE }

/** [contacts] counts Contacts as the user sees them, so a Link is one. */
data class SafetyCopy(val file: File, val createdAt: Instant, val reason: Reason, val contacts: Int)

/** One Raw contact in a Safety copy: [card] without photo rows, and the [photoHash] of the [photo] that is shown, if there is one. */
data class SafetyCard(val card: Card, val photo: String?)

/** All of a Safety copy but the photos themselves. [broken] is only more than 0 if the file was damaged after it was made. */
data class SafetyContent(val cards: List<SafetyCard>, val broken: Int)

/** The newest copies that stay; one that is being restored stays in addition. */
private const val KEPT = 3

private const val UNFINISHED = ".tmp"

/** A running number, the time, the reason and the number of Contacts. The number gives the order, as clocks can be set back. */
private val FILE_NAME = Regex("""(\d{1,18})-(\d{1,15})-([A-Z]+)-(\d{1,9})\.vcf""")

/**
 * The Safety copies in [dir]. There may only be one object for a folder.
 *
 * [load] gives the Contacts of all Accounts, also of hidden ones, and throws if it cannot. Their photos come one
 * Contact at a time, so that they need not fit into memory: [withThumbnails] adds the blobs of the photo rows, and
 * [fullPhoto] gives the photo of a Raw contact as large as there is one, or null if it cannot be read.
 * [through] is for tests, which damage there what is written.
 */
class SafetyCopies(
    private val dir: File,
    private val load: suspend () -> List<Contact>,
    private val withThumbnails: suspend (Contact) -> Contact,
    private val fullPhoto: suspend (RawContact) -> ByteArray?,
    private val onProblem: (String, Exception) -> Unit = ::logProblem,
    private val now: () -> Instant = Instant::now,
    private val through: (OutputStream) -> OutputStream = { it },
) {
    constructor(dir: File, reader: ContactReader) : this(dir, reader::loadAll, reader::withThumbnails, reader::fullPhoto)

    /** One copy at a time: they share the unfinished file, and each deletes older ones. */
    private val turn = Mutex()

    /**
     * Copies all Contacts and deletes the oldest copies, but never [keep]. The copy has been read back and is
     * complete when this returns; if it fails or is cancelled, the older ones are as they were.
     */
    suspend fun create(reason: Reason, keep: SafetyCopy? = null): Result<SafetyCopy> = withContext(Dispatchers.IO) {
        turn.withLock {
            try {
                deleteUnfinished()
                val createdAt = now().toEpochMilli()
                val contacts = load()
                dir.mkdirs()
                val unfinished = File(dir, "safety$UNFINISHED")
                verify(unfinished, write(contacts, unfinished))
                currentCoroutineContext().ensureActive()
                val number = (numbered().firstOrNull()?.first ?: 0) + 1
                val file = File(dir, "$number-$createdAt-$reason-${contacts.size}.vcf")
                // Unlike File.renameTo, this tells if it fails.
                Files.move(unfinished.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
                numbered().drop(KEPT).map { it.second.file }.filter { it.name != keep?.file?.name }.forEach { it.delete() }
                Result.success(SafetyCopy(file, Instant.ofEpochMilli(createdAt), reason, contacts.size))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onProblem("Making a safety copy failed", e)
                Result.failure(e)
            } finally {
                deleteUnfinished()
            }
        }
    }

    /** All copies, the newest first. Reads only the names of the files. */
    fun list(): List<SafetyCopy> = numbered().map { it.second }

    /** What [copy] holds, without the photos; [photos] gives those. Throws an [IOException] if the file cannot be read. */
    suspend fun read(copy: SafetyCopy): SafetyContent {
        val cards = mutableListOf<SafetyCard>()
        val broken = readCards(copy.file) { card ->
            val rows = card.rows.filter { it.mimeType != MimeTypes.PHOTO }
            cards += SafetyCard(card.copy(rows = rows), card.shownPhoto()?.photoHash())
        }
        return SafetyContent(cards, broken)
    }

    /**
     * The photos of those cards of [copy] whose places in [SafetyContent.cards] are in [indexes], each with its place
     * and in that order. Only one or two are in memory at a time, so they should not be collected in a list.
     */
    fun photos(copy: SafetyCopy, indexes: Set<Int>): Flow<Pair<Int, ByteArray>> = channelFlow {
        var index = 0
        readCards(copy.file) { card ->
            val place = index++
            // Throws if nobody wants any more, which ends the reading.
            if (place in indexes) card.shownPhoto()?.let { trySendBlocking(place to it).getOrThrow() }
        }
    }.buffer(Channel.RENDEZVOUS).flowOn(Dispatchers.IO)

    /** Writes the Contacts of [copy] to [out] for other apps, without the lines that only Safety copies have. */
    suspend fun export(copy: SafetyCopy, out: OutputStream) {
        val broken = readCards(copy.file) { card ->
            val raw = RawContact(id = 0, AccountRef(null, null), sourceId = null, version = 0, starred = false, rows = card.rows)
            VCards.write(listOf(raw), out, withMeta = false)
        }
        if (broken > 0) throw IOException("Broken cards: $broken")
    }

    /** Deletes what is left over if the process was killed while it made a copy. */
    suspend fun removeUnfinished() = withContext(Dispatchers.IO) { turn.withLock { deleteUnfinished() } }

    private fun deleteUnfinished() = files().filter { it.name.endsWith(UNFINISHED) }.forEach { it.delete() }

    private fun files(): List<File> = dir.listFiles().orEmpty().filter { it.isFile }

    /** The copies with their running numbers, the newest first. Files with other names are none of ours. */
    private fun numbered(): List<Pair<Long, SafetyCopy>> = files().mapNotNull { file ->
        val (number, time, reasonName, contacts) = FILE_NAME.matchEntire(file.name)?.destructured ?: return@mapNotNull null
        val reason = Reason.entries.firstOrNull { it.name == reasonName } ?: return@mapNotNull null
        number.toLong() to SafetyCopy(file, Instant.ofEpochMilli(time.toLong()), reason, contacts.toInt())
    }.sortedByDescending { it.first }

    /** What has to be found again for one card; the [photos] by their hash. */
    private class Written(val account: AccountRef, val rawId: Long, val photos: List<String>) {
        fun isIn(card: Card) = card.meta?.account == account && card.meta.rawId == rawId && card.photoBlobs().map { it.photoHash() } == photos
    }

    private suspend fun write(contacts: List<Contact>, file: File): List<Written> {
        val written = mutableListOf<Written>()
        FileOutputStream(file).use { disk ->
            through(disk.buffered()).use { out ->
                for (contact in contacts) {
                    currentCoroutineContext().ensureActive()
                    val raws = withThumbnails(contact).raws.map { withPhoto(it) }
                    // Only has a meaning within this file.
                    val link = if (raws.size > 1) contact.id.toString() else null
                    VCards.write(raws, out, withMeta = true) { link }
                    raws.mapTo(written) { raw -> Written(raw.account, raw.id, raw.photos.mapNotNull { it.blob?.photoHash() }) }
                }
                out.flush()
                disk.fd.sync()
            }
        }
        return written
    }

    /** [raw] with the best photo there is. One that cannot be read must not prevent every Bulk change for good. */
    private suspend fun withPhoto(raw: RawContact): RawContact {
        val shown = raw.shownPhoto ?: return raw
        val full = fullPhoto(raw)
        val best = raw.withBestPhoto(full)
        val blob = best.rows.first { it.id == shown.id }.blob
        when {
            blob == null -> onProblem("A photo cannot be read and is missing in the safety copy", IOException())
            blob !== full -> onProblem("A photo cannot be read; the safety copy has its thumbnail", IOException())
        }
        return best
    }

    /** Throws unless [file] holds exactly what was [written], in that order. */
    private suspend fun verify(file: File, written: List<Written>) {
        var count = 0
        val broken = readCards(file) { card ->
            if (written.getOrNull(count)?.isIn(card) != true) throw IOException("Card $count is not the one that was written")
            count++
        }
        if (broken > 0 || count != written.size) throw IOException("$count of ${written.size} cards, $broken broken")
    }

    /** Hands the cards of [file] to [onCard] one by one and returns the number of broken ones. */
    private suspend fun readCards(file: File, onCard: (Card) -> Unit): Int = withContext(Dispatchers.IO) {
        file.inputStream().use { input ->
            VCards.read(input) { card ->
                ensureActive()
                onCard(card)
            }
        }
    }
}

private fun Card.photoBlobs(): List<ByteArray> = rows.filter { it.mimeType == MimeTypes.PHOTO }.mapNotNull { it.blob }

/** The photo that Android showed, see [RawContact.shownPhoto]. */
private fun Card.shownPhoto(): ByteArray? =
    rows.filter { it.mimeType == MimeTypes.PHOTO && it.blob != null }.maxByOrNull { it.isPrimary }?.blob
