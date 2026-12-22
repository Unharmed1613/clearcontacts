package eu.clearcontacts.app.core

/**
 * A number, email address, postal address or website in the form. [id] is that of its data row, or
 * negative for a new one. [type] is Android's (data2), null if there is none; [label] is the user's
 * own word for it and only counts with [CUSTOM_TYPE].
 */
data class FormRow(val id: Long, val value: String, val type: Int?, val label: String)

/** The type whose name the user wrote, the same for all kinds of rows. */
const val CUSTOM_TYPE = 0

/**
 * What can be edited of one Raw contact. Whatever else it holds is not in here and stays as it is,
 * also a second name, company, birthday or note.
 */
data class EditForm(
    val namePrefix: String = "",
    val firstName: String = "",
    val middleName: String = "",
    val lastName: String = "",
    val nameSuffix: String = "",
    val company: String = "",
    val jobTitle: String = "",
    val phones: List<FormRow> = emptyList(),
    val emails: List<FormRow> = emptyList(),
    val addresses: List<FormRow> = emptyList(),
    val websites: List<FormRow> = emptyList(),
    /** As Android stores it, or any text that another app put there; see [parseBirthday]. */
    val birthday: String = "",
    /** The note without its Custom fields. */
    val note: String = "",
    val fields: List<CustomField> = emptyList(),
)

/** The kinds of rows that a form lists, with the type that says nothing in particular ("other"). */
private class ListKind(val mimeType: String, val field: FormField, val otherType: Int, val get: (EditForm) -> List<FormRow>)

private val LISTS = listOf(
    ListKind(MimeTypes.PHONE, FormField.NUMBER, 7, EditForm::phones),
    ListKind(MimeTypes.EMAIL, FormField.EMAIL, 3, EditForm::emails),
    ListKind(MimeTypes.ADDRESS, FormField.ADDRESS, 3, EditForm::addresses),
    ListKind(MimeTypes.WEBSITE, FormField.WEBSITE, 7, EditForm::websites),
)

/** Columns of the form's texts, and all columns of the row that hold something the user wrote. */
private class TextKind(val mimeType: String, val columns: Map<Int, (EditForm) -> String>, val content: List<Int>)

private val NAME = TextKind(
    MimeTypes.NAME,
    mapOf(2 to EditForm::firstName, 3 to EditForm::lastName, 4 to EditForm::namePrefix, 5 to EditForm::middleName, 6 to EditForm::nameSuffix),
    // Up to the phonetic name. The full name in column 1 is made of the parts.
    content = (2..9).toList(),
)
private val COMPANY = TextKind(
    MimeTypes.ORGANIZATION,
    mapOf(1 to EditForm::company, 4 to EditForm::jobTitle),
    // Columns 2 and 3 are its type, which means nothing without a company.
    content = listOf(1) + (4..9),
)

/** Street to country, which Android derives from the whole address in column 1. */
private val ADDRESS_PARTS = 4..10

fun RawContact.toForm(): EditForm {
    val name = nameValues(row(MimeTypes.NAME))
    val company = row(MimeTypes.ORGANIZATION)?.values.orEmpty()
    val note = NoteBlock.parse(row(MimeTypes.NOTE)?.values?.get(1).orEmpty())
    fun list(mimeType: String) = rows.filter { it.mimeType == mimeType && !it.values[1].isNullOrBlank() }
        .map { FormRow(it.id, it.values.getValue(1), it.values[2]?.toIntOrNull(), it.values[3].orEmpty()) }
    return EditForm(
        namePrefix = name[4].orEmpty(),
        firstName = name[2].orEmpty(),
        middleName = name[5].orEmpty(),
        lastName = name[3].orEmpty(),
        nameSuffix = name[6].orEmpty(),
        company = company[1].orEmpty(),
        jobTitle = company[4].orEmpty(),
        phones = list(MimeTypes.PHONE),
        emails = list(MimeTypes.EMAIL),
        addresses = list(MimeTypes.ADDRESS),
        websites = list(MimeTypes.WEBSITE),
        birthday = row(MimeTypes.EVENT)?.values?.get(1).orEmpty(),
        note = note.text,
        fields = note.fields,
    )
}

/** What has to be written to bring [before] to the state of [form]; empty if nothing really changed. */
fun changes(before: RawContact, form: EditForm): List<RowChange> {
    val old = before.toForm()
    return listOfNotNull(textChange(before, NAME, old, form), textChange(before, COMPANY, old, form)) +
        LISTS.flatMap { listChanges(before, it, old, form) } +
        listOfNotNull(birthdayChange(before, old, form), noteChange(before, old, form))
}

/** What brings [after] back to the state of [before]. */
fun inverse(before: RawContact, after: RawContact): List<RowChange> {
    val old = before.rows.associateBy { it.id }
    val new = after.rows.associateBy { it.id }
    return after.rows.filter { it.id !in old }.map { RowChange.Delete(it.id) } +
        before.rows.filter { it.id in new && it != new[it.id] }.map { RowChange.Update(it) } +
        // Last, because inserting a primary row takes that mark from the others.
        before.rows.filter { it.id !in new }.map { RowChange.Insert(it) }
}

