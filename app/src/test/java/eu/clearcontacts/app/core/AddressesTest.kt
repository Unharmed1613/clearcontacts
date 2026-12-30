package eu.clearcontacts.app.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class AddressesTest {
    private fun shown(text: String, city: String?, postcode: String?, country: String? = null, region: String? = null, home: String = "DE") =
        addressText(DataRow(1, MimeTypes.ADDRESS, listOf(1 to text, 7 to city, 8 to region, 9 to postcode, 10 to country).mapNotNull { (k, v) -> v?.let { k to it } }.toMap()), home)

    @Test
    fun `the postcode comes first where people write it like that`() {
        assertEquals("Weg 1\n28195 Bremen", shown("Weg 1\nBremen 28195", "Bremen", "28195"))
        assertEquals("Weg 1\n28195 Bremen", shown("Weg 1\nBremen 28195", "Bremen", "28195", home = "de"))
        assertEquals("Weg 1\n28195 Bremen\nDeutschland", shown("Weg 1\nBremen 28195\nDeutschland", "Bremen", "28195", "Deutschland", home = "US"))
        assertEquals("Weg 1\n28195 Bremen, HB", shown("Weg 1\nBremen, HB 28195", "Bremen", "28195", region = "HB"))
        assertEquals("Bremen 5\n28195 Bremen", shown("Bremen 5\nBremen 28195", "Bremen", "28195"))
    }

    @Test
    fun `the code of a country is written out in the language of the app`() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("Weg 1\n28195 Bremen\nDeutschland", shown("Weg 1\nBremen 28195\nDE", "Bremen", "28195", "DE"))
            assertEquals("Weg 1\nDeutschland", shown("Weg 1\nde", null, null, "de"))
            assertEquals("DE", shown("DE", null, null, "DE"))
            assertEquals("Weg 1\nXQ", shown("Weg 1\nXQ", null, null, "XQ"))
            assertEquals("Weg 1\nGermany", shown("Weg 1\nGermany", null, null, "Germany"))
            Locale.setDefault(Locale.FRANCE)
            assertEquals("Weg 1\n28195 Bremen\nAllemagne", shown("Weg 1\nBremen 28195\nDE", "Bremen", "28195", "DE"))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun `other countries keep their way`() {
        assertEquals("1 Main St\nSpringfield, IL 62701", shown("1 Main St\nSpringfield, IL 62701", "Springfield", "62701", region = "IL", home = "US"))
        assertEquals("12 Mill Lane\nBristol BS1 4XX", shown("12 Mill Lane\nBristol BS1 4XX", "Bristol", "BS1 4XX", "United Kingdom"))
    }

    @Test
    fun `what is right or unclear stays`() {
        assertEquals("Weg 1\n28195 Bremen", shown("Weg 1\n28195 Bremen", "Bremen", "28195"))
        assertEquals("Weg 1, Bremen 28195", shown("Weg 1, Bremen 28195", null, null))
        assertEquals("Weg 1\nBremen", shown("Weg 1\nBremen", "Bremen", "28195"))
        assertEquals("Weg 1\nBremen 281950", shown("Weg 1\nBremen 281950", "Bremen", "28195"))
        assertEquals("Bad $1 (Süd)", shown("Bad $1 (Süd)", "(", "$1"))
    }

    @Test
    fun `it is found and opened as it is shown`() {
        val row = DataRow(1, MimeTypes.ADDRESS, mapOf(1 to "Weg 1\nBremen 28195", 7 to "Bremen", 9 to "28195", 10 to "DE"))
        val contact = Contact(1, "Anna", "Anna", null, listOf(RawContact(1, AccountRef(null, null), null, 1, false, listOf(row))))
        assertEquals("28195 Bremen", SearchIndex(listOf(contact), "49").find("28195").single().foundIn)
    }
}
