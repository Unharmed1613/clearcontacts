package eu.clearcontacts.app.ui.safety

import eu.clearcontacts.app.core.Birthday
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.Difference
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.titleOf
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.Place
import eu.clearcontacts.app.data.account
import eu.clearcontacts.app.data.placeFor
import eu.clearcontacts.app.ui.contact.entries
import eu.clearcontacts.app.ui.contact.shownText
import java.text.Collator

/** One value in the preview: what is there [now] and what will be [then]. Null for nothing, so without [then] it is removed. */
data class ChangeLine(val label: String, val now: String?, val then: String?)

/** The differences by what happens to them, each sorted by title. */
class RestoreLists(val missing: List<Difference.Missing>, val changed: List<Difference.Changed>)

fun restoreLists(differences: List<Difference>): RestoreLists {
    val collator = Collator.getInstance()
    val sorted = differences.map { it to collator.getCollationKey(it.title) }.sortedBy { it.second }.map { it.first }
    return RestoreLists(sorted.filterIsInstance<Difference.Missing>(), sorted.filterIsInstance<Difference.Changed>())
}

/** What the Contact is called on the phone, or in the copy if it is missing; empty if nothing names it. */
val Difference.title: String
    get() = titleOf(
        when (this) {
            is Difference.Missing -> card.rows
            is Difference.Changed -> current.rows
        },
    ).orEmpty()

/** The changes of values in words. [date] writes a date, [label] names the kind of a row, [default] is the word for the one that is used by default. */
fun changeLines(changed: Difference.Changed, date: (Birthday) -> String, label: (DataRow) -> String, default: String): List<ChangeLine> {
    fun row(id: Long) = changed.current.rows.first { it.id == id }
    return changed.changes.map { change ->
        when (change) {
            is RowChange.Delete -> row(change.rowId).let { ChangeLine(label(it), it.text(date), null) }
            is RowChange.Insert -> change.row.let { ChangeLine(label(it), null, it.text(date) + if (it.isSuperPrimary) " ($default)" else "") }
            is RowChange.Update -> {
                val old = row(change.row.id)
                val hasOtherText = old.text(date) != change.row.text(date)
                // Whether there is a company, which the label tells there, is seen in the text.
                val hasOtherLabel = old.mimeType != MimeTypes.ORGANIZATION && label(old) != label(change.row)
                val hasOtherDefault = old.isSuperPrimary != change.row.isSuperPrimary
                fun words(row: DataRow): String {
                    // Something must be seen to change, if only a part that is not shown elsewhere.
                    val text = if (hasOtherText || hasOtherLabel || hasOtherDefault) row.text(date) else row.details
                    val marks = listOfNotNull(label(row).takeIf { hasOtherLabel }, default.takeIf { hasOtherDefault && row.isSuperPrimary })
                    return if (marks.isEmpty()) text else "$text (${marks.joinToString()})"
                }
                ChangeLine(label(change.row), words(old), words(change.row))
            }
        }
    }
}

/** As the contact screen shows it, so without the marks of Custom fields. */
private fun DataRow.text(date: (Birthday) -> String): String =
    (if (mimeType == MimeTypes.NOTE) entries(this).joinToString("\n") { listOfNotNull(it.label, it.value).joinToString(": ") } else shownText(this, date))
        .ifBlank { details }

/** Every value of the row but its type, which the label tells. */
private val DataRow.details: String
    get() {
        val withoutType = if (mimeType == MimeTypes.NAME) values else values - setOf(2, 3)
        // The whole name says nothing about its parts.
        val parts = if (mimeType == MimeTypes.NAME && values.size > 1) withoutType - 1 else withoutType
        return parts.toSortedMap().values.filter { it.isNotBlank() }.joinToString()
    }

/** What fits into the preview of [text]. If it starts like [other], which stands next to it, it begins shortly before they differ. */
fun excerpt(text: String, other: String?): String {
    val same = if (other == null) 0 else text.commonPrefixWith(other).length
    var start = if (same > LEAD * 2) same - LEAD else 0
    if (start > 0 && text[start].isLowSurrogate()) start++
    var end = minOf(start + EXCERPT, text.length)
    if (end < text.length && text[end].isLowSurrogate()) end--
    return (if (start > 0) "…" else "") + text.substring(start, end) + if (end < text.length) "…" else ""
}

private const val LEAD = 20
private const val EXCERPT = 200

/** Whether one of [chosen] has to be created again where nothing can be created right now, so that the user has to choose another Account. */
fun needsTarget(chosen: List<Difference>, accounts: List<AccountInfo>): Boolean =
    chosen.any { it is Difference.Missing && placeFor(it.account, accounts) == Place.Locked }

/** Whether [difference] can be restored at all: not if it is missing and its Account is as well. */
fun canBeRestored(difference: Difference, accounts: List<AccountInfo>): Boolean =
    difference !is Difference.Missing || placeFor(difference.account, accounts) != Place.Gone

/** What is [chosen] after the user has ticked or unticked "select all", which stands for [allPlaces]. What was picked by hand besides them stays. */
fun chooseAll(chosen: Set<Int>, allPlaces: Set<Int>, isTicked: Boolean): Set<Int> = if (isTicked) chosen + allPlaces else chosen - allPlaces

/**
 * The places of those that "select all" stands for: not of those that could be somebody else, that another Account has, or
 * that cannot be restored.
 */
fun selectedByAll(differences: List<Difference>, accounts: List<AccountInfo>): Set<Int> = differences.filter {
    canBeRestored(it, accounts) && when (it) {
        is Difference.Missing -> it.existsIn.isEmpty()
        is Difference.Changed -> !it.isRenamed
    }
}.map { it.index }.toSet()
