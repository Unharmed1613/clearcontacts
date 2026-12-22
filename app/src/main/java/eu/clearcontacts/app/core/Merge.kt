package eu.clearcontacts.app.core

/** Two values of which a merged Contact can only have one: [a] of the Raw contact that stays and [b] of the one that is removed. */
data class Choice(val mimeType: String, val a: DataRow, val b: DataRow)

/**
 * How [keep] takes over what [remove] has, which is deleted then. [changes] are those that depend on no choice; without a
 * choice, the values of [keep] stay. [dropped] are the values of [remove] that get lost whatever is chosen. Those of
 * [withoutSim] lose the SIM card they are called with, and those of [withoutLock] can be changed by everybody then.
 */
data class MergePlan(
    val keep: RawContact,
    val remove: RawContact,
    val changes: List<RowChange>,
    val choices: List<Choice>,
    val dropped: List<DataRow> = emptyList(),
    val withoutSim: List<DataRow> = emptyList(),
    val withoutLock: List<DataRow> = emptyList(),
) {
    /** Both have a ringtone of their own, and only that of [keep] can stay. */
    val losesRingtone: Boolean get() = remove.calls.ringtone != null && keep.calls.ringtone != null && keep.calls.ringtone != remove.calls.ringtone

    /** Whether calls go straight to voicemail stays as it is for [keep], but was different for [remove]. */
    val losesVoicemail: Boolean get() = remove.calls.toVoicemail != keep.calls.toVoicemail

    /** Whether [withoutLock] is all there is. */
    val knowsLocks: Boolean get() = keep.knowsLocks && remove.knowsLocks

    /** Something gets lost beside the values themselves. */
    val losesSettings: Boolean get() = losesRingtone || losesVoicemail || withoutSim.isNotEmpty() || withoutLock.isNotEmpty()

    /** Whether [keep] has a row that only a sync may change, but that one of [changes] or [choices] would. */
    val changesLockedRow: Boolean
        get() {
            val photo = choices.firstOrNull { it.mimeType == MimeTypes.PHOTO }?.b?.blob?.let(keep::photoWrite)
            val changed = (changes + listOfNotNull(photo)).filterIsInstance<RowChange.Update>().map { it.row.id } + choices.map { it.a.id }
            return keep.rows.any { it.isReadOnly && it.id in changed }
        }

    /** All changes to [keep]; [chosen] has the row to take by the kind of the [Choice]. */
    fun changesWith(chosen: Map<String, DataRow>): List<RowChange> {
        chosen.forEach { (mimeType, row) -> require(choices.any { it.mimeType == mimeType && (row == it.a || row == it.b) }) { "Not one of the choices" } }
        return choices.filter { chosen[it.mimeType] == it.b }.map {
            if (it.mimeType == MimeTypes.PHOTO) keep.photoWrite(checkNotNull(it.b.blob)) else RowChange.Update(it.a.copy(values = it.b.values))
        } + changes
    }

    /** The values of both that the merged Contact will not have. */
    fun notTaken(chosen: Map<String, DataRow>): List<DataRow> = choices.flatMap {
        when {
            chosen[it.mimeType] != it.b -> listOf(it.b)
            it.mimeType == MimeTypes.PHOTO && it.b.losesTo(it.a) -> listOf(it.a, it.b.withoutPicture())
            else -> listOf(it.a)
        }
    } + dropped

    /** What the merged Contact will be. */
    fun merged(chosen: Map<String, DataRow>): RawContact = keep.with(changesWith(chosen)).copy(starred = mergedStar, calls = mergedCalls)

    /**
     * Whether [after], read after merging, is nothing but the result of it. False if in doubt, such as if somebody else has
     * changed it as well; only a photo that was replaced is not looked at, because Android writes it anew.
     */
    fun isResult(chosen: Map<String, DataRow>, after: RawContact): Boolean {
        val changes = changesWith(chosen)
        if (after.id != keep.id || after.starred != mergedStar || !isResultOf(keep, changes, after)) return false
        val known = keep.rows.map { it.id }.toSet()
        val new = after.rows.filter { it.id !in known }.toMutableList()
        return changes.all { change ->
            when (change) {
                is RowChange.Update -> after.rows.any { it.id == change.row.id && it.isWritten(change.row) }
                is RowChange.Insert -> new.indexOfFirst { it.isWritten(change.row) }.also { if (it >= 0) new.removeAt(it) } >= 0
                is RowChange.Delete -> true
            }
        }
    }

    private val mergedStar get() = keep.starred || remove.starred
    private val mergedCalls get() = mergedCalls(keep, remove)
}

