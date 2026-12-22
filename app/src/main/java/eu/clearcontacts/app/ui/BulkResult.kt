package eu.clearcontacts.app.ui

import android.os.TransactionTooLargeException
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.data.AccountGoneException
import eu.clearcontacts.app.data.BulkEnd
import eu.clearcontacts.app.data.BulkResult
import eu.clearcontacts.app.data.IncompleteMoveException
import eu.clearcontacts.app.data.ReadOnlySourceException
import eu.clearcontacts.app.data.UnclearMoveException
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.ui.theme.clearColors

/** Why a single Contact was left out, in words for the user. */
@StringRes
fun failureText(reason: WriteResult): Int = when {
    reason == WriteResult.DeviceLocked -> R.string.account_locked
    reason == WriteResult.Rejected -> R.string.failure_rejected
    reason == WriteResult.Conflict -> R.string.failure_conflict
    reason is WriteResult.Failed && reason.cause is AccountGoneException -> R.string.failure_account_gone
    reason is WriteResult.Failed && reason.cause is SecurityException -> R.string.failure_no_access
    reason is WriteResult.Failed && reason.cause is TransactionTooLargeException -> R.string.failure_too_large
    reason is WriteResult.Failed && reason.cause is ReadOnlySourceException -> R.string.move_read_only
    reason is WriteResult.Failed && reason.cause is IncompleteMoveException -> R.string.failure_incomplete
    reason is WriteResult.Failed && reason.cause is UnclearMoveException -> R.string.failure_unclear
    else -> R.string.failure_other
}

/** Why a Bulk change ended early; null if it did not. */
@StringRes
fun endText(end: BulkEnd): Int? = when (end) {
    BulkEnd.Complete -> null
    BulkEnd.Stopped -> R.string.end_stopped
    BulkEnd.Unreadable -> R.string.end_unreadable
    is BulkEnd.Refused -> when (val text = failureText(end.reason)) {
        R.string.failure_rejected -> R.string.account_takes_no_new
        R.string.failure_other, R.string.failure_too_large -> R.string.end_same_reason
        else -> text
    }
}

/** The Contacts that [result] names, one row each, so that a list of thousands stays usable. */
fun LazyListScope.namedContacts(result: BulkResult) {
    namedContacts(R.string.result_twice, result.twice.map { it to null })
    namedContacts(R.string.result_failed, result.failed.map { it.title to failureText(it.reason) })
    namedContacts(R.string.result_without_photo, result.withoutPhoto.map { it to null })
    namedContacts(R.string.result_without_link, result.withoutLink.map { it to null })
    namedContacts(R.string.result_without_default, result.withoutDefault.map { it to null })
    namedContacts(R.string.result_linked_too, result.linkedToo.map { it to null })
    namedContacts(R.string.result_maybe_linked, result.maybeLinked.map { it to null })
}

/** [contacts] with why each is named, under the heading [title], which gets their number. */
fun LazyListScope.namedContacts(@StringRes title: Int, contacts: List<Pair<String, Int?>>) {
    if (contacts.isEmpty()) return
    item(key = title, contentType = "header") {
        Text(
            stringResource(title, contacts.size),
            style = MaterialTheme.typography.titleMedium,
            color = clearColors.heading,
            modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 16.dp, bottom = 8.dp).semantics { heading() },
        )
    }
    itemsIndexed(contacts, contentType = { _, _ -> "contact" }) { index, (name, reason) -> NamedContact(name, reason, index, contacts.size) }
}

@Composable
private fun NamedContact(name: String, @StringRes reason: Int?, index: Int, count: Int) {
    val c = clearColors
    Column(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(groupShape(index, count))
            .background(c.raised)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            name.ifEmpty { stringResource(R.string.no_name) },
            style = MaterialTheme.typography.bodyLarge,
            color = c.heading,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (reason != null) Text(stringResource(reason), style = MaterialTheme.typography.bodyMedium, color = c.body)
    }
}
