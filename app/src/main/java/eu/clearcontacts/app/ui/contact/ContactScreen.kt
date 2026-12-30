package eu.clearcontacts.app.ui.contact

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Event
import android.provider.ContactsContract.CommonDataKinds.Im
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Relation
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal
import android.text.format.DateFormat
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Birthday
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.parseBirthday
import eu.clearcontacts.app.core.positionAndCompany
import eu.clearcontacts.app.core.title
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ChoiceDialog
import eu.clearcontacts.app.ui.ChoiceRow
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.ContactPhoto
import eu.clearcontacts.app.ui.MenuEntry
import eu.clearcontacts.app.ui.OverflowMenu
import eu.clearcontacts.app.ui.Unreadable
import eu.clearcontacts.app.ui.accounts.writableParts
import eu.clearcontacts.app.ui.permission.canWriteContacts
import eu.clearcontacts.app.ui.permission.openAppSettings
import eu.clearcontacts.app.ui.permission.rememberWriteAccess
import eu.clearcontacts.app.ui.theme.clearColors
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * One Contact with its Quick actions: the one that the Raw contact [rawId] belongs to, see [ContactViewModel]. [onExport], [onHistory]
 * and [onMove] get the Raw contact that it is about by then. Editing concerns one of its Raw contacts, whose id [onEdit] gets;
 * deleting all that can be deleted, whose ids [onDelete] gets after the user has agreed. [onUnlinked] gets the result of
 * separating the parts, and their ids.
 */
