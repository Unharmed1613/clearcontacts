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
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.changes
import eu.clearcontacts.app.core.hasSamePhoto
import eu.clearcontacts.app.core.inverse
import eu.clearcontacts.app.core.isResultOf
import eu.clearcontacts.app.core.photoWrite
import eu.clearcontacts.app.core.photos
import eu.clearcontacts.app.core.rebase
import eu.clearcontacts.app.core.shownPhoto
import eu.clearcontacts.app.core.toForm
import eu.clearcontacts.app.core.withFullPhoto
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.ContactWriter
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.ui.accounts.accountForNew
import eu.clearcontacts.app.ui.accounts.standsIn
import eu.clearcontacts.app.ui.photo.PhotoForm
import eu.clearcontacts.app.ui.photo.PhotoInput
import eu.clearcontacts.app.ui.photo.isSameImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Why nothing was saved, or with [PHOTO] not all of it. */
enum class SaveProblem {
    EMPTY, NO_ACCESS, DEVICE_LOCKED, REJECTED, GONE, FAILED,

    /** Everything else was saved, only the new photo was not. */
    PHOTO,
}

/** How the form was left behind by saving. */
sealed interface SaveOutcome {
    /** [contact] is null if it could not be read back. */
    data class Created(val contact: Contact?) : SaveOutcome
    data object Unchanged : SaveOutcome

    /** [undo] is null if somebody else wrote at the same time, whose changes it would take back as well. */
    data class Changed(val undo: EditUndo?) : SaveOutcome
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
    suspend fun run(writer: ContactWriter): Int = when (writer.update(after, inverse(before, after))) {
        is WriteResult.Done -> R.string.undone
        WriteResult.Conflict -> R.string.undo_conflict
        else -> R.string.undo_failed
    }
}

/** Where undo goes back to: [raw], whose whole photo is [photo]. */
private class UndoStart(private val raw: RawContact, private val photo: ByteArray?) {
    /** Null if the photo was changed and cannot be brought back. */
    fun undo(after: RawContact): EditUndo? = (if (after.photos == raw.photos) raw else raw.withFullPhoto(photo))?.let { EditUndo(it, after) }
}

/** What is left of an attempt to save that could not store [photo]; [start] is null if undo would hit changes of others as well. */
private data class Unfinished(val start: UndoStart?, val photo: ByteArray, val savedText: Boolean)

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
    /** The contact to edit no longer exists. */
    val missing: Boolean = false,
    val outcome: SaveOutcome? = null,
) {
    val isTouched: Boolean get() = outcome == null && form != initialForm
}

/**
 * The form for the Raw contact [rawId], or for a new one if that is null. The input is only kept here:
 * a long note would not fit into the saved instance state. [photoWriter] stores new photos.
 */
