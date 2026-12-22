package eu.clearcontacts.app.data

import java.io.File
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UnfinishedMovesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file by lazy { File(folder.root, "unfinished-moves") }
    private fun moves() = UnfinishedMoves(file)
    private val phone = FakePhone()
    private suspend fun twice() = moves().findTwice { phone.contacts() }

    @Test
    fun `is there after a restart until the contact is done`() {
        moves().begin(7, "com.example")
        assertEquals(listOf(UnfinishedMove(7, null, "com.example")), moves().all())
        moves().onCreated(7, 9)
        assertEquals(listOf(UnfinishedMove(7, 9, "com.example")), moves().all())
        assertTrue("ids and a type only", file.readText().matches(Regex("7 9 com\\.example\n")))
        moves().end(7)
        assertEquals(emptyList<UnfinishedMove>(), moves().all())
    }

    @Test
    fun `an older one stays, and the device has no type`() {
        moves().begin(7, "com.example")
        moves().begin(8, null)
        moves().end(8)
        assertEquals(listOf(UnfinishedMove(7, null, "com.example")), moves().all())
        moves().begin(8, null)
        assertEquals(UnfinishedMove(8, null, null), moves().all().last())
    }

    @Test
    fun `a damaged line is skipped`() {
        file.writeText("kaputt\n7 9 com.example\n8")
        assertEquals(listOf(UnfinishedMove(7, 9, "com.example")), moves().all())
    }

    @Test
    fun `nothing is created without the note`() {
        file.mkdirs()
        File(file, "in the way").writeText("x")
        try {
            moves().begin(7, null)
        } catch (_: IOException) {
            return
        }
        fail("must be told")
    }

    @Test
    fun `both are there`() = runTest {
        val from = phone.add(phone.name("Anna"))
        val to = phone.add(phone.name("Anna"), account = phone.cloud)
        moves().begin(from, "com.example")
        moves().onCreated(from, to)

        val found = twice()!!
        assertEquals(FoundTwice(UnfinishedMove(from, to, "com.example"), isSure = true, areLinked = false, isLinkedElsewhere = false), found)
        assertEquals("told again until it was seen", found, twice())
        assertEquals("nothing is deleted", 2, phone.raws.size)
        moves().forget(found.move)
        assertNull(twice())
    }

    @Test
    fun `only one is there`() = runTest {
        for (gone in 0..1) {
            val ids = listOf(phone.add(phone.name("Anna $gone")), phone.add(phone.name("Anna $gone"), account = phone.cloud))
            moves().begin(ids[0], "com.example")
            moves().onCreated(ids[0], ids[1])
            phone.raws -= ids[gone]
            assertNull(twice())
            assertEquals(emptyList<UnfinishedMove>(), moves().all())
        }
    }

    @Test
    fun `the new one is found by what it holds if its id is not known or another one by now`() = runTest {
        val from = phone.add(phone.name("Anna"), phone.phone("0421 1"), phone.photo(3))
        phone.add(phone.name("Anna"), account = phone.cloud)
        moves().begin(from, "com.example")
        assertNull("a namesake is none", twice())

        phone.add(phone.name("Anna"), phone.phone("0421 1"), phone.photo(4), account = phone.cloud)
        for (to in listOf(null, 999L)) {
            moves().begin(from, "com.example")
            if (to != null) moves().onCreated(from, to)
            val found = twice()!!
            assertEquals(from, found.move.from)
            assertFalse("only recognized", found.isSure)
            moves().forget(found.move)
        }
        moves().begin(from, "com.other")
        assertNull("in another account", twice())
    }

    @Test
    fun `without access it stays for the next start`() = runTest {
        moves().begin(7, "com.example")
        try {
            moves().findTwice { throw SecurityException() }
            fail("must be told")
        } catch (_: SecurityException) {
        }
        assertEquals(1, moves().all().size)
    }

    @Test
    fun `without a note nothing is read`() = runTest { assertNull(moves().findTwice { error("not needed") }) }

    @Test
    fun `tells whether android has linked the two`() = runTest {
        val from = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        val other = phone.add(phone.name("Ben"))
        phone.join(from, other)
        val to = phone.add(phone.name("Anna"), phone.phone("0421 1"), account = phone.cloud)

        for (isSure in listOf(true, false)) {
            phone.contactOf[to] = to
            moves().begin(from, "com.example")
            if (isSure) moves().onCreated(from, to)
            val apart = twice()!!
            assertEquals(isSure, apart.isSure)
            assertFalse("linked with somebody else only", apart.areLinked)
            assertTrue("the original is linked with somebody else", apart.isLinkedElsewhere)

            phone.join(from, to)
            assertTrue(twice()!!.areLinked)
            moves().forget(apart.move)
        }
    }

    @Test
    fun `tells whether the new one is linked with somebody else`() = runTest {
        val from = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        val to = phone.add(phone.name("Anna"), phone.phone("0421 1"), account = phone.cloud)
        val other = phone.add(phone.name("Ben"))

        for (isSure in listOf(true, false)) {
            phone.contactOf[to] = to
            moves().begin(from, "com.example")
            if (isSure) moves().onCreated(from, to)
            assertFalse("both stand alone", twice()!!.isLinkedElsewhere)

            phone.join(other, to)
            val found = twice()!!
            assertEquals(isSure, found.isSure)
            assertFalse(found.areLinked)
            assertTrue(found.isLinkedElsewhere)
            moves().forget(found.move)
        }
    }
}
