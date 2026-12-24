package eu.clearcontacts.app.ui.accounts

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.AccountKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountLogicTest {
    private fun info(name: String?, kind: AccountKind, writable: Boolean = true, acceptsNew: Boolean = true) =
        AccountInfo(AccountRef(name, name?.let { "type" }), kind, name.orEmpty(), writable, acceptsNew)

    private val device = info(null, AccountKind.DEVICE)
    private val locked = device.copy(acceptsNew = false)
    private val cloud = info("cloud", AccountKind.SYNCED)
    private val other = info("other", AccountKind.SYNCED)
    private val readOnly = info("read only", AccountKind.SYNCED, writable = false, acceptsNew = false)

    @Test
    fun `the chosen account wins over the default one`() {
        assertEquals(other, accountForNew(other.ref, default = cloud.ref, listOf(device, cloud, other)))
        assertEquals(device, accountForNew(device.ref, default = cloud.ref, listOf(device, cloud)))
    }

    @Test
    fun `the default account stands in for one that takes no new contacts or is gone`() {
        assertEquals(cloud, accountForNew(null, default = cloud.ref, listOf(device, cloud)))
        assertEquals(cloud, accountForNew(device.ref, default = cloud.ref, listOf(locked, cloud)))
        assertEquals(cloud, accountForNew(other.ref, default = cloud.ref, listOf(device, cloud)))
    }

    @Test
    fun `an account that stands in for the chosen one is named`() {
        assertTrue(standsIn(used = cloud.ref, chosen = device.ref))
        assertFalse(standsIn(used = device.ref, chosen = device.ref))
        assertFalse("nothing was chosen", standsIn(used = cloud.ref, chosen = null))
        assertFalse("the user is asked instead", standsIn(used = null, chosen = device.ref))
    }

    @Test
    fun `without a usable account the user is asked`() {
        assertNull(accountForNew(null, default = null, listOf(device, cloud)))
        assertNull(accountForNew(readOnly.ref, default = null, listOf(device, readOnly)))
        assertNull(accountForNew(null, default = other.ref, listOf(device, cloud)))
    }

    @Test
    fun `a refused account says why`() {
        val sim = info("sim", AccountKind.SIM, acceptsNew = false)
        val all = listOf(locked, sim, cloud, readOnly)

        assertEquals(listOf(Refusal.LOCKED, Refusal.LOCKED, null, Refusal.READ_ONLY), all.map { refusal(it, all) })
        // An old local account next to the one that takes new contacts is not locked by Android.
        val old = info("old", AccountKind.DEVICE, acceptsNew = false)
        assertEquals(Refusal.READ_ONLY, refusal(old, listOf(device, old)))
    }

    @Test
    fun `a SIM card takes new contacts, but none that are moved`() {
        val sim = info("sim", AccountKind.SIM, acceptsNew = true)
        assertNull(refusal(sim, listOf(device, sim)))
        assertEquals(Refusal.SIM, refusal(sim, listOf(device, sim), isMove = true))
        assertEquals("the lock is not the only reason", Refusal.SIM, refusal(sim.copy(acceptsNew = false), listOf(locked, sim), isMove = true))
        assertNull(refusal(device, listOf(device, sim), isMove = true))
    }

    @Test
    fun `only parts in writable accounts can be edited`() {
        fun raw(id: Long, account: AccountInfo) = RawContact(id, account.ref, null, 1, false, emptyList())
        val parts = listOf(raw(1, device), raw(2, readOnly), raw(3, cloud), raw(4, other))

        assertEquals(listOf(1L, 3L), writableParts(parts, listOf(locked, readOnly, cloud)).map { it.id })
    }

    @Test
    fun `an account is called by its app, with its own name below`() {
        val telegram = other.copy(label = "1234567890", app = "Telegram")
        assertEquals(AccountLines("Telegram", "1234567890"), accountLines(telegram))
        assertEquals("the same name is not said twice", AccountLines("Meet", null), accountLines(other.copy(label = "Meet", app = "Meet")))
        assertEquals("the app is unknown", AccountLines("1234567890", null), accountLines(telegram.copy(app = null)))
        assertEquals(AccountLines("1234567890", null), accountLines(telegram.copy(app = " ")))
    }

    @Test
    fun `accounts of apps that only add entries are listed apart`() {
        val meet = other.copy(isPlace = false)
        assertEquals(AccountGroups(places = listOf(device, cloud), apps = listOf(meet)), accountGroups(listOf(device, meet, cloud)))
    }
}