/**
 * Whether [after] differs from [before] only in the rows that [changes] wrote. If not, somebody else
 * wrote as well, and [inverse] would take that back too.
 */
fun isResultOf(before: RawContact, changes: List<RowChange>, after: RawContact): Boolean {
    val written = changes.mapNotNullTo(mutableSetOf()) {
        when (it) {
            is RowChange.Update -> it.row.id
            is RowChange.Delete -> it.rowId
            is RowChange.Insert -> null
        }
    }
    val known = before.rows.mapTo(mutableSetOf()) { it.id }
    // Android makes another row primary when the primary one is deleted.
    fun untouched(raw: RawContact) = raw.rows.filter { it.id in known && it.id !in written }.map { it.copy(isPrimary = false) }
    return untouched(before) == untouched(after) && after.rows.count { it.id !in known } == changes.count { it is RowChange.Insert }
}

/** What a value of the form is called. */
enum class FormField { NAME, COMPANY, JOB_TITLE, NUMBER, EMAIL, ADDRESS, WEBSITE, BIRTHDAY, NOTE, CUSTOM_FIELDS }

/** A value that was changed elsewhere and in the form; [theirs] is empty if it was removed there. */
data class Overlap(val field: FormField, val theirs: String)

data class Rebased(val form: EditForm, val overlaps: List<Overlap>)

/**
 * [form], filled in for [base], as a form for [now], the same Raw contact after it was changed
 * elsewhere. What was not touched in the form gets the current values, what was typed stays.
 * [Rebased.overlaps] names the current values that saving the form would replace.
 */
fun rebase(base: RawContact, form: EditForm, now: RawContact): Rebased {
    val old = base.toForm()
    val new = now.toForm()
    val overlaps = mutableListOf<Overlap>()

    fun <T> merged(field: FormField, get: (EditForm) -> T, text: (T) -> String): T {
        val typed = get(form)
        val theirs = get(new)
        return when {
            typed == get(old) -> theirs
            theirs == get(old) || theirs == typed -> typed
            else -> typed.also { overlaps += Overlap(field, text(theirs)) }
        }
    }
    fun text(field: FormField, get: (EditForm) -> String) = merged(field, get) { it }
    fun list(kind: ListKind) = rebaseRows(kind.get(old), kind.get(form), kind.get(new)) { overlaps += Overlap(kind.field, it.value) }

    return Rebased(
        EditForm(
            namePrefix = text(FormField.NAME, EditForm::namePrefix),
            firstName = text(FormField.NAME, EditForm::firstName),
            middleName = text(FormField.NAME, EditForm::middleName),
            lastName = text(FormField.NAME, EditForm::lastName),
            nameSuffix = text(FormField.NAME, EditForm::nameSuffix),
            company = text(FormField.COMPANY, EditForm::company),
            jobTitle = text(FormField.JOB_TITLE, EditForm::jobTitle),
            phones = list(LISTS[0]),
            emails = list(LISTS[1]),
            addresses = list(LISTS[2]),
            websites = list(LISTS[3]),
            birthday = text(FormField.BIRTHDAY, EditForm::birthday),
            note = text(FormField.NOTE, EditForm::note),
            fields = merged(FormField.CUSTOM_FIELDS, EditForm::fields) { fields -> fields.joinToString("\n") { "${it.label}: ${it.value}" } },
        ),
        overlaps,
    )
}

private fun rebaseRows(old: List<FormRow>, typed: List<FormRow>, now: List<FormRow>, onOverlap: (FormRow) -> Unit): List<FormRow> {
    val known = old.mapTo(mutableSetOf()) { it.id }
    val added = now.filterTo(mutableListOf()) { it.id !in known }
    var newId = newRowId(typed)
    val result = mutableListOf<FormRow>()
    for (row in old) {
        val input = typed.firstOrNull { it.id == row.id }
        // Some sync apps write all rows anew, so an equal one with another id is still the same.
        val current = now.firstOrNull { it.id == row.id } ?: added.firstOrNull { it.copy(id = row.id) == row }?.also { added -= it }
        when {
            input == row -> if (current != null) result += current
            // Deleted elsewhere, but typed in here.
            current == null -> if (input != null) result += input.copy(id = newId--)
            else -> {
                if (input != null) result += input.copy(id = current.id)
                val theirs = current.copy(id = row.id)
                if (theirs != row && theirs != input) onOverlap(current)
            }
        }
    }
    return result + added + typed.filter { it.id !in known }
}

/** An id for a new row that none of [rows] has. */
fun newRowId(rows: List<FormRow>): Long = minOf(rows.minOfOrNull { it.id } ?: 0, 0) - 1

