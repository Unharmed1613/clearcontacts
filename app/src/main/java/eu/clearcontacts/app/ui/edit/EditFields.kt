package eu.clearcontacts.app.ui.edit

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.AddressParts
import eu.clearcontacts.app.core.Birthday
import eu.clearcontacts.app.core.CUSTOM_TYPE
import eu.clearcontacts.app.core.CustomField
import eu.clearcontacts.app.core.EditForm
import eu.clearcontacts.app.core.FormRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.newRowId
import eu.clearcontacts.app.core.parseBirthday
import eu.clearcontacts.app.core.withCountryCode
import eu.clearcontacts.app.ui.contact.dateText
import eu.clearcontacts.app.ui.contact.typeLabel
import eu.clearcontacts.app.ui.theme.clearColors
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Types to choose from, the usual one first; the user's own word comes last. */
private val PHONE_TYPES = listOf(2, 1, 3, 12, 5, 4, 7, CUSTOM_TYPE)
private val EMAIL_TYPES = listOf(1, 2, 4, 3, CUSTOM_TYPE)
private val ADDRESS_TYPES = listOf(1, 2, 3, CUSTOM_TYPE)

/** Android has no words for types of websites, so they are not offered. */
private const val WEBSITE_TYPE = 7

/** Everything of [form] from the name to the Custom fields. */
@Composable
fun FormFields(form: EditForm, addressSearch: AddressSearch, update: ((EditForm) -> EditForm) -> Unit) {
    NameCard(form, update)
    RowsCard(
        MimeTypes.PHONE, form.phones, PHONE_TYPES, R.string.section_numbers, R.string.field_number, R.string.add_number,
        KeyboardOptions(keyboardType = KeyboardType.Phone),
    ) { change -> update { it.copy(phones = change(it.phones)) } }
    RowsCard(
        MimeTypes.EMAIL, form.emails, EMAIL_TYPES, R.string.section_emails, R.string.field_email, R.string.add_email,
        KeyboardOptions(keyboardType = KeyboardType.Email),
    ) { change -> update { it.copy(emails = change(it.emails)) } }
    RowsCard(
        MimeTypes.ADDRESS, form.addresses, ADDRESS_TYPES, R.string.section_addresses, R.string.field_address, R.string.add_address,
        KeyboardOptions(capitalization = KeyboardCapitalization.Words),
        singleLine = false,
        addressSearch = addressSearch,
    ) { change -> update { it.copy(addresses = change(it.addresses)) } }
    RowsCard(
        MimeTypes.WEBSITE, form.websites, listOf(WEBSITE_TYPE), R.string.section_websites, R.string.field_website, R.string.add_website,
        KeyboardOptions(keyboardType = KeyboardType.Uri),
    ) { change -> update { it.copy(websites = change(it.websites)) } }
    FormCard { BirthdayInput(form.birthday, onChange = { v -> update { it.copy(birthday = v) } }) }
    FormCard {
        OutlinedTextField(
            value = form.note,
            onValueChange = { v -> update { it.copy(note = v) } },
            label = { Text(stringResource(R.string.field_note)) },
            minLines = 3,
            // Scrolls within itself from here on; a very long note would be too high to lay out.
            maxLines = 10,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth(),
        )
    }
    CustomFieldsCard(form.fields, onChange = { change -> update { it.copy(fields = change(it.fields)) } })
}

