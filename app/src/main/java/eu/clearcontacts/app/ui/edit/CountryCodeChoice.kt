package eu.clearcontacts.app.ui.edit

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.countries
import eu.clearcontacts.app.core.matching
import eu.clearcontacts.app.core.writtenCountryCode
import eu.clearcontacts.app.data.deviceRegion
import eu.clearcontacts.app.ui.ChoiceRow
import eu.clearcontacts.app.ui.theme.clearColors

/** Shows the country code that [number] is written with, and offers all others. [onChoose] gets the chosen one, such as 49. */
@Composable
fun CountryCodeChoice(number: String, onChoose: (String) -> Unit) {
    val c = clearColors
    var open by rememberSaveable { mutableStateOf(false) }
    val code = writtenCountryCode(number)?.let { "+$it" } ?: stringResource(R.string.country_code_none)
    TextButton(onClick = { open = true }, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(R.string.country_code_of, code), color = c.mark)
        Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = c.mark)
    }
    if (open) {
        CountryCodeDialog(
            onDismiss = { open = false },
            onChoose = {
                open = false
                onChoose(it)
            },
        )
    }
}

/** All countries, the one that the phone belongs to first. */
@Composable
private fun CountryCodeDialog(onDismiss: () -> Unit, onChoose: (String) -> Unit) {
    val context = LocalContext.current
    val locale = LocalResources.current.configuration.locales[0]
    val all = remember(locale) {
        val home = deviceRegion(context).uppercase()
        // Stable: the others keep their order.
        countries(locale).sortedBy { it.region != home }
    }
    var query by rememberSaveable { mutableStateOf("") }
    val found = remember(all, query) { all.matching(query) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.choose_country_code)) },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.search_country)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                // Always the same height, so that the dialog does not jump while searching; less above a keyboard.
                LazyColumn(Modifier.weight(1f, fill = false).height(400.dp).fillMaxWidth().padding(top = 8.dp)) {
                    items(found, key = { it.region }) { country ->
                        ChoiceRow(country.name, "+${country.code}", onClick = { onChoose(country.code) })
                    }
                    if (found.isEmpty()) {
                        item { Text(stringResource(R.string.no_country), color = clearColors.body, modifier = Modifier.padding(8.dp)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