/** What applies to calls from [keep] after [remove] was merged into it: only a ringtone is taken over, if there is none yet. */
fun mergedCalls(keep: RawContact, remove: RawContact) = keep.calls.copy(ringtone = keep.calls.ringtone ?: remove.calls.ringtone)

/** Whether this is what Android makes of the [written] row, to which it only adds what it derives from that. */
private fun DataRow.isWritten(written: DataRow): Boolean {
    if (mimeType != written.mimeType || preferredSim != written.preferredSim) return false
    if (mimeType == MimeTypes.PHOTO) return blob != null
    val derived = DERIVED[mimeType].orEmpty()
    return blob.contentEquals(written.blob) && (1..14).all { text(it) == written.text(it) || it in derived && !written.has(it) }
}

/** Why two Contacts can only be linked. */
enum class MergeObstacle {
    /** One of them has several parts already, of which merging would delete one. */
    LINKED,
    OTHER_ACCOUNT,
    READ_ONLY,

    /** Another app keeps something with the one to be removed that cannot be written to the other one. */
    UNKNOWN_DATA,

    /** Something of the one that stays would have to change, but only a sync may do that. */
    LOCKED,

    /** Something of them, such as a photo, cannot be read right now. */
    UNREADABLE,
}

/** Why [a] and [b], read with all their parts, cannot be merged; null if they can. */
fun mergeObstacle(a: Contact, b: Contact, isWritable: (AccountRef) -> Boolean): MergeObstacle? {
    val first = a.raws.singleOrNull() ?: return MergeObstacle.LINKED
    val second = b.raws.singleOrNull() ?: return MergeObstacle.LINKED
    return when {
        first.account != second.account -> MergeObstacle.OTHER_ACCOUNT
        !isWritable(first.account) -> MergeObstacle.READ_ONLY
        inOrder(first, second).second.rows.any { it.isPartial } -> MergeObstacle.UNKNOWN_DATA
        else -> null
    }
}

/**
 * How [a] and [b], two Raw contacts of the same Account, become one: the fuller one stays and gets what it lacks. Both
 * have to be read with their blobs, the photo in full. [countryCode] is the one that a leading 0 in a number stands for.
 */
fun mergePlan(a: RawContact, b: RawContact, countryCode: String): MergePlan {
    require(a.account == b.account) { "Contacts of different accounts can only be linked" }
    require(a.id != b.id) { "A contact cannot be merged with itself" }
    val (keep, remove) = inOrder(a, b)
    require(remove.rows.none { it.isPartial }) { "Not all of the contact can be written anew" }
    require(listOf(a, b).all { it.shownPhoto == null || it.shownPhoto?.blob != null }) { "Photo without its data" }
    return Merger(keep, remove, countryCode).plan()
}

