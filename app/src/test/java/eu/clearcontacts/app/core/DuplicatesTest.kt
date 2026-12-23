package eu.clearcontacts.app.core

import kotlin.system.measureTimeMillis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicatesTest {
    private var nextId = 1L

    private fun row(mimeType: String, value: String?) = DataRow(nextId++, mimeType, if (value == null) emptyMap() else mapOf(1 to value))
    private fun phone(number: String) = row(MimeTypes.PHONE, number)
    private fun email(address: String) = row(MimeTypes.EMAIL, address)
    private fun raw(name: String?, vararg rows: DataRow) =
        RawContact(nextId++, AccountRef(null, null), null, 1, false, listOf(row(MimeTypes.NAME, name)) + rows)

    private fun contact(vararg raws: RawContact) = Contact(nextId++, "key", raws.first().rows.first().values[1], null, null, raws.toList())
    private fun contact(name: String?, vararg rows: DataRow) = contact(raw(name, *rows))
    private fun find(vararg contacts: Contact, dismissed: Set<String> = emptySet()) = findDuplicates(contacts.toList(), dismissed, "49")

    private fun assertPair(a: Contact, b: Contact, vararg reasons: MatchReason) = assertEquals(listOf(DuplicatePair(a, b, reasons.toSet())), find(a, b))
    private fun assertNone(vararg contacts: Contact) = assertEquals(emptyList<DuplicatePair>(), find(*contacts))

    @Test
    fun `the same number in another notation`() {
        assertPair(contact("Anna", phone("0151 1234567")), contact("Mama", phone("+49 (0)151 / 12345-67")), MatchReason.PHONE)
        assertNone(contact("Anna", phone("0151 1234567")), contact("Ben", phone("0151 1234568")))
    }

    @Test
    fun `numbers of one office with different extensions are not the same`() {
        assertNone(contact("Anna", phone("0421 123456,1")), contact("Ben", phone("0421 123456,2")))
        assertNone(contact("Anna", phone("0421 123456,1")), contact("Ben", phone("0421 1234561")))
        assertPair(contact("Anna", phone("0421 123456,1")), contact("Ben", phone("+49421123456,1")), MatchReason.PHONE)
    }

    @Test
    fun `an email regardless of case`() {
        assertPair(contact("Anna", email("Anna@Example.org ")), contact("Mama", email("anna@example.org")), MatchReason.EMAIL)
        assertNone(contact("Anna", email("anna@example.org")), contact("Ben", email("ben@example.org")))
    }

    @Test
    fun `a name without accents, case and further spaces`() {
        assertPair(contact("René  Groß"), contact("rene gross "), MatchReason.NAME)
        assertNone(contact("René"), contact("Renée"))
    }

    @Test
    fun `a name that consists only of its parts`() {
        val parts = Contact(900, "key", null, null, null, listOf(RawContact(901, AccountRef(null, null), null, 1, false, listOf(DataRow(902, MimeTypes.NAME, mapOf(2 to "Anna", 3 to "Muster"))))))
        assertPair(contact("Anna Muster"), parts, MatchReason.NAME)
    }

    @Test
    fun `a pair comes once with all its reasons`() {
        assertPair(
            contact("Anna", phone("0151 1234567"), phone("0421 1234567"), email("a@example.org")),
            contact("anna", phone("+49 421 1234567"), phone("+49 151 1234567"), email("A@example.org")),
            MatchReason.PHONE, MatchReason.EMAIL, MatchReason.NAME,
        )
    }

    @Test
    fun `linked contacts are not suggested`() {
        val linked = contact(raw("Anna", phone("0151 1234567")), raw("Anna", phone("0151 1234567")))
        assertNone(linked)
        // But somebody else can be like any of the parts.
        assertPair(contact(raw("Anna"), raw("Annika")), contact("Annika"), MatchReason.NAME)
    }

    @Test
    fun `dismissed pair stays away`() {
        val (a, b, c) = List(3) { contact("Anna") }

        val left = find(a, b, c, dismissed = dismissalKeys(b, a))

        assertEquals(listOf(setOf(a.id, c.id), setOf(b.id, c.id)), left.map { setOf(it.a.id, it.b.id) })
        assertEquals("in either order", emptyList<DuplicatePair>(), find(b, a, dismissed = dismissalKeys(a, b)))
    }

    @Test
    fun `a dismissed pair stays one after a move`() {
        val keys = setOf("3-7", "7-20", "4-5", "17-70")
        assertEquals(setOf("3-12", "12-20", "4-5", "17-70"), dismissalKeysWith(keys, old = 7, new = 12))
        assertEquals("nothing with itself", setOf("4-5"), dismissalKeysWith(setOf("4-5", "7-12"), old = 7, new = 12))
    }

    @Test
    fun `a dismissed pair stays away also if one of them is linked with a third`() {
        val (a, b, c) = List(3) { raw("Anna") }
        val dismissed = dismissalKeys(contact(a), contact(b))

        assertEquals(emptyList<DuplicatePair>(), find(contact(a, c), contact(b), dismissed = dismissed))
        assertEquals(1, find(contact(b), contact(c), dismissed = dismissed).size)
    }

    @Test
    fun `empty names never match`() {
        assertNone(contact(null), contact(null))
        assertNone(contact(""), contact("  "))
        assertNone(contact("."), contact("."))
        assertNone(contact("Anna", phone(""), email(" ")), contact("Ben", phone(" "), email("")))
    }

    @Test
    fun `a contact without a name is not taken for one that is called like its number`() {
        val nameless = List(2) { contact(raw(null, row(MimeTypes.ORGANIZATION, "Firma"))).copy(displayName = "Firma") }
        assertNone(*nameless.toTypedArray())
    }

    @Test
    fun `numbers with fewer than six digits never match`() {
        assertNone(contact("Anna", phone("110-11")), contact("Ben", phone("11011")))
        assertPair(contact("Anna", phone("110-111")), contact("Ben", phone("110111")), MatchReason.PHONE)
    }

    @Test
    fun `a value that more than twenty contacts share makes no suggestions and is named`() {
        val office = List(21) { contact("Person $it", phone("0421 100100")) }

        assertEquals(emptyList<DuplicatePair>(), find(*office.toTypedArray()))
        assertEquals(listOf("0421 100100"), commonValues(office, "49"))

        val twenty = office.drop(1)
        assertEquals(190, find(*twenty.toTypedArray()).size)
        assertEquals(emptyList<String>(), commonValues(twenty, "49"))
    }

    @Test
    fun `a pair with another reason also gets that of a value too many share`() {
        val office = List(21) { contact("Person ${it / 2 * 2}", phone("0421 100100")) }

        val pairs = find(*office.toTypedArray())

        assertEquals(10, pairs.size)
        assertTrue(pairs.all { it.reasons == setOf(MatchReason.NAME, MatchReason.PHONE) })
    }

    @Test
    fun `2000 contacts in under one second`() {
        val contacts = List(2_000) { contact("Person ${it % 1_500}", phone("0421 ${100_000 + it % 1_800}"), email("p$it@example.org")) }
        findDuplicates(contacts.take(50), emptySet(), "49")

        var pairs = emptyList<DuplicatePair>()
        val time = measureTimeMillis { pairs = findDuplicates(contacts, emptySet(), "49") }

        assertEquals(700, pairs.size)
        assertTrue("$time ms", time < 1_000)
    }

    // --- Files to import ---

    private fun file(vararg cards: List<DataRow>) = cards.map { matchKeys(it, "49").keys }

    @Test
    fun `cards of a file are compared with the phone by the same rules`() {
        val phone = listOf(contact("Anna", phone("0151 1234567")), contact("Ben"))
        val cards = file(
            listOf(row(MimeTypes.NAME, "Mama"), phone("+49 151 1234567")),
            listOf(row(MimeTypes.NAME, "BEN"), phone("110")),
            listOf(row(MimeTypes.NAME, "Carl"), phone("110")),
            listOf(row(MimeTypes.NAME, "Carl")),
        )

        assertEquals("two alike in the file are none on the phone", 2, duplicatesOnPhone(cards, phone, "49"))
        assertEquals(0, duplicatesOnPhone(cards, emptyList(), "49"))
    }

    @Test
    fun `a value that many cards share does not make them duplicates`() {
        val cards = file(*Array(20) { listOf(phone("0421 100100")) })
        assertEquals(0, duplicatesOnPhone(cards, listOf(contact("Zentrale", phone("0421 100100"))), "49"))
        assertEquals(19, duplicatesOnPhone(cards.drop(1), listOf(contact("Zentrale", phone("0421 100100"))), "49"))
    }
}
