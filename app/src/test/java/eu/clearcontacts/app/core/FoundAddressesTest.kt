package eu.clearcontacts.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FoundAddressesTest {
    private val market = FoundAddress("Am Markt", "21", "28195", "Bremen", "Bremen", "Deutschland", "Am Markt 21, 28195 Bremen, Deutschland")

    @Test
    fun `a rough input becomes a whole address`() {
        assertEquals(AddressParts("Am Markt 21", "28195", "Bremen", "", "Deutschland"), AddressParts("am markt 21 bremen").with(market))
    }

    @Test
    fun `the region is filled in unless it only repeats the city`() {
        val found = FoundAddress("Domkloster", "4", "50667", "Köln", "Nordrhein-Westfalen", "Deutschland", "Domkloster 4, 50667 Köln, Deutschland")
        assertEquals("Nordrhein-Westfalen", AddressParts("domkloster 4").with(found).region)
        assertEquals("HB", AddressParts("am markt 21", region = "HB").with(market).region)
    }

    @Test
    fun `the house number stands where the country writes it`() {
        val house = FoundAddress("Pennsylvania Avenue Northwest", "1600", "20500", "Washington", "District of Columbia", "USA", "1600 Pennsylvania Ave NW, Washington, DC 20500, USA")
        assertEquals("1600 Pennsylvania Avenue Northwest", AddressParts("1600 pennsylvania").with(house).street)
        val downing = FoundAddress("Downing Street", "10", "SW1A 2AA", "London", "England", "UK", "10 Downing Street, London SW1A 2AA, UK")
        assertEquals(AddressParts("10 Downing Street", "SW1A 2AA", "London", "England", "UK"), AddressParts("10 downing st").with(downing))
    }

    @Test
    fun `the town is taken from the text where it stands before the postcode`() {
        assertEquals("London", townBefore("SW1A 2AA", "10 Downing St, London SW1A 2AA, Vereinigtes Königreich"))
        assertEquals("Milton Keynes", townBefore("MK9 3EP", "1 Silbury Blvd\nMilton Keynes MK9 3EP"))
        assertNull(townBefore("28195", "Am Markt 21, 28195 Bremen, Deutschland"))
        assertNull(townBefore("", "Baker St, London, UK"))
    }

    @Test
    fun `a typed house number stays if only the street is found`() {
        val street = market.copy(houseNumber = "", text = "Am Markt, 28195 Bremen, Deutschland")
        assertEquals("Am Markt 99", AddressParts("am markt 99").with(street).street)
        assertEquals("Am Markt 99a", AddressParts("am markt 99a, 28195 Bremen").with(street).street)
        assertEquals("Am Markt 5-7", AddressParts("am markt 5-7").with(street).street)
        assertEquals("99 Am Markt", AddressParts("99 am markt").with(street).street)
        assertEquals("Am Markt", AddressParts("am markt").with(street).street)
        assertEquals("Am Markt", AddressParts("am markt 28195").with(street).street)
    }

    @Test
    fun `the street stays as typed if its number is unclear`() {
        val street = market.copy(houseNumber = "")
        assertEquals("am markt 9 whg 12", AddressParts("am markt 9 whg 12").with(street).street)
        assertEquals("am markt 9ab", AddressParts("am markt 9ab").with(street).street)
    }

    @Test
    fun `a number in the name of the street is no house number`() {
        val street = FoundAddress("Straße des 17. Juni", "", "10623", "Berlin", "Berlin", "Deutschland", "Straße des 17. Juni, Berlin")
        assertEquals("Straße des 17. Juni 135", AddressParts("straße des 17. juni 135").with(street).street)
    }

    @Test
    fun `what was not found stays as it was typed`() {
        val city = FoundAddress(city = "Bremen", country = "Deutschland", text = "Bremen, Deutschland")
        assertEquals(AddressParts("Weg 1", "28195", "Bremen", "HB", "Deutschland"), AddressParts("Weg 1", "28195", "bremn", "HB", "DE").with(city))
    }

    @Test
    fun `everything of the address is sent in one line`() {
        assertEquals("Weg 1, 28195 Bremen, DE", AddressParts("Weg 1 ", "28195", "Bremen", "", "DE").query)
        assertEquals("Weg 1, Hinterhaus", AddressParts("Weg 1\nHinterhaus\n").query)
    }
}
