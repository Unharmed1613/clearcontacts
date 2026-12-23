package eu.clearcontacts.app.data

import android.database.sqlite.SQLiteException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ContactReaderLogicTest {
    @Test
    fun `a refused query means that nobody knows`() {
        assertEquals(setOf(1L), unlessRefused { setOf(1L) })
        assertNull(unlessRefused<Set<Long>> { throw IllegalArgumentException("Invalid token is_read_only") })
        assertNull(unlessRefused<Set<Long>> { throw SQLiteException("no such column: is_read_only") })
    }

    @Test
    fun `a failure keeps the contacts that were read, and is said if there are none`() {
        val read = ContactsState.Ready(emptyList())
        assertEquals(read, read.afterFailure())
        listOf(ContactsState.Loading, ContactsState.NoPermission, ContactsState.Unreadable).forEach { assertEquals(ContactsState.Unreadable, it.afterFailure()) }
    }

    @Test
    fun `trying again only takes back that nothing could be read`() {
        assertEquals(ContactsState.Loading, ContactsState.Unreadable.beforeRetry())
        listOf(ContactsState.Loading, ContactsState.NoPermission, ContactsState.Ready(emptyList())).forEach { assertEquals(it, it.beforeRetry()) }
    }

    @Test
    fun `a dead provider or missing access is something else`() {
        assertThrows(IllegalStateException::class.java) { unlessRefused<Set<Long>> { throw IllegalStateException() } }
        assertThrows(SecurityException::class.java) { unlessRefused<Set<Long>> { throw SecurityException() } }
    }
}