/** The one that stays comes first: the one with more values, else with more parts of a name, else the older one. */
private fun inOrder(a: RawContact, b: RawContact): Pair<RawContact, RawContact> {
    fun values(raw: RawContact) = raw.rows.filter { it.hasContent }.sumOf { row ->
        when (row.mimeType) {
            // They say nothing about the person.
            MimeTypes.GROUP -> 0
            MimeTypes.NOTE -> NoteBlock.parse(row.values[1].orEmpty()).let { it.fields.size + if (it.text.isBlank()) 0 else 1 }
            else -> 1
        }
    }
    fun nameParts(raw: RawContact) = raw.rows.filter { it.mimeType == MimeTypes.NAME }.sumOf { row -> NAME_PARTS.count { row.has(it) } }
    val isFirst = compareBy(::values, ::nameParts).thenByDescending(RawContact::id).compare(a, b) >= 0
    return if (isFirst) a to b else b to a
}

private val NAME_PARTS = 2..9

/** Name parts that the full name in column 1 is made of, and those that it does not show. */
private val WRITTEN_NAME = 2..6
private val PHONETIC_NAME = 7..9
private val ADDRESS_PARTS = listOf(4, 5, 6, 9, 7, 8, 10)

/** Kinds with a type in column 2, which is 0 for one of the user's own words in column 3, that does not count for being equal. */
private val LABELLED = setOf(
    MimeTypes.PHONE, MimeTypes.EMAIL, MimeTypes.ADDRESS, MimeTypes.WEBSITE, MimeTypes.NICKNAME, MimeTypes.SIP, MimeTypes.ORGANIZATION, MimeTypes.MESSENGER,
)

/** Columns beside the value that one row may have and an equal one may lack: display name, job title and the like. */
private val EXTRAS = mapOf(MimeTypes.NAME to PHONETIC_NAME.toList(), MimeTypes.EMAIL to listOf(4), MimeTypes.ORGANIZATION to (4..9).toList())

/** Columns that Android fills by itself from the others of a row. */
internal val DERIVED = mapOf(
    MimeTypes.NAME to ((1..6) + 10 + 11).toSet(), MimeTypes.PHONE to setOf(4), MimeTypes.ADDRESS to ((4..10) + 1).toSet(), MimeTypes.ORGANIZATION to setOf(10),
)

/** Columns with parts of the text in column 1. */
private val PARTS = mapOf(MimeTypes.NAME to WRITTEN_NAME, MimeTypes.ADDRESS to 4..10)

private val BLANKS = Regex("\\s+")
private val ADDRESS_BLANKS = Regex("[\\s,;]+")
private val WEB_SCHEME = Regex("^https?://", RegexOption.IGNORE_CASE)

private fun DataRow.has(column: Int) = !values[column].isNullOrBlank()
private fun DataRow.text(column: Int) = values[column].orEmpty().trim()

/** Whether there is anything in it that could get lost. */
private val DataRow.hasContent: Boolean
    get() = when (mimeType) {
        MimeTypes.NAME -> (1..9).any(::has)
        MimeTypes.ORGANIZATION -> has(1) || (4..9).any(::has)
        MimeTypes.ADDRESS -> has(1) || (4..10).any(::has)
        MimeTypes.PHOTO -> blob != null
        MimeTypes.EVENT, MimeTypes.NOTE, MimeTypes.RELATION, in LABELLED -> has(1)
        else -> blob != null || values.values.any { it.isNotBlank() }
    }

/**
 * The columns with something of the user's or of another app's: not the type of a value, what Android derives from it, or
 * where it keeps the file of a photo.
 */
internal val DataRow.meaningfulColumns: List<Int>
    get() = values.keys.filter { column ->
        has(column) && when (mimeType) {
            MimeTypes.PHONE -> column != 4 && !isType(column)
            MimeTypes.NAME -> column != 10 && column != 11
            MimeTypes.ORGANIZATION -> column != 10 && !isType(column)
            MimeTypes.MESSENGER -> column != 5 && !isType(column)
            MimeTypes.PHOTO -> column != 14
            MimeTypes.EVENT, MimeTypes.RELATION, in LABELLED -> !isType(column)
            else -> true
        }
    }.sorted()

