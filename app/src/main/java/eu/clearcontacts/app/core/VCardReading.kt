package eu.clearcontacts.app.core

import com.github.mangstadt.vinnie.codec.QuotedPrintableCodec
import com.github.mangstadt.vinnie.io.VObjectPropertyValues
import ezvcard.VCardVersion
import ezvcard.io.scribe.RawPropertyScribe
import ezvcard.io.scribe.ScribeIndex
import ezvcard.io.scribe.VCardPropertyScribe
import ezvcard.io.text.VCardReader
import ezvcard.property.RawProperty
import ezvcard.property.VCardProperty
import ezvcard.util.DataUri
import ezvcard.util.TelUri
import ezvcard.util.org.apache.commons.codec.binary.Base64
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.Locale
import kotlinx.serialization.json.Json

/**
 * Cuts the file into cards itself and hands them to ez-vcard one by one: so a broken card cannot
 * affect the others, only one is in memory as text, and each line can have its own encoding.
 */
internal fun readCards(input: InputStream): ParseResult {
    val cards = mutableListOf<Card>()
    var broken = 0
    val nextLine = linesOf(input)
    var current: MutableList<ByteArray>? = null
    // Cards inside the current one, which version 2.1 allows for the property AGENT.
    var inner = 0
    while (true) {
        val line = nextLine() ?: break
        val lines = current
        when {
            line.isShort(BEGIN) -> when {
                lines == null -> current = mutableListOf()
                lines.lastOrNull { it.isNotEmpty() }?.isShort(AGENT) == true -> {
                    inner++
                    lines += line
                }
                else -> {
                    broken++
                    current = mutableListOf()
                    inner = 0
                }
            }
            lines == null -> Unit
            !line.isShort(END) -> lines += line
            inner > 0 -> {
                inner--
                lines += line
            }
            else -> {
                current = null
                val card = try {
                    readCard(lines)
                } catch (_: Exception) {
                    null
                }
                if (card == null) broken++ else cards += card
            }
        }
    }
    if (current != null) broken++
    return ParseResult(cards, broken)
}

/** Joined files can have a byte order mark before any card. */
private val BEGIN = Regex("""(?:\u00EF\u00BB\u00BF)?\s*BEGIN\s*:\s*VCARD\s*""", RegexOption.IGNORE_CASE)
private val END = Regex("""END\s*:\s*VCARD\s*""", RegexOption.IGNORE_CASE)
private val AGENT = Regex("""(?:[\w-]+\.)?AGENT[^:]*:\s*""", RegexOption.IGNORE_CASE)

/** Whether [pattern] matches this line; only for patterns that match no long ones. */
private fun ByteArray.isShort(pattern: Regex) = size <= 80 && pattern.matches(String(this, Charsets.ISO_8859_1))

// --- Lines and encodings ---

private const val LF = '\n'.code.toByte()
private const val CR = '\r'.code.toByte()

/** The lines of [input] without their ends, null after the last one; UTF-16 becomes UTF-8. */
private fun linesOf(input: InputStream): () -> ByteArray? {
    val buffered = BufferedInputStream(input)
    buffered.mark(2)
    val start = List(2) { buffered.read() }
    buffered.reset()
    if (start == listOf(0xFE, 0xFF) || start == listOf(0xFF, 0xFE)) {
        val reader = buffered.bufferedReader(Charsets.UTF_16)
        return { reader.readLine()?.toByteArray() }
    }
    return Lines(buffered)::next
}

private class Lines(private val input: InputStream) {
    private val buffer = ByteArray(1 shl 16)
    private var position = 0
    private var end = 0
    private var afterCr = false

    fun next(): ByteArray? {
        var line: ByteArrayOutputStream? = null
        while (true) {
            if (position == end) {
                position = 0
                end = input.read(buffer).coerceAtLeast(0)
                if (end == 0) return line?.toByteArray()
            }
            if (afterCr) {
                afterCr = false
                if (buffer[position] == LF) {
                    position++
                    continue
                }
            }
            var stop = position
            while (stop < end && buffer[stop] != LF && buffer[stop] != CR) stop++
            val from = position
            if (stop == end) {
                line = (line ?: ByteArrayOutputStream()).apply { write(buffer, from, stop - from) }
                position = end
                continue
            }
            afterCr = buffer[stop] == CR
            position = stop + 1
            return line?.apply { write(buffer, from, stop - from) }?.toByteArray() ?: buffer.copyOfRange(from, stop)
        }
    }
}

