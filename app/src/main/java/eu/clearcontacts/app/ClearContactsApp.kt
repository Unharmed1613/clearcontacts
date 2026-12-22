package eu.clearcontacts.app

import android.app.Application
import eu.clearcontacts.app.core.withoutRawContacts
import eu.clearcontacts.app.data.Accounts
import eu.clearcontacts.app.data.ContactReader
import eu.clearcontacts.app.data.ContactWriter
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.data.PendingDelete
import eu.clearcontacts.app.data.SafetyCopies
import eu.clearcontacts.app.data.Settings
import eu.clearcontacts.app.data.ShareFiles
import eu.clearcontacts.app.ui.photo.PhotoFiles
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Holds what lives as long as the process. */
class ClearContactsApp : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        // Left over if the process was killed while a photo was being taken.
        photoFiles.clear()
        scope.launch(Dispatchers.IO) {
            safetyCopies.removeUnfinished()
            shareFiles.removeOld()
        }
    }

    val reader by lazy { ContactReader(this, scope) }
    val accounts by lazy { Accounts(this) }
    val writer by lazy { ContactWriter(contentResolver, accounts) }
    val settings by lazy { Settings(this) }
    val photoFiles by lazy { PhotoFiles(this) }
    val shareFiles by lazy { ShareFiles(File(cacheDir, "shared")) }

    /** Reads the contacts itself, because [contacts] leaves some out. The folder is not backed up; see res/xml/backup_rules.xml. */
    val safetyCopies by lazy { SafetyCopies(File(filesDir, "safety"), reader) }
    val pendingDelete by lazy { PendingDelete(scope, awaitReload = { reader.reload() }) { writer.delete(it) } }

    /** The phone's contacts as every screen shows them: without those that are being deleted. */
    val contacts: Flow<ContactsState> by lazy {
        combine(reader.state, pendingDelete.hidden) { _, _ ->
            // Asked for anew and in this order: a deleted contact is only un-hidden after it is gone from the
            // reader's state, but the two changes may arrive here the other way round.
            val hidden = pendingDelete.hidden.value
            when (val state = reader.state.value) {
                is ContactsState.Ready -> ContactsState.Ready(state.contacts.withoutRawContacts(hidden))
                else -> state
            }
        }
    }
}