/** The type in column 2; column 3 only counts as the user's own word, which other types can have left over. */
private fun DataRow.isType(column: Int) = column == 2 || column == 3 && values[2] != CUSTOM_TYPE.toString()

/** What is left to be named of a photo if the picture itself stays. */
private fun DataRow.withoutPicture() = copy(blob = null)

/** Whether something would be gone if [other], a row that says the same, stood for this one. */
private fun DataRow.losesTo(other: DataRow): Boolean = meaningfulColumns.any { column ->
    column != 1 && text(column) != other.text(column) &&
        !(PARTS[mimeType]?.contains(column) == true && other.text(1).contains(text(column), ignoreCase = true))
}

private val DataRow.isBirthday get() = mimeType == MimeTypes.EVENT && values[2] == MimeTypes.EVENT_TYPE_BIRTHDAY

/** Whether [other] says the same. One can still have [EXTRAS] that the other lacks, but none that differ. */
private fun DataRow.isSame(other: DataRow, countryCode: String): Boolean =
    mimeType == other.mimeType && value(countryCode) == other.value(countryCode) &&
        EXTRAS[mimeType].orEmpty().all { !has(it) || !other.has(it) || text(it) == other.text(it) }

private fun DataRow.value(countryCode: String): Any = when (mimeType) {
    MimeTypes.NAME -> titleOf(listOf(this)).orEmpty().trim().replace(BLANKS, " ")
    MimeTypes.PHONE -> {
        // What is dialled after a pause is not part of the number, but must not be ignored either.
        val pause = text(1).indexOfAny(charArrayOf(',', ';')).let { if (it < 0) text(1).length else it }
        (phoneKey(text(1).substring(0, pause), countryCode).ifEmpty { text(1) }) to text(1).substring(pause)
    }
    MimeTypes.WEBSITE -> text(1).replace(WEB_SCHEME, "").let { address ->
        val end = address.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) address.length else it }
        address.substring(0, end).lowercase() + address.substring(end).removeSuffix("/")
    }
    MimeTypes.ADDRESS -> text(1).ifEmpty { ADDRESS_PARTS.map(::text).filter { it.isNotEmpty() }.joinToString(" ") }.replace(ADDRESS_BLANKS, " ").trim().lowercase()
    MimeTypes.ORGANIZATION -> text(1)
    MimeTypes.EVENT -> if (isBirthday) parseBirthday(text(1)) ?: text(1) else meaning(countryCode)
    MimeTypes.PHOTO -> blob?.toList().orEmpty()
    MimeTypes.EMAIL, MimeTypes.NICKNAME, MimeTypes.SIP, MimeTypes.RELATION, MimeTypes.MESSENGER -> meaning(countryCode)
    else -> values to blob?.toList()
}

/** This row with what only the equal row [other] has. */
private fun DataRow.filledFrom(other: DataRow): DataRow {
    val missing = EXTRAS[mimeType].orEmpty().filter { !has(it) && other.has(it) } +
        if (mimeType == MimeTypes.NAME && WRITTEN_NAME.none(::has)) WRITTEN_NAME.filter(other::has) else emptyList()
    return if (missing.isEmpty()) this else copy(values = values + missing.associateWith(other.values::getValue))
}

/** Whether this row, which has no value yet, can take those of [other] without losing what it has. */
private fun DataRow.isFreeFor(other: DataRow) = !hasContent && meaningfulColumns.all { !other.has(it) || text(it) == other.text(it) }

/** This row with the values of [other], of which blank ones count for nothing; see [isFreeFor]. */
private fun DataRow.filledWith(other: DataRow) = copy(values = values.filterKeys(::has) + other.values.filterKeys(other::has))

private class Merger(private val keep: RawContact, private val remove: RawContact, private val countryCode: String) {
    /** What [keep] becomes; new rows have the id 0. */
    private val rows = keep.rows.toMutableList()
    private val choices = mutableListOf<Choice>()
    private val dropped = mutableListOf<DataRow>()

