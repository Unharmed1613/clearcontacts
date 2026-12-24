package eu.clearcontacts.app.ui.request

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.PickKind
import eu.clearcontacts.app.core.isPickable
import eu.clearcontacts.app.core.pickRows
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.data.deviceCountryCode
import eu.clearcontacts.app.request.Request
import eu.clearcontacts.app.request.pickResult
import eu.clearcontacts.app.ui.ChoiceDialog
import eu.clearcontacts.app.ui.ChoiceRow
import eu.clearcontacts.app.ui.contact.rowLabel
import eu.clearcontacts.app.ui.list.ListScreen
import eu.clearcontacts.app.ui.list.ListViewModel
import eu.clearcontacts.app.ui.permission.PermissionScreen
import kotlinx.coroutines.launch

/** What the user sees of a [request] of another app. [onAnswer] gets the result for it, [onCancel] is for leaving without one. */
@Composable
fun RequestNavHost(request: Request, onAnswer: (Intent?) -> Unit, onCancel: () -> Unit) {
    // For the system's Back; the screens have their own for what comes before that.
    BackHandler(onBack = onCancel)
    when (request) {
        is Request.Pick -> WithContacts { PickScreen(request.kind, onAnswer, onCancel) }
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
                ChoiceRow(row.values.getValue(1), rowLabel(resources, row), onClick = { give(contact, row) })
            }
        }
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
