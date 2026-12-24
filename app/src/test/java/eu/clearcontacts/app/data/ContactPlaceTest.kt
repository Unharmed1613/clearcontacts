package eu.clearcontacts.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactPlaceTest {
    @Test
    fun `an app that lets contacts be edited keeps them`() {
        assertTrue(isContactPlace("bitfire.at.davdroid.address_book", uploads = true, hasEditSchema = true))
    }

    @Test
    fun `an app that only adds its own entries is no place for contacts`() {
        // Telegram claims to send changes on, Meet does not.
        assertFalse(isContactPlace("org.telegram.messenger", uploads = true, hasEditSchema = false))
        assertFalse(isContactPlace("com.google.android.apps.tachyon", uploads = false, hasEditSchema = false))
        assertFalse(isContactPlace("com.example", uploads = false, hasEditSchema = true))
    }

    @Test
    fun `Google and Exchange keep contacts without saying what can be edited`() {
        assertTrue(isContactPlace("com.google", uploads = true, hasEditSchema = false))
        assertTrue(isContactPlace("com.google.android.gm.exchange", uploads = true, hasEditSchema = false))
    }
}