/** A raised card holding fields. */
@Composable
fun FormCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .fillMaxWidth()
            .background(clearColors.raised, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
private fun NameCard(form: EditForm, update: ((EditForm) -> EditForm) -> Unit) {
    val hasMore = form.namePrefix.isNotEmpty() || form.middleName.isNotEmpty() || form.nameSuffix.isNotEmpty()
    // Once open they stay open, also when the last one is emptied.
    var more by rememberSaveable { mutableStateOf(hasMore) }
    if (hasMore && !more) more = true
    FormCard {
        if (more) TextInput(form.namePrefix, R.string.field_name_prefix) { v -> update { it.copy(namePrefix = v) } }
        TextInput(form.firstName, R.string.field_first_name) { v -> update { it.copy(firstName = v) } }
        if (more) TextInput(form.middleName, R.string.field_middle_name) { v -> update { it.copy(middleName = v) } }
        TextInput(form.lastName, R.string.field_last_name) { v -> update { it.copy(lastName = v) } }
        if (more) {
            TextInput(form.nameSuffix, R.string.field_name_suffix) { v -> update { it.copy(nameSuffix = v) } }
        } else {
            AddButton(R.string.more_name_fields) { more = true }
        }
        TextInput(form.company, R.string.field_organization) { v -> update { it.copy(company = v) } }
        TextInput(form.jobTitle, R.string.field_job_title) { v -> update { it.copy(jobTitle = v) } }
    }
}

@Composable
private fun TextInput(
    value: String,
    label: Int,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    keyboard: KeyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
    cursor: MutableState<TextFieldValue> = remember { mutableStateOf(TextFieldValue(value)) },
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        // The text is the form's; only the cursor is kept here.
        value = cursor.value.copy(text = value),
        onValueChange = {
            cursor.value = it
            if (it.text != value) onChange(it.text)
        },
        // With a large font a second line would lie over the text of the field.
        label = { Text(stringResource(label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        singleLine = singleLine,
        keyboardOptions = keyboard,
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
private fun AddButton(text: Int, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) {
        Icon(Icons.Filled.Add, contentDescription = null, tint = clearColors.mark)
        Text(stringResource(text), color = clearColors.mark, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun RemoveButton(what: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.remove_value, what), tint = clearColors.mark)
    }
}

/** All values of one kind; [types] with only one entry offers no choice. */
@Composable
private fun RowsCard(
    mimeType: String,
    rows: List<FormRow>,
    types: List<Int>,
    title: Int,
    label: Int,
    add: Int,
    keyboard: KeyboardOptions,
    singleLine: Boolean = true,
    addressSearch: AddressSearch? = null,
    onChange: ((List<FormRow>) -> List<FormRow>) -> Unit,
) {
    FormCard {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium, color = clearColors.heading, modifier = Modifier.semantics { heading() })
        rows.forEach { row ->
            fun change(change: (FormRow) -> FormRow) = onChange { all -> all.map { if (it.id == row.id) change(it) else it } }
            key(row.id) {
                val cursor = remember { mutableStateOf(TextFieldValue(row.value)) }
                val focus = remember { FocusRequester() }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (row.parts == null) {
                        TextInput(row.value, label, Modifier.weight(1f).focusRequester(focus), singleLine, keyboard, cursor) { v ->
                            change { it.copy(value = v) }
                        }
                    } else {
                        // Other apps may have put a whole address into the street.
                        TextInput(row.parts.street, R.string.field_street, Modifier.weight(1f), singleLine = false) { v ->
                            addressSearch?.typed(row.id)
                            change { it.copy(parts = it.parts?.copy(street = v)) }
                        }
                    }
                    RemoveButton(row.text.ifEmpty { stringResource(label) }) { onChange { all -> all.filter { it.id != row.id } } }
                }
                if (row.parts != null) {
                    if (addressSearch != null) AddressSearchFields(addressSearch, row.id, row.parts) { parts -> change { it.copy(parts = parts) } }
                    MoreAddressInputs(row.parts) { part ->
                        addressSearch?.typed(row.id)
                        change { it.copy(parts = it.parts?.let(part)) }
                    }
                }
                if (types.size > 1) {
                    // Below each other if they do not fit side by side.
                    FlowRow {
                        TypeChoice(mimeType, row, types) { type -> change { it.copy(type = type) } }
                        if (mimeType == MimeTypes.PHONE) {
                            CountryCodeChoice(row.value) { code ->
                                val number = withCountryCode(row.value, code)
                                change { it.copy(value = number) }
                                // Ready to type on behind it.
                                cursor.value = TextFieldValue(number, TextRange(number.length))
                                focus.requestFocus()
                            }
                        }
                    }
                    if (row.type == CUSTOM_TYPE) {
                        TextInput(row.label, R.string.field_label, keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)) { v ->
                            change { it.copy(label = v) }
                        }
                    }
                }
            }
        }
        AddButton(add) { onChange { it + FormRow(newRowId(it), "", types.first(), "", AddressParts().takeIf { mimeType == MimeTypes.ADDRESS }) } }
    }
}

/** The parts of an address below its street. */
@Composable
private fun MoreAddressInputs(parts: AddressParts, onChange: ((AddressParts) -> AddressParts) -> Unit) {
    // Not a number everywhere.
    TextInput(parts.postcode, R.string.field_postcode, keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Characters)) { v ->
        onChange { it.copy(postcode = v) }
    }
    TextInput(parts.city, R.string.field_city) { v -> onChange { it.copy(city = v) } }
    TextInput(parts.region, R.string.field_region) { v -> onChange { it.copy(region = v) } }
    TextInput(parts.country, R.string.field_country) { v -> onChange { it.copy(country = v) } }
}

@Composable
private fun TypeChoice(mimeType: String, row: FormRow, types: List<Int>, onChange: (Int) -> Unit) {
    val c = clearColors
    val resources = LocalResources.current
    val custom = stringResource(R.string.type_custom)
    fun label(type: Int?) = if (type == CUSTOM_TYPE) custom else typeLabel(resources, mimeType, type, null)
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.type_of, label(row.type)), color = c.mark)
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = c.mark)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            types.forEach { type ->
                DropdownMenuItem(
                    text = { Text(label(type)) },
                    onClick = {
                        open = false
                        onChange(type)
                    },
                )
            }
        }
    }
}

