package eu.clearcontacts.app.ui.transfer

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.fileName
import eu.clearcontacts.app.core.title
import eu.clearcontacts.app.core.withoutAccounts
import eu.clearcontacts.app.core.withoutRawContacts
import eu.clearcontacts.app.data.ContactRead
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.data.DocumentTarget
import eu.clearcontacts.app.data.ExportState
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What can be exported. */
sealed interface ExportContent {
    data object Loading : ExportContent
    data object NoPermission : ExportContent

    /** [leavesOut] tells that there are more in hidden Accounts. */
    data class Ready(val contacts: List<Contact>, val fileName: String, val leavesOut: Boolean = false) : ExportContent

    /** The single Contact cannot be read right now. */
    data object Unreadable : ExportContent
}

/** All of [contacts] that the list shows. */
fun visibleContent(contacts: List<Contact>, hidden: Set<String>, today: LocalDate): ExportContent.Ready {
    val visible = contacts.withoutAccounts(hidden)
    return ExportContent.Ready(visible, "contacts-$today.vcf", leavesOut = visible.sumOf { it.raws.size } < contacts.sumOf { it.raws.size })
}

/** Exports the Contact with [contactId] and [lookupKey] as its own screen shows it, or all visible ones if that is null. */
class ExportViewModel(application: Application, private val contactId: Long?, private val lookupKey: String) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp

    /** What the user has seen last. */
    private var seen: ExportState = ExportState.Idle

    val state: StateFlow<ExportState> = app.exports.state

    val content: StateFlow<ExportContent> = combine(
        app.contacts, app.settings.hiddenAccounts.distinctUntilChanged(), app.settings.displayOrder.distinctUntilChanged(),
    ) { state, hidden, order ->
        when (state) {
            ContactsState.Loading -> ExportContent.Loading
            ContactsState.NoPermission -> ExportContent.NoPermission
            is ContactsState.Ready -> if (contactId == null) {
                visibleContent(state.contacts, hidden, LocalDate.now())
            } else {
                when (val read = find(state.contacts, contactId)) {
                    is ContactRead.Found -> ExportContent.Ready(listOf(read.contact), fileName(read.contact.title(order)))
                    ContactRead.Gone -> ExportContent.Ready(emptyList(), "")
                    ContactRead.Failed -> ExportContent.Unreadable
                }
            }
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, ExportContent.Loading)

    /** The Contact, also if Android has given it another id. */
    private suspend fun find(contacts: List<Contact>, id: Long): ContactRead {
        contacts.firstOrNull { it.id == id }?.let { return ContactRead.Found(it) }
        val read = app.reader.find(id, lookupKey)
        if (read !is ContactRead.Found) return read
        return listOf(read.contact).withoutRawContacts(app.pendingDelete.hidden.value).firstOrNull()?.let(ContactRead::Found) ?: ContactRead.Gone
    }

    /** Writes into the document [uri], which Android has already created. */
    fun save(uri: Uri) {
        viewModelScope.launch {
            val target = DocumentTarget(app.contentResolver, uri)
            // Android may have ended the app while the user chose the place.
            val ready = content.filterIsInstance<ExportContent.Ready>().first()
            if (!app.exports.save(ready.contacts, target)) launch(Dispatchers.IO) { target.delete() }
        }
    }

    fun share() {
        val ready = content.value as? ExportContent.Ready ?: return
        app.exports.share(ready.contacts, ready.fileName)
    }

    fun onShared() = app.exports.shared()

    fun stop() = app.exports.stop()

    fun onSeen(state: ExportState) {
        seen = state
    }

    /** The screen is left for good; a result that nobody has seen stays. */
    override fun onCleared() {
        if (seen == app.exports.state.value) app.exports.close()
    }
}
