package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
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
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The Bulk change that a Safety copy was made for. The names are part of the file names, so none may be renamed or taken away. */
enum class Reason { IMPORT, MERGE, MOVE, RESTORE }

/** [contacts] counts Contacts as the user sees them, so a Link is one. */
data class SafetyCopy(val file: File, val createdAt: Instant, val reason: Reason, val contacts: Int)

/** All of a Safety copy but the photos themselves. [broken] is only more than 0 if the file was damaged after it was made. */
data class SafetyContent(val cards: List<SafetyCard>, val broken: Int)

/** Somebody changed the contacts while they were being copied. */
class ContactsChangedException : IOException("The contacts have changed")

/** How many copies with contacts stay, the newest ones. Those that are still needed stay in addition; an empty one only stays while it is the newest of all. */
private const val KEPT = 3

private const val UNFINISHED = ".tmp"

/** A running number, the time, the reason and the number of Contacts. The number gives the order, as clocks can be set back. */
private val FILE_NAME = Regex("""(\d{1,18})-(\d{1,15})-([A-Z]+)-(\d{1,9})\.vcf""")

/**
 * The Safety copies in [dir]. There may only be one object for a folder.
 *
 * [load] gives the Contacts of all Accounts, also of hidden ones, and throws if it cannot. Their photos come one
 * Contact at a time, so that they need not fit into memory: [withThumbnails] adds the blobs of the photo rows or throws
 * a [ContactsChangedException], after which everything is read once more, and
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

    /** One copy at a time: they share the unfinished file. */
    private val turn = Mutex()

    /** [add]s a copy and deletes the oldest ones at once, but never [keep]; see [deleteOld]. */
    suspend fun create(reason: Reason, keep: Collection<SafetyCopy> = emptyList(), onRead: (List<Contact>) -> Unit = {}): Result<SafetyCopy> =
        add(reason, onRead).also { if (it.isSuccess) tidyUp(unneeded = null, keep) }

    /**
     * Copies all Contacts and deletes no older copy; that is up to [tidyUp]. The copy has been read back and is complete when
     * this returns; if it fails or is cancelled, there is none.
     *
     * [onRead] gets the Contacts before any of them is written, and once more if they have to be read again: what it got
     * last is in the copy, as it was then or newer.
     */
    suspend fun add(reason: Reason, onRead: (List<Contact>) -> Unit = {}): Result<SafetyCopy> {
        var added: SafetyCopy? = null
        try {
            return make(reason, onRead) { added = it }
        } catch (e: CancellationException) {
            // It came right at the end, and nobody will know of the copy.
            added?.file?.delete()
            throw e
        }
    }

    /** Deletes [unneeded] and then the oldest copies, but never [keep]; see [deleteOld]. */
    suspend fun tidyUp(unneeded: SafetyCopy?, keep: Collection<SafetyCopy> = emptyList()) = withContext(Dispatchers.IO) {
        turn.withLock {
            unneeded?.file?.delete()
            deleteOld(keep)
        }
    }

    private suspend fun make(reason: Reason, onRead: (List<Contact>) -> Unit, onAdded: (SafetyCopy) -> Unit): Result<SafetyCopy> = withContext(Dispatchers.IO) {
        turn.withLock {
            try {
                deleteUnfinished()
                dir.mkdirs()
                val unfinished = File(dir, "safety$UNFINISHED")
                val copy = try {
                    copyTo(unfinished, reason, onRead)
                } catch (_: ContactsChangedException) {
                    // A sync, perhaps, which is over by now.
                    copyTo(unfinished, reason, onRead)
                }
                currentCoroutineContext().ensureActive()
                // Unlike File.renameTo, this tells if it fails.
                Files.move(unfinished.toPath(), copy.file.toPath(), StandardCopyOption.ATOMIC_MOVE)
                onAdded(copy)
                syncFolder()
                Result.success(copy)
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

    /** Writes all Contacts to [unfinished] and checks it. The result names the file that it is to become. */
    private suspend fun copyTo(unfinished: File, reason: Reason, onRead: (List<Contact>) -> Unit): SafetyCopy {
        val createdAt = now().toEpochMilli()
        val contacts = load().also(onRead)
        verify(unfinished, write(contacts, unfinished))
        val number = (numbered().firstOrNull()?.first ?: 0) + 1
        return SafetyCopy(File(dir, "$number-$createdAt-$reason-${contacts.size}.vcf"), Instant.ofEpochMilli(createdAt), reason, contacts.size)
    }

    /** Makes the new name last through a power failure before older copies go. Not every file system can do that. */
    private fun syncFolder() = try {
        FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
    } catch (_: IOException) {
        // The copy itself is safe, and renaming has worked.
    }

    /**
     * Leaves [keep] and the newest copies that are not empty. An empty one is nothing to go back to, so it takes no place of
     * those, and only stays as long as it is the newest of all.
     */
    private fun deleteOld(keep: Collection<SafetyCopy>) {
        val copies = list()
        val staying = copies.take(1) + copies.filter { it.contacts > 0 }.take(KEPT) + keep
        val names = staying.map { it.file.name }.toSet()
        copies.filter { it.file.name !in names }.forEach { it.file.delete() }
    }

    /** All copies, the newest first. Reads only the names of the files. */
    fun list(): List<SafetyCopy> = numbered().map { it.second }

    /** The copy in the file [name], if there still is one. */
    fun named(name: String?): SafetyCopy? = if (name == null) null else list().firstOrNull { it.file.name == name }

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
            if (place in indexes) card.shownPhoto()?.let { sendFromReader(place to it) }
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

    private suspend fun write(contacts: List<Contact>, file: File): WrittenFile {
        val written = mutableListOf<WrittenCard>()
        val digest = sha256()
        FileOutputStream(file).use { disk ->
            DigestOutputStream(through(disk.buffered()), digest).use { out ->
                for (contact in contacts) {
                    currentCoroutineContext().ensureActive()
                    val incomplete = mutableSetOf<Long>()
                    val raws = withThumbnails(contact).raws.map { raw -> withPhoto(raw, onIncomplete = { incomplete += raw.id }) }
                    // Only has a meaning within this file.
                    val link = if (raws.size > 1) contact.id.toString() else null
                    VCards.write(raws, out, withMeta = true, linkGroup = { link }, isPhotoIncomplete = { it.id in incomplete })
                    raws.mapTo(written) { WrittenCard(it, link, it.id in incomplete) }
                }
                out.flush()
                disk.fd.sync()
            }
        }
        return WrittenFile(written, digest.digest())
    }

    /** [raw] with the best photo there is. One that cannot be read must not prevent every Bulk change for good. */
    private suspend fun withPhoto(raw: RawContact, onIncomplete: () -> Unit): RawContact {
        val shown = raw.shownPhoto ?: return raw
        val full = fullPhoto(raw)
        val best = raw.withBestPhoto(full)
        val blob = best.rows.first { it.id == shown.id }.blob
        if (blob == null || blob !== full) onIncomplete()
        when {
            blob == null -> onProblem("A photo cannot be read and is missing in the safety copy", IOException())
            blob !== full -> onProblem("A photo cannot be read or is too large; the safety copy has its thumbnail", IOException())
        }
        return best
    }

    /** Throws unless [file] holds exactly what was [written], and that can be read as the same cards in the same order. */
    private suspend fun verify(file: File, written: WrittenFile) {
        var count = 0
        val digest = sha256()
        val broken = readCards(file, digest) { card ->
            if (written.cards.getOrNull(count)?.isIn(card) != true) throw IOException("Card $count is not the one that was written")
            count++
        }
        if (broken > 0 || count != written.cards.size) throw IOException("$count of ${written.cards.size} cards, $broken broken")
        if (!digest.digest().contentEquals(written.hash)) throw IOException("Other bytes than those that were written")
    }

    /** Hands the cards of [file] to [onCard] one by one and returns the number of broken ones. */
    private suspend fun readCards(file: File, digest: MessageDigest? = null, onCard: (Card) -> Unit): Int = withContext(Dispatchers.IO) {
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

/** The [cards] of a file and the SHA-256 of all its bytes, as the vCard writer handed them out. */
private class WrittenFile(val cards: List<WrittenCard>, val hash: ByteArray)

private fun sha256(): MessageDigest = MessageDigest.getInstance("SHA-256")

private fun List<DataRow>.photoHashes(): List<String> = filter { it.mimeType == MimeTypes.PHOTO }.mapNotNull { it.blob?.photoHash() }

/** The photo that Android showed, see [RawContact.shownPhoto]. */
private fun Card.shownPhoto(): ByteArray? =
    rows.filter { it.mimeType == MimeTypes.PHOTO && it.blob != null }.maxByOrNull { it.isPrimary }?.blob
