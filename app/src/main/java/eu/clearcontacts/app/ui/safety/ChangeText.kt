package eu.clearcontacts.app.ui.safety

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.Difference
import eu.clearcontacts.app.ui.contact.rememberDateText
import eu.clearcontacts.app.ui.contact.rowLabel
import eu.clearcontacts.app.ui.theme.clearColors

/** What restoring would change, value by value. */
@Composable
internal fun ChangeText(changed: Difference.Changed) {
    val resources = LocalResources.current
    val default = stringResource(R.string.restore_default)
    // Their identity changes with the language, on which the names of the kinds depend.
    val date = rememberDateText()
    val lines = remember(changed, resources, date) { changeLines(changed, date, { rowLabel(resources, it) }, default) }
    lines.forEach { line ->
        val now = line.now
        val then = line.then
        Text(line.label, style = MaterialTheme.typography.labelLarge, color = clearColors.mark, modifier = Modifier.padding(top = 6.dp))
        when {
            now == null -> Detail(stringResource(R.string.restore_added, excerpt(then.orEmpty(), null)))
            then == null -> Detail(stringResource(R.string.restore_removed, excerpt(now, null)), isEmphasized = true)
            else -> {
                Detail(stringResource(R.string.restore_now, excerpt(now, then)))
                Detail(stringResource(R.string.restore_then, excerpt(then, now)))
            }
        }
    }
    changed.starred?.let { Detail(stringResource(if (it) R.string.restore_starred else R.string.restore_unstarred)) }
    changed.photo?.let { photo ->
        when {
            photo.then == null -> Detail(stringResource(R.string.restore_photo_removed), isEmphasized = true)
            photo.now == null -> Detail(stringResource(R.string.restore_photo_back))
            else -> Detail(stringResource(R.string.restore_photo_replaced))
        }
    }
}

@Composable
internal fun Detail(text: String, isEmphasized: Boolean = false) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = if (isEmphasized) clearColors.error else clearColors.body)