class EditViewModel(
    application: Application,
    private val rawId: Long?,
    private val photoWriter: ContactWriter = (application as ClearContactsApp).writer,
) : AndroidViewModel(application) {
    private val app = application as ClearContactsApp

    val photo = PhotoForm(viewModelScope, app.contentResolver, app.reader, app.photoFiles, onInput = { state = state.copy(problem = null) })

    var state by mutableStateOf(EditState())
        private set

    /** The Raw contact as the form knows it; an empty one for a new contact. */
    private var base = RawContact(0, AccountRef(null, null), sourceId = null, version = 0, starred = false, rows = emptyList())

    private var unfinished: Unfinished? = null

    init {
        viewModelScope.launch { if (rawId == null) startNew() else startEdit(rawId) }
    }

    private suspend fun startNew() {
        val accounts = app.accounts.all()
        val chosen = app.settings.newContactAccount.first()
        val account = accountForNew(chosen, app.accounts.defaultForNew(), accounts)
        val form = EditForm(phones = listOf(FormRow(-1, "", 2, "")), emails = listOf(FormRow(-1, "", 1, "")))
        state = EditState(
            form = form,
            initialForm = form,
            accounts = accounts,
            account = account?.ref,
            accountStandsIn = standsIn(account?.ref, chosen),
            hiddenAccounts = app.settings.hiddenAccounts.first(),
            pickingAccount = account == null,
        )
    }

    private suspend fun startEdit(rawId: Long) {
        val raw = read(rawId)
        if (raw == null) state = state.copy(missing = true) else show(raw, app.accounts.all())
    }

    private fun show(raw: RawContact, accounts: List<AccountInfo>) {
        base = raw
        photo.show(raw)
        val form = raw.toForm()
        state = EditState(form = form, initialForm = form, accounts = accounts, account = raw.account)
    }

    private suspend fun read(rawId: Long): RawContact? = app.reader.loadByRaw(rawId)?.raws?.firstOrNull { it.id == rawId }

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
        state = state.copy(pickingAccount = true)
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
            is WriteResult.Done -> finish(SaveOutcome.Created(app.reader.loadByRaw(result.rawId)))
            // Android's default account has changed since the form was opened.
            WriteResult.DeviceLocked -> fail(SaveProblem.DEVICE_LOCKED, app.accounts.all())
            WriteResult.Rejected -> fail(SaveProblem.REJECTED, app.accounts.all())
            is WriteResult.Failed -> fail(result.problem())
            WriteResult.Conflict -> fail(SaveProblem.FAILED)
        }
    }

    /**
     * Writes the text first and then a new photo, which Android stores on its own. Removing a photo goes
     * along with the text.
     */
    private suspend fun saveEdit(rawId: Long, form: EditForm, input: PhotoInput) {
        val before = base
        val earlier = unfinished
        val jpeg = (input as? PhotoInput.New)?.jpeg
        val removal = if (input == PhotoInput.Removed) before.photos.map { RowChange.Delete(it.id) } else emptyList()
        val changes = changes(before, form) + removal
        if (changes.isEmpty() && jpeg == null) {
            return finish(if (earlier?.savedText == true) SaveOutcome.Changed(earlier.start?.undo(before)) else SaveOutcome.Unchanged)
        }
        // Read now, because afterwards the whole photo is gone.
        val start = if (earlier != null) earlier.start else UndoStart(before, if (input == PhotoInput.Unchanged) null else app.reader.fullPhoto(before))
        if (changes.isNotEmpty()) when (val result = app.writer.update(before, changes)) {
            is WriteResult.Done -> Unit
            WriteResult.Conflict -> return resolveConflict(rawId, form, input)
            is WriteResult.Failed -> return fail(result.problem())
            WriteResult.DeviceLocked, WriteResult.Rejected -> return fail(SaveProblem.FAILED)
        }
        if (jpeg != null) {
            val saved = if (changes.isEmpty()) before else read(rawId) ?: return fail(SaveProblem.GONE)
            val result = if (saved.hasSamePhoto(before)) photoWriter.setPhoto(rawId, jpeg, saved) else WriteResult.Conflict
            when {
                result is WriteResult.Done -> Unit
                changes.isNotEmpty() -> return keepPhotoForNextTime(rawId, before, changes, start, jpeg)
                result == WriteResult.Conflict -> return resolveConflict(rawId, form, input)
                else -> {
                    val savedText = earlier?.savedText == true
                    unfinished = Unfinished(start, jpeg, savedText)
                    return fail(if (savedText) SaveProblem.PHOTO else (result as? WriteResult.Failed)?.problem() ?: SaveProblem.FAILED)
                }
            }
        }
        val written = changes + listOfNotNull(jpeg?.let(before::photoWrite))
        val after = read(rawId)?.takeIf { isResultOf(before, written, it) }
        finish(SaveOutcome.Changed(after?.let { start?.undo(it) }))
    }

    /** The text of the form is stored by [changes], its new photo [jpeg] is not. Goes on from there, so that the text is not written twice. */
    private suspend fun keepPhotoForNextTime(rawId: Long, before: RawContact, changes: List<RowChange>, start: UndoStart?, jpeg: ByteArray) {
        val now = read(rawId) ?: return fail(SaveProblem.GONE)
        unfinished = Unfinished(start.takeIf { isOwnResult(before, changes, jpeg, now) }, jpeg, savedText = true)
        val overlaps = listOfNotNull(photoOverlap(before, now))
        base = now
        photo.show(now)
        val form = now.toForm()
        state = state.copy(form = form, initialForm = form, overlaps = overlaps)
        fail(SaveProblem.PHOTO)
    }

    /** Nothing was written, because the contact is no longer as the form knows it. Asks the user, if that matters to the form. */
    private suspend fun resolveConflict(rawId: Long, form: EditForm, input: PhotoInput) {
        val before = base
        val now = read(rawId) ?: return fail(SaveProblem.GONE)
        // What the form does not show, or does not change of the photo, is left alone by saving.
        if (now.toForm() == before.toForm() && now.version != before.version && (input == PhotoInput.Unchanged || photoOverlap(before, now) == null)) {
            unfinished = unfinished?.let { it.copy(start = it.start.takeIf { _ -> isOwnResult(before, emptyList(), it.photo, now) }) }
            base = now
            photo.show(now)
            saveEdit(rawId, form, photo.input)
        } else {
            state = state.copy(saving = false, conflict = true)
        }
    }

    /** Whether only this form wrote since [before]: [changes] and maybe [jpeg], which can arrive late. */
    private suspend fun isOwnResult(before: RawContact, changes: List<RowChange>, jpeg: ByteArray, now: RawContact): Boolean =
        isResultOf(before, changes, now) || shows(now, jpeg) && isResultOf(before, changes + before.photoWrite(jpeg), now)

    /** The photo that was stored elsewhere after [before] was read; null if it is the same or one that this form tried to store. */
    private suspend fun photoOverlap(before: RawContact, now: RawContact): Overlap? = when {
        now.hasSamePhoto(before) || unfinished?.let { shows(now, it.photo) } == true -> null
        else -> Overlap(FormField.PHOTO, if (now.shownPhoto == null) "" else getApplication<Application>().getString(R.string.photo_replaced))
    }

    private suspend fun shows(raw: RawContact, jpeg: ByteArray): Boolean =
        raw.shownPhoto?.blob?.let { withContext(Dispatchers.Default) { isSameImage(it, jpeg) } } == true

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
        unfinished = null
        photo.reset()
        show(it, state.accounts)
    }

    /**
     * After a conflict: keeps the input and takes over the rest as it is now. What was changed in both
     * places is named in [EditState.overlaps], so saving never replaces it unseen.
     */
    fun keepEditing() = afterConflict { now ->
        val rebased = rebase(base, state.form ?: return@afterConflict, now)
        val photoOverlap = photoOverlap(base, now)
        unfinished = unfinished?.copy(start = null)
        base = now
        photo.show(now)
        val overlaps = (state.overlaps + rebased.overlaps + listOfNotNull(photoOverlap.takeIf { photo.input != PhotoInput.Unchanged })).distinct()
        state = state.copy(form = rebased.form, initialForm = now.toForm(), overlaps = overlaps, saving = false)
    }

    private fun afterConflict(goOn: suspend (RawContact) -> Unit) {
        val rawId = rawId ?: return
        if (!state.conflict) return
        state = state.copy(conflict = false, saving = true)
        viewModelScope.launch { read(rawId)?.let { goOn(it) } ?: fail(SaveProblem.GONE) }
    }

    override fun onCleared() = photo.close()
}
