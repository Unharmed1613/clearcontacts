package eu.clearcontacts.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PhoneNumbersTest {
    @Test
    fun `every notation of a number gives the same key`() {
        val notations = listOf(
            "+49 151-23456", "0049 151 23456", "0151/23456", "(0151) 23456", "+49 (0)151 23456", "+49 (0151) 23456", "(+49) 151.23456",
        )

        assertEquals(setOf("+4915123456"), notations.map { phoneKey(it, "49") }.toSet())
    }

    @Test
    fun `numbers of other countries keep their own country code`() {
        assertEquals(phoneKey("+43 (0)1 234", "49"), phoneKey("0043 1 234", "49"))
        assertNotEquals(phoneKey("01 234", "49"), phoneKey("+43 1 234", "49"))
        assertEquals(phoneKey("01 234", "43"), phoneKey("+43 1 234", "43"))
    }

    @Test
    fun `numbers without a prefix and service codes stay as they are`() {
        assertEquals("110", phoneKey("110", "49"))
        assertEquals("*100#", phoneKey("*100#", "49"))
        assertEquals("", phoneKey(" - ", "49"))
    }

    @Test
    fun `what is dialled after a pause tells numbers apart`() {
        val main = phoneValue("0421 1234", "49")

        assertEquals(main, phoneValue("+49 421 1234", "49"))
        assertEquals(phoneValue("0421 1234,5", "49"), phoneValue("+49 (0)421/1234,5", "49"))
        assertEquals(4, setOf(main, phoneValue("0421 12345", "49"), phoneValue("0421 1234,5", "49"), phoneValue("0421 1234;5", "49")).size)
        assertEquals("nothing to compare by", listOf("-", ",5"), listOf("-", ",5").map { phoneValue(it, "49") })
    }

    @Test
    fun `without a known country only the notation is evened out`() {
        assertEquals("015123456", phoneKey("0151/23456", ""))
        assertEquals("+4915123456", phoneKey("0049 151 23456", ""))
    }

    @Test
    fun `country code belongs to the region`() {
        assertEquals("49", countryCodeOf("DE"))
        assertEquals("1", countryCodeOf("CA"))
        assertEquals("44", countryCodeOf("gb"))
        assertEquals("998", countryCodeOf("UZ"))
        assertEquals("", countryCodeOf(""))
        assertEquals("", countryCodeOf("001"))
    }

    @Test
    fun `region of the SIM goes before that of the language`() {
        assertEquals("de", homeRegion(simRegion = "de", languageRegion = "US"))
        assertEquals("US", homeRegion(simRegion = "", languageRegion = "US"))
        assertEquals("US", homeRegion(simRegion = null, languageRegion = "US"))
    }
}
