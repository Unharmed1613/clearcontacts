package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LinkUndoTest {
    private val phone = FakePhone()

    private fun default(number: String) = phone.phone(number).copy(isPrimary = true, isSuperPrimary = true)
    private fun email(address: String) = DataRow(0, MimeTypes.EMAIL, mapOf(1 to address), isPrimary = true, isSuperPrimary = true)

    /** Links [a] and [b] as Android does and gives what takes that back. */
    private suspend fun link(a: Long, b: Long): LinkUndo {
        val undo = LinkUndo(contact(a), contact(b), onProblem = { _, _ -> })
        phone.join(a, b)
        phone.clearDefaultsOf(a)
        return undo
    }

    private fun contact(id: Long) = phone.contacts().single { contact -> contact.raws.any { it.id == id } }

    private suspend fun LinkUndo.run() = run(phone) { own, others ->
        own.forEach { phone.separate(it, others.toSet()) }
        WriteResult.Done(own.first())
    }

    @Test
    fun `both get their default number back`() = runTest {
        val a = phone.add(phone.name("Anna"), phone.phone("0421 1"), default("0421 2"))
        val b = phone.add(phone.name("Anna A."), default("0421 3"))
        val undo = link(a, b)
        assertEquals("cleared by Android", emptyList<String?>(), phone.defaultsOf(a) + phone.defaultsOf(b))

        assertEquals(Unlinked(WriteResult.Done(a)), undo.run())

        assertFalse(phone.contactOf[a] == phone.contactOf[b])
        assertEquals(listOf("0421 2"), phone.defaultsOf(a))
        assertEquals(listOf("0421 3"), phone.defaultsOf(b))
    }

    @Test
    fun `nothing is written if only one has a default of the kind`() = runTest {
        val a = phone.add(phone.name("Anna"), default("0421 2"))
        val b = phone.add(phone.name("Anna A."), phone.phone("0421 3"), email("a@example.org"))

        link(a, b).run()

        assertFalse("update" in phone.log)
        assertEquals(listOf("0421 2"), phone.defaultsOf(a))
        assertEquals(listOf("a@example.org"), phone.defaultsOf(b))
    }

    @Test
    fun `a number that is gone or a contact that is gone does not matter`() = runTest {
        val a = phone.add(phone.name("Anna"), default("0421 2"))
        val b = phone.add(phone.name("Anna A."), default("0421 3"))
        val undo = link(a, b)
        phone.edit(a) { it.copy(rows = it.rows.filter { row -> row.mimeType != MimeTypes.PHONE }) }
        phone.raws -= b

        assertEquals(Unlinked(WriteResult.Done(a)), undo.run())
        assertFalse("update" in phone.log)
    }

    @Test
    fun `a default that was chosen meanwhile stays`() = runTest {
        val a = phone.add(phone.name("Anna"), default("0421 2"))
        val work = phone.add(phone.name("Anna Arbeit"), phone.phone("0421 4"))
        phone.join(a, work)
        val b = phone.add(phone.name("Anna A."), default("0421 3"))
        val undo = link(a, b)
        phone.edit(work) { it.copy(rows = it.rows.map { row -> if (row.mimeType == MimeTypes.PHONE) row.copy(isPrimary = true, isSuperPrimary = true) else row }) }

        assertEquals(Unlinked(WriteResult.Done(a)), undo.run())

        assertEquals(emptyList<String?>(), phone.defaultsOf(a))
        assertEquals(listOf("0421 4"), phone.defaultsOf(work))
        assertEquals(listOf("0421 3"), phone.defaultsOf(b))
    }

    @Test
    fun `one that fails is told and does not cost the other`() = runTest {
        val a = phone.add(phone.name("Anna"), default("0421 2"))
        val b = phone.add(phone.name("Anna A."), default("0421 3"))
        val undo = link(a, b)
        phone.updateResult = { raw, _ -> if (raw.id == a) WriteResult.Failed(IOException("full")) else null }

        assertEquals(Unlinked(WriteResult.Done(a), hasLostDefault = true), undo.run())

        assertEquals(listOf("0421 3"), phone.defaultsOf(b))
    }

    @Test
    fun `without separating them nothing is set`() = runTest {
        val a = phone.add(phone.name("Anna"), default("0421 2"))
        val b = phone.add(phone.name("Anna A."), default("0421 3"))

        assertEquals(Unlinked(WriteResult.Conflict), link(a, b).run(phone) { _, _ -> WriteResult.Conflict })

        assertFalse("update" in phone.log)
    }
}
