package eu.clearcontacts.app.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.VCards
import eu.clearcontacts.app.core.photoPart
import eu.clearcontacts.app.core.shownPhoto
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
    /** Throws, or gives null, if nothing can be written there. */
    fun open(): OutputStream?

    /** Removes what was written; false if that is not possible. */
    fun delete(): Boolean
}

sealed interface ExportState {
    data object Idle : ExportState
    data class Running(val done: Int, val total: Int) : ExportState

    /**
     * [contacts] were written, [photosLost] of them without their photo or only with its thumbnail. [toShare] is the file
     * that is still to be handed to another app.
     */
    data class Done(val contacts: Int, val photosLost: Int, val toShare: File? = null) : ExportState

    /** There is no complete file. [stopped] tells that the user wanted it so, [leftover] that an incomplete one could not be deleted. */
    data class Failed(val stopped: Boolean, val leftover: Boolean) : ExportState
}

/** Whether an export has ended and the user has to learn how. */
val ExportState.isOver: Boolean get() = this is ExportState.Done || this is ExportState.Failed

/** The document [uri] that the user has created in Android's dialog for that. */
class DocumentTarget(private val resolver: ContentResolver, private val uri: Uri) : ExportTarget {
    // The user may have chosen an existing file, of which nothing may stay behind the new content.
    override fun open(): OutputStream? = resolver.openOutputStream(uri, "wt")

    override fun delete(): Boolean = try {
        DocumentsContract.deleteDocument(resolver, uri)
    } catch (_: Exception) {
        // Every app that offers files has its own way to refuse.
        false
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

    /** Writes [contacts] to [target], as they are given: only their parts, not others that Android knows. False if an export is running. */
    fun save(contacts: List<Contact>, target: ExportTarget): Boolean = run(contacts.size, target::delete) {
        val out = target.open() ?: throw IOException("Nothing can be written there")
        out.buffered().use { write(contacts, it) }
    }

    /** Like [save], but into a file called [name] for another app; see [ExportState.Done.toShare]. */
    fun share(contacts: List<Contact>, name: String): Boolean = run(contacts.size, delete = { true }) {
        var done = ExportState.Done(0, 0)
        val file = files.create(name) { done = write(contacts, it) }
        done.copy(toShare = file)
    }

    private fun run(total: Int, delete: () -> Boolean, block: suspend () -> ExportState.Done): Boolean {
        val running = ExportState.Running(0, total)
        val before = mutableState.getAndUpdate { if (it is ExportState.Running) it else running }
        if (before is ExportState.Running) return false
        // Atomic: a stop before it has begun still has to clean up.
        @OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
        job = scope.launch(Dispatchers.IO, CoroutineStart.ATOMIC) {
            mutableState.value = try {
                block()
            } catch (_: CancellationException) {
                ExportState.Failed(stopped = true, leftover = !delete())
            } catch (e: Exception) {
                // The place to save to may belong to another app, which can fail in any way.
                onProblem("Exporting failed", e)
                ExportState.Failed(stopped = false, leftover = !delete())
            }
        }
        return true
    }

    private suspend fun write(contacts: List<Contact>, out: OutputStream): ExportState.Done {
        var written = 0
        var photosLost = 0
        val country = countryCode()
        contacts.forEachIndexed { index, contact ->
            currentCoroutineContext().ensureActive()
            val current = withPhotos(contact)
            if (current != null) {
                val part = current.photoPart
                val full = part?.let { fullPhoto(it) }
                val photo = part?.let { raw -> raw.withBestPhoto(full).rows.first { it.id == raw.shownPhoto?.id } }
                if (photo != null && (full == null || photo.blob !== full)) photosLost++
                VCards.write(listOf(current.united(photo, country)), out, withMeta = false)
                written++
            }
            mutableState.value = ExportState.Running(index + 1, contacts.size)
        }
        return ExportState.Done(written, photosLost)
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