private val QUOTED_PRINTABLE = Regex("""[;=]\s*QUOTED-PRINTABLE\s*(?=;|$)""", RegexOption.IGNORE_CASE)
private val CHARSET = Regex(""";\s*CHARSET\s*=\s*"?([^;"]+)"?""", RegexOption.IGNORE_CASE)
private val NO_ESCAPE = Regex("=(?![0-9A-Fa-f]{2})")
private val WINDOWS_1252: Charset = Charset.forName("windows-1252")

/** A card's [lines] as text for ez-vcard: each property in one line, and decoded. */
private fun cardText(lines: List<ByteArray>): String = buildString {
    append("BEGIN:VCARD\r\n")
    var index = 0
    while (index < lines.size) {
        val first = lines[index++]
        if (first.isEmpty()) continue
        val header = String(first, 0, first.indexOf(':'.code.toByte()).let { if (it < 0) first.size else it }, Charsets.ISO_8859_1)
        val quoted = QUOTED_PRINTABLE.containsMatchIn(header)
        val whole = ByteArrayOutputStream(first.size)
        var piece = first
        while (true) {
            if (quoted && piece.lastOrNull() == '='.code.toByte()) {
                whole.write(piece, 0, piece.size - 1)
                piece = lines.getOrNull(index)?.takeIf { it.isNotEmpty() } ?: break
                index++
            } else {
                whole.write(piece, 0, piece.size)
                // Some files have an empty line after each one.
                val next = (index until lines.size).firstOrNull { lines[it].isNotEmpty() } ?: break
                if (lines[next][0] != ' '.code.toByte() && lines[next][0] != '\t'.code.toByte()) break
                piece = lines[next].copyOfRange(1, lines[next].size)
                index = next + 1
            }
        }
        val declared = CHARSET.find(header)?.let { charset(it.groupValues[1].trim()) }
        append(if (quoted) quotedLine(header, whole.toByteArray(), declared) else decode(whole.toByteArray(), declared))
        append("\r\n")
    }
    append("END:VCARD\r\n")
}

/** Null for an unknown one, and for one that cannot be right as the line itself is readable. */
private fun charset(name: String): Charset? = try {
    Charset.forName(name).takeIf { "A".toByteArray(it).size == 1 }
} catch (_: IllegalArgumentException) {
    null
}

private fun decode(bytes: ByteArray, declared: Charset?): String {
    if (declared != null && declared != Charsets.UTF_8) return String(bytes, declared)
    return if (isUtf8(bytes)) String(bytes, Charsets.UTF_8) else String(bytes, WINDOWS_1252)
}

private fun isUtf8(bytes: ByteArray): Boolean = try {
    Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes))
    true
} catch (_: CharacterCodingException) {
    false
}

/** A quoted-printable line in a form that ez-vcard decodes completely, whatever it holds. */
private fun quotedLine(header: String, line: ByteArray, declared: Charset?): String {
    val value = buildString {
        for (index in header.length + 1 until line.size) {
            if (line[index] < 0) append("=%02X".format(Locale.ROOT, line[index])) else append(line[index].toInt().toChar())
        }
    }.replace(NO_ESCAPE, "=3D")
    val decoded = QuotedPrintableCodec("ISO-8859-1").decode(value).toByteArray(Charsets.ISO_8859_1)
    val charset = declared?.takeIf { it != Charsets.UTF_8 } ?: if (isUtf8(decoded)) Charsets.UTF_8 else WINDOWS_1252
    return "${header.replace(CHARSET, "")};CHARSET=${charset.name()}:$value"
}

// --- Properties ---

