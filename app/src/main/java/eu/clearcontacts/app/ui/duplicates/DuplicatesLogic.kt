package eu.clearcontacts.app.ui.duplicates

import android.os.TransactionTooLargeException
import androidx.annotation.StringRes
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.CUSTOM_TYPE
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MatchReason
import eu.clearcontacts.app.core.MergeObstacle
import eu.clearcontacts.app.core.MergePlan
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.conflictingDefaults
import eu.clearcontacts.app.core.meaningfulColumns
import eu.clearcontacts.app.core.titleOf
import eu.clearcontacts.app.data.BulkChangeRunningException
import eu.clearcontacts.app.data.NoSafetyCopyException
import eu.clearcontacts.app.data.NoTrashException
import eu.clearcontacts.app.data.PairRead
import eu.clearcontacts.app.data.UnreadablePairException
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.ui.contact.entries
import eu.clearcontacts.app.ui.contact.rowText
import eu.clearcontacts.app.ui.contact.shownRows

/**
 * One value in the preview; [isNew] if the Contact that stays does not have it yet. It is called [label], or else
 * [labelText], or else what the [row] is.
 */
data class PreviewLine(val row: DataRow, val label: String?, val value: String, val isNew: Boolean, @param:StringRes val labelText: Int? = null)

/** Details of a company that the contact screen does not show. */
private val COMPANY_DETAILS = mapOf(6 to R.string.company_task, 7 to R.string.company_symbol, 8 to R.string.company_phonetic, 9 to R.string.company_office)

/** All that [raw] has to show, also what the contact screen leaves out; [before] are the lines that are not new. */
fun previewLines(raw: RawContact, before: List<PreviewLine>? = null): List<PreviewLine> {
    val shown = shownRows(raw).flatMap { row -> entries(row).map { PreviewLine(row, it.label, it.value, isNew = false) } }
    val details = raw.rows.filter { it.mimeType == MimeTypes.ORGANIZATION }.flatMap { row ->
        COMPANY_DETAILS.mapNotNull { (column, text) -> row.values[column]?.takeIf { it.isNotBlank() }?.let { PreviewLine(row, null, it, isNew = false, text) } }
    }
    fun PreviewLine.content() = listOf(row.mimeType, label, labelText, value)
    val known = before?.map { it.content() }?.toSet()
    return (shown + details).map { it.copy(isNew = known != null && it.content() !in known) }
}

/** What [row] holds beside the text that it is shown with, such as something of another app. */
fun otherTexts(row: DataRow): List<String> {
    val shown = if (row.mimeType == MimeTypes.NAME) nameText(row) else rowText(row)
    return row.meaningfulColumns.filter { it != 3 || row.mimeType == MimeTypes.NAME || ownLabel(row) == null }
        .map { row.values.getValue(it).trim() }.filter { !shown.contains(it, ignoreCase = true) }.distinct()
}

/** What the preview shows of the merged Contact, apart from name and photo. */
data class MergePreview(
    val merged: RawContact,
    val lines: List<PreviewLine>,
    /** How many groups and rows of other apps come along, which have no text to show. */
    val newGroups: Int,
    val newOther: Int,
    /** What is on neither the merged Contact nor the phone afterwards. */
    val notTaken: List<DataRow>,
)

fun mergePreview(plan: MergePlan, chosen: Map<String, DataRow>): MergePreview {
    val merged = plan.merged(chosen)
    val lines = previewLines(merged, before = previewLines(plan.keep))
    val hidden = plan.changes.mapNotNull { (it as? RowChange.Insert)?.row }.filter { row ->
        row.mimeType != MimeTypes.NAME && row.mimeType != MimeTypes.PHOTO && lines.none { it.row.mimeType == row.mimeType && it.row.values == row.values }
    }
    return MergePreview(
        merged,
        lines,
        newGroups = hidden.count { it.mimeType == MimeTypes.GROUP },
        newOther = hidden.count { it.mimeType != MimeTypes.GROUP },
        notTaken = plan.notTaken(chosen),
    )
}

/** The user's own word for what [row] is, if there is one. */
fun ownLabel(row: DataRow): String? = row.values[3]?.takeIf { row.values[2] == CUSTOM_TYPE.toString() && it.isNotBlank() }

/** The name in [row] with its phonetic parts, in which two equal names can differ. */
fun nameText(row: DataRow): String {
    val phonetic = listOf(9, 8, 7).mapNotNull { row.values[it] }.filter { it.isNotBlank() }.joinToString(" ")
    return listOf(titleOf(listOf(row)).orEmpty(), phonetic).filter { it.isNotEmpty() }.joinToString("\n")
}

@StringRes
fun reasonText(reason: MatchReason): Int = when (reason) {
    MatchReason.PHONE -> R.string.duplicates_same_number
    MatchReason.EMAIL -> R.string.duplicates_same_email
    MatchReason.NAME -> R.string.duplicates_same_name
}

/** Why merging is not offered. */
@StringRes
fun obstacleText(obstacle: MergeObstacle): Int = when (obstacle) {
    MergeObstacle.LINKED -> R.string.merge_not_linked
    MergeObstacle.OTHER_ACCOUNT -> R.string.merge_not_other_account
    MergeObstacle.READ_ONLY -> R.string.merge_not_read_only
    MergeObstacle.UNKNOWN_DATA -> R.string.merge_not_unknown_data
    MergeObstacle.LOCKED -> R.string.merge_not_locked
    MergeObstacle.UNREADABLE -> R.string.merge_not_unreadable
}

/** Why merging failed, for a [result] that is neither done nor a conflict. */
@StringRes
fun mergeProblem(result: WriteResult): Int = when ((result as? WriteResult.Failed)?.cause) {
    is NoSafetyCopyException -> R.string.merge_no_copy
    is NoTrashException -> R.string.merge_no_trash
    is UnreadablePairException -> R.string.pair_unreadable
    is BulkChangeRunningException -> R.string.merge_other_running
    is TransactionTooLargeException -> R.string.merge_too_large
    is SecurityException -> R.string.save_no_access
    else -> R.string.merge_failed
}

/** What linking the two of [pair] means, as sentences. */
fun linkHint(pair: PairRead.Found): List<Int> {
    val kinds = conflictingDefaults(pair.a, pair.b)
    val lost = listOfNotNull(
        R.string.pair_link_default_number.takeIf { MimeTypes.PHONE in kinds },
        R.string.pair_link_default_email.takeIf { MimeTypes.EMAIL in kinds },
    )
    return if (lost.isEmpty()) listOf(R.string.pair_link_hint) else listOf(R.string.pair_link_hint_short) + lost
}
