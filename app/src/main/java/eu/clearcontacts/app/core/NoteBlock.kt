package eu.clearcontacts.app.core

/** A Custom field; label and value are one line each, and the label has no colon. */
data class CustomField(val label: String, val value: String)

/** A contact's note, split into its free [text] and its Custom [fields]. */
data class ParsedNote(val text: String, val fields: List<CustomField>)

/**
 * Custom fields in the contact note (ADR 0001): "label: value" lines from a line that reads
 * [MARKER] to the end. The format is the same in all languages.
 */
object NoteBlock {
    const val MARKER = "[clearcontacts]"

    /** Also the separators that only some apps break a line at. */
    private val LINE_BREAKS = Regex("\r\n|[\n\r\u000B\u000C\u0085\u2028\u2029]")

    fun isMarker(line: String): Boolean = line.trim() == MARKER

    /**
     * A note without a marker line is returned as it is. In the block, lines that are no field
     * go behind the text before it, and further marker lines only continue the block.
     *
     * A field is split at the first colon. A line is no field if it has no colon, nothing before
     * it, or if that colon is directly followed by "//" or stands directly between two digits,
     * as in a web address or a time.
     */
    fun parse(note: String): ParsedNote {
        val lines = note.lines()
        val start = lines.indexOfFirst(::isMarker)
        if (start < 0) return ParsedNote(note, emptyList())

        val fields = mutableListOf<CustomField>()
        val rest = mutableListOf<String>()
        for (line in lines.subList(start + 1, lines.size)) {
            if (isMarker(line)) continue
            val colon = fieldColon(line)
            val label = if (colon < 0) "" else line.substring(0, colon).trim()
            if (label.isEmpty()) rest += line else fields += CustomField(label, line.substring(colon + 1).trim())
        }
        return ParsedNote(join(lines.subList(0, start), rest), fields)
    }

    /**
     * The note that holds [text] and [fields]. A field with a blank label is added to the text,
     * or dropped if its value is blank or reads like the marker; a marker already in [text] is
     * merged into the one block. A space follows the colon of each field with a value, so that
     * [parse] never takes it for text.
     *
     * This does not tell whether anything changed, and the result can differ from the note that
     * [parse] read: do not pass an unchanged note through it, keep the note as it is.
     */
    fun write(text: String, fields: List<CustomField>): String {
        val parsed = parse(text)
        val (labelled, unlabelled) = (parsed.fields + fields)
            .map { CustomField(oneLine(it.label.replace(':', ' ')), oneLine(it.value)) }
            .partition { it.label.isNotEmpty() }
        // A value that reads like the marker would vanish in the next parse anyway.
        val loose = unlabelled.map { it.value }.filter { it.isNotEmpty() && !isMarker(it) }
        val body = if (loose.isEmpty()) parsed.text else join(parsed.text.lines(), loose)
        if (labelled.isEmpty()) return body

        val block = labelled.joinToString("\n", prefix = "$MARKER\n") {
            if (it.value.isEmpty()) "${it.label}:" else "${it.label}: ${it.value}"
        }
        val above = join(body.lines(), emptyList())
        return if (above.isEmpty()) block else "$above\n\n$block"
    }

    /** Where [line] splits into label and value, or -1 if its first colon does not do that. */
    private fun fieldColon(line: String): Int {
        val colon = line.indexOf(':')
        if (colon < 0 || line.startsWith("//", colon + 1)) return -1
        val inTime = line.getOrNull(colon - 1)?.isDigit() == true && line.getOrNull(colon + 1)?.isDigit() == true
        return if (inTime) -1 else colon
    }

    private fun oneLine(text: String): String = text.replace(LINE_BREAKS, " ").trim()

    /** [first] and then [second], without the blank lines where they meet and at the end. */
    private fun join(first: List<String>, second: List<String>): String =
        (first.dropLastWhile { it.isBlank() } + second.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() })
            .joinToString("\n")
}
