package eu.clearcontacts.app.core

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CountryCodesTest {
    @Test
    fun `finds the country code a number is written with`() {
        val written = listOf("+49 151 23456", "0049 151 23456", "(+49) 151", "+49", "+1 212 555", "+998 90")

        assertEquals(listOf("49", "49", "49", "49", "1", "998"), written.map(::writtenCountryCode))
    }

    @Test
    fun `a number without a known country code has none`() {
        listOf("", "0151 23456", "110", "*100#", "+", "+4", "+999 1", "49 151").forEach { assertNull(it, writtenCountryCode(it)) }
    }

    @Test
    fun `a chosen country code takes the place of the leading 0`() {
        assertEquals("+49 151/23456", withCountryCode("0151/23456", "49"))
        assertEquals("+49 (151) 23456", withCountryCode("(0151) 23456", "49"))
        assertEquals("+49 151 23456", withCountryCode(" 151 23456", "49"))
    }

    @Test
    fun `a chosen country code replaces the one that is there`() {
        assertEquals("+43 664 123", withCountryCode("+49 664 123", "43"))
        assertEquals("+43 664 123", withCountryCode("0049 (0)664 123", "43"))
        assertEquals("+43 664 123", withCountryCode("(+49) 0664 123", "43"))
        assertEquals("+49 151", withCountryCode("+1151", "49"))
        assertEquals("the same one again", "+49 151 23456", withCountryCode("+49 151 23456", "49"))
    }

    @Test
    fun `an empty number starts with the country code`() {
        assertEquals("+49 ", withCountryCode("", "49"))
        assertEquals("+43 ", withCountryCode("+49 ", "43"))
        assertEquals("+49 ", withCountryCode("+", "49"))
    }

    @Test
    fun `the 0 stays where it belongs to the number`() {
        assertEquals("+39 06 1234", withCountryCode("06 1234", "39"))
        assertEquals("+225 07 1234", withCountryCode("07 1234", "225"))
    }

    @Test
    fun `other prefixes for calls inside a country go as well`() {
        assertEquals("+36 30 123 4567", withCountryCode("06 30 123 4567", "36"))
        assertEquals("+7 916 123-45-67", withCountryCode("8 916 123-45-67", "7"))
        assertEquals("+7 812 123-45-67", withCountryCode("812 123-45-67", "7"))
        assertEquals("+1 212 555 0100", withCountryCode("1 212 555 0100", "1"))
    }

    @Test
    fun `codes for services stay as they are`() {
        assertEquals("*100#", withCountryCode("*100#", "49"))
    }

    @Test
    fun `countries are named in the language and sorted by it`() {
        val names = countries(Locale.GERMAN).map { it.name }

        assertTrue(Country("DE", "Deutschland", "49") in countries(Locale.GERMAN))
        assertTrue("Ä is sorted as A", names.indexOf("Ägypten") < names.indexOf("Belgien"))
    }

    @Test
    fun `countries are found by the start of a word or of the code`() {
        val all = listOf(Country("DE", "Deutschland", "49"), Country("EG", "Ägypten", "20"), Country("GB", "Vereinigtes Königreich", "44"))
        fun found(query: String) = all.matching(query).map { it.region }

        assertEquals(listOf("EG"), found("agy"))
        assertEquals(listOf("GB"), found(" König "))
        assertEquals(listOf("DE", "GB"), found("+4"))
        assertEquals(listOf("DE"), found("0049"))
        assertEquals(listOf("DE", "EG", "GB"), found(""))
        assertEquals(emptyList<String>(), found("land"))
    }
}