@Composable
fun ContactScreen(
    rawId: Long,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onEdit: (Long) -> Unit,
    onExport: (Long) -> Unit,
    onHistory: (Long) -> Unit,
    onMove: (Long) -> Unit,
    onDelete: (List<Long>) -> Unit,
    onUnlinked: (WriteResult, List<Long>) -> Unit,
) {
    val context = LocalContext.current
    val activity = checkNotNull(LocalActivity.current)
    val scope = rememberCoroutineScope()
    val app = context.applicationContext as Application
    val viewModel: ContactViewModel = viewModel(key = "contact-$rawId") { ContactViewModel(app, rawId, createSavedStateHandle()) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val shown = state as? ContactScreenState.Shown
    val editable = shown?.let { writableParts(it.contact.raws, it.accounts) }.orEmpty()
    var choosingPart by rememberSaveable { mutableStateOf(false) }
    val deletion = shown?.let { deletion(it.contact.raws, it.accounts) }
    // The parts that the question names, by their ids: the Contact may change while it is open.
    var askedToDelete by rememberSaveable { mutableStateOf<List<Long>?>(null) }
    var hasDeletionChanged by rememberSaveable { mutableStateOf(false) }
    val noAccess = stringResource(R.string.delete_no_access)
    val noWriteAccess = stringResource(R.string.save_no_access)
    val openSettings = stringResource(R.string.permission_open_settings)
    val tellNoAccess: (String) -> Unit = { text ->
        scope.launch {
            val result = snackbar.showSnackbar(text, openSettings, duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) activity.openAppSettings()
        }
    }
    val unlink = rememberWriteAccess { granted -> if (granted) viewModel.unlink(onUnlinked) else tellNoAccess(noWriteAccess) }
    // Before the question, so that nothing can stand in the way once the user has left the app.
    val askToDelete = rememberWriteAccess { granted ->
        if (granted) {
            askedToDelete = deletion?.rawIds
            hasDeletionChanged = false
        } else {
            tellNoAccess(noAccess)
        }
    }
    val starFailed = stringResource(R.string.star_failed)
    val star = rememberWriteAccess { granted ->
        if (granted) viewModel.switchStar { scope.launch { snackbar.showSnackbar(starFailed) } } else tellNoAccess(noWriteAccess)
    }
    val c = clearColors

    LaunchedEffect(state) {
        when (state) {
            ContactScreenState.Gone -> {
                // A toast, because it has to outlive this screen.
                Toast.makeText(context, R.string.contact_gone, Toast.LENGTH_LONG).show()
                onBack()
            }
            // The list asks for access again.
            ContactScreenState.NoPermission, ContactScreenState.Deleting -> onBack()
            else -> Unit
        }
    }

    Scaffold(
        containerColor = c.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            ClearTopBar(
                navigationIcon = { BackButton(onBack) },
                actions = {
                    if (shown != null) {
                        IconButton(onClick = star) {
                            Icon(
                                if (shown.isStarred) Icons.Filled.Star else Icons.Filled.StarBorder,
                                contentDescription = stringResource(if (shown.isStarred) R.string.star_remove else R.string.star_add),
                            )
                        }
                    }
                    if (editable.isNotEmpty()) {
                        IconButton(onClick = {
                            // With several parts the user has to see which one it is, even if only one can be edited.
                            if (shown?.contact?.raws?.size == 1) onEdit(editable.single().id) else choosingPart = true
                        }) {
                            Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.edit))
                        }
                    }
                    if (shown != null) {
                        OverflowMenu(
                            listOfNotNull(
                                MenuEntry(R.string.export) { onExport(shown.rawId) },
                                MenuEntry(R.string.history) { onHistory(shown.rawId) },
                                // Also if it cannot be moved: the screen says why.
                                MenuEntry(R.string.move) { onMove(shown.rawId) },
                                if (shown.contact.raws.size > 1) MenuEntry(R.string.unlink, unlink) else null,
                                if (deletion != null) MenuEntry(R.string.delete, askToDelete) else null,
                            ),
                        )
                    }
                },
            )
        },
    ) { padding ->
        if (shown != null) ContactContent(shown, padding, snackbar)
        if (state == ContactScreenState.Unreadable) Unreadable(Modifier.padding(padding))
    }

    if (choosingPart && shown != null) {
        PartDialog(
            shown.contact.raws, editable, shown.accounts,
            onDismiss = { choosingPart = false },
            onChoose = {
                choosingPart = false
                onEdit(it.id)
            },
        )
    }
    val asked = askedToDelete
    if (asked != null && deletion != null) {
        DeleteDialog(
            shown.contact.title(shown.displayOrder) ?: stringResource(R.string.no_name),
            deletion.asked(asked),
            isLinked = shown.contact.raws.size > 1,
            hasChanged = hasDeletionChanged,
            shown.accounts,
            onDismiss = { askedToDelete = null },
            onConfirm = {
                when {
                    !deletion.isAgreedBy(asked) -> {
                        askedToDelete = deletion.rawIds
                        hasDeletionChanged = true
                    }
                    // The right may have been taken away while the question was open.
                    !context.canWriteContacts() -> {
                        askedToDelete = null
                        askToDelete()
                    }
                    else -> {
                        askedToDelete = null
                        onDelete(asked)
                    }
                }
            },
        )
    }
}

/**
 * Asks whether the Contact [title] is to be deleted. If it [isLinked], its parts may be different people, so each one that goes
 * is named. [hasChanged] tells that the user had agreed to something else, because the Contact has changed meanwhile.
 */
