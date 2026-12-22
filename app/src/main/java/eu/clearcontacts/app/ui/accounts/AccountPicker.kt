package eu.clearcontacts.app.ui.accounts

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.ui.ChoiceDialog
import eu.clearcontacts.app.ui.ChoiceRow
import eu.clearcontacts.app.ui.contact.accountLabel

/** Asks in which Account new Contacts are to be stored; one that takes none says why. */
@Composable
fun AccountPicker(title: String, accounts: List<AccountInfo>, onDismiss: () -> Unit, onChoose: (AccountRef) -> Unit) {
    val device = stringResource(R.string.account_device)
    ChoiceDialog(title, onDismiss) {
        accounts.forEach { account ->
            val reason = when (refusal(account, accounts)) {
                null -> null
                Refusal.LOCKED -> R.string.account_locked
                Refusal.READ_ONLY -> R.string.account_takes_no_new
            }
            ChoiceRow(
                accountLabel(account.ref, accounts, device),
                reason?.let { stringResource(it) }.orEmpty(),
                enabled = reason == null,
                onClick = { onChoose(account.ref) },
            )
        }
    }
}
