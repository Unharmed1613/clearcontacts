package eu.clearcontacts.app.ui.edit

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.EditForm
import eu.clearcontacts.app.core.FormField
import eu.clearcontacts.app.core.FormRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.Overlap
import eu.clearcontacts.app.core.Prefill
import eu.clearcontacts.app.core.PrefillNote
import eu.clearcontacts.app.core.Prefilled
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.changes
import eu.clearcontacts.app.core.hasSamePhoto
import eu.clearcontacts.app.core.inverse
import eu.clearcontacts.app.core.isEmptiedBy
import eu.clearcontacts.app.core.isResultOf
import eu.clearcontacts.app.core.photoWrite
import eu.clearcontacts.app.core.photos
import eu.clearcontacts.app.core.rebase
import eu.clearcontacts.app.core.shownPhoto
import eu.clearcontacts.app.core.toForm
import eu.clearcontacts.app.core.with
import eu.clearcontacts.app.core.withFullPhoto
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.AddressLookup
import eu.clearcontacts.app.data.Cause
import eu.clearcontacts.app.data.ContactRead
import eu.clearcontacts.app.data.ContactReader
import eu.clearcontacts.app.data.ContactWriter
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.data.deviceCountryCode
import eu.clearcontacts.app.ui.accounts.accountForNew
import eu.clearcontacts.app.ui.accounts.standsIn
import eu.clearcontacts.app.ui.permission.canWriteContacts
import eu.clearcontacts.app.ui.photo.PhotoForm
import eu.clearcontacts.app.ui.photo.PhotoInput
import eu.clearcontacts.app.ui.undoText
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Why nothing was saved. [EMPTY] is a new contact without anything, [EMPTIED] one from which everything was taken, and
 * [EMPTIED_PART] the same for one part of a linked Contact.
 */
enum class SaveProblem { EMPTY, EMPTIED, EMPTIED_PART, NO_ACCESS, DEVICE_LOCKED, REJECTED, GONE, UNREADABLE, FAILED }

/** How the form was left behind by saving. */
sealed interface SaveOutcome {
    /** The new Raw contact [rawId] and its [contact], which is null if it could not be read back. For [hasLighterPhoto] see [WriteResult.Done]. */
    data class Created(val contact: Contact?, val rawId: Long, val hasLighterPhoto: Boolean = false) : SaveOutcome
    data object Unchanged : SaveOutcome

    /**
     * [undo] is null if the old photo or the saved contact could not be read, or if somebody else wrote at the same time, whose
     * changes it would take back as well. If it [isKept], the history has the contact as it was before.
     */
    data class Changed(val undo: EditUndo?, val hasLighterPhoto: Boolean = false, val isKept: Boolean = true) : SaveOutcome
}

/** What happens when the user wants to leave the form. */
enum class Leaving {
    /** Nothing yet: it is being saved, and whether that worked decides. */
    WAIT,

    /** The input would be lost. */
    ASK,
    GO,
}

/** Takes an edit back that turned [before] into [after]. */
class EditUndo(private val before: RawContact, private val after: RawContact) {
    /** Writes nothing if the contact was changed since. Returns the text resource that says how it went. */
    suspend fun run(writer: ContactWriter): Int = undoText(writer.update(after, inverse(before, after)))
}

