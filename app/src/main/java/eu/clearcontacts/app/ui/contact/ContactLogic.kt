package eu.clearcontacts.app.ui.contact

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact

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

/** The text of [row] as the user wrote it. */
fun rowText(row: DataRow): String {
    // Company, job title, department.
    val columns = if (row.mimeType == MimeTypes.ORGANIZATION) listOf(1, 4, 5) else listOf(1)
    return columns.mapNotNull { row.values[it] }.filter { it.isNotBlank() }.joinToString("\n")
}

/** What the user knows [account] by; [device] is the word for the Device account. */
fun accountLabel(account: AccountRef, device: String): String = account.name ?: account.type ?: device