/** The birthday, chosen from a calendar. Text of another app that is no date is shown as it is. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BirthdayInput(value: String, onChange: (String) -> Unit) {
    val birthday = parseBirthday(value)
    val locale = LocalResources.current.configuration.locales[0]
    var picking by rememberSaveable { mutableStateOf(false) }
    // Whether the year of the picked day counts.
    var withYear by rememberSaveable { mutableStateOf(true) }
    fun pick(year: Boolean) {
        withYear = year
        picking = true
    }
    val taps = remember { MutableInteractionSource() }
    val hasYear = birthday == null || birthday.year != null
    LaunchedEffect(taps, hasYear) {
        taps.interactions.collect { if (it is PressInteraction.Release) pick(hasYear) }
    }
    val label = stringResource(R.string.field_birthday)
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = birthday?.let { dateText(it, locale) } ?: value,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            interactionSource = taps,
            trailingIcon = {
                IconButton(onClick = { pick(hasYear) }) {
                    Icon(Icons.Outlined.CalendarMonth, contentDescription = stringResource(R.string.pick_birthday))
                }
            },
            modifier = Modifier.weight(1f),
        )
        if (value.isNotEmpty()) RemoveButton(label) { onChange("") }
    }
    if (birthday != null) {
        Row(
            Modifier
                .fillMaxWidth()
                .toggleable(value = !hasYear, role = Role.Checkbox) { without ->
                    if (without) onChange(birthday.copy(year = null).stored()) else pick(true)
                }
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = !hasYear, onCheckedChange = null, modifier = Modifier.padding(horizontal = 12.dp))
            Text(stringResource(R.string.birthday_without_year), color = clearColors.heading)
        }
    }
    if (picking) {
        val today = LocalDate.now()
        // If a year is wanted but not known, the user has to give a whole date; none is made up.
        val initial = birthday?.takeIf { it.year != null || !withYear }?.let { LocalDate.of(it.year ?: 2000, it.month, it.day) }
        val picker = rememberDatePickerState(
            initialSelectedDateMillis = initial?.toUtcMillis(),
            initialDisplayedMonthMillis = (initial ?: today).toUtcMillis(),
            yearRange = minOf(1900, initial?.year ?: 1900)..maxOf(today.year, initial?.year ?: 0),
            // Typing is quicker than going back decades; the calendar is one tap away.
            initialDisplayMode = DisplayMode.Input,
        )
        val picked = picker.selectedDateMillis?.let { millis ->
            val date = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
            Birthday(date.monthValue, date.dayOfMonth, date.year.takeIf { withYear })
        }
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(
                    // Nothing is picked as long as a typed date is not valid.
                    enabled = picked != null,
                    onClick = {
                        picked?.let { onChange(it.stored()) }
                        picking = false
                    },
                ) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text(stringResource(R.string.cancel)) } },
        ) {
            DatePicker(
                picker,
                // Material's own headline is cut off while nothing is picked.
                headline = {
                    Text(
                        (picked ?: birthday)?.let { dateText(it, locale) } ?: label,
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.padding(start = 24.dp, end = 12.dp, bottom = 12.dp),
                    )
                },
            )
        }
    }
}

private fun LocalDate.toUtcMillis(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

@Composable
private fun CustomFieldsCard(fields: List<CustomField>, onChange: ((List<CustomField>) -> List<CustomField>) -> Unit) {
    val sentences = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
    FormCard {
        Text(
            stringResource(R.string.section_fields),
            style = MaterialTheme.typography.titleMedium,
            color = clearColors.heading,
            modifier = Modifier.semantics { heading() },
        )
        Text(stringResource(R.string.fields_hint), style = MaterialTheme.typography.bodySmall, color = clearColors.body)
        fields.forEachIndexed { index, field ->
            fun change(change: (CustomField) -> CustomField) = onChange { all -> all.mapIndexed { i, it -> if (i == index) change(it) else it } }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextInput(field.label, R.string.field_label, Modifier.weight(1f), keyboard = sentences) { v -> change { it.copy(label = v) } }
                RemoveButton(field.label.ifBlank { stringResource(R.string.custom_field) }) {
                    onChange { all -> all.filterIndexed { i, _ -> i != index } }
                }
            }
            TextInput(field.value, R.string.field_value, keyboard = sentences) { v -> change { it.copy(value = v) } }
        }
        AddButton(R.string.add_field) { onChange { it + CustomField("", "") } }
    }
}