data class EditState(
    /** Null while loading. */
    val form: EditForm? = null,
    /** The form as it was filled in, to tell whether anything was typed. */
    val initialForm: EditForm? = null,
    val accounts: List<AccountInfo> = emptyList(),
    /** Where the contact is or will be stored; null until the user has chosen. */
    val account: AccountRef? = null,
    /** [account] is not the one the user has chosen, because that takes no new Contacts right now. */
    val accountStandsIn: Boolean = false,
    val hiddenAccounts: Set<String> = emptySet(),
    val pickingAccount: Boolean = false,
    /** Stays true after saving until the screen is left, so that a second tap cannot write again. */
    val saving: Boolean = false,
    /** Why the last attempt to save did not work; until the input changes or the next attempt. */
    val problem: SaveProblem? = null,
    /** Counts the problems, because the same one can come up twice in a row. */
    val problemCount: Int = 0,
    /** The contact was changed elsewhere, and the user has to say how to go on. */
    val conflict: Boolean = false,
    /** What was changed elsewhere and would be replaced by saving. */
    val overlaps: List<Overlap> = emptyList(),
    /** Counts how often there was something new to say about [overlaps]. */
    val overlapCount: Int = 0,
    /** The contact to edit no longer exists. */
    val missing: Boolean = false,
    /** The contact to edit could not be read, so there is no form. */
    val unreadable: Boolean = false,
    /** What there is to say about the form being filled in with what another app has sent. */
    val prefillNote: PrefillNote? = null,
    val outcome: SaveOutcome? = null,
) {
    val isTouched: Boolean get() = outcome == null && form != initialForm

    /** With what another change elsewhere has brought: [found], in addition to what is not saved yet from before. */
    fun withOverlaps(found: List<Overlap>): EditState =
        if (found.isEmpty()) this else copy(overlaps = (overlaps + found).distinct(), overlapCount = overlapCount + 1)
}

/**
 * The form for the Raw contact [rawId], or for a new one if that is null. The input is only kept here:
 * a long note would not fit into the saved instance state. The form already has what is in [prefill], from another app.
 */