/** Has ez-vcard hand over every property as it is; its own classes drop some of what a line holds. */
private object RawScribes : ScribeIndex() {
    override fun getPropertyScribe(propertyName: String): VCardPropertyScribe<out VCardProperty> = RawPropertyScribe(propertyName)
}

/** Null if there is nothing in the card that clearcontacts can use. */
private fun readCard(lines: List<ByteArray>): Card? {
    val vcard = VCardReader(cardText(lines)).apply { scribeIndex = RawScribes }.readNext() ?: return null
    return CardRows(vcard.version, vcard.properties.filterIsInstance<RawProperty>()).card()
}

private class Property(raw: RawProperty, labels: Map<String?, String>) {
    private val parameters = raw.parameters
    val name: String = raw.propertyName.trim().uppercase(Locale.ROOT)
    val group: String? = raw.group?.lowercase(Locale.ROOT)
    val label: String? = if (group == null) null else labels[group]
    val value: String = raw.value.orEmpty()
    val text: String get() = plainText(value)
    val isLink = raw.dataType?.name?.lowercase(Locale.ROOT).let { it == "uri" || it == "url" }
    val types: List<String> = parameters.get("TYPE").flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }
    val isPreferred = types.any { it.equals("PREF", ignoreCase = true) }

    /** From version 4.0 on, 1 is the most preferred and 100 the least. */
    val rank: Int? = parameter("PREF")?.trim()?.toIntOrNull()

    fun parameter(name: String): String? = parameters.first(name)
}

/** [value] without its escapes; line breaks are always plain ones. */
private fun plainText(value: String) = VObjectPropertyValues.unescape(value).replace("\r\n", "\n").replace('\r', '\n')

/** The parts of [value] between semicolons. Commas stay, as many apps do not escape them. */
private fun parts(value: String): List<String> = VObjectPropertyValues.parseSemiStructured(value).map { it.replace("\r\n", "\n").replace('\r', '\n') }

private val APPLE_LABEL = Regex("_\\$!<(.*)>!\\\$_")

/** Words that say nothing about the type of a row. */
private val NO_TYPES = setOf(
    "PREF", "INTERNET", "X400", "VOICE", "TEXT", "VIDEO", "BBS", "MODEM", "PCS", "DOM", "INTL", "POSTAL", "PARCEL",
)

/** Whether a row of this kind is worth keeping for its [column] alone. */
private fun String.isContent(column: Int) =
    column == 1 || (this == MimeTypes.ADDRESS || this == MimeTypes.ORGANIZATION) && column !in 2..3

private val ANNIVERSARIES = setOf("ANNIVERSARY", "X-ANNIVERSARY", "X-EVOLUTION-ANNIVERSARY")
private val RELATIONS = mapOf(
    "X-SPOUSE" to "14", "X-EVOLUTION-SPOUSE" to "14", "X-MANAGER" to "7", "X-EVOLUTION-MANAGER" to "7", "X-ASSISTANT" to "1", "X-EVOLUTION-ASSISTANT" to "1",
)

/** The kinds of rows that Android's own contacts app writes as X-ANDROID-CUSTOM and that clearcontacts knows. */
private val ANDROID_CUSTOM = setOf(MimeTypes.NICKNAME, MimeTypes.EVENT, MimeTypes.RELATION)

/** The rows of one card, built from its properties. */
private class CardRows(private val version: VCardVersion, raws: List<RawProperty>) {
    private class Entry(val property: Property, val mimeType: String, val values: MutableMap<Int, String>, val blob: ByteArray? = null)

    private val properties: List<Property>
    private val entries = mutableListOf<Entry>()

    init {
        val labels = raws.filter { it.propertyName.equals("X-ABLabel", ignoreCase = true) && it.group != null }
            .associate { it.group?.lowercase(Locale.ROOT) to plainText(it.value.orEmpty()) }
            .filterValues { it.isNotBlank() }
        properties = raws.map { Property(it, labels) }
    }

    fun card(): Card? {
        properties.forEach(::read)
        properties.forEach(::readCompanyDetail)
        properties.filter { it.name == "LABEL" }.forEach(::readAddressLabel)
        val rows = rows()
        val meta = meta()
        // A Raw contact with nothing but rows that are not written still has its place in a Safety copy.
        return if (rows.isEmpty() && meta == null) null else Card(rows, meta)
    }

