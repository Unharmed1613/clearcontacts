package eu.clearcontacts.app.ui.request

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.PickKind
import eu.clearcontacts.app.core.Prefill
import eu.clearcontacts.app.core.isPickable
import eu.clearcontacts.app.core.pickRows
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.data.deviceCountryCode
import eu.clearcontacts.app.request.Request
import eu.clearcontacts.app.request.Resolved
import eu.clearcontacts.app.request.pickResult
import eu.clearcontacts.app.request.resolve
import eu.clearcontacts.app.request.savedResult
import eu.clearcontacts.app.request.savedText
import eu.clearcontacts.app.ui.ChoiceDialog
import eu.clearcontacts.app.ui.ChoiceRow
import eu.clearcontacts.app.ui.Route
import eu.clearcontacts.app.ui.accounts.writableParts
import eu.clearcontacts.app.ui.contact.PartDialog
import eu.clearcontacts.app.ui.contact.rowLabel
import eu.clearcontacts.app.ui.contact.rowText
import eu.clearcontacts.app.ui.edit.EditScreen
import eu.clearcontacts.app.ui.edit.SaveOutcome
import eu.clearcontacts.app.ui.list.ListScreen
import eu.clearcontacts.app.ui.list.ListViewModel
import eu.clearcontacts.app.ui.permission.PermissionScreen
import eu.clearcontacts.app.ui.shows
import eu.clearcontacts.app.ui.theme.clearColors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** What the user sees of a [request] of another app. [onAnswer] gets the result for it, [onCancel] is for leaving without one. */
@Composable
fun RequestNavHost(request: Request, onAnswer: (Intent?) -> Unit, onCancel: () -> Unit) {
    // For the system's Back; the screens have their own for what comes before that.
    BackHandler(onBack = onCancel)
    when (request) {
        is Request.Pick -> WithContacts { PickScreen(request.kind, onAnswer, onCancel) }
        is Request.Create -> Form(rawId = null, request.prefill, onBack = onCancel, onAnswer)
        is Request.AddTo -> AddToNavHost(request.prefill, onAnswer, onCancel)
        is Request.Edit -> WithContacts { EditFound(request, onAnswer, onCancel) }
    }
}

/** Shows [screen] as soon as the contacts may be read. */
@Composable
private fun WithContacts(screen: @Composable () -> Unit) {
    val app = LocalContext.current.applicationContext as ClearContactsApp
    val state by app.reader.state.collectAsStateWithLifecycle()
    if (state == ContactsState.NoPermission) PermissionScreen(app.settings, onGranted = app.reader::refresh) else screen()
}

/** Lists the Contacts that have what is asked for, and lets the user choose if one has several. */
@Composable
private fun PickScreen(kind: PickKind, onAnswer: (Intent?) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as ClearContactsApp
    val scope = rememberCoroutineScope()
    var choosing by remember { mutableStateOf<Contact?>(null) }
    var isAnswering by remember { mutableStateOf(false) }

    fun give(contact: Contact, row: DataRow?) {
        // A second tap must not name another contact while the first one is on its way.
        if (isAnswering) return
        isAnswering = true
        choosing = null
        scope.launch {
            val result = context.pickResult(contact, row)
            if (result != null) return@launch onAnswer(result)
            isAnswering = false
            Toast.makeText(context, R.string.contact_gone, Toast.LENGTH_LONG).show()
        }
    }

    ListScreen(
        onOpenContact = { contact ->
            val rows = pickRows(contact, kind, deviceCountryCode(app))
            if (rows.size > 1) choosing = contact else give(contact, rows.singleOrNull())
        },
        title = stringResource(titleOf(kind)),
        onBack = onCancel,
        emptyText = emptyTextOf(kind),
        viewModel = viewModel { ListViewModel(app, createSavedStateHandle()) { isPickable(it, kind) } },
    )
    choosing?.let { contact ->
        val resources = LocalResources.current
        ChoiceDialog(stringResource(titleOf(kind)), onDismiss = { choosing = null }) {
            pickRows(contact, kind, deviceCountryCode(app)).forEach { row ->
                ChoiceRow(rowText(row), rowLabel(resources, row), onClick = { give(contact, row) })
            }
        }
    }
}

