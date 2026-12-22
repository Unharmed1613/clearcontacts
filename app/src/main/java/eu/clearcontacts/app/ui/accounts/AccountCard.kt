package eu.clearcontacts.app.ui.accounts

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.ui.contact.accountLabel
import eu.clearcontacts.app.ui.theme.clearColors

/**
 * Names the [account] that something is stored in, or asks for one with the [question] if it is null; [onPick] if it can be changed.
 * [standsIn] tells that it is not the one the user has chosen, [hiddenNote] what it means that it is hidden.
 */
@Composable
fun AccountCard(
    account: AccountRef?,
    accounts: List<AccountInfo>,
    standsIn: Boolean,
    hiddenNote: String?,
    onPick: (() -> Unit)?,
    @StringRes question: Int = R.string.choose_account,
) {
    val c = clearColors
    val label = account?.let { accountLabel(it, accounts, stringResource(R.string.account_device)) }
    Row(
        Modifier
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(c.raised)
            .then(if (onPick != null) Modifier.clickable(role = Role.Button, onClick = onPick) else Modifier)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                if (label == null) stringResource(question) else stringResource(R.string.account, label),
                style = MaterialTheme.typography.bodyLarge,
                color = c.heading,
            )
            if (standsIn && label != null) {
                Text(stringResource(R.string.account_stands_in, label), style = MaterialTheme.typography.bodyMedium, color = c.heading)
            }
            if (hiddenNote != null) Text(hiddenNote, style = MaterialTheme.typography.bodySmall, color = c.body)
        }
        if (onPick != null) Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = c.mark)
    }
}