    fun plan(): MergePlan {
        val (birthdays, others) = remove.rows.filter { it.hasContent }.partition { it.isBirthday }
        val byKind = others.groupBy { it.mimeType }
        single(MimeTypes.NAME, byKind[MimeTypes.NAME].orEmpty()) { it.mimeType == MimeTypes.NAME }
        single(MimeTypes.EVENT, birthdays) { it.isBirthday }
        // The one that is shown comes first.
        val photo = photo(remove.photos.filter { it.hasContent })
        list(others.filter { it.mimeType != MimeTypes.NAME && it.mimeType != MimeTypes.PHOTO && it.mimeType != MimeTypes.NOTE })
        notes(byKind[MimeTypes.NOTE].orEmpty())
        // Nothing that could be shown or joined, but perhaps something of another app.
        dropped += remove.rows.filter { row ->
            !row.hasContent && row.meaningfulColumns.isNotEmpty() && rows.none { it.mimeType == row.mimeType && !row.losesTo(it) }
        }

        val before = keep.rows.associateBy { it.id }
        val updates = rows.filter { it.id != 0L && it != before[it.id] }.map { RowChange.Update(it) }
        return MergePlan(keep, remove, listOfNotNull(photo) + updates + rows.filter { it.id == 0L }.map { RowChange.Insert(it.copy(isReadOnly = false)) }, choices, dropped, withoutSim(), withoutLock())
    }

    /** Those of [remove] that are called with a SIM card, unless the same number has that in the merged Contact. */
    private fun withoutSim() = remove.rows.filter { row ->
        row.preferredSim != null && row.hasContent && rows.none { it.preferredSim == row.preferredSim && it.isSame(row, countryCode) }
    }

    /** No app can lock a row, so only one that is locked in [keep] already stays that. */
    private fun withoutLock() = remove.rows.filter { row ->
        row.isReadOnly && row.hasContent && keep.rows.none { it.isReadOnly && it.isSame(row, countryCode) }
    }

    private fun DataRow.isIn(other: DataRow) = other.isSame(this, countryCode) && other.filledFrom(this) == other && !losesTo(other)

    /** Of names and birthdays there is only one: of [theirs] the first counts. */
    private fun single(mimeType: String, theirs: List<DataRow>, isKind: (DataRow) -> Boolean) {
        val other = theirs.firstOrNull() ?: return
        val equal = rows.indexOfFirst { isKind(it) && it.hasContent && it.isSame(other, countryCode) }
        val own = rows.firstOrNull { isKind(it) && it.hasContent }
        val empty = rows.indexOfFirst { isKind(it) && it.isFreeFor(other) }
        when {
            equal >= 0 -> {
                rows[equal] = rows[equal].filledFrom(other)
                if (other.losesTo(rows[equal])) dropped += other
            }
            own != null -> choices += Choice(mimeType, own, other)
            empty >= 0 -> rows[empty] = rows[empty].filledWith(other)
            else -> rows += other.copy(id = 0)
        }
        dropped += theirs.drop(1).filter { row -> !row.isIn(other) && rows.none { isKind(it) && row.isIn(it) } }
    }

    private fun photo(theirs: List<DataRow>): RowChange? {
        val other = theirs.firstOrNull() ?: return null
        val own = keep.shownPhoto
        dropped += theirs.drop(1).filter { !it.isIn(other) && (own == null || !it.isIn(own)) }
        if (own != null && !own.isSame(other, countryCode)) choices += Choice(MimeTypes.PHOTO, own, other)
        // Only the picture is taken over.
        else if (other.losesTo(own ?: keep.photos.firstOrNull() ?: other.copy(values = emptyMap()))) dropped += other.withoutPicture()
        if (own == null) return keep.photoWrite(checkNotNull(other.blob))
        return null
    }

