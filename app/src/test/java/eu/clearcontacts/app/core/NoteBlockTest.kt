package eu.clearcontacts.app.core

import kotlin.system.measureNanoTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteBlockTest {
    private fun field(label: String, value: String) = CustomField(label, value)

    private fun parsed(text: String, vararg fields: CustomField) = ParsedNote(text, fields.toList())

    @Test
    fun `reads fields after the marker`() {
        assertEquals(
            parsed("Hallo", field("Kundennummer", "12345")),
            NoteBlock.parse("Hallo\n\n[clearcontacts]\nKundennummer: 12345"),
        )
    }

    @Test
    fun `splits at the first colon`() {
        assertEquals(parsed("", field("Web", "https://a.de")), NoteBlock.parse("[clearcontacts]\nWeb: https://a.de"))
    }

    @Test
    fun `line without a colon becomes note text and is not lost`() {
        assertEquals(
            parsed("Hallo\nruft gern an\n\n  zweiter Absatz", field("A", "1"), field("B", "2")),
            NoteBlock.parse("Hallo\n\n[clearcontacts]\nA: 1\nruft gern an\n\n  zweiter Absatz\nB: 2"),
        )
    }

    @Test
    fun `colon of a URL or a time does not make a field`() {
        for (line in listOf("https://a.de", "Meeting 10:30", "12:00: Treffen", "see https://a.de: good")) {
            assertEquals(parsed(line), NoteBlock.parse("[clearcontacts]\n$line"))
        }
    }

    @Test
    fun `only the first colon tells whether a line is text`() {
        assertEquals(
            parsed(
                "",
                field("Web", "https://a.de"),
                field("Web", "https://a.de"),
                field("B", "2"),
                field("Termin", "10:30"),
                field("Haus 1", "2"),
            ),
            NoteBlock.parse("[clearcontacts]\nWeb: https://a.de\nWeb:https://a.de\nB:2\nTermin: 10:30\nHaus 1: 2"),
        )
    }

    @Test
    fun `a written field is never read as text`() {
        val fields = listOf(field("Haus 1", "2"), field("Netz", "//server/a"), field("Raum 7", ""))

        val written = NoteBlock.write("", fields)

        assertEquals("[clearcontacts]\nHaus 1: 2\nNetz: //server/a\nRaum 7:", written)
        assertEquals(ParsedNote("", fields), NoteBlock.parse(written))
    }

    @Test
    fun `line with an empty label is note text`() {
        assertEquals(parsed(": x\n  : y"), NoteBlock.parse("[clearcontacts]\n: x\n  : y"))
    }

    @Test
    fun `blank lines inside the block are not text`() {
        assertEquals(
            parsed("Hallo", field("A", "1"), field("B", "")),
            NoteBlock.parse("Hallo\n[clearcontacts]\n\nA: 1\n   \n\nB:\n\n"),
        )
    }

    @Test
    fun `note without marker is all text`() {
        for (note in listOf("Tel: 123", "", "a\r\nb\n\n\n", "[CLEARCONTACTS]\nA: 1", "see [clearcontacts] here\nA: 1", "[clearcontacts]: x")) {
            assertEquals(parsed(note), NoteBlock.parse(note))
        }
    }

    @Test
    fun `accepts CRLF and spaces around the marker`() {
        assertEquals(
            parsed("Hallo\nWelt", field("A", "1"), field("B", "2")),
            NoteBlock.parse("Hallo\r\nWelt\r\n\r\n  [clearcontacts] \t\r\nA : 1 \r\nB:2\r\n"),
        )
    }

    @Test
    fun `trailing blank lines of the text are dropped before a block`() {
        assertEquals(parsed("\n  Hallo", field("A", "1")), NoteBlock.parse("\n  Hallo\n\n \n\n[clearcontacts]\nA: 1"))
    }

    @Test
    fun `no fields means no block`() {
        for (text in listOf("", "Hallo", "Hallo\n\n", "Tel: 123\r\n")) assertEquals(text, NoteBlock.write(text, emptyList()))
        assertEquals("Hallo", NoteBlock.write("Hallo", listOf(field(" ", "\n"))))
    }

    @Test
    fun `writes the block behind the text`() {
        assertEquals(
            "Hallo\n\n[clearcontacts]\nKundennummer: 12345\nKennengelernt: Messe Bremen",
            NoteBlock.write("Hallo\n\n", listOf(field("Kundennummer", "12345"), field("Kennengelernt", "Messe Bremen"))),
        )
        assertEquals("[clearcontacts]\nA: 1", NoteBlock.write("", listOf(field("A", "1"))))
    }

    @Test
    fun `write then parse returns the same`() {
        val fields = listOf(field("Kundennummer", "12345"), field("Leer", ""), field("Web", "https://a.de"), field("Ä 😀", ": x"))
        for (text in listOf("", "Hallo", "Zeile 1\n\nTel: 123\n  eingerückt", "a\u2028b")) {
            assertEquals(ParsedNote(text, fields), NoteBlock.parse(NoteBlock.write(text, fields)))
        }
    }

    @Test
    fun `line breaks in a value and colons in a label are replaced`() {
        assertEquals(
            "[clearcontacts]\nA B C: 1 2 3 4 5 6",
            NoteBlock.write("", listOf(field("A:B\nC:", "1\r\n2\r3\u20284\u20295\u00856\n"))),
        )
    }

    @Test
    fun `value of a field with a blank label becomes text`() {
        assertEquals(
            "Hallo\nlose\n\n[clearcontacts]\nA: 1",
            NoteBlock.write("Hallo", listOf(field("", "lose"), field("A", "1"), field(" ", " "))),
        )
        assertEquals("lose", NoteBlock.write("", listOf(field(":", "lose"))))
    }

    @Test
    fun `value with a blank label that reads like the marker is left out`() {
        assertEquals("Hallo\n", NoteBlock.write("Hallo\n", listOf(field("", " [clearcontacts] "))))
        assertEquals("[clearcontacts]\nA: 1", NoteBlock.write("", listOf(field("", NoteBlock.MARKER), field("A", "1"))))
    }

    @Test
    fun `a damaged note stays the same once written`() {
        val damaged = "Hallo\r\n\r\n[clearcontacts]\r\nA:1\r\nlose Zeile\r\n[clearcontacts]\r\nhttps://a.de\r\nB : 2\r\n"

        val first = NoteBlock.parse(damaged)
        val written = NoteBlock.write(first.text, first.fields)
        val second = NoteBlock.parse(written)

        assertEquals(parsed("Hallo\nlose Zeile\nhttps://a.de", field("A", "1"), field("B", "2")), first)
        assertEquals(first, second)
        assertEquals(written, NoteBlock.write(second.text, second.fields))
    }

    @Test
    fun `second marker merges into one block`() {
        val note = "Hallo\n[clearcontacts]\nA: 1\n\n[clearcontacts]\nrest\nB: 2"

        assertEquals(parsed("Hallo\nrest", field("A", "1"), field("B", "2")), NoteBlock.parse(note))
    }

    @Test
    fun `text with a marker line is written as one block`() {
        val written = NoteBlock.write("Hallo\n[clearcontacts]\nA: 1\nrest", listOf(field("B", "2")))

        assertEquals("Hallo\nrest\n\n[clearcontacts]\nA: 1\nB: 2", written)
    }

    @Test
    fun `reads a very long note quickly`() {
        val text = "Met at the fair.\n".repeat(12_000)
        val note = text + "[clearcontacts]\n" + "Key: value\nplain line\n".repeat(10_000)
        assertTrue(note.length > 400_000)
        repeat(3) { NoteBlock.parse(note) }

        val best = (1..5).minOf { measureNanoTime { assertEquals(10_000, NoteBlock.parse(note).fields.size) } }

        assertTrue("took ${best / 1_000} µs", best < 500_000_000)
    }
}