/** The form, which ends the request once it is saved. */
@Composable
private fun Form(rawId: Long?, prefill: Prefill, onBack: () -> Unit, onAnswer: (Intent?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    EditScreen(rawId, onBack, prefill) { outcome ->
        scope.launch {
            val saved = when (outcome) {
                is SaveOutcome.Created -> outcome.rawId
                SaveOutcome.Unchanged -> null
                is SaveOutcome.Changed -> rawId
            }
            val result = saved?.let { context.savedResult(it) }
            // A toast, because the other app is on screen by then.
            savedText(outcome)?.let { Toast.makeText(context.applicationContext, it, Toast.LENGTH_LONG).show() }
            onAnswer(result)
        }
    }
}

/** Lists the Contacts to add [prefill] to, with a new one on top. Every form is a screen of its own, from which Back leads to the list. */
@Composable
private fun AddToNavHost(prefill: Prefill, onAnswer: (Intent?) -> Unit, onCancel: () -> Unit) {
    val navController = rememberNavController()
    NavHost(navController, startDestination = Route.Home) {
        composable<Route.Home> { entry ->
            val open: (Long) -> Unit = { rawId -> if (navController.shows(entry)) navController.navigate(Route.Edit(rawId)) { launchSingleTop = true } }
            WithContacts {
                var chosen by remember { mutableStateOf<Contact?>(null) }
                ListScreen(
                    onOpenContact = { chosen = it },
                    title = stringResource(R.string.add_to_contact),
                    onBack = onCancel,
                    topRow = { NewContactRow(onClick = { open(Route.NEW) }) },
                )
                chosen?.let { contact ->
                    PartToEdit(
                        contact,
                        onDismiss = { chosen = null },
                        onChoose = {
                            chosen = null
                            open(it)
                        },
                    )
                }
            }
        }
        composable<Route.Edit> { entry ->
            val rawId = entry.toRoute<Route.Edit>().rawId.takeIf { it != Route.NEW }
            Form(rawId, prefill, onBack = { navController.popBackStack<Route.Edit>(inclusive = true) }, onAnswer)
        }
    }
}

/** The form for the Contact at the address in [request], or for the part of it that the address names. */
@Composable
private fun EditFound(request: Request.Edit, onAnswer: (Intent?) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as ClearContactsApp
    var rawId by rememberSaveable { mutableStateOf<Long?>(null) }
    var found by remember { mutableStateOf<Contact?>(null) }
    LaunchedEffect(request) {
        if (rawId != null) return@LaunchedEffect
        // Before that, nobody knows whether they may be read.
        app.reader.state.first { it is ContactsState.Ready || it == ContactsState.Unreadable }
        when (val resolved = app.resolve(request.uri)) {
            // A single part is all there is to ask about if the address names it.
            is Resolved.Found -> found = resolved.contact.run { if (resolved.rawId == null) this else copy(raws = raws.filter { it.id == resolved.rawId }) }
            Resolved.Unknown -> {
                Toast.makeText(context, R.string.contact_not_shown, Toast.LENGTH_LONG).show()
                onCancel()
            }
        }
    }
    val chosen = rawId
    if (chosen != null) Form(chosen, request.prefill, onBack = onCancel, onAnswer) else found?.let { PartToEdit(it, onDismiss = onCancel, onChoose = { id -> rawId = id }) }
}

/** Finds out which part of [contact] is to be edited, and only asks if it has several. */
@Composable
private fun PartToEdit(contact: Contact, onDismiss: () -> Unit, onChoose: (Long) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as ClearContactsApp
    var accounts by remember(contact.id) { mutableStateOf<List<AccountInfo>?>(null) }
    LaunchedEffect(contact.id) {
        val all = app.accounts.all()
        val editable = writableParts(contact.raws, all)
        when {
            editable.isEmpty() -> {
                Toast.makeText(context, R.string.add_to_read_only, Toast.LENGTH_LONG).show()
                onDismiss()
            }
            contact.raws.size == 1 -> onChoose(editable.single().id)
            else -> accounts = all
        }
    }
    accounts?.let { PartDialog(contact.raws, writableParts(contact.raws, it), it, onDismiss, onChoose = { raw -> onChoose(raw.id) }) }
}

@Composable
private fun NewContactRow(onClick: () -> Unit) {
    val c = clearColors
    Row(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(c.raised)
            .clickable(onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Add, contentDescription = null, tint = c.mark, modifier = Modifier.padding(horizontal = 8.dp))
        Spacer(Modifier.width(16.dp))
        Text(stringResource(R.string.add_contact), style = MaterialTheme.typography.titleMedium, color = c.heading)
    }
}

@StringRes
private fun titleOf(kind: PickKind): Int = when (kind) {
    PickKind.CONTACT -> R.string.pick_contact
    PickKind.PHONE -> R.string.choose_number
    PickKind.EMAIL -> R.string.choose_email
    PickKind.ADDRESS -> R.string.choose_address
}

@StringRes
private fun emptyTextOf(kind: PickKind): Int = when (kind) {
    PickKind.CONTACT -> R.string.empty_contacts
    PickKind.PHONE -> R.string.pick_empty_phone
    PickKind.EMAIL -> R.string.pick_empty_email
    PickKind.ADDRESS -> R.string.pick_empty_address
}