/** The row of the kind [mimeType] that the form shows, of events only birthdays; one with content if there is any. */
private fun RawContact.row(mimeType: String): DataRow? {
    val content = when (mimeType) {
        MimeTypes.NAME -> NAME.content + 1
        MimeTypes.ORGANIZATION -> COMPANY.content
        else -> listOf(1)
    }
    val candidates = rows.filter { it.mimeType == mimeType && (mimeType != MimeTypes.EVENT || it.values[2] == MimeTypes.EVENT_TYPE_BIRTHDAY) }
    return candidates.firstOrNull { it.hasAny(content) } ?: candidates.firstOrNull()
}

private fun DataRow.hasAny(columns: Iterable<Int>) = columns.any { !values[it].isNullOrBlank() }

/** The values of a name row; if it holds nothing but a full name, that is the first name too. */
private fun nameValues(row: DataRow?): Map<Int, String> {
    val values = row?.values.orEmpty()
    val whole = values[1]
    return if (whole.isNullOrBlank() || row!!.hasAny(NAME.columns.keys)) values else values + (2 to whole)
}

private fun textChange(raw: RawContact, kind: TextKind, old: EditForm, form: EditForm): RowChange? {
    val changed = kind.columns.filterValues { it(old) != it(form) }
    if (changed.isEmpty()) return null
    val row = raw.row(kind.mimeType)
    val values = (if (kind === NAME) nameValues(row) else row?.values.orEmpty()).toMutableMap()
    changed.forEach { (column, get) -> values.putText(column, get(form)) }
    val after = DataRow(row?.id ?: 0, kind.mimeType, values, row?.isPrimary ?: false, row?.blob)
    val isEmpty = !after.hasAny(kind.content)
    return when {
        row == null -> if (isEmpty) null else RowChange.Insert(after)
        isEmpty -> RowChange.Delete(row.id)
        after == row -> null
        else -> RowChange.Update(after)
    }
}

private fun MutableMap<Int, String>.putText(column: Int, text: String) {
    if (text.isBlank()) remove(column) else put(column, text.trim())
}

private fun listChanges(raw: RawContact, kind: ListKind, oldForm: EditForm, form: EditForm): List<RowChange> {
    val old = kind.get(oldForm)
    val new = kind.get(form).filter { it.value.isNotBlank() }
    val known = old.mapTo(mutableSetOf()) { it.id }
    val rows = raw.rows.associateBy { it.id }
    return old.mapNotNull { before ->
        val row = rows.getValue(before.id)
        val after = new.firstOrNull { it.id == before.id } ?: return@mapNotNull RowChange.Delete(before.id)
        row.edited(before, after, kind).takeIf { it != row }?.let { RowChange.Update(it) }
    } + new.filter { it.id !in known }.map { RowChange.Insert(DataRow(0, kind.mimeType, emptyMap()).edited(null, it, kind)) }
}

/** This row with what differs between [before] and [after]; the other columns stay. */
private fun DataRow.edited(before: FormRow?, after: FormRow, kind: ListKind): DataRow {
    val values = values.toMutableMap()
    val value = after.value.trim()
    if (after.value != before?.value && value != before?.value?.trim()) {
        values[1] = value
        // Android splits the new address itself if no parts are given.
        if (mimeType == MimeTypes.ADDRESS) values -= ADDRESS_PARTS.toSet()
    }
    // A label that is not in use may be left over in either of them.
    fun FormRow.usedLabel() = if (type == CUSTOM_TYPE) label else null
    if (before == null || after.type != before.type || after.usedLabel() != before.usedLabel()) {
        val label = after.usedLabel()?.trim()
        val type = if (label?.isEmpty() == true) kind.otherType else after.type
        if (type == null) values -= 2 else values[2] = type.toString()
        if (label.isNullOrEmpty()) values -= 3 else values[3] = label
    }
    return copy(values = values)
}

private fun birthdayChange(raw: RawContact, old: EditForm, form: EditForm): RowChange? {
    // The same date can be written in several ways.
    if (form.birthday == old.birthday || form.birthday.isNotBlank() && parseBirthday(form.birthday).let { it != null && it == parseBirthday(old.birthday) }) return null
    return wholeText(raw.row(MimeTypes.EVENT), DataRow(0, MimeTypes.EVENT, mapOf(2 to MimeTypes.EVENT_TYPE_BIRTHDAY)), form.birthday.trim())
}

private fun noteChange(raw: RawContact, old: EditForm, form: EditForm): RowChange? {
    val fields = form.fields.filter { it.label.isNotBlank() || it.value.isNotBlank() }
    // Writing it again could change line breaks and more, so an unchanged note does not get that far.
    if (form.note == old.note && fields == old.fields) return null
    return wholeText(raw.row(MimeTypes.NOTE), DataRow(0, MimeTypes.NOTE, emptyMap()), NoteBlock.write(form.note, fields))
}

/** The change that makes [text] the content of [row], or of a new row like [new] if there is none. */
private fun wholeText(row: DataRow?, new: DataRow, text: String): RowChange? = when {
    text.isBlank() -> row?.let { RowChange.Delete(it.id) }
    row == null -> RowChange.Insert(new.copy(values = new.values + (1 to text)))
    text == row.values[1] -> null
    else -> RowChange.Update(row.copy(values = row.values + (1 to text)))
}
