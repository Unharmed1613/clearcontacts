package eu.clearcontacts.app.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.VCards
import eu.clearcontacts.app.core.photoPart
import eu.clearcontacts.app.core.shownPhoto
import eu.clearcontacts.app.core.title
import eu.clearcontacts.app.core.united
import eu.clearcontacts.app.core.withBestPhoto
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where the user wants an export to be saved. */
interface ExportTarget {
    /** Whether the document was made for this export; null if nobody can tell. Asked before anything is written. */
    fun isNew(): Boolean?

    /** Empties the document. Throws, or gives null, if nothing can be written there. */
    fun open(): OutputStream?

    /** Removes what was written; false if that is not possible. */
    fun delete(): Boolean
}

/** What an export holds, as the user would call it. */
sealed interface ExportScope {
    data object All : ExportScope

    /** A single Contact; [title] is empty if it has none. */
    data class One(val title: String) : ExportScope
}

/** One tap on Save or Share. Compared by reference, so that a screen recognizes its own. */
class ExportRequest(val scope: ExportScope)

/** Why there is no complete file. */
enum class ExportProblem { STOPPED, NOT_WRITTEN, CONTACT_GONE, UNREADABLE, NO_ACCESS, NOTHING_WRITTEN }

/** What a failed export has left at the place the user has chosen. */
enum class Leftover {
    NOTHING,

    /** A document that could not be deleted. */
    INCOMPLETE,

    /** Perhaps an empty document; one that the user had before cannot be ruled out, so it was not deleted. */
    PERHAPS_EMPTY,

    /** A file that the user had before, of which the beginning at least is lost. */
    OVERWRITTEN,
}

/** Thrown instead of giving the contacts to export, if there are none to be had. */
class ExportProblemException(val problem: ExportProblem) : Exception(problem.name)

sealed interface ExportState {
    data object Idle : ExportState

    /** An export of [request]; [total] is null until the contacts are known. */
    data class Running(val request: ExportRequest, val done: Int = 0, val total: Int? = null) : ExportState

    /**
     * [contacts] were written, [photosLost] of them without their photo or only with its thumbnail. [leftOut] names those
     * that are gone or hold nothing that a vCard has a place for. [toShare] is the file that is still to be handed to another app.
     */
    data class Done(
        val request: ExportRequest,
        val contacts: Int,
        val photosLost: Int = 0,
        val leftOut: List<String> = emptyList(),
        val toShare: File? = null,
    ) : ExportState

    /** There is no complete file. */
    data class Failed(
        val request: ExportRequest,
        val problem: ExportProblem,
        val leftover: Leftover = Leftover.NOTHING,
        val leftOut: List<String> = emptyList(),
    ) : ExportState
}

/** What was asked for, if the export has ended and the user has to learn how. The same object for as long as that is the last one. */
val ExportState.finishedRequest: ExportRequest?
    get() = when (this) {
        is ExportState.Done -> request
        is ExportState.Failed -> request
        ExportState.Idle, is ExportState.Running -> null
    }

/** The file to hand on without another tap: only on the screen that asked for it with [own], as anywhere else nobody would expect it. */
fun ExportState.fileToOffer(own: ExportRequest?): File? = (this as? ExportState.Done)?.takeIf { it.request === own }?.toShare

/** Clocks of two parts of the same phone do not differ by more, and some file systems only keep every other second. */
private const val CLOCK_TOLERANCE_MS = 2_000L

/** Whether a document was made after [askedAt], as its [size] and the time it was [changed] tell; null if they do not. */
internal fun isNewDocument(size: Long?, changed: Long?, askedAt: Long): Boolean? = when {
    size != null && size > 0 -> false
    size == null || changed == null -> null
    changed >= askedAt - CLOCK_TOLERANCE_MS -> true
    // One that the user had, or a new one in a place that keeps other times.
    else -> null
}

/** The document [uri] from Android's dialog for that, which was opened at the time [askedAt]. The user may have chosen an existing file there. */
class DocumentTarget(private val resolver: ContentResolver, private val uri: Uri, private val askedAt: Long) : ExportTarget {
    override fun isNew(): Boolean? = try {
        resolver.query(uri, arrayOf(Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED), null, null, null)?.use {
            fun long(column: String) = it.getColumnIndex(column).takeIf { index -> index >= 0 && !it.isNull(index) }?.let(it::getLong)
            if (!it.moveToFirst()) return null
            isNewDocument(long(Document.COLUMN_SIZE), long(Document.COLUMN_LAST_MODIFIED), askedAt)
        }
    } catch (_: Exception) {
        // Every app that offers files has its own way to refuse.
        null
    }

    // Nothing of an existing file may stay behind the new content.
    override fun open(): OutputStream? = resolver.openOutputStream(uri, "wt")

    override fun delete(): Boolean = try {
        DocumentsContract.deleteDocument(resolver, uri)
    } catch (_: Exception) {
        false
    }
}

/** Opens [target] only when there is something to write, so that until then an existing file stays as it is. */
private class LateStream(private val target: ExportTarget) : OutputStream() {
    private var out: OutputStream? = null
    val hasBegun get() = out != null

    private fun opened() = out ?: (target.open() ?: throw IOException("Nothing can be written there")).also { out = it }

    override fun write(byte: Int) = opened().write(byte)
    override fun write(bytes: ByteArray, start: Int, length: Int) {
        if (length > 0) opened().write(bytes, start, length)
    }

    override fun flush() {
        out?.flush()
    }

    override fun close() {
        out?.close()
    }
}

