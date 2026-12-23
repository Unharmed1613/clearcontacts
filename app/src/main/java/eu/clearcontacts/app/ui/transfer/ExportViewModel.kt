package eu.clearcontacts.app.ui.transfer

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.fileName
import eu.clearcontacts.app.core.title
import eu.clearcontacts.app.core.withoutAccounts
import eu.clearcontacts.app.core.withoutRawContacts
import eu.clearcontacts.app.data.ContactRead
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.data.DocumentTarget
import eu.clearcontacts.app.data.ExportProblem
import eu.clearcontacts.app.data.ExportProblemException
import eu.clearcontacts.app.data.ExportRequest
import eu.clearcontacts.app.data.ExportScope
import eu.clearcontacts.app.data.ExportState
import eu.clearcontacts.app.data.fileToOffer
import eu.clearcontacts.app.ui.contact.withRaw
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withTimeoutOrNull

/** Nobody waits any longer for a file that does not even begin. */
private const val READ_TIMEOUT_MS = 60_000L

/** What can be exported. */
sealed interface ExportContent {
    data object Loading : ExportContent
    data object NoPermission : ExportContent

    /** [leavesOut] tells that there are more in hidden Accounts; [title] is that of the only one if just that is asked for. */
    data class Ready(val contacts: List<Contact>, val fileName: String, val leavesOut: Boolean = false, val title: String? = null) : ExportContent

    /** The single Contact cannot be read right now. */
    data object Unreadable : ExportContent

    /** No Contact at all can be read, and there are none from before. */
    data object AllUnreadable : ExportContent
}

/** All of [contacts] that the list shows. */
fun visibleContent(contacts: List<Contact>, hidden: Set<String>, today: LocalDate): ExportContent.Ready {
    val visible = contacts.withoutAccounts(hidden)
    return ExportContent.Ready(visible, "contacts-$today.vcf", leavesOut = visible.sumOf { it.raws.size } < contacts.sumOf { it.raws.size })
}

/** Just [contact], with its name as [order] writes it, so that nobody hands on the wrong one. */
fun singleContent(contact: Contact, order: NameOrder): ExportContent.Ready =
    contact.title(order).let { ExportContent.Ready(listOf(contact), fileName(it), title = it) }

/** Exports the Contact that the Raw contact [rawId] belongs to as its own screen shows it, or all visible ones if that is null. */
class ExportViewModel(application: Application, private val rawId: Long?) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp

    /** What was started last on this screen. */
    private var own: ExportRequest? = null

    /** What the user has seen last. */
    private var seen: ExportState = ExportState.Idle

    val state: StateFlow<ExportState> = app.exports.state

    val content: StateFlow<ExportContent> = combine(
        app.contacts, app.settings.hiddenAccounts.distinctUntilChanged(), app.settings.displayOrder.distinctUntilChanged(),
    ) { state, hidden, order ->
        when (state) {
            ContactsState.Loading -> ExportContent.Loading
            ContactsState.NoPermission -> ExportContent.NoPermission
            ContactsState.Unreadable -> ExportContent.AllUnreadable
            is ContactsState.Ready -> if (rawId == null) {
                visibleContent(state.contacts, hidden, LocalDate.now())
            } else {
                when (val read = find(state.contacts, app.moving.latestId(rawId))) {
                    is ContactRead.Found -> singleContent(read.contact, order)
                    ContactRead.Gone -> ExportContent.Ready(emptyList(), "")
                    ContactRead.Failed -> ExportContent.Unreadable
                }
            }
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, ExportContent.Loading)

    /** The Contact, also if it is newer than [contacts]. */
    private suspend fun find(contacts: List<Contact>, rawId: Long): ContactRead {
        contacts.withRaw(rawId)?.let { return ContactRead.Found(it) }
        val read = app.reader.loadByRaw(rawId)
        if (read !is ContactRead.Found) return read
        return listOf(read.contact).withoutRawContacts(app.pendingDelete.hidden.value).withRaw(rawId)?.let(ContactRead::Found) ?: ContactRead.Gone
    }

    /** Writes into the document [uri] from Android's dialog, which was opened at the time [askedAt]. False if another export is running. */
    fun save(uri: Uri, askedAt: Long): Boolean {
        return start { app.exports.save(it, DocumentTarget(app.contentResolver, uri, askedAt)) { contactsToSave() } }
    }

    /** Android may have ended the app while the user chose the place, so they may have to be read first. */
    private suspend fun contactsToSave(): List<Contact> {
        val what = withTimeoutOrNull(READ_TIMEOUT_MS) { content.first { it != ExportContent.Loading } }
        if (what is ExportContent.Ready && what.contacts.isNotEmpty()) return what.contacts
        throw ExportProblemException(
            when (what) {
                is ExportContent.Ready -> if (rawId == null) ExportProblem.NOTHING_WRITTEN else ExportProblem.CONTACT_GONE
                ExportContent.NoPermission -> ExportProblem.NO_ACCESS
                else -> ExportProblem.UNREADABLE
            },
        )
    }

    /** False if another export is running. */
    fun share(): Boolean {
        val ready = content.value as? ExportContent.Ready ?: return true
        return start { app.exports.share(it, ready.fileName, ready.contacts) }
    }

    private fun start(export: (ExportRequest) -> Boolean): Boolean {
        // Not known yet if Android has ended the app meanwhile.
        val title = (content.value as? ExportContent.Ready)?.contacts?.singleOrNull()?.title(NameOrder.FIRST_LAST)
        val request = ExportRequest(if (rawId == null) ExportScope.All else ExportScope.One(title.orEmpty()))
        return export(request).also { isStarted -> if (isStarted) own = request }
    }

    /** The file of [state] that can be handed on right away; see [fileToOffer]. */
    fun fileToOffer(state: ExportState): File? = state.fileToOffer(own)

    /** Reads the contacts again. */
    fun retry() = app.reader.retry()

    fun onShared() = app.exports.shared()

    /** The user is done with a result that another screen has asked for. */
    fun close() = app.exports.close()

    fun stop() = app.exports.stop()

    fun onSeen(state: ExportState) {
        seen = state
    }

    /** The screen is left for good; a result that nobody has seen stays. */
    override fun onCleared() {
        if (seen == app.exports.state.value) app.exports.close()
    }
}