    private fun rows(): List<DataRow> {
        val filled = entries.filter { it.blob != null || it.values.any { (column, value) -> value.isNotBlank() && it.mimeType.isContent(column) } }
        val others = filled.map { entry ->
            val same = filled.filter { it.mimeType == entry.mimeType }.map { it.property }
            val best = if (same.any { it.isPreferred }) null else same.filter { it.rank != null }.minByOrNull { it.rank!! }
            DataRow(
                id = 0,
                mimeType = entry.mimeType,
                values = entry.values.toMap(),
                isPrimary = entry.property.isPreferred || entry.property === best,
                blob = entry.blob,
                isSuperPrimary = entry.property.isPreferred && entry.property.rank == 1,
            )
        }
        return listOfNotNull(nameRow(others)) + others
    }

    private fun nameRow(others: List<DataRow>): DataRow? {
        fun text(name: String) = properties.firstOrNull { it.name == name && it.value.isNotBlank() }?.text
        val name = properties.filter { it.name == "N" }.map(::nameParts).let { names -> names.firstOrNull { it.isNotEmpty() } ?: names.firstOrNull() }
        val fullName = text("FN")?.takeUnless { name != null && name.isEmpty() && isStandIn(it, others) }
        val values = name.orEmpty() + mapOf(
            1 to fullName, 7 to text("X-PHONETIC-FIRST-NAME"), 8 to text("X-PHONETIC-MIDDLE-NAME"), 9 to text("X-PHONETIC-LAST-NAME"),
        ).filterValues { !it.isNullOrBlank() }.mapValues { it.value!! }
        return if (values.isEmpty()) null else DataRow(0, MimeTypes.NAME, values)
    }

