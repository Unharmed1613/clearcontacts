package eu.clearcontacts.app.ui.permission

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionLogicTest {
    @Test
    fun `dismissed first dialog is not remembered as a refusal`() {
        assertFalse(isRefusal(rationaleBefore = false, rationaleAfter = false))
    }

    @Test
    fun `first refusal is remembered and the app may ask again`() {
        val refused = isRefusal(rationaleBefore = false, rationaleAfter = true)

        assertTrue(refused)
        assertFalse(leadsToSettings(refusedBefore = refused, rationale = true))
    }

    @Test
    fun `final refusal after an outside revoke leads to the settings`() {
        // The first refusal happened elsewhere, so nothing was remembered before this request.
        val refused = isRefusal(rationaleBefore = true, rationaleAfter = false)

        assertTrue(refused)
        assertTrue(leadsToSettings(refusedBefore = refused, rationale = false))
    }

    @Test
    fun `without a refusal the app asks`() {
        assertFalse(leadsToSettings(refusedBefore = false, rationale = false))
    }
}
