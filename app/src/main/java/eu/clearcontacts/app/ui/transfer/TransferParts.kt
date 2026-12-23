package eu.clearcontacts.app.ui.transfer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.unit.dp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.ui.edit.FormCard
import eu.clearcontacts.app.ui.theme.clearColors

private val ButtonPadding = PaddingValues(vertical = 16.dp, horizontal = 24.dp)
private val ButtonModifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)

/** What the screen is for. */
@Composable
fun MainButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val c = clearColors
    Button(
        onClick,
        ButtonModifier,
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(containerColor = c.action, contentColor = c.onAction),
        contentPadding = ButtonPadding,
    ) { Text(text, style = MaterialTheme.typography.titleMedium) }
}

@Composable
fun SideButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(
        onClick,
        ButtonModifier,
        enabled = enabled,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = clearColors.mark),
        contentPadding = ButtonPadding,
    ) { Text(text, style = MaterialTheme.typography.titleMedium) }
}

/** One or more sentences on a card, which TalkBack reads as soon as they appear. */
@Composable
fun Notice(title: String, vararg details: String?, isProblem: Boolean = false) {
    val c = clearColors
    FormCard(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = if (isProblem) c.error else c.heading)
        details.filterNotNull().forEach { Text(it, style = MaterialTheme.typography.bodyLarge, color = c.body) }
    }
}

/** Says that the phone's contacts cannot be read, and lets the user try again. */
@Composable
fun ContactsUnreadable(onRetry: () -> Unit) {
    Column {
        Notice(stringResource(R.string.contacts_unreadable), isProblem = true)
        SideButton(stringResource(R.string.try_again), onClick = onRetry)
    }
}

/**
 * What is being done right now, called [step], and how far it is; [done] is null as long as that is not known. TalkBack
 * reads each new step by itself, but not every single Contact. [detail] tells what it is about.
 */
@Composable
fun Progress(step: String, done: Int?, total: Int, detail: String? = null) {
    val c = clearColors
    FormCard {
        Text(step, style = MaterialTheme.typography.titleMedium, color = c.heading, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodyLarge, color = c.body)
        if (done == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = step }, color = c.mark, trackColor = c.soft)
        } else {
            val text = stringResource(R.string.progress, done, total)
            val share = done.toFloat() / total.coerceAtLeast(1)
            Text(text, style = MaterialTheme.typography.bodyLarge, color = c.body)
            LinearProgressIndicator(
                progress = { share },
                // The number stands above it.
                modifier = Modifier.fillMaxWidth().clearAndSetSemantics {
                    contentDescription = step
                    progressBarRangeInfo = ProgressBarRangeInfo(share, 0f..1f)
                },
                color = c.mark,
                trackColor = c.soft,
            )
        }
    }
}
