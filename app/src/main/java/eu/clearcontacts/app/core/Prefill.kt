package eu.clearcontacts.app.core

/** What another app hands over for a Contact. [isIncomplete] if it had more than the form can take or than could be read. */
data class Prefill(val rows: List<DataRow>, val isIncomplete: Boolean = false)

/** What the user should know about a form that was filled in: some of it is missing, or all of it was there already. */
enum class PrefillNote { PARTIAL, KNOWN }

/** [note] is null if there is nothing to say. */
data class Prefilled(val form: EditForm, val note: PrefillNote?)

/**
 * This form with what [prefill] adds to it. Whatever is filled in stays as it is: values that can be there several times are
 * added unless they are there already, the others only fill gaps. A Contact keeps its name, and nothing is said about that,
 * because the other app may well call the same person something else.
 */
fun EditForm.with(prefill: Prefill, countryCode: String): Prefilled {
    val lists = listOf(phones, emails, addresses, websites)
    // Below all others, so that they count as new rows.
    val firstId = lists.minOf(::newRowId)
    val rows = prefill.rows.mapIndexed { index, row -> row.copy(id = firstId - index) }
    val given = RawContact(0, AccountRef(null, null), sourceId = null, version = 0, starred = false, rows = rows).toForm()
    var isPartial = prefill.isIncomplete || rows.any { !it.fitsForm() } || SINGLE_KINDS.any { kind -> rows.count { it.mimeType == kind } > 1 }

    fun list(mimeType: String, old: List<FormRow>, new: List<FormRow>): List<FormRow> {
        fun FormRow.key() = sameValueKey(mimeType, text, countryCode)
        val known = old.mapTo(mutableSetOf()) { it.key() }
        val added = new.filter { known.add(it.key()) }
        // The empty rows of a new contact are only there to be filled in.
        return if (added.isEmpty()) old else old.filterNot { it.id < 0 && it.text.isEmpty() } + added
    }

    fun text(old: String, new: String): String = when {
        old.isBlank() -> new
        else -> old.also { if (new.isNotBlank() && !new.trim().equals(old.trim(), ignoreCase = true)) isPartial = true }
    }

    // A position belongs to its company.
    val isOtherCompany = company.isNotBlank() && given.company.isNotBlank() && !given.company.trim().equals(company.trim(), ignoreCase = true)
    if (isOtherCompany) isPartial = true
    val filled = named(rows, given).copy(
        company = if (isOtherCompany) company else text(company, given.company),
        jobTitle = if (isOtherCompany) jobTitle else text(jobTitle, given.jobTitle),
        phones = list(MimeTypes.PHONE, phones, given.phones),
        emails = list(MimeTypes.EMAIL, emails, given.emails),
        addresses = list(MimeTypes.ADDRESS, addresses, given.addresses),
        websites = list(MimeTypes.WEBSITE, websites, given.websites),
        birthday = if (birthday.isNotBlank() && parseBirthday(birthday).let { it != null && it == parseBirthday(given.birthday) }) birthday else text(birthday, given.birthday),
        note = if (note.isBlank()) given.note else if ("\n${given.note}\n" in "\n$note\n") note else note + "\n" + given.note,
        fields = fields + (given.fields.distinct() - fields.toSet()),
    )
    val note = when {
        isPartial -> PrefillNote.PARTIAL
        filled == this && rows.any { it.mimeType != MimeTypes.NAME } -> PrefillNote.KNOWN
        else -> null
    }
    return Prefilled(filled, note)
}

/** The kinds of which the form shows only one row. */
private val SINGLE_KINDS = listOf(MimeTypes.NAME, MimeTypes.ORGANIZATION, MimeTypes.EVENT, MimeTypes.NOTE)

/** Whether the form can show all that this row says. */
private fun DataRow.fitsForm(): Boolean = when (mimeType) {
    MimeTypes.NAME, MimeTypes.PHONE, MimeTypes.EMAIL, MimeTypes.ADDRESS, MimeTypes.WEBSITE, MimeTypes.NOTE -> true
    // Department and the like.
    MimeTypes.ORGANIZATION -> (5..9).all { values[it].isNullOrBlank() }
    MimeTypes.EVENT -> values[2] == MimeTypes.EVENT_TYPE_BIRTHDAY
    else -> false
}

/** With the name in [given], which was made of [rows], if there is nothing yet that this Contact is called by. */
private fun EditForm.named(rows: List<DataRow>, given: EditForm): EditForm {
    if (listOf(namePrefix, firstName, middleName, lastName, nameSuffix, company).any { it.isNotBlank() }) return this
    val isWhole = rows.firstOrNull { it.mimeType == MimeTypes.NAME }?.let { name -> (2..6).all { name.values[it].isNullOrBlank() } } == true
    val (first, last) = if (isWhole) splitName(given.firstName) else given.firstName to given.lastName
    return copy(namePrefix = given.namePrefix, firstName = first, middleName = given.middleName, lastName = last, nameSuffix = given.nameSuffix)
}

/** First and last name of [whole], "Anna Maria Muster" or "Muster, Anna". A single word is the first name. */
internal fun splitName(whole: String): Pair<String, String> {
    val name = whole.trim()
    val first = name.substringAfter(',', "").trim()
    val last = name.substringBefore(',').trim()
    return when {
        ',' !in name -> name.substringBeforeLast(' ').trim() to name.substringAfterLast(' ', "")
        first.isEmpty() || last.isEmpty() -> first + last to ""
        else -> first to last
    }
}