@Composable
private fun DeleteDialog(
    title: String,
    deletion: Deletion,
    isLinked: Boolean,
    hasChanged: Boolean,
    accounts: List<AccountInfo>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val device = stringResource(R.string.account_device)
    val names = { refs: List<AccountRef> -> refs.map { accountLabel(it, accounts, device) }.distinct().joinToString("\n") }
    val count = deletion.parts.size
    val date = rememberDateText()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.delete_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (hasChanged) Text(stringResource(R.string.delete_changed))
                when {
                    !isLinked -> Text(stringResource(R.string.delete_from, title, names(deletion.parts.map { it.account })))
                    count > 1 && deletion.staying.isEmpty() -> Text(stringResource(R.string.delete_all_parts, count))
                    else -> Text(pluralStringResource(R.plurals.delete_parts, count, count))
                }
                if (isLinked) {
                    deletion.parts.forEach { raw ->
                        Column(Modifier.semantics(mergeDescendants = true) {}) {
                            Text(partSummary(raw, date).ifEmpty { stringResource(R.string.no_name) }, color = clearColors.heading)
                            Text(accountLabel(raw.account, accounts, device), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                if (deletion.staying.isNotEmpty()) Text(stringResource(R.string.delete_staying, names(deletion.staying)))
                Text(stringResource(R.string.delete_to_trash))
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.delete), color = clearColors.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ContactContent(shown: ContactScreenState.Shown, padding: PaddingValues, snackbar: SnackbarHostState) {
    val contact = shown.contact
    val title = contact.title(shown.displayOrder) ?: stringResource(R.string.no_name)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val noApp = stringResource(R.string.no_app)
    val copied = stringResource(R.string.copied)
    val copyFailed = stringResource(R.string.copy_failed)
    val open: (QuickAction, String) -> Unit = { action, target ->
        if (!openQuickAction(context, action, target)) scope.launch { snackbar.showSnackbar(noApp) }
    }
    val copy: (String, String) -> Unit = { label, value ->
        when {
            !copyToClipboard(context, label, value) -> scope.launch { snackbar.showSnackbar(copyFailed) }
            // From Android 13 on the system shows its own confirmation.
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> scope.launch { snackbar.showSnackbar(copied) }
        }
    }
    var choosing by rememberSaveable { mutableStateOf<QuickAction?>(null) }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(padding)
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ContactPhoto(contact, contact.title(shown.displayOrder), size = 112.dp)
        val nameLabel = stringResource(R.string.field_name)
        val position = contact.positionAndCompany(title)
        val hasOnlyPosition = contact.organizations.any { it.values[4]?.trim() == position }
        val companyLabel = stringResource(if (hasOnlyPosition) R.string.field_job_title else R.string.field_organization)
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                color = clearColors.heading,
                textAlign = TextAlign.Center,
                modifier = Modifier.copyOnLongPress { copy(nameLabel, title) }.semantics { heading() },
            )
            if (position != null) {
                Text(
                    position,
                    style = MaterialTheme.typography.bodyLarge,
                    color = clearColors.body,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.copyOnLongPress { copy(companyLabel, position) },
                )
            }
        }
        if (shown.targets.isNotEmpty()) {
            QuickActionBar(shown.targets.keys) { action ->
                val targets = shown.targets.getValue(action)
                if (targets.size == 1) open(action, targets.single()) else choosing = action
            }
        }
        shown.parts.forEach { raw -> Part(raw, accounts = null, title.takeIf { contact.raws.size > 1 }, copy) }
    }

    // The targets may have changed or gone since the dialog opened.
    choosing?.let { action ->
        shown.targets[action]?.let { targets ->
            TargetDialog(
                action, targets, contact,
                onDismiss = { choosing = null },
                onChoose = {
                    choosing = null
                    open(action, it)
                },
            )
        }
    }
}

@Composable
private fun QuickActionBar(actions: Set<QuickAction>, onAction: (QuickAction) -> Unit) {
    val c = clearColors
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        actions.forEach { action ->
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.quiet)
                    .clickable(role = Role.Button) { onAction(action) }
                    .heightIn(min = 64.dp)
                    .padding(horizontal = 4.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // The text below says what it is.
                Icon(actionIcon(action), contentDescription = null, tint = c.heading)
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(actionLabel(action)),
                    style = MaterialTheme.typography.labelLarge,
                    color = c.heading,
                    // With a large font, long words such as the French "Appeler" get smaller instead of being cut off.
                    autoSize = TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = MaterialTheme.typography.labelLarge.fontSize, stepSize = 0.5.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun actionIcon(action: QuickAction): ImageVector = when (action) {
    QuickAction.CALL -> Icons.Filled.Call
    QuickAction.MESSAGE -> Icons.AutoMirrored.Filled.Message
    QuickAction.EMAIL -> Icons.Filled.Email
    QuickAction.ROUTE -> Icons.Filled.Directions
}

private fun actionLabel(action: QuickAction): Int = when (action) {
    QuickAction.CALL -> R.string.action_call
    QuickAction.MESSAGE -> R.string.action_message
    QuickAction.EMAIL -> R.string.action_email
    QuickAction.ROUTE -> R.string.action_route
}

/** Asks which of several [targets] is meant. */
@Composable
private fun TargetDialog(
    action: QuickAction,
    targets: List<String>,
    contact: Contact,
    onDismiss: () -> Unit,
    onChoose: (String) -> Unit,
) {
    val resources = LocalResources.current
    val (title, rows) = when (action) {
        QuickAction.CALL, QuickAction.MESSAGE -> R.string.choose_number to contact.phones
        QuickAction.EMAIL -> R.string.choose_email to contact.emails
        QuickAction.ROUTE -> R.string.choose_address to contact.addresses
    }
    ChoiceDialog(stringResource(title), onDismiss) {
        targets.forEach { target ->
            val label = rows.firstOrNull { rowText(it) == target }?.let { rowLabel(resources, it) }
            ChoiceRow(target, label.orEmpty(), onClick = { onChoose(target) })
        }
    }
}

/** Asks which part of a linked Contact is to be edited; those not in [editable] are only listed. */
@Composable
internal fun PartDialog(
    raws: List<RawContact>,
    editable: List<RawContact>,
    accounts: List<AccountInfo>,
    onDismiss: () -> Unit,
    onChoose: (RawContact) -> Unit,
) {
    val device = stringResource(R.string.account_device)
    val readOnly = stringResource(R.string.account_read_only)
    val date = rememberDateText()
    ChoiceDialog(stringResource(R.string.choose_part), onDismiss) {
        raws.forEach { raw ->
            val enabled = raw in editable
            // Several parts can be in the same Account.
            val details = partSummary(raw, date)
            ChoiceRow(
                accountLabel(raw.account, accounts, device),
                if (enabled) details else listOf(details, readOnly).filter { it.isNotEmpty() }.joinToString("\n"),
                enabled = enabled,
                onClick = { onChoose(raw) },
            )
        }
    }
}

/**
 * What one Account holds about the Contact; nothing if there is nothing to show. The Account is named if [accounts] are given.
 * [linkedTitle] is the Contact's title if it has several parts, else null. A long press calls [onCopy], if there is one.
 */
@Composable
internal fun Part(raw: RawContact, accounts: List<AccountInfo>?, linkedTitle: String?, onCopy: ((label: String, value: String) -> Unit)?) {
    val c = clearColors
    val resources = LocalResources.current
    val locale = resources.configuration.locales[0]
    // Linked parts may be named differently.
    val name = raw.rows.firstOrNull { it.mimeType == MimeTypes.NAME }?.values?.get(1)
        ?.takeIf { linkedTitle != null && it.isNotBlank() && it != linkedTitle }
    val rows = shownRows(raw)
    if (accounts == null && name == null && rows.isEmpty()) return
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.raised).padding(vertical = 8.dp)) {
        if (name != null) Field(stringResource(R.string.field_name), name, onCopy = onCopy)
        rows.forEach { row ->
            val label = rowLabel(resources, row)
            // Kept, because splitting a long note on every redraw is wasted work.
            val listed = remember(row) { entries(row) }
            val birthday = if (row.mimeType == MimeTypes.EVENT) parseBirthday(rowText(row)) else null
            if (birthday == null) {
                listed.forEach { Field(it.label ?: label, it.value, onCopy = onCopy) }
            } else {
                val date = dateText(birthday, locale)
                val age = birthday.ageOn(LocalDate.now()).takeIf { row.values[2] == MimeTypes.EVENT_TYPE_BIRTHDAY }
                Field(label, date, shown = age?.let { stringResource(R.string.date_with_age, date, it) } ?: date, onCopy = onCopy)
            }
        }
        if (accounts != null) {
            Text(
                stringResource(R.string.account, accountLabel(raw.account, accounts, stringResource(R.string.account_device))),
                style = MaterialTheme.typography.bodySmall,
                color = c.body,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}

/** Label above, value below, so that long values wrap. A long press copies [value], if there is an [onCopy]. */
@Composable
private fun Field(label: String, value: String, shown: String = value, onCopy: ((label: String, value: String) -> Unit)?) {
    val c = clearColors
    Column(
        Modifier
            .fillMaxWidth()
            // A Custom field may have no value.
            .then(if (value.isEmpty() || onCopy == null) Modifier else Modifier.copyOnLongPress { onCopy(label, value) })
            .semantics(mergeDescendants = true) { }
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = c.body)
        Text(shown, style = MaterialTheme.typography.bodyLarge, color = c.heading)
    }
}

/** Not clickable: a tap does nothing, so TalkBack should not announce one. */
@Composable
private fun Modifier.copyOnLongPress(onCopy: () -> Unit): Modifier {
    val currentOnCopy by rememberUpdatedState(onCopy)
    val haptic = LocalHapticFeedback.current
    val label = stringResource(R.string.copy)
    return pointerInput(Unit) {
        detectTapGestures(onLongPress = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            currentOnCopy()
        })
    }.semantics {
        onLongClick(label) {
            currentOnCopy()
            true
        }
    }
}

/** Android's own word for the [type] of a number, email address or postal address ("Mobile"), or the user's [custom] one. */
fun typeLabel(resources: Resources, mimeType: String, type: Int?, custom: String?): String = when (mimeType) {
    MimeTypes.PHONE -> Phone.getTypeLabel(resources, type ?: Phone.TYPE_OTHER, custom)
    MimeTypes.EMAIL -> Email.getTypeLabel(resources, type ?: Email.TYPE_OTHER, custom)
    MimeTypes.ADDRESS -> StructuredPostal.getTypeLabel(resources, type ?: StructuredPostal.TYPE_OTHER, custom)
    else -> error("No types for $mimeType")
}.toString()

/** What kind of value [row] is. */
@Suppress("DEPRECATION") // Messengers are no longer supported by Android, but still in people's contacts.
fun rowLabel(resources: Resources, row: DataRow): String {
    val type = row.values[2]?.toIntOrNull()
    val custom = row.values[3]
    return when (row.mimeType) {
        MimeTypes.PHONE, MimeTypes.EMAIL, MimeTypes.ADDRESS -> typeLabel(resources, row.mimeType, type, custom)
        MimeTypes.EVENT -> Event.getTypeLabel(resources, type ?: Event.TYPE_OTHER, custom).toString()
        MimeTypes.RELATION -> Relation.getTypeLabel(resources, type ?: Relation.TYPE_CUSTOM, custom).toString()
        MimeTypes.MESSENGER ->
            Im.getProtocolLabel(resources, row.values[5]?.toIntOrNull() ?: Im.PROTOCOL_CUSTOM, row.values[6]).toString()
        MimeTypes.NAME -> resources.getString(R.string.field_name)
        MimeTypes.NICKNAME -> resources.getString(R.string.field_nickname)
        MimeTypes.ORGANIZATION -> resources.getString(organizationLabel(row))
        MimeTypes.SIP -> resources.getString(R.string.field_sip)
        MimeTypes.WEBSITE -> resources.getString(R.string.field_website)
        else -> resources.getString(R.string.field_note)
    }
}

/** "3. Mai 1985" or "3. Mai", as [locale] writes it. */
fun dateText(date: Birthday, locale: Locale): String {
    val pattern = DateFormat.getBestDateTimePattern(locale, if (date.year != null) "dMMMMy" else "dMMMM")
    return LocalDate.of(date.year ?: 2000, date.month, date.day).format(DateTimeFormatter.ofPattern(pattern, locale))
}

/** [dateText] in the language of the app. */
@Composable
fun rememberDateText(): (Birthday) -> String {
    val locale = LocalResources.current.configuration.locales[0]
    return remember(locale) { { dateText(it, locale) } }
}

/** False if Android refuses [value], as it does with very long texts. */
private fun copyToClipboard(context: Context, label: String, value: String): Boolean = try {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, value))
    true
} catch (_: RuntimeException) {
    false
}
