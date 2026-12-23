package eu.clearcontacts.app.core

import com.github.mangstadt.vinnie.io.VObjectPropertyValues
import ezvcard.VCard
import ezvcard.VCardDataType
import ezvcard.VCardVersion
import ezvcard.io.text.VCardWriter
import ezvcard.property.RawProperty
import java.io.OutputStream
import java.util.Base64
import java.util.Locale

internal fun writeCards(
    raws: List<RawContact>,
    out: OutputStream,
    withMeta: Boolean,
    linkGroup: (RawContact) -> String?,
    isPhotoIncomplete: (RawContact) -> Boolean,
): Int {
    // Not closed, because that would close the stream of the caller.
    val writer = VCardWriter(out.writer(Charsets.UTF_8), VCardVersion.V3_0).apply {
        isAddProdId = false
        // Otherwise it looks up by reflection what each property is allowed to do.
        isVersionStrict = false
        isCaretEncodingEnabled = true
    }
    var written = 0
    for (raw in raws) {
        val card = CardBuilder(raw.rows)
        if (withMeta) card.addMeta(raw, linkGroup(raw), isPhotoIncomplete(raw)) else if (!card.hasContent) continue
        writer.write(card.vcard)
        written++
    }
    writer.flush()
    return written
}

/** The one name of [rows] that a card holds. */
internal fun writtenName(rows: List<DataRow>): DataRow? = rows.firstOrNull { row -> row.mimeType == MimeTypes.NAME && (1..9).any { row.has(it) } }

/** Turns rows into properties. All are raw ones, as ez-vcard's own classes do not keep everything. */
private class CardBuilder(rows: List<DataRow>) {
    val vcard = VCard(VCardVersion.V3_0)
    val hasContent: Boolean
    private var groups = 0

    init {
        val name = writtenName(rows)
        val others = rows.filter { it.mimeType != MimeTypes.NAME }
        addName(name?.values.orEmpty(), others)
        val before = vcard.properties.size
        val severalCompanies = others.count { it.mimeType == MimeTypes.ORGANIZATION } > 1
        others.forEach { add(it, severalCompanies) }
        hasContent = name != null || vcard.properties.size > before
    }

    fun addMeta(raw: RawContact, linkGroup: String?, isPhotoIncomplete: Boolean) {
        add(MetaLines.VERSION, MetaLines.VERSION_NOW)
        add(MetaLines.ACCOUNT, escape(raw.account.key))
        add(MetaLines.STARRED, if (raw.starred) "1" else "0")
        if (linkGroup != null) add(MetaLines.LINK, escape(linkGroup))
        add(MetaLines.RAW_ID, raw.id.toString())
        if (isPhotoIncomplete) add(MetaLines.PHOTO, MetaLines.PHOTO_INCOMPLETE)
    }

    private fun addName(name: Map<Int, String>, others: List<DataRow>) {
        fun part(column: Int) = name[column]?.takeIf { it.isNotBlank() }
        val parts = listOf(3, 2, 5, 4, 6).map(::part)
        val whole = part(1)
        // An empty N tells that FN is only a stand-in. If it looks like one but is not, N is left out.
        if (parts.any { it != null } || whole == null || !isStandIn(whole, others)) add("N", structured(parts))
        add("FN", escape(whole ?: listOfNotNull(part(4), part(2), part(5), part(3), part(6)).joinToString(" ").ifEmpty { standIns(others).firstOrNull().orEmpty() }))
        part(7)?.let { add("X-PHONETIC-FIRST-NAME", escape(it)) }
        part(8)?.let { add("X-PHONETIC-MIDDLE-NAME", escape(it)) }
        part(9)?.let { add("X-PHONETIC-LAST-NAME", escape(it)) }
    }

    private fun add(row: DataRow, severalCompanies: Boolean) {
        val text = row.values[1].orEmpty()
        when (row.mimeType) {
            MimeTypes.ADDRESS -> addAddress(row)
            MimeTypes.ORGANIZATION -> addCompany(row, severalCompanies)
            MimeTypes.PHOTO -> addPhoto(row)
            else -> if (text.isNotBlank()) when (row.mimeType) {
                MimeTypes.PHONE -> addPhone(row, text)
                MimeTypes.EMAIL -> addTyped(row, "EMAIL", escape(text))
                MimeTypes.WEBSITE -> addTyped(row, "URL", escape(text))
                MimeTypes.NOTE -> addTyped(row, "NOTE", escape(text))
                MimeTypes.NICKNAME -> addTyped(row, "NICKNAME", escape(text))
                MimeTypes.RELATION -> addTyped(row, "X-ABRELATEDNAMES", escape(text))
                MimeTypes.EVENT -> addEvent(row, text)
                MimeTypes.MESSENGER -> addMessenger(row, text)
                MimeTypes.SIP -> addTyped(row, "IMPP", if (SIP_SCHEME.containsMatchIn(text)) escape(text) else "sip:${uriPart(text)}")
            }
        }
    }

    private fun addPhone(row: DataRow, number: String) {
        val phone = addTyped(row, "TEL", escape(number))
        // Otherwise it would be read as a link that only contains the number.
        if (CALL_SCHEME.containsMatchIn(number)) phone.dataType = VCardDataType.TEXT
    }

