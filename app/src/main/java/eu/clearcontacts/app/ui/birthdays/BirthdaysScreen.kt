package eu.clearcontacts.app.ui.birthdays

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.Upcoming
import eu.clearcontacts.app.core.birthdayTexts
import eu.clearcontacts.app.core.title
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.ContactPhoto
import eu.clearcontacts.app.ui.contact.dateText
import eu.clearcontacts.app.ui.groupShape
import eu.clearcontacts.app.ui.theme.clearColors
import eu.clearcontacts.app.ui.transfer.ContactsUnreadable
import eu.clearcontacts.app.ui.transfer.Hint
import eu.clearcontacts.app.ui.transfer.Notice
import eu.clearcontacts.app.ui.transfer.Progress

/** The birthdays of all visible Contacts, those of today first. */
@Composable
fun BirthdaysScreen(onBack: () -> Unit, onOpenContact: (Contact) -> Unit, viewModel: BirthdaysViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val c = clearColors
    Scaffold(
        containerColor = c.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { ClearTopBar(stringResource(R.string.birthdays), navigationIcon = { BackButton(onBack) }) },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            when (val now = state) {
                BirthdaysState.Loading -> item { Progress(stringResource(R.string.birthdays_reading), done = null, total = 0) }
                BirthdaysState.NoPermission -> item { Notice(stringResource(R.string.failure_no_access), isProblem = true) }
                BirthdaysState.Unreadable -> item { ContactsUnreadable(viewModel::retry) }
                is BirthdaysState.Ready -> {
                    if (now.today.isEmpty() && now.later.isEmpty() && now.unreadable.isEmpty()) item(key = "none") { Notice(stringResource(R.string.birthdays_none)) }
                    group("today", R.string.birthdays_on_day, now.today, now.displayOrder, c.active, onOpenContact)
                    group("later", R.string.birthdays_next, now.later, now.displayOrder, c.raised, onOpenContact)
                    if (now.unreadable.isNotEmpty()) {
                        item(key = "unreadable") { Hint(pluralStringResource(R.plurals.birthdays_unreadable, now.unreadable.size, now.unreadable.size)) }
                        itemsIndexed(now.unreadable, key = { _, it -> "unreadable-${it.id}" }, contentType = { _, _ -> "contact" }) { index, contact ->
                            Person(contact, now.displayOrder, contact.birthdayTexts.joinToString(), index, now.unreadable.size, c.raised, onOpenContact)
                        }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.group(key: String, title: Int, birthdays: List<Upcoming>, displayOrder: NameOrder, color: Color, onOpenContact: (Contact) -> Unit) {
    if (birthdays.isEmpty()) return
    item(key = key, contentType = "header") {
        Text(
            stringResource(title).uppercase(LocalResources.current.configuration.locales[0]),
            style = MaterialTheme.typography.labelLarge,
            color = clearColors.body,
            modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 12.dp, bottom = 8.dp).semantics { heading() },
        )
    }
    // A Contact can have several; see upcoming().
    itemsIndexed(birthdays, key = { _, it -> "${it.contact.id}-${it.date}" }, contentType = { _, _ -> "contact" }) { index, birthday ->
        val date = dateText(birthday.birthday, LocalResources.current.configuration.locales[0])
        val details = birthday.turns?.let { stringResource(R.string.birthday_turns, date, it) } ?: date
        Person(birthday.contact, displayOrder, details, index, birthdays.size, color, onOpenContact)
    }
}

/** One of [count] rows with a common background of [color]. */
@Composable
private fun Person(contact: Contact, displayOrder: NameOrder, details: String, index: Int, count: Int, color: Color, onOpen: (Contact) -> Unit) {
    val c = clearColors
    val title = contact.title(displayOrder)
    Row(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(groupShape(index, count))
            .background(color)
            .clickable { onOpen(contact) }
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ContactPhoto(contact, title, circle = if (color == c.active) c.tint else c.quiet)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title ?: stringResource(R.string.no_name), style = MaterialTheme.typography.titleMedium, color = c.heading, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(details, style = MaterialTheme.typography.bodyMedium, color = c.body, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}
