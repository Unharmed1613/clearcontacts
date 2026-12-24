package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.Contact
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** How long the Trash and the history keep a Contact. */
val KEPT_FOR: Duration = Duration.ofDays(30)

/** What a Contact was kept for. The names are part of the file names, so none may be renamed or taken away. */
enum class Cause { DELETE, EDIT, MERGE, RESTORE }

/** A Contact as it was [at] that time. [key] is the id of the Raw contact that this is about, in the Trash that of the first part. */
data class Kept(val file: File, val number: Long, val at: Instant, val cause: Cause, val key: Long)

private const val UNFINISHED = ".tmp"

/** A running number, the time, the cause and the key. The number gives the order, as clocks can be set back. */
private val FILE_NAME = Regex("""(\d{1,18})-(\d{1,15})-([A-Z]+)-(\d{1,18})\.vcf""")

/** Contacts in [dir], each in a file of its own, for [KEPT_FOR]. There may only be one object for a folder. */
class CardStore(private val dir: File, val files: CardFiles, private val now: () -> Instant = Instant::now) {
    /** One change at a time: they share the unfinished file. */
    private val turn = Mutex()

    /** Keeps [contact] with its photos. The file has been read back and is complete when this returns; if it fails or is cancelled, there is none. */
    suspend fun add(cause: Cause, contact: Contact): Result<Kept> {
        var added: Kept? = null
        try {
            return write {
                val at = now().toEpochMilli()
                files.write(listOf(contact), it)
                val number = (list().firstOrNull()?.number ?: 0) + 1
                val key = contact.raws.first().id
                Kept(File(dir, "$number-$at-$cause-$key.vcf"), number, Instant.ofEpochMilli(at), cause, key).also { kept -> added = kept }
            }
        } catch (e: CancellationException) {
            // It came right at the end, and nobody will know of the file.
            added?.file?.delete()
            throw e
        }
    }

    /** All that is kept, the newest first. Reads only the names of the files; those with other names are none of ours. */
    fun list(): List<Kept> = allFiles().mapNotNull { file ->
        val (number, time, causeName, key) = FILE_NAME.matchEntire(file.name)?.destructured ?: return@mapNotNull null
        val cause = Cause.entries.firstOrNull { it.name == causeName } ?: return@mapNotNull null
        Kept(file, number.toLong(), Instant.ofEpochMilli(time.toLong()), cause, key.toLong())
    }.sortedByDescending { it.number }

    suspend fun remove(kept: Collection<Kept>) = change { kept.forEach { it.file.delete() } }

    /** What was kept of the Raw contact [from] belongs to [to] from now on. */
    suspend fun follow(from: Long, to: Long) = change {
        for (kept in list().filter { it.key == from }) {
            val name = "${kept.number}-${kept.at.toEpochMilli()}-${kept.cause}-$to.vcf"
            Files.move(kept.file.toPath(), File(dir, name).toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
    }

    /** Leaves only the cards of [kept] at the places [indexes], with their photos and what is known about them. If it fails, all stay. */
    suspend fun keepOnly(kept: Kept, indexes: Set<Int>): Result<Kept> = write {
        files.copy(kept.file, indexes, it)
        kept
    }

    /** Deletes what is older than [KEPT_FOR], and unfinished files. Returns what has expired. */
    suspend fun tidyUp(): List<Kept> = change {
        deleteUnfinished()
        val oldest = now().minus(KEPT_FOR)
        // Something from the future stays: the clock was wrong, then or now.
        list().filter { it.at <= oldest }.onEach { it.file.delete() }
    }

    private suspend fun <T> change(block: suspend () -> T): T = withContext(Dispatchers.IO) { turn.withLock { block() } }

    /** Has [fill] write a file, which then gets the name that is given back. */
    private suspend fun write(fill: suspend (File) -> Kept): Result<Kept> = change {
        try {
            deleteUnfinished()
            dir.mkdirs()
            val unfinished = File(dir, "kept$UNFINISHED")
            val kept = fill(unfinished)
            currentCoroutineContext().ensureActive()
            // Unlike File.renameTo, this tells if it fails.
            Files.move(unfinished.toPath(), kept.file.toPath(), StandardCopyOption.ATOMIC_MOVE)
            dir.syncFolder()
            Result.success(kept)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            deleteUnfinished()
        }
    }

    private fun deleteUnfinished() = allFiles().filter { it.name.endsWith(UNFINISHED) }.forEach { it.delete() }

    private fun allFiles(): List<File> = dir.listFiles().orEmpty().filter { it.isFile }
}