/** The one export there can be at a time. It outlives the screens in [scope]. */
class Exports(
    private val scope: CoroutineScope,
    private val files: ShareFiles,
    private val withThumbnails: suspend (Contact) -> Contact,
    private val find: suspend (Contact) -> ContactRead,
    private val fullPhoto: suspend (RawContact) -> ByteArray?,
    private val countryCode: () -> String,
    private val onProblem: (String, Exception) -> Unit = ::logProblem,
) {
    private val mutableState = MutableStateFlow<ExportState>(ExportState.Idle)
    val state: StateFlow<ExportState> = mutableState.asStateFlow()

    private var job: Job? = null

    /**
     * Writes what [contacts] gives to [target], as it is given: only those parts, not others that Android knows. [contacts]
     * may take its time or throw an [ExportProblemException]. False if another export is running; a document made for this
     * one is deleted then.
     */
    fun save(request: ExportRequest, target: ExportTarget, contacts: suspend () -> List<Contact>): Boolean {
        val out = LateStream(target)
        var isNew: Boolean? = null
        val isStarted = run(request, cleanUp = { cleanUp(target, isNew, out.hasBegun) }) {
            isNew = target.isNew()
            // Without closing the buffer after a failure, which would still write what is in it.
            out.use {
                val buffer = it.buffered()
                write(request, contacts(), buffer).also { buffer.flush() }
            }
        }
        if (!isStarted) scope.launch(Dispatchers.IO) { cleanUp(target, target.isNew(), hasBegun = false) }
        return isStarted
    }

    /** Like [save], but into a file called [name] for another app; see [ExportState.Done.toShare]. */
    fun share(request: ExportRequest, name: String, contacts: List<Contact>): Boolean = run(request, cleanUp = { Leftover.NOTHING }) {
        lateinit var done: ExportState.Done
        val file = files.create(name) { done = write(request, contacts, it) }
        done.copy(toShare = file)
    }

    private fun run(request: ExportRequest, cleanUp: () -> Leftover, block: suspend () -> ExportState.Done): Boolean {
        val running = ExportState.Running(request)
        val before = mutableState.getAndUpdate { if (it is ExportState.Running) it else running }
        if (before is ExportState.Running) return false
        // Atomic: a stop before it has begun still has to clean up.
        @OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
        job = scope.launch(Dispatchers.IO, CoroutineStart.ATOMIC) {
            mutableState.value = try {
                block()
            } catch (_: CancellationException) {
                ExportState.Failed(request, ExportProblem.STOPPED, cleanUp())
            } catch (e: ExportProblemException) {
                ExportState.Failed(request, e.problem, cleanUp())
            } catch (e: NothingWrittenException) {
                ExportState.Failed(request, ExportProblem.NOTHING_WRITTEN, cleanUp(), e.leftOut)
            } catch (e: Exception) {
                // The place to save to may belong to another app, which can fail in any way.
                onProblem("Exporting failed", e)
                ExportState.Failed(request, ExportProblem.NOT_WRITTEN, cleanUp())
            }
        }
        return true
    }

    /** Deletes the document of [target] if it was made for this export, and nothing else. */
    private fun cleanUp(target: ExportTarget, isNew: Boolean?, hasBegun: Boolean): Leftover = when {
        isNew == true -> if (target.delete()) Leftover.NOTHING else Leftover.INCOMPLETE
        isNew == false -> if (hasBegun) Leftover.OVERWRITTEN else Leftover.NOTHING
        hasBegun -> Leftover.INCOMPLETE
        else -> Leftover.PERHAPS_EMPTY
    }

    private class NothingWrittenException(val leftOut: List<String>) : Exception()

    private suspend fun write(request: ExportRequest, contacts: List<Contact>, out: OutputStream): ExportState.Done {
        var written = 0
        var photosLost = 0
        val leftOut = mutableListOf<String>()
        val country = countryCode()
        contacts.forEachIndexed { index, contact ->
            currentCoroutineContext().ensureActive()
            val current = withPhotos(contact)
            val part = current?.photoPart
            val full = part?.let { fullPhoto(it) }
            val photo = part?.let { raw -> raw.withBestPhoto(full).rows.first { it.id == raw.shownPhoto?.id } }
            if (current != null && VCards.write(listOf(current.united(photo, country)), out, withMeta = false) > 0) {
                written++
                if (photo != null && (full == null || photo.blob !== full)) photosLost++
            } else {
                leftOut += contact.title(NameOrder.FIRST_LAST).orEmpty()
            }
            mutableState.value = ExportState.Running(request, index + 1, contacts.size)
        }
        if (written == 0) throw NothingWrittenException(leftOut)
        return ExportState.Done(request, written, photosLost, leftOut)
    }

    /** [contact] with its thumbnails. If it has changed since it was read, as it is now; null if it is gone. */
    private suspend fun withPhotos(contact: Contact): Contact? = try {
        withThumbnails(contact)
    } catch (_: ContactsChangedException) {
        val shown = contact.raws.map { it.id }.toSet()
        when (val read = find(contact)) {
            // Parts of hidden Accounts were left out before and must not come in here.
            is ContactRead.Found -> read.contact.copy(raws = read.contact.raws.filter { it.id in shown }).takeIf { it.raws.isNotEmpty() }
            ContactRead.Gone -> null
            ContactRead.Failed -> throw IOException("A contact cannot be read")
        }
    }

    /** The file was handed to another app. */
    fun shared() = mutableState.update { if (it is ExportState.Done) it.copy(toShare = null) else it }

    fun stop() {
        job?.cancel()
    }

    /** The user has seen how the last export ended. */
    fun close() = mutableState.update { if (it is ExportState.Running) it else ExportState.Idle }
}
