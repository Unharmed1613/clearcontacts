package eu.clearcontacts.app.ui.edit

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.AddressParts
import eu.clearcontacts.app.ui.theme.clearColors

/** Below the street of the address [rowId]: the question whether to look for addresses online, the button for it, and what came of it. */
@Composable
fun AddressSearchFields(search: AddressSearch, rowId: Long, parts: AddressParts, onChange: (AddressParts) -> Unit) {
    val c = clearColors
    when (val help = search.help(rowId, parts)) {
        AddressHelp.None -> Unit
        AddressHelp.Ask -> Question(search::answer)
        AddressHelp.Offer -> SearchButton { search.search(rowId, parts) }
        AddressHelp.Searching -> News(R.string.address_search_running)
        AddressHelp.NotFound -> {
            News(R.string.address_search_none)
            SearchButton { search.search(rowId, parts) }
        }
        AddressHelp.Failed -> {
            News(R.string.address_search_failed, isProblem = true)
            SearchButton { search.search(rowId, parts) }
        }
        is AddressHelp.Found -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            News(R.string.address_search_choose)
            help.addresses.forEach { found ->
                Text(
                    found.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = c.heading,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.page)
                        .clickable(role = Role.Button) { onChange(search.take(rowId, parts, found)) }
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                )
            }
        }
        is AddressHelp.Taken -> FlowRow(itemVerticalAlignment = Alignment.CenterVertically) {
            News(R.string.address_search_taken)
            TextButton(onClick = { onChange(help.before) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.undo), color = c.mark)
            }
        }
    }
}

/** No dialog, so that the keyboard and what is being typed stay. */
@Composable
private fun Question(onAnswer: (Boolean) -> Unit) {
    val c = clearColors
    Column(Modifier.fillMaxWidth().background(c.page, RoundedCornerShape(12.dp)).padding(start = 12.dp, end = 12.dp, top = 12.dp)) {
        Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            Text(stringResource(R.string.address_search_title), style = MaterialTheme.typography.titleMedium, color = c.heading)
            Text(stringResource(R.string.address_search_text), style = MaterialTheme.typography.bodyMedium, color = c.body, modifier = Modifier.padding(top = 4.dp))
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { onAnswer(false) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.address_search_refuse), color = c.mark)
            }
            TextButton(onClick = { onAnswer(true) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.address_search_allow), color = c.mark)
            }
        }
    }
}

@Composable
private fun SearchButton(onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) {
        Icon(Icons.Filled.Search, contentDescription = null, tint = clearColors.mark)
        Text(stringResource(R.string.address_search_button), color = clearColors.mark, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun News(text: Int, isProblem: Boolean = false) = Text(
    stringResource(text),
    style = MaterialTheme.typography.bodyMedium,
    color = if (isProblem) clearColors.error else clearColors.body,
    modifier = Modifier.padding(vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
)
