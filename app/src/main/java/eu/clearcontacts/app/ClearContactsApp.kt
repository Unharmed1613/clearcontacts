package eu.clearcontacts.app

import android.app.Application
import eu.clearcontacts.app.core.addressRegion
import eu.clearcontacts.app.core.withoutRawContacts
import eu.clearcontacts.app.data.Accounts
import eu.clearcontacts.app.data.AddressLookup
import eu.clearcontacts.app.data.AndroidAddressLookup
import eu.clearcontacts.app.data.BulkActions
import eu.clearcontacts.app.data.CardFiles
import eu.clearcontacts.app.data.CardStore
import eu.clearcontacts.app.data.Cause
import eu.clearcontacts.app.data.ContactReader
import eu.clearcontacts.app.data.ContactWriter
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.data.Exports
import eu.clearcontacts.app.data.FoundTwice
import eu.clearcontacts.app.data.History
import eu.clearcontacts.app.data.HistoryRestore
import eu.clearcontacts.app.data.Imports
import eu.clearcontacts.app.data.InOrder
import eu.clearcontacts.app.data.Merging
import eu.clearcontacts.app.data.Moves
import eu.clearcontacts.app.data.Moving
import eu.clearcontacts.app.data.Pairs
import eu.clearcontacts.app.data.PendingDelete
import eu.clearcontacts.app.data.PhotoOrigins
import eu.clearcontacts.app.data.Restores
import eu.clearcontacts.app.data.Restoring
import eu.clearcontacts.app.data.SafetyCopies
import eu.clearcontacts.app.data.Settings
import eu.clearcontacts.app.data.ShareFiles
import eu.clearcontacts.app.data.Trash
import eu.clearcontacts.app.data.TrashRestore
import eu.clearcontacts.app.data.UnfinishedMove
import eu.clearcontacts.app.data.UnfinishedMoves
import eu.clearcontacts.app.data.deviceCountryCode
import eu.clearcontacts.app.data.deviceRegion
import eu.clearcontacts.app.data.logProblem
import eu.clearcontacts.app.reminders.AndroidReminderPhone
import eu.clearcontacts.app.reminders.BirthdayReminder
import eu.clearcontacts.app.ui.ToldRuns
import eu.clearcontacts.app.ui.photo.PhotoFiles
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Holds what lives as long as the process. */
class ClearContactsApp : Application() {
    /** For what has to come to its end, and be told, also if the screen that began it is left. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        addressRegion = deviceRegion(this)
        // Left over if the process was killed while a photo was being taken.
        photoFiles.clear()
        scope.launch(Dispatchers.IO) {
            safetyCopies.removeUnfinished()
            shareFiles.removeOld()
            // Each on its own, so that a problem with one does not keep the other from being tidied up.
            for (store in listOf(trashStore, historyStore)) try {
                store.tidyUp()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logProblem("Tidying up what was kept failed", e)
            }
        }
        scope.launch(Dispatchers.IO) {
            try {
                mutableInterruptedMove.value = unfinishedMoves.findTwice(reader::loadAll)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Such as without access; what is noted stays for the next start.
                logProblem("Looking for an interrupted move failed", e)
            }
        }
    }

    private val mutableInterruptedMove = MutableStateFlow<FoundTwice?>(null)

    /** A move that was going on when the app was killed, and has left a Contact there twice. Until the user [hasSeen] it. */
    val interruptedMove: StateFlow<FoundTwice?> = mutableInterruptedMove.asStateFlow()

    fun hasSeen(move: UnfinishedMove) {
        mutableInterruptedMove.value = null
        scope.launch(Dispatchers.IO) { unfinishedMoves.forget(move) }
    }

    val reader by lazy { ContactReader(this, scope) }
    val accounts by lazy { Accounts(this) }
    val writer by lazy { ContactWriter(contentResolver, accounts) }
    val settings by lazy { Settings(this) }
    val addressLookup: AddressLookup by lazy { AndroidAddressLookup(this) }
    val photoFiles by lazy { PhotoFiles(this) }
    val shareFiles by lazy { ShareFiles(File(cacheDir, "shared")) }

    /** Reads the contacts itself, because [contacts] leaves some out. The folder is not backed up; see res/xml/backup_rules.xml. */
    val safetyCopies by lazy { SafetyCopies(File(filesDir, "safety"), reader) }
    private val cardFiles by lazy { CardFiles(reader) }

    /** Not backed up either, like all folders with contacts. */
    private val trashStore by lazy { CardStore(File(filesDir, "trash"), cardFiles) }
    val trash by lazy { Trash(trashStore, reader::loadByRaw, { writer.deleteIfUnchanged(it) }) }
    val trashRestore by lazy { TrashRestore(trashStore, restoring, accounts::all, bulkActions, history) }
    private val historyStore by lazy { CardStore(File(filesDir, "history"), cardFiles) }
    val history by lazy { History(historyStore) }
    val historyRestore by lazy { HistoryRestore(historyStore, restoring, pendingDelete, history) }
    val restoring by lazy { Restoring(safetyCopies, reader, writer, accounts, PhotoOrigins(File(filesDir, "photo-origins"))) { deviceCountryCode(this) } }
    val bulkActions by lazy {
        BulkActions(
            safetyCopies, writer, accounts, restoring, merging, moving,
            openCopy = { restores.openCopy },
            cutOffCopy = { safetyCopies.named(restores.cutOffCopy) },
            keepVersion = { raw, write -> history.keeping(Cause.RESTORE, raw, write = write) },
        )
    }
    val pairs by lazy {
        Pairs(reader::loadByRaw, reader::forMerging, accounts::all, { pendingDelete.hidden.value }, { deviceCountryCode(this) }, { settings.hiddenAccounts.first() })
    }
    val merging by lazy { Merging(pairs, pendingDelete, trash, history, writer::merge) }
    val moving by lazy { Moving(reader, writer, accounts, settings, pendingDelete, unfinishedMoves, history) }
    /** Holds only ids and is not backed up either. */
    private val unfinishedMoves by lazy { UnfinishedMoves(File(filesDir, "unfinished-moves")) }
    val moves by lazy { Moves(scope, moving, bulkActions) }
    val restores: Restores by lazy { Restores(scope, restoring, bulkActions, mark = File(filesDir, "unfinished-restore"), settle = pendingDelete::settle) }
    val imports by lazy { Imports(scope, File(cacheDir, "import"), bulkActions, mark = File(filesDir, "unfinished-import")) }
    val exports by lazy {
        Exports(scope, shareFiles, reader::withThumbnails, reader::loadAgain, reader::fullPhoto, { deviceCountryCode(this) })
    }
    val pendingDelete by lazy { PendingDelete(scope, awaitReload = { reader.reload() }) { trash.delete(it) } }

    val toldRuns = ToldRuns()

    /** What the user changes on the settings screen. */
    val settingChanges by lazy { InOrder(scope) }

    val birthdayReminder by lazy {
        BirthdayReminder(
            settings,
            AndroidReminderPhone(this, load = { reader.loadNow().withoutRawContacts(pendingDelete.hidden.value) }, displayOrder = { settings.displayOrder.first() }),
            scope,
        )
    }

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
