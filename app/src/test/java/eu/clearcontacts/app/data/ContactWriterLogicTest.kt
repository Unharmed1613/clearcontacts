package eu.clearcontacts.app.data

import android.os.TransactionTooLargeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ContactWriterLogicTest {
    private val written = mutableListOf<String>()

    private fun write(isAllowed: Boolean, lighter: String = "light") = writeLighterIfNeeded("heavy", isAllowed, lighter = { lighter }) {
        written += it
        if (it == "heavy") throw TransactionTooLargeException() else WriteResult.Done(1)
    }

    @Test
    fun `what is too much is written once more with a lighter photo`() {
        assertEquals(WriteResult.Done(1), write(isAllowed = true))
        assertEquals(listOf("heavy", "light"), written)
    }

    @Test
    fun `a move never makes a photo worse`() {
        assertThrows(TransactionTooLargeException::class.java) { write(isAllowed = false) }
        assertEquals(listOf("heavy"), written)
    }

    @Test
    fun `nothing is tried twice if it does not get lighter`() {
        assertThrows(TransactionTooLargeException::class.java) { write(isAllowed = true, lighter = "heavy") }
        assertEquals(listOf("heavy"), written)
    }
}
