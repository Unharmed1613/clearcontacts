package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.VCards
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The Bulk change that a Safety copy was made for. The names are part of the file names, so none may be renamed or taken away. */
enum class Reason { IMPORT, MERGE, MOVE, RESTORE }

/** [contacts] counts Contacts as the user sees them, so a Link is one. */
data class SafetyCopy(val file: File, val createdAt: Instant, val reason: Reason, val contacts: Int)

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
    withThumbnails: suspend (Contact) -> Contact,
    fullPhoto: suspend (RawContact) -> ByteArray?,
    private val onProblem: (String, Exception) -> Unit = ::logProblem,
    private val now: () -> Instant = Instant::now,
    through: (OutputStream) -> OutputStream = { it },
) {
    constructor(dir: File, reader: ContactReader) : this(dir, reader::loadAll, reader::withThumbnails, reader::fullPhoto)

    private val files = CardFiles(withThumbnails, fullPhoto, onProblem, through)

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
                dir.syncFolder()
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
        files.write(contacts, unfinished)
        val number = (numbered().firstOrNull()?.first ?: 0) + 1
        return SafetyCopy(File(dir, "$number-$createdAt-$reason-${contacts.size}.vcf"), Instant.ofEpochMilli(createdAt), reason, contacts.size)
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
    suspend fun read(copy: SafetyCopy): SafetyContent = files.read(copy.file)

    /**
     * The photos of those cards of [copy] whose places in [SafetyContent.cards] are in [indexes], each with its place
     * and in that order. Only one or two are in memory at a time, so they should not be collected in a list.
     */
    fun photos(copy: SafetyCopy, indexes: Set<Int>): Flow<Pair<Int, ByteArray>> = files.photos(copy.file, indexes)

    /** Writes the Contacts of [copy] to [out] for other apps, without the lines that only Safety copies have. */
    suspend fun export(copy: SafetyCopy, out: OutputStream) {
        val broken = files.readCards(copy.file) { card ->
            val raw = RawContact(id = 0, AccountRef(null, null), sourceId = null, version = 0, starred = false, rows = card.rows)
            VCards.write(listOf(raw), out, withMeta = false)
        }
        if (broken > 0) throw IOException("Broken cards: $broken")
    }

    /** Deletes what is left over if the process was killed while it made a copy. */
    suspend fun removeUnfinished() = withContext(Dispatchers.IO) { turn.withLock { deleteUnfinished() } }

    private fun deleteUnfinished() = allFiles().filter { it.name.endsWith(UNFINISHED) }.forEach { it.delete() }

    private fun allFiles(): List<File> = dir.listFiles().orEmpty().filter { it.isFile }

    /** The copies with their running numbers, the newest first. Files with other names are none of ours. */
    private fun numbered(): List<Pair<Long, SafetyCopy>> = allFiles().mapNotNull { file ->
        val (number, time, reasonName, contacts) = FILE_NAME.matchEntire(file.name)?.destructured ?: return@mapNotNull null
        val reason = Reason.entries.firstOrNull { it.name == reasonName } ?: return@mapNotNull null
        number.toLong() to SafetyCopy(file, Instant.ofEpochMilli(time.toLong()), reason, contacts.toInt())
    }.sortedByDescending { it.first }
}
