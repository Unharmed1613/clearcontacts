package eu.clearcontacts.app.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.ui.theme.clearColors

/** Back arrow for top bars; mirrors itself in right-to-left languages. */
@Composable
fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
    }
}

/** Top bar in the app's colours; without [title] if the screen shows its heading itself. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClearTopBar(
    title: String? = null,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    val c = clearColors
    TopAppBar(
        title = { title?.let { Text(it, modifier = Modifier.semantics { heading() }) } },
        navigationIcon = navigationIcon,
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = c.page,
            scrolledContainerColor = c.page,
            titleContentColor = c.heading,
            navigationIconContentColor = c.heading,
            actionIconContentColor = c.heading,
        ),
    )
}

/** An entry of the ⋮ menu. */
class MenuEntry(@param:StringRes val label: Int, val onClick: () -> Unit)

/** The ⋮ button and what it opens. */
@Composable
fun OverflowMenu(entries: List<MenuEntry>) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.menu_more), tint = clearColors.heading)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            entries.forEach { entry ->
                DropdownMenuItem(
                    text = { Text(stringResource(entry.label)) },
                    onClick = {
                        open = false
                        entry.onClick()
                    },
                )
            }
        }
    }
}

/** A dialog that offers several [ChoiceRow]s and is left by choosing one or by Cancel. */
@Composable
fun ChoiceDialog(title: String, onDismiss: () -> Unit, rows: @Composable ColumnScope.() -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), content = rows) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** [details] may say why the row is not [enabled]. */
@Composable
fun ChoiceRow(text: String, details: String, enabled: Boolean = true, onClick: () -> Unit) {
    val c = clearColors
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = if (enabled) c.heading else c.body.copy(alpha = DISABLED_ALPHA))
        // Not greyed: the reason has to be readable.
        if (details.isNotEmpty()) Text(details, style = MaterialTheme.typography.bodySmall, color = c.body)
    }
}

/** Stands where a contact would be that cannot be read right now. */
@Composable
fun Unreadable(modifier: Modifier = Modifier) {
    Text(
        stringResource(R.string.contact_unreadable),
        style = MaterialTheme.typography.bodyLarge,
        color = clearColors.heading,
        modifier = modifier.padding(horizontal = 20.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** How strongly Material shows what cannot be used. */
private const val DISABLED_ALPHA = 0.38f

/** Switches in the app's colours. Where there is one in every row ([isInRows]), they are quieter. */
@Composable
fun clearSwitchColors(isInRows: Boolean = false): SwitchColors {
    val c = clearColors
    return SwitchDefaults.colors(
        checkedThumbColor = if (isInRows) c.action else c.onAction,
        checkedTrackColor = if (isInRows) c.tint else c.action,
        uncheckedThumbColor = c.body,
        uncheckedTrackColor = c.soft,
        uncheckedBorderColor = c.body,
    )
}

/** Rounded top on the first and bottom on the last row of a group, so the rows read as one card. */
fun groupShape(index: Int, size: Int): Shape {
    val top = if (index == 0) 16.dp else 0.dp
    val bottom = if (index == size - 1) 16.dp else 0.dp
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}