class EditViewModel(
    application: Application,
    private val rawId: Long?,
    private val reader: ContactReader = (application as ClearContactsApp).reader,
    private val prefill: Prefill? = null,
    private val seesAccounts: () -> Boolean = application::canWriteContacts,
    addressLookup: AddressLookup = (application as ClearContactsApp).addressLookup,
) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp

    val photo = PhotoForm(viewModelScope, app.contentResolver, reader, app.photoFiles, onInput = { state = state.copy(problem = null) })

    val addressSearch = AddressSearch(viewModelScope, addressLookup, app.settings.addressSearch) { isWanted ->
        // Also if the form is left at once.
        app.settingChanges.launch { app.settings.setAddressSearch(isWanted) }
    }

    var state by mutableStateOf(EditState())
        private set

    /** Whether the accounts in [state] are all there are. Without access to the contacts, Android only tells of the Device account. */
    private var knowsAccounts = rawId != null

    /** The Raw contact as the form knows it; an empty one for a new contact. */
    private var base = RawContact(0, AccountRef(null, null), sourceId = null, version = 0, starred = false, rows = emptyList())

    init {
        viewModelScope.launch { if (rawId == null) startNew() else startEdit(rawId) }
    }

    private suspend fun startNew() {
        val filled = filled(EditForm(phones = listOf(FormRow(-1, "", 2, "")), emails = listOf(FormRow(-1, "", 1, ""))))
        val empty = EditState(form = filled.form, initialForm = filled.form, prefillNote = filled.note)
        state = if (seesAccounts()) loadAccounts()(empty) else empty
    }

    /** Finds out where the new contact can go. The result adds that to the state, which may have changed meanwhile. */
    private suspend fun loadAccounts(): (EditState) -> EditState {
        val accounts = app.accounts.all()
        val chosen = app.settings.newContactAccount.first()
        val account = accountForNew(chosen, app.accounts.defaultForNew(), accounts)
        val hidden = app.settings.hiddenAccounts.first()
        knowsAccounts = true
        return { it.copy(
            accounts = accounts,
            account = account?.ref,
            accountStandsIn = standsIn(account?.ref, chosen),
            hiddenAccounts = hidden,
            pickingAccount = account == null,
        ) }
    }

    /** Counts as untouched, because the other app still has what it has sent. */
    private fun filled(form: EditForm): Prefilled = prefill?.let { form.with(it, deviceCountryCode(app)) } ?: Prefilled(form, note = null)

    private suspend fun startEdit(rawId: Long) {
        when (val read = read(rawId)) {
            is RawRead.Found -> show(read.raw, app.accounts.all())
            RawRead.Gone -> state = state.copy(missing = true)
            RawRead.Failed -> state = state.copy(unreadable = true)
        }
    }

    private fun show(raw: RawContact, accounts: List<AccountInfo>) {
        base = raw
        photo.show(raw)
        val filled = filled(raw.toForm())
        state = EditState(form = filled.form, initialForm = filled.form, accounts = accounts, account = raw.account, prefillNote = filled.note)
    }

    /** [ContactRead] for one part of the Contact. */
    private sealed interface RawRead {
        class Found(val raw: RawContact) : RawRead
        data object Gone : RawRead
        data object Failed : RawRead
    }

    private suspend fun read(rawId: Long): RawRead = when (val read = reader.loadByRaw(rawId)) {
        is ContactRead.Found -> read.contact.raws.firstOrNull { it.id == rawId }?.let(RawRead::Found) ?: RawRead.Gone
        ContactRead.Gone -> RawRead.Gone
        ContactRead.Failed -> RawRead.Failed
    }

    /** Whether the Contact would still have other parts without [rawId]. */
    private suspend fun isLinked(rawId: Long): Boolean = (reader.loadByRaw(rawId) as? ContactRead.Found)?.contact.let { it != null && it.raws.size > 1 }

    fun update(change: (EditForm) -> EditForm) {
        // What is typed while saving would neither be saved nor asked about.
        if (state.saving) return
        val form = state.form?.let(change)
        if (form != state.form) state = state.copy(form = form, problem = null)
    }

    /** What leaving the form means right now. */
    fun leaving(): Leaving = when {
        state.saving -> Leaving.WAIT
        hasChanges() -> Leaving.ASK
        else -> Leaving.GO
    }

    /** More precise than [EditState.isTouched]. */
    private fun hasChanges(): Boolean =
        photo.input != PhotoInput.Unchanged || state.isTouched && state.form?.let { changes(base, it) }.orEmpty().isNotEmpty()

    fun pickAccount() {
        if (knowsAccounts) {
            state = state.copy(pickingAccount = true)
        } else if (!state.saving) write {
            state = loadAccounts()(state).copy(saving = false, pickingAccount = true)
        }
    }

    fun dismissAccountPicker() {
        state = state.copy(pickingAccount = false)
    }

    /** Stores the new contact in [account], and further ones too. */
    fun chooseAccount(account: AccountRef) {
        state = state.copy(account = account, accountStandsIn = false, pickingAccount = false, problem = null)
        viewModelScope.launch { app.settings.setNewContactAccount(account) }
    }

    fun report(problem: SaveProblem) {
        state = state.copy(problem = problem, problemCount = state.problemCount + 1)
    }

    fun save() {
        val form = state.form ?: return
        if (state.saving || state.conflict || photo.isBusy) return
        state = state.copy(problem = null)
        if (rawId != null) return write { saveEdit(rawId, form, photo.input) }
        val rows = changes(base, form).filterIsInstance<RowChange.Insert>().map { it.row }
        val account = state.account
        when {
            rows.isEmpty() -> report(SaveProblem.EMPTY)
            // The user has only just allowed it.
            !knowsAccounts -> write {
                state = loadAccounts()(state).copy(saving = false)
                // Only goes on if it is where the user wants it.
                if (state.account != null && !state.accountStandsIn) save() else pickAccount()
            }
            account == null -> pickAccount()
            else -> {
                val picture = (photo.input as? PhotoInput.New)?.let { DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = it.jpeg) }
                write { saveNew(account, rows + listOfNotNull(picture)) }
            }
        }
    }

    private fun write(block: suspend () -> Unit) {
        state = state.copy(saving = true)
        viewModelScope.launch { block() }
    }

    private suspend fun saveNew(account: AccountRef, rows: List<DataRow>) {
        when (val result = app.writer.create(account, rows)) {
            is WriteResult.Done -> finish(SaveOutcome.Created((reader.loadByRaw(result.rawId) as? ContactRead.Found)?.contact, result.rawId, result.hasLighterPhoto))
            // Android's default account has changed since the form was opened.
            WriteResult.DeviceLocked -> fail(SaveProblem.DEVICE_LOCKED, app.accounts.all())
            WriteResult.Rejected -> fail(SaveProblem.REJECTED, app.accounts.all())
            is WriteResult.Failed -> fail(result.problem())
            WriteResult.Conflict -> fail(SaveProblem.FAILED)
        }
    }

    /** Writes the text and the photo together. */
    private suspend fun saveEdit(rawId: Long, form: EditForm, input: PhotoInput) {
        val before = base
        val changes = changes(before, form) + when (input) {
            PhotoInput.Unchanged -> emptyList()
            PhotoInput.Removed -> before.photos.map { RowChange.Delete(it.id) }
            is PhotoInput.New -> listOf(before.photoWrite(input.jpeg))
        }
        if (changes.isEmpty()) return finish(SaveOutcome.Unchanged)
        if (isEmptiedBy(before, changes)) return fail(if (isLinked(rawId)) SaveProblem.EMPTIED_PART else SaveProblem.EMPTIED)
        // Read now, because afterwards the whole photo is gone. Without it there is no undo.
        val undoable = if (input == PhotoInput.Unchanged) before else before.withFullPhoto(reader.fullPhoto(before))
        var isKept = true
        when (val result = app.history.keeping(Cause.EDIT, before, onNotKept = { isKept = false }) { app.writer.update(before, changes) }) {
            is WriteResult.Done -> {
                val after = (read(rawId) as? RawRead.Found)?.raw?.takeIf { isResultOf(before, changes, it) }
                finish(SaveOutcome.Changed(if (undoable != null && after != null) EditUndo(undoable, after) else null, result.hasLighterPhoto, isKept))
            }
            WriteResult.Conflict -> {
                val read = read(rawId)
                val now = (read as? RawRead.Found)?.raw
                when {
                    read == RawRead.Failed -> fail(SaveProblem.UNREADABLE)
                    now == null -> fail(SaveProblem.GONE)
                    // Something changed that the form does not show, or not change of the photo, and saving leaves it alone.
                    now.toForm() == before.toForm() && now.version != before.version && photoOverlap(input, before, now) == null -> {
                        base = now
                        photo.show(now)
                        saveEdit(rawId, form, photo.input)
                    }
                    else -> state = state.copy(saving = false, conflict = true)
                }
            }
            is WriteResult.Failed -> fail(result.problem())
            WriteResult.DeviceLocked, WriteResult.Rejected -> fail(SaveProblem.FAILED)
        }
    }

    /** The photo that was changed elsewhere after [before] was read and that [input] would replace. */
    private fun photoOverlap(input: PhotoInput, before: RawContact, now: RawContact): Overlap? = when {
        input == PhotoInput.Unchanged || now.hasSamePhoto(before) -> null
        else -> Overlap(FormField.PHOTO, if (now.shownPhoto == null) "" else getApplication<Application>().getString(R.string.photo_replaced))
    }

    private fun WriteResult.Failed.problem() = if (cause is SecurityException) SaveProblem.NO_ACCESS else SaveProblem.FAILED

    private fun fail(problem: SaveProblem, accounts: List<AccountInfo> = state.accounts) {
        state = state.copy(saving = false, accounts = accounts)
        report(problem)
    }

    private fun finish(outcome: SaveOutcome) {
        state = state.copy(outcome = outcome)
    }

    /** After a conflict: drops the input and shows the contact as it is now. */
    fun reload() = afterConflict {
        photo.reset()
        show(it, state.accounts)
    }

    /**
     * After a conflict: keeps the input and takes over the rest as it is now. What was changed in both
     * places is named in [EditState.overlaps], so saving never replaces it unseen.
     */
    fun keepEditing() = afterConflict { now ->
        val rebased = rebase(base, state.form ?: return@afterConflict, now)
        val overlaps = rebased.overlaps + listOfNotNull(photoOverlap(photo.input, base, now))
        base = now
        photo.show(now)
        state = state.copy(form = rebased.form, initialForm = now.toForm(), saving = false).withOverlaps(overlaps)
    }

    private fun afterConflict(goOn: (RawContact) -> Unit) {
        val rawId = rawId ?: return
        if (!state.conflict) return
        state = state.copy(conflict = false, saving = true)
        viewModelScope.launch {
            when (val read = read(rawId)) {
                is RawRead.Found -> goOn(read.raw)
                RawRead.Gone -> fail(SaveProblem.GONE)
                // The next attempt to save comes upon the conflict again.
                RawRead.Failed -> fail(SaveProblem.UNREADABLE)
            }
        }
    }

    override fun onCleared() = photo.close()
}
