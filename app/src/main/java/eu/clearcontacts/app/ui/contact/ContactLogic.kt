package eu.clearcontacts.app.ui.contact

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Birthday
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.NoteBlock
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.addressText
import eu.clearcontacts.app.core.meaning
import eu.clearcontacts.app.core.parseBirthday
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.AccountKind
import eu.clearcontacts.app.data.ContactRead
import eu.clearcontacts.app.data.firstOf
import eu.clearcontacts.app.ui.accounts.writableParts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The Contact that the Raw contact [rawId] belongs to. */
fun List<Contact>.withRaw(rawId: Long): Contact? = firstOrNull { contact -> contact.raws.any { it.id == rawId } }

/**
 * The Raw contact that a screen of this Contact stays with if the parts are separated: the first of [known], those that it has
 * shown so far, that is still there. Otherwise the one that gives the name.
 */
fun Contact.anchor(known: List<Long>): Long = known.firstOrNull { id -> raws.any { it.id == id } } ?: namedAfter.id

/**
 * The Contact that the first of the Raw contacts [known] belongs to by now, or if it is not among these, what [load] finds for
 * them after [shown] was seen last; see [firstOf].
 */
suspend fun List<Contact>.follow(known: List<Long>, shown: Contact?, load: suspend (Long) -> ContactRead): ContactRead =
    withRaw(known.first())?.let(ContactRead::Found) ?: firstOf(known, shown, load)

/**
 * The Raw contact that a screen stays with, at first [rawId]. [latestId] gives its id after moves in this run of the app; what is
 * [save]d in [saved] is still known after Android has ended the app.
 */
class OpenedRaw(private val saved: SavedStateHandle, rawId: Long, private val latestId: (Long) -> Long) {
    private val mutableAnchor = MutableStateFlow(saved.get<Long>(KEY) ?: rawId)

    /** Changes if the screen has to stay with another part; a move does not change it. */
    val anchor: StateFlow<Long> = mutableAnchor.asStateFlow()

    /** The id that it has by now. */
    val id: Long get() = latestId(mutableAnchor.value)

    /** By now, this one and then the other parts of [shown], the Contact as it was shown last. */
    fun known(shown: Contact?): List<Long> = (listOf(mutableAnchor.value) + shown?.raws.orEmpty().map { it.id }).map(latestId).distinct()

    fun stayWith(rawId: Long) {
        mutableAnchor.value = rawId
    }

    /** Only from the main thread, as [saved] asks for that. */
    fun save() {
        saved[KEY] = id
    }

    private companion object {
        const val KEY = "rawId"
    }
}

/** The kinds of data on the contact screen, from top to bottom. */
private val SHOWN = listOf(
    MimeTypes.NICKNAME,
    MimeTypes.ORGANIZATION,
    MimeTypes.PHONE,
    MimeTypes.EMAIL,
    MimeTypes.MESSENGER,
    MimeTypes.SIP,
    MimeTypes.ADDRESS,
    MimeTypes.WEBSITE,
    MimeTypes.EVENT,
    MimeTypes.RELATION,
    MimeTypes.NOTE,
)

/** The rows of [raw] that the contact screen shows, in its order. */
fun shownRows(raw: RawContact): List<DataRow> =
    raw.rows.filter { it.mimeType in SHOWN && rowText(it).isNotBlank() }.sortedBy { SHOWN.indexOf(it.mimeType) }

/** The parts of a Contact that the contact screen lists: all but those of apps, such as Meet, that only repeat what others say. */
fun shownParts(raws: List<RawContact>, accounts: List<AccountInfo>, countryCode: String): List<RawContact> {
    fun RawContact.meanings() = shownRows(this).map { it.mimeType to it.meaning(countryCode) }
    val (apps, places) = raws.partition { raw -> accounts.any { it.ref == raw.account && !it.isPlace } }
    if (places.isEmpty()) return raws
    val known = places.flatMapTo(mutableSetOf()) { it.meanings() }
    return raws - apps.filter { known.containsAll(it.meanings()) }.toSet()
}

/** The text of [row] as the user wrote it, an address as is usual in its country. */
fun rowText(row: DataRow): String {
    if (row.mimeType == MimeTypes.ADDRESS) return addressText(row).orEmpty()
    // Company, job title, department.
    val columns = if (row.mimeType == MimeTypes.ORGANIZATION) listOf(1, 4, 5) else listOf(1)
    return columns.mapNotNull { row.values[it] }.filter { it.isNotBlank() }.joinToString("\n")
}

/** Like [rowText], but a date is written by [date] if it can be read. */
fun shownText(row: DataRow, date: (Birthday) -> String): String {
    val text = rowText(row)
    return if (row.mimeType == MimeTypes.EVENT) parseBirthday(text)?.let(date) ?: text else text
}

/** What a [row] with a company is called: a position on its own is none. */
@StringRes
fun organizationLabel(row: DataRow): Int =
    if (row.values[1].isNullOrBlank() && !row.values[4].isNullOrBlank()) R.string.field_job_title else R.string.field_organization

/** What tells [raw] apart from other parts of the same Contact: its name and the first of its other data; for [date] see [shownText]. */
fun partSummary(raw: RawContact, date: (Birthday) -> String): String =
    listOfNotNull(raw.rows.firstOrNull { it.mimeType == MimeTypes.NAME }?.values?.get(1), shownRows(raw).firstOrNull()?.let { shownText(it, date) })
        .filter { it.isNotBlank() }.joinToString(" · ") { it.lineSequence().first { line -> line.isNotBlank() } }

/** What the user knows [account] by, as [accounts] tell; [device] is the word for the Device account. */
fun accountLabel(account: AccountRef, accounts: List<AccountInfo>, device: String): String {
    val info = accounts.firstOrNull { it.ref == account }
    // The device's word comes from the screen, which knows the current language.
    return if (info?.kind == AccountKind.DEVICE) device else info?.label ?: account.name ?: account.type ?: device
}

/** One labelled text on the contact screen; [label] is null for the name of the row's own kind. */
data class Entry(val label: String?, val value: String)

/** What the screen lists for [row]: a note gives each Custom field and then its remaining text. */
fun entries(row: DataRow): List<Entry> {
    if (row.mimeType != MimeTypes.NOTE) return listOf(Entry(null, rowText(row)))
    val note = NoteBlock.parse(rowText(row))
    return note.fields.map { Entry(it.label, it.value) } +
        listOfNotNull(note.text.takeIf { it.isNotBlank() }?.let { Entry(null, it) })
}

/** What deleting a Contact means: [parts] go; those in the Accounts [staying] cannot be deleted. */
data class Deletion(val parts: List<RawContact>, val staying: List<AccountRef>) {
    val rawIds: List<Long> get() = parts.map { it.id }

    /**
     * What of this the user was asked about, by the [ids] of the parts. If none of them is there any more, all of this, which
     * the user has to agree to anew.
     */
    fun asked(ids: List<Long>): Deletion = copy(parts = parts.filter { it.id in ids }.ifEmpty { parts })

    /** Whether agreeing to delete the parts [ids] still means this, and nothing that has come or gone since. */
    fun isAgreedBy(ids: List<Long>): Boolean = ids.toSet() == rawIds.toSet()
}

/** The [Deletion] of the Contact with the parts [raws]; null if none of them can be deleted. */
fun deletion(raws: List<RawContact>, accounts: List<AccountInfo>): Deletion? {
    val going = writableParts(raws, accounts)
    if (going.isEmpty()) return null
    return Deletion(going, (raws - going.toSet()).map { it.account }.distinct())
}