    private fun addAddress(row: DataRow) {
        val whole = row.values[1]?.takeIf { it.isNotBlank() }
        val parts = listOf(5, 6, 4, 7, 8, 9, 10).map { row.values[it] }
        if (whole == null && parts.all { it.isNullOrBlank() }) return
        // An address that is only one text goes into the street, as Android does it.
        val shown = if (parts.all { it.isNullOrBlank() }) parts.toMutableList().also { it[2] = whole } else parts
        val address = addTyped(row, "ADR", structured(shown), grouped = whole != null)
        if (whole != null) add("LABEL", escape(whole)).group = address.group
    }

    /** One row becomes up to four lines. The group tells which of them belong together. */
    private fun addCompany(row: DataRow, grouped: Boolean) {
        val lines = buildList {
            // Not with the library's function for it, which also cuts off a semicolon that belongs to the last name.
            if (row.has(1) || row.has(5)) add("ORG" to structured(if (row.has(5)) listOf(row.values[1], row.values[5]) else listOf(row.values[1])))
            if (row.has(4)) add("TITLE" to escape(row.values.getValue(4)))
            if (row.has(6)) add("ROLE" to escape(row.values.getValue(6)))
            if (row.has(8)) add("X-PHONETIC-ORG" to escape(row.values.getValue(8)))
        }
        val (name, value) = lines.firstOrNull() ?: return
        val first = addTyped(row, name, value, grouped)
        lines.drop(1).forEach { (name, value) -> add(name, value).group = first.group }
    }

    private fun addEvent(row: DataRow, text: String) {
        val date = eventDate(text)
        if (row.values[2] != MimeTypes.EVENT_TYPE_BIRTHDAY) {
            addTyped(row, "X-ABDATE", escape(date))
        } else {
            val birthday = addTyped(row, "BDAY", escape(date))
            if (parseBirthday(date) == null) birthday.dataType = VCardDataType.TEXT
        }
    }

    private fun addMessenger(row: DataRow, handle: String) {
        val known = MESSENGERS.firstOrNull { it.number.toString() == row.values[5] }
        val property = addTyped(row, "IMPP", "${known?.scheme ?: NO_SCHEME}:${uriPart(handle)}")
        val service = known?.service ?: row.values[6]?.takeIf { row.values[5] == CUSTOM_MESSENGER && it.isNotBlank() } ?: return
        // Control characters are not allowed there.
        property.setParameter("X-SERVICE-TYPE", service.map { if (it.isISOControl()) ' ' else it }.joinToString(""))
    }

    private fun addPhoto(row: DataRow) {
        val photo = row.blob?.takeIf { it.isNotEmpty() } ?: return
        val property = add("PHOTO", Base64.getEncoder().encodeToString(photo))
        property.setParameter("ENCODING", "b")
        imageType(photo)?.let { property.setParameter("TYPE", it) }
        // Next to the format, PREF as a type could be taken for a part of it.
        if (row.isPrimary || row.isSuperPrimary) property.setParameter("PREF", "1")
    }

    /** Adds a property with the type, the label and the primary mark of [row]. */
    private fun addTyped(row: DataRow, name: String, value: String, grouped: Boolean = false): RawProperty {
        val number = row.values[2]?.toIntOrNull()
        val type = ROW_TYPES[row.mimeType]?.firstOrNull { it.number == number }
        val label = when {
            number == CUSTOM_TYPE -> row.values[3]?.takeIf { it.isNotBlank() }
            type != null && type.words.isEmpty() -> "_$!<${type.label}>!\$_"
            else -> null
        }
        val property = add(name, value)
        type?.words?.forEach { property.addParameter("TYPE", it) }
        if (row.isPrimary || row.isSuperPrimary) property.addParameter("TYPE", "PREF")
        if (row.isSuperPrimary) property.setParameter("PREF", "1")
        if (label != null || grouped) property.group = "item${++groups}"
        if (label != null) add("X-ABLabel", escape(label)).group = property.group
        return property
    }

    private fun add(name: String, value: String): RawProperty = RawProperty(name, value).also(vcard::addProperty)
}

private val SIP_SCHEME = Regex("^sips?:", RegexOption.IGNORE_CASE)
private val CALL_SCHEME = Regex("^(sip|tel):", RegexOption.IGNORE_CASE)

private fun DataRow.has(column: Int) = !values[column].isNullOrBlank()

private fun escape(text: String): String = VObjectPropertyValues.escape(text)

private fun structured(parts: List<String?>): String = parts.joinToString(";") { escape(it.orEmpty()) }

/** [text] with everything that does not belong in the address of a messenger as %XX. */
private fun uriPart(text: String): String = buildString {
    for (byte in text.toByteArray()) {
        val char = byte.toInt().toChar()
        if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "-._~@+:") append(char) else append("%%%02X".format(Locale.ROOT, byte))
    }
}

/** The brands of HEIF pictures, which stand behind "ftyp". */
private val HEIF = setOf("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "msf1")

/** The format of [image] by its first bytes; null if it is no picture that clearcontacts knows. */
internal fun imageType(image: ByteArray): String? {
    val start = String(image, 0, minOf(12, image.size), Charsets.ISO_8859_1)
    return when {
        start.startsWith("\u00FF\u00D8\u00FF") -> "JPEG"
        start.startsWith("\u0089PNG") -> "PNG"
        start.startsWith("GIF8") -> "GIF"
        start.startsWith("RIFF") && start.endsWith("WEBP") -> "WEBP"
        start.startsWith("ftyp", 4) && start.drop(8) in HEIF -> "HEIF"
        else -> null
    }
}