package eu.clearcontacts.app.ui.transfer

import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.data.AccountGoneException
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.AccountKind
import eu.clearcontacts.app.data.BulkEnd
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.ui.endText
import eu.clearcontacts.app.ui.failureText
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class TransferLogicTest {
    private val device = AccountRef(null, null)
    private val cloud = AccountRef("me", "com.example")
    private val other = AccountRef("other", "com.example")

    private fun accounts(locked: Boolean) = listOf(
        AccountInfo(device, AccountKind.DEVICE, "Device", writable = true, acceptsNew = !locked),
        AccountInfo(cloud, AccountKind.SYNCED, "me", writable = true, acceptsNew = true),
        AccountInfo(other, AccountKind.SYNCED, "other", writable = true, acceptsNew = true),
    )

    @Test
    fun `goes where new contacts go unless another account is picked`() {
        assertEquals(device, importTarget(null, device, cloud, accounts(locked = false), emptySet()).account)
        assertEquals(cloud, importTarget(null, null, cloud, accounts(locked = false), emptySet()).account)
        assertEquals(other, importTarget(other, device, cloud, accounts(locked = false), emptySet()).account)
        assertEquals("the user has to choose", null, importTarget(null, null, null, accounts(locked = false), emptySet()).account)
    }

    @Test
    fun `says if another account stands in for a locked one, and if it is hidden`() {
        val target = importTarget(null, device, cloud, accounts(locked = true), setOf(cloud.key))

        assertEquals(ImportTarget(accounts(locked = true), cloud, standsIn = true, isHidden = true), target)
    }

    @Test
    fun `exports what the list shows and tells if that is not all`() {
        fun raw(id: Long, account: AccountRef) = RawContact(id, account, null, 1, false, emptyList())
        fun contact(id: Long, vararg raws: RawContact) = Contact(id, "$id", null, null, null, raws.toList())
        val contacts = listOf(contact(1, raw(1, device), raw(2, cloud)), contact(2, raw(3, cloud)))
        val today = LocalDate.of(2026, 12, 22)

        assertEquals(ExportContent.Ready(contacts, "contacts-2026-12-22.vcf", leavesOut = false), visibleContent(contacts, emptySet(), today))
        val some = visibleContent(contacts, setOf(cloud.key), today)
        assertEquals(listOf(listOf(1L)), some.contacts.map { contact -> contact.raws.map { it.id } })
        assertEquals(true, some.leavesOut)
        assertEquals(emptyList<Contact>(), visibleContent(contacts, setOf(cloud.key, device.key), today).contacts)
    }

    @Test
    fun `a single contact is named before it is exported`() {
        val contact = Contact(1, "1", "Anna Muster", "Muster, Anna", null, emptyList())

        assertEquals(ExportContent.Ready(listOf(contact), "Anna Muster.vcf", title = "Anna Muster"), singleContent(contact, NameOrder.FIRST_LAST))
        assertEquals("Muster, Anna", singleContent(contact, NameOrder.LAST_FIRST).title)
        assertEquals("all of them have no name", null, visibleContent(listOf(contact), emptySet(), LocalDate.of(2026, 12, 22)).title)
    }

    @Test
    fun `every reason has words of its own`() {
        assertEquals(R.string.account_locked, failureText(WriteResult.DeviceLocked))
        assertEquals(R.string.failure_rejected, failureText(WriteResult.Rejected))
        assertEquals(R.string.failure_conflict, failureText(WriteResult.Conflict))
        assertEquals(R.string.failure_account_gone, failureText(WriteResult.Failed(AccountGoneException())))
        assertEquals(R.string.failure_no_access, failureText(WriteResult.Failed(SecurityException("android text"))))
        assertEquals(R.string.failure_other, failureText(WriteResult.Failed(IllegalStateException("android text"))))

        assertEquals(null, endText(BulkEnd.Complete))
        assertEquals(R.string.account_locked, endText(BulkEnd.Refused(WriteResult.DeviceLocked)))
        assertEquals("about the account, not one contact", R.string.account_takes_no_new, endText(BulkEnd.Refused(WriteResult.Rejected)))
        assertEquals(R.string.end_same_reason, endText(BulkEnd.Refused(WriteResult.Failed(IllegalStateException()))))
    }
}