    /** All kinds of which there can be any number. */
    private fun list(theirs: List<DataRow>) {
        val places = theirs.map { row ->
            val equal = rows.indexOfFirst { it.isSame(row, countryCode) }
            if (equal < 0) {
                rows += row.copy(id = 0, isPrimary = false, isSuperPrimary = false)
            } else {
                rows[equal] = rows[equal].filledFrom(row).let { if (it.preferredSim == null) it.copy(preferredSim = row.preferredSim) else it }
                if (row.losesTo(rows[equal])) dropped += row
            }
            row to if (equal < 0) rows.lastIndex else equal
        }
        for ((row, place) in places) {
            val same = rows.filter { it.mimeType == row.mimeType }
            // Android takes the mark from the others by itself.
            if (row.isSuperPrimary && same.none { it.isSuperPrimary }) rows[place] = rows[place].copy(isPrimary = true, isSuperPrimary = true)
            else if (row.isPrimary && same.none { it.isPrimary }) rows[place] = rows[place].copy(isPrimary = true)
        }
    }

    private fun notes(theirs: List<DataRow>) {
        if (theirs.isEmpty()) return
        val place = rows.indexOfFirst { it.mimeType == MimeTypes.NOTE && it.hasContent }
        if (place < 0) {
            // Unchanged, if that is all.
            val empty = rows.indexOfFirst { it.mimeType == MimeTypes.NOTE && it.isFreeFor(theirs.first()) }
            if (empty >= 0) rows[empty] = rows[empty].filledWith(theirs.first()) else rows += theirs.first().copy(id = 0)
            return notes(theirs.drop(1))
        }
        dropped += theirs.filter { note -> rows.none { it.mimeType == MimeTypes.NOTE && !note.losesTo(it) } }
        val known = rows.filter { it.mimeType == MimeTypes.NOTE }.map { NoteBlock.parse(it.values[1].orEmpty()) }
        val texts = known.map { it.text }.toMutableList()
        val fields = known.flatMap { it.fields }.toMutableSet()
        val own = NoteBlock.parse(rows[place].values.getValue(1))
        val newTexts = mutableListOf<String>()
        val newFields = mutableListOf<CustomField>()
        for (note in theirs.map { NoteBlock.parse(it.values[1].orEmpty()) }) {
            if (note.text.isNotBlank() && texts.none { note.text.isPartOf(it) }) {
                texts += note.text
                newTexts += note.text.trim('\n', '\r')
            }
            note.fields.filterTo(newFields, fields::add)
        }
        // Writing it again could change line breaks and more.
        if (newTexts.isEmpty() && newFields.isEmpty()) return
        val text = (listOf(own.text.trimEnd()).filter { it.isNotEmpty() } + newTexts).joinToString("\n\n")
        rows[place] = rows[place].copy(values = rows[place].values + (1 to NoteBlock.write(text, own.fields + newFields)))
    }

    /** Whether this is all of [text], or some of its paragraphs. */
    private fun String.isPartOf(text: String): Boolean {
        fun plain(text: String) = "\n\n" + text.lines().joinToString("\n") { it.trimEnd() }.trim('\n') + "\n\n"
        return plain(text).contains(plain(this))
    }
}

/** This Raw contact after [changes], as Android would have it, apart from the ids of new rows. */
private fun RawContact.with(changes: List<RowChange>): RawContact = copy(
    rows = changes.fold(rows) { rows, change ->
        fun others(marked: DataRow) = rows.map { row ->
            if (row.mimeType != marked.mimeType) row
            else row.copy(isPrimary = row.isPrimary && !marked.isPrimary, isSuperPrimary = row.isSuperPrimary && !marked.isSuperPrimary)
        }
        when (change) {
            is RowChange.Insert -> others(change.row) + change.row
            is RowChange.Update -> others(change.row).map { if (it.id == change.row.id) change.row else it }
            is RowChange.Delete -> rows.filter { it.id != change.rowId }
        }
    },
)