    private fun nameParts(property: Property): Map<Int, String> {
        val found = if (version == VCardVersion.V2_1) {
            parts(property.value)
        } else {
            // Several names in one part are separated by commas.
            VObjectPropertyValues.parseStructured(property.value).map { names -> names.singleOrNull() ?: names.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ") }
        }
        return listOf(3, 2, 5, 4, 6).zip(found).filter { it.second.isNotBlank() }.toMap()
    }

    private fun read(property: Property) {
        val text = property.text
        when (property.name) {
            "TEL" -> readPhone(property, text)
            "EMAIL" -> add(property, MimeTypes.EMAIL, text)
            "URL" -> add(property, MimeTypes.WEBSITE, text)
            "NOTE" -> entries += Entry(property, MimeTypes.NOTE, mutableMapOf(1 to text))
            "NICKNAME" -> VObjectPropertyValues.parseList(property.value).forEach { add(property, MimeTypes.NICKNAME, it) }
            "ADR" -> {
                val parts = listOf(5, 6, 4, 7, 8, 9, 10).zip(parts(property.value)).toMap()
                entries += Entry(property, MimeTypes.ADDRESS, filled(parts + type(property, MimeTypes.ADDRESS) + (1 to property.parameter("LABEL")?.let(::plainText).orEmpty())))
            }
            "ORG" -> {
                val names = parts(property.value)
                val department = names.drop(1).filter { it.isNotBlank() }.joinToString(", ")
                entries += Entry(property, MimeTypes.ORGANIZATION, filled(type(property, MimeTypes.ORGANIZATION) + (1 to names.firstOrNull().orEmpty()) + (5 to department)))
            }
            "BDAY" -> entries += Entry(property, MimeTypes.EVENT, mutableMapOf(1 to date(property), 2 to MimeTypes.EVENT_TYPE_BIRTHDAY))
            "X-ABDATE" -> add(property, MimeTypes.EVENT, date(property))
            in ANNIVERSARIES -> entries += Entry(property, MimeTypes.EVENT, mutableMapOf(1 to date(property), 2 to "1"))
            "X-ABRELATEDNAMES" -> add(property, MimeTypes.RELATION, text)
            // Can also point to another card, which says nothing outside its file.
            "RELATED" -> if (!text.startsWith("urn:", ignoreCase = true)) add(property, MimeTypes.RELATION, text)
            in RELATIONS -> entries += Entry(property, MimeTypes.RELATION, mutableMapOf(1 to text, 2 to RELATIONS.getValue(property.name)))
            "IMPP" -> readMessenger(property, text)
            "X-SIP" -> add(property, MimeTypes.SIP, text.removeScheme("sip"))
            "PHOTO" -> photo(property)?.let { entries += Entry(property, MimeTypes.PHOTO, mutableMapOf(), it) }
            "X-ANDROID-CUSTOM" -> readAndroidCustom(property)
            else -> readMessengerLine(property, text)
        }
    }

    private fun add(property: Property, mimeType: String, text: String, more: Map<Int, String> = emptyMap()) {
        entries += Entry(property, mimeType, (mapOf(1 to text) + type(property, mimeType) + more).toMutableMap())
    }

    private fun filled(values: Map<Int, String>) = values.filterValues { it.isNotBlank() }.toMutableMap()

    /** The columns 2 and 3 for a row of the kind [mimeType]. */
    private fun type(property: Property, mimeType: String): Map<Int, String> {
        fun known(words: Set<String>) = ROW_TYPES.getValue(mimeType).firstOrNull { it.isNamedBy(words) }?.let { mapOf(2 to it.number.toString()) }
        fun custom(label: String) = mapOf(2 to CUSTOM_TYPE.toString(), 3 to label)
        if (property.label != null) {
            val apple = APPLE_LABEL.matchEntire(property.label)?.groupValues?.get(1) ?: return custom(property.label)
            return known(setOf(plainWord(apple))) ?: custom(apple)
        }
        return known(property.types.mapTo(mutableSetOf(), ::plainWord))
            ?: property.types.firstOrNull { plainWord(it) !in NO_TYPES }?.let { custom(it.replace(Regex("^X-", RegexOption.IGNORE_CASE), "")) }
            ?: emptyMap()
    }

    private fun date(property: Property) = eventDate(property.text, property.parameter("X-APPLE-OMIT-YEAR"))

    private fun readPhone(property: Property, text: String) {
        if (text.hasScheme("sip")) return add(property, MimeTypes.SIP, text.removeScheme("sip"))
        val number = if (!text.hasScheme("tel")) {
            text
        } else {
            try {
                // A comma makes the phone wait before it dials the extension.
                TelUri.parse(text).let { uri -> uri.number + uri.extension?.let { ",$it" }.orEmpty() }
            } catch (_: IllegalArgumentException) {
                text.removeScheme("tel").substringBefore(';')
            }
        }
        add(property, MimeTypes.PHONE, number)
    }

    private fun readMessenger(property: Property, text: String) {
        val scheme = SCHEME.find(text)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
        val service = property.parameter("X-SERVICE-TYPE")?.takeIf { it.isNotBlank() }
        if (scheme == "sip" || scheme == "sips") return add(property, MimeTypes.SIP, uriText(text.substringAfter(':')))
        val known = when {
            service != null -> plainWord(service).let { word -> MESSENGERS.firstOrNull { plainWord(it.service) == word } }
            scheme != NO_SCHEME -> MESSENGERS.firstOrNull { it.scheme == scheme }
            else -> null
        }
        val isWebAddress = text.substringAfter(':').startsWith("//")
        val hasScheme = scheme != null && !isWebAddress &&
            (service == null || scheme == NO_SCHEME || scheme == service.lowercase(Locale.ROOT) || MESSENGERS.any { it.scheme == scheme })
        val handle = if (hasScheme) uriText(text.substringAfter(':')) else text
        val name = service ?: scheme.takeIf { hasScheme && it != NO_SCHEME }
        add(
            property, MimeTypes.MESSENGER, handle,
            when {
                known != null -> mapOf(5 to known.number.toString())
                name != null -> mapOf(5 to CUSTOM_MESSENGER, 6 to name)
                else -> emptyMap()
            },
        )
    }

    /** A line of its own for one messenger, such as X-JABBER. Apple writes those in addition to IMPP. */
    private fun readMessengerLine(property: Property, text: String) {
        val messenger = MESSENGERS.firstOrNull { property.name in it.lines } ?: return
        val isKnown = properties.any { it.name == "IMPP" && uriText(it.text.substringAfter(':')) == text }
        if (!isKnown) add(property, MimeTypes.MESSENGER, text, mapOf(5 to messenger.number.toString()))
    }

    private fun readAndroidCustom(property: Property) {
        val columns = parts(property.value)
        val mimeType = columns.firstOrNull()?.trim()?.takeIf { it in ANDROID_CUSTOM } ?: return
        entries += Entry(property, mimeType, filled((1..14).zip(columns.drop(1)).toMap()))
    }

    private fun readCompanyDetail(property: Property) {
        val column = when (property.name) {
            "TITLE" -> 4
            "ROLE" -> 6
            "X-PHONETIC-ORG" -> 8
            else -> return
        }
        if (property.value.isBlank()) return
        val companies = entries.filter { it.mimeType == MimeTypes.ORGANIZATION }
        val company = companies.firstOrNull { property.group != null && it.property.group == property.group }
            // Two different groups say that they do not belong together.
            ?: companies.firstOrNull { column !in it.values && (property.group == null || it.property.group == null) }
            ?: Entry(property, MimeTypes.ORGANIZATION, type(property, MimeTypes.ORGANIZATION).toMutableMap()).also { entries += it }
        company.values.putIfAbsent(column, property.text)
    }

    /** The whole address as one text. It belongs to an address of the same group, or else of the same type if that is clear. */
    private fun readAddressLabel(property: Property) {
        val addresses = entries.filter { it.mimeType == MimeTypes.ADDRESS }
        val address = addresses.firstOrNull { property.group != null && it.property.group == property.group }
            ?: addresses.filter { 1 !in it.values && type(property, MimeTypes.ADDRESS) == type(it.property, MimeTypes.ADDRESS) }.singleOrNull()
        when {
            address != null -> address.values.putIfAbsent(1, property.text)
            addresses.isEmpty() -> add(property, MimeTypes.ADDRESS, property.text)
        }
    }

    private fun meta(): CardMeta? {
        val lines = properties.filter { it.name.startsWith(MetaLines.PREFIX) }.associate { it.name to it.text }
        if (lines.isEmpty()) return null
        val account = lines[MetaLines.ACCOUNT]?.let {
            try {
                Json.decodeFromString<List<String?>>(it).takeIf { parts -> parts.size == 3 }
            } catch (_: IllegalArgumentException) {
                null
            }
        }
        return CardMeta(
            account = account?.let { (name, type, dataSet) -> AccountRef(name, type, dataSet) },
            starred = lines[MetaLines.STARRED] == "1",
            linkGroup = lines[MetaLines.LINK],
            rawId = lines[MetaLines.RAW_ID]?.toLongOrNull(),
        )
    }
}

private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*):")

private fun String.hasScheme(scheme: String) = startsWith("$scheme:", ignoreCase = true)

private fun String.removeScheme(scheme: String) = if (hasScheme(scheme)) substring(scheme.length + 1) else this

/** The address in [part] of a URI, without %XX and the query behind it. */
private fun uriText(part: String): String {
    val address = part.substringBefore('?')
    return try {
        URLDecoder.decode(address.replace("+", "%2B"), "UTF-8")
    } catch (_: IllegalArgumentException) {
        address
    }
}

/** The picture in the file; null for a link to one. */
private fun photo(property: Property): ByteArray? {
    val data = when {
        property.value.trimStart().hasScheme("data") -> try {
            DataUri.parse(property.text.trim()).data
        } catch (_: IllegalArgumentException) {
            null
        }
        property.isLink || LINK.containsMatchIn(property.value) -> null
        else -> Base64.decodeBase64(property.value)
    }
    return data?.takeIf { it.isNotEmpty() }
}

private val LINK = Regex("""^\s*[A-Za-z][A-Za-z0-9+.-]*\\?:""")