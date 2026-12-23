package eu.clearcontacts.app.core

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BirthdaysTest {
    @Test
    fun `reads dates with and without a year`() {
        assertEquals(Birthday(5, 3, 1985), parseBirthday("1985-05-03"))
        assertEquals(Birthday(5, 3, 1985), parseBirthday("19850503"))
        assertEquals(Birthday(5, 3, 1985), parseBirthday("1985-05-03T00:00:00.000Z"))
        assertEquals(Birthday(5, 3, null), parseBirthday("--05-03"))
        assertEquals(Birthday(2, 29, null), parseBirthday("--02-29"))
    }

    @Test
    fun `anything else is no date`() {
        assertNull(parseBirthday("3. Mai"))
        assertNull(parseBirthday("1985-02-30"))
        assertNull(parseBirthday("1985-13-01"))
        assertNull(parseBirthday(""))
    }

    @Test
    fun `age grows on the birthday`() {
        val birthday = Birthday(5, 3, 1985)

        assertEquals(40, birthday.ageOn(LocalDate.of(2026, 5, 2)))
        assertEquals(41, birthday.ageOn(LocalDate.of(2026, 5, 3)))
    }

    @Test
    fun `29 February counts on 1 March in years without one`() {
        val leapling = Birthday(2, 29, 2000)

        assertEquals("a common year", listOf(26, 27), listOf("2027-02-28", "2027-03-01").map { leapling.ageOn(day(it)) })
        assertEquals("a leap year", listOf(27, 28, 28), listOf("2028-02-28", "2028-02-29", "2028-03-01").map { leapling.ageOn(day(it)) })
        assertEquals("2100 is none", listOf(99, 100), listOf("2100-02-28", "2100-03-01").map { leapling.ageOn(day(it)) })
        assertNull(leapling.copy(year = null).ageOn(day("2027-03-01")))
    }

    @Test
    fun `no age without a year or before the birth`() {
        assertNull(Birthday(5, 3, null).ageOn(LocalDate.of(2026, 5, 3)))
        assertNull(Birthday(5, 3, 2027).ageOn(LocalDate.of(2026, 5, 3)))
    }

    @Test
    fun `is stored as it is read`() {
        listOf("1985-05-03", "--02-29", "0987-12-31").forEach { assertEquals(it, parseBirthday(it)!!.stored()) }
    }

    @Test
    fun `1604 stands for no year`() {
        assertEquals(Birthday(5, 3, null), parseBirthday("1604-05-03"))
        assertEquals(Birthday(2, 29, null), parseBirthday("16040229"))
        assertEquals(Birthday(5, 3, 1605), parseBirthday("1605-05-03"))
    }

    @Test
    fun `0000 stands for no year as well`() {
        assertEquals(Birthday(5, 3, null), parseBirthday("0000-05-03"))
        assertEquals(Birthday(2, 29, null), parseBirthday("00000229"))
        assertEquals(listOf(Triple("Anna", "2026-05-03", null)), next("2026-01-01", contact("Anna", "0000-05-03")))
    }

    // --- The next ones ---

    private var nextId = 1L

    private fun contact(name: String, vararg birthdays: String, account: AccountRef = AccountRef(null, null)): Contact {
        // Each on a part of its own, as in a linked contact.
        val raws = birthdays.toList().ifEmpty { listOf(null) }.map { text ->
            val event = text?.let { DataRow(nextId++, MimeTypes.EVENT, mapOf(1 to it, 2 to MimeTypes.EVENT_TYPE_BIRTHDAY)) }
            RawContact(nextId++, account, null, 1, false, listOf(DataRow(nextId++, MimeTypes.NAME, mapOf(1 to name))) + listOfNotNull(event))
        }
        return Contact(nextId++, "", name, name, null, raws)
    }

    private fun day(text: String) = LocalDate.parse(text)

    /** Name, date and age of the next ones. */
    private fun next(today: String, vararg contacts: Contact) =
        upcoming(contacts.toList(), day(today)).map { Triple(it.contact.displayName, it.date.toString(), it.turns) }

    @Test
    fun `today comes first, and what has just been comes last`() {
        val contacts = arrayOf(contact("Gestern", "1990-05-02"), contact("Morgen", "--05-04"), contact("Heute", "1985-05-03"), contact("Ohne"))
        assertEquals(
            listOf(Triple("Heute", "2026-05-03", 41), Triple("Morgen", "2026-05-04", null), Triple("Gestern", "2027-05-02", 37)),
            next("2026-05-03", *contacts),
        )
        assertEquals("the next day", listOf("Morgen", "Gestern", "Heute"), next("2026-05-04", *contacts).map { it.first })
    }

    @Test
    fun `the year changes in between`() {
        assertEquals(
            listOf(Triple("Silvester", "2026-12-31", 1), Triple("Neujahr", "2027-01-01", 7), Triple("Vorbei", "2027-12-29", 28)),
            next("2026-12-30", contact("Neujahr", "2020-01-01"), contact("Vorbei", "1999-12-29"), contact("Silvester", "2025-12-31")),
        )
    }

    @Test
    fun `29 February falls on 1 March in years without one`() {
        val expected = mapOf(
            "2026-12-01" to ("2027-03-01" to 27),
            "2027-02-28" to ("2027-03-01" to 27),
            "2027-03-01" to ("2027-03-01" to 27),
            "2027-03-02" to ("2028-02-29" to 28),
            "2028-02-28" to ("2028-02-29" to 28),
            "2028-02-29" to ("2028-02-29" to 28),
            "2028-03-01" to ("2029-03-01" to 29),
            "2100-02-28" to ("2100-03-01" to 100),
            "2100-03-01" to ("2100-03-01" to 100),
        )
        for ((today, next) in expected) {
            val (date, age) = next
            assertEquals(today, listOf(Triple("Anna", date, age)), next(today, contact("Anna", "2000-02-29")))
            assertEquals("$today without a year", listOf(Triple("Anna", date, null)), next(today, contact("Anna", "--02-29")))
        }
    }

    @Test
    fun `no age without a year, before the birth and on the day of it`() {
        assertEquals(
            listOf(null, null, null, null),
            next("2026-05-03", contact("A", "--05-03"), contact("B", "1604-05-03"), contact("C", "2030-05-03"), contact("D", "2026-05-03")).map { it.third },
        )
    }

    @Test
    fun `linked contacts with the same birthday appear once`() {
        assertEquals(listOf(Triple("Anna", "2026-05-03", 41)), next("2026-01-01", contact("Anna", "1985-05-03", "19850503")))
        assertEquals("the year is known", listOf(Triple("Anna", "2026-05-03", 41)), next("2026-01-01", contact("Anna", "--05-03", "1985-05-03")))
        assertEquals("nobody knows which year", listOf(Triple("Anna", "2026-05-03", null)), next("2026-01-01", contact("Anna", "1986-05-03", "1985-05-03")))
    }

    @Test
    fun `linked contacts with different birthdays appear with each`() {
        val both = contact("Anna", "1985-05-03", "1985-03-05", "kaputt")
        assertEquals(listOf("2026-03-05", "2026-05-03"), next("2026-01-01", both).map { it.second })
        assertEquals(emptyList<Contact>(), unreadableBirthdays(listOf(both)))
    }

    @Test
    fun `other dates are no birthdays`() {
        val wedding = contact("Anna", "2010-05-03").let { it.copy(raws = it.raws.map { raw -> raw.copy(rows = raw.rows.map { row -> row.copy(values = row.values + (2 to "1")) }) }) }
        assertEquals(emptyList<Any>(), next("2026-01-01", wedding))
    }

    @Test
    fun `birthdays that cannot be read are counted apart`() {
        val unreadable = contact("Anna", "im Mai")
        val contacts = listOf(contact("Ohne"), unreadable, contact("Leer", " "), contact("Gut", "--05-03"))
        assertEquals(listOf(unreadable), unreadableBirthdays(contacts))
        assertEquals(listOf("Gut"), next("2026-01-01", *contacts.toTypedArray()).map { it.first })
    }

    @Test
    fun `hidden accounts do not count`() {
        val hidden = AccountRef("me@example.org", "com.example")
        val contacts = listOf(contact("Versteckt", "--05-03", account = hidden), contact("Kaputt", "im Mai", account = hidden), contact("Anna", "--05-03"))
        val visible = contacts.withoutAccounts(setOf(hidden.key))
        assertEquals(listOf("Anna"), next("2026-05-03", *visible.toTypedArray()).map { it.first })
        assertEquals(emptyList<Contact>(), unreadableBirthdays(visible))
    }

    @Test
    fun `2,000 contacts are sorted by date, and those of one day stay in their order`() {
        val contacts = List(2_000) { contact("%04d".format(it), "--%02d-%02d".format(it * 7 % 12 + 1, it / 12 % 28 + 1)) }
        val next = upcoming(contacts, day("2026-07-15"))
        assertEquals(2_000, next.size)
        assertEquals(next.sortedWith(compareBy({ it.date }, { it.contact.displayName })), next)
        assertEquals(day("2026-07-15"), next.first().date)
        assertEquals(day("2027-07-14"), next.last().date)
    }

    @Test
    fun `the own reminder is off until the user switches it on`() {
        assertFalse(ownReminderActive(null))
        assertFalse(ownReminderActive(false))
        assertTrue(ownReminderActive(true))
    }
}
