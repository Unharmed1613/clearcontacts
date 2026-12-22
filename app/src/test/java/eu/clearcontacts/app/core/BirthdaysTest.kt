package eu.clearcontacts.app.core

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun `29 February counts on the 28th in other years`() {
        assertEquals(26, Birthday(2, 29, 2000).ageOn(LocalDate.of(2026, 2, 28)))
        assertEquals(27, Birthday(2, 29, 2000).ageOn(LocalDate.of(2028, 2, 28)))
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
}
