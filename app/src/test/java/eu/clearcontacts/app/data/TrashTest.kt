package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TrashTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val dir by lazy { File(folder.root, "trash") }
    private var time = Instant.parse("2026-12-24T10:00:00Z")

    /** The contacts on the phone, by the ids of their parts. */
    private val phone = linkedMapOf<Long, RawContact>()
    private var contactOf: (Long) -> Long = { it }
    private var isUnreadable = false
    private var isFull = false

    /** What deleting does instead, if it is not null. */
    private var instead: (List<RawContact>) -> WriteResult? = { null }
    private val deleted = mutableListOf<List<RawContact>>()

    private val store by lazy {
        CardStore(dir, CardFiles({ it }, { null }, { _, _ -> }, { out -> if (isFull) Full else out }), { time })
    }
    private val trash by lazy { trash() }

    private object Full : OutputStream() {
        override fun write(b: Int) = throw IOException("No space left")
    }

    private fun trash() = Trash(
        store,
        load = { rawId ->
            val raws = phone.values.filter { contactOf(it.id) == contactOf(rawId) }
            when {
                isUnreadable -> ContactRead.Failed
                rawId !in phone -> ContactRead.Gone
                else -> ContactRead.Found(Contact(contactOf(rawId), null, null, null, raws))
            }
        },
        deleteUnchanged = { raws ->
            deleted += raws
            instead(raws) ?: if (raws.all { phone[it.id] == it }) WriteResult.Done(raws.first().id).also { raws.forEach { phone -= it.id } } else WriteResult.Conflict
        },
        onProblem = { _, _ -> },
    )

    private fun add(id: Long, name: String) {
        phone[id] = RawContact(id, AccountRef(null, null), null, 1, false, listOf(DataRow(id * 10, MimeTypes.NAME, mapOf(1 to name))))
    }

    private fun rename(id: Long, name: String) {
        val version = phone.getValue(id).version + 1
        add(id, name)
        phone[id] = phone.getValue(id).copy(version = version)
    }

    @Test
    fun `the entry is complete before anything is deleted`() = runTest {
        add(1, "Anna")
        instead = { raws ->
            assertEquals(1, store.list().size)
            assertTrue(store.list().single().file.readText().contains("END:VCARD"))
            assertEquals(listOf(1L), raws.map { it.id })
            null
        }

        assertEquals(WriteResult.Done(1), trash.delete(listOf(1)))

        assertEquals(emptySet<Long>(), phone.keys)
        val entry = trash.entries().single()
        assertEquals(listOf("Anna", listOf(1L), true, Cause.DELETE), listOf(entry.title, entry.rawIds, entry.isReadable, entry.kept.cause))
        assertEquals(entry, trash.entry(entry.kept.file.name))
        assertNull(trash.entry("other.vcf"))
    }

    @Test
    fun `without an entry nothing is deleted`() = runTest {
        add(1, "Anna")
        isFull = true

        val result = trash.delete(listOf(1)) as WriteResult.Failed

        assertTrue(result.cause is NoTrashException)
        assertEquals(emptyList<Any>(), deleted)
        assertEquals(setOf(1L), phone.keys)
    }

    @Test
    fun `linked parts are one entry, only with those that go`() = runTest {
        listOf(1L, 2L, 3L).forEach { add(it, "Anna $it") }
        contactOf = { 1 }

        trash.delete(listOf(1, 3))

        val cards = trash.entries().single().cards
        assertEquals(listOf(1L, 3L), cards.map { it.card.meta?.rawId })
        assertNotNull(cards[0].card.meta?.linkGroup)
        assertEquals(cards[0].card.meta?.linkGroup, cards[1].card.meta?.linkGroup)
        assertEquals(setOf(2L), phone.keys)
    }

    @Test
    fun `parts that were separated meanwhile still go together`() = runTest {
        listOf(1L, 2L).forEach { add(it, "Anna $it") }

        assertTrue(trash.delete(listOf(1, 2)) is WriteResult.Done)

        assertEquals(listOf(1L, 2L), trash.entries().single().rawIds)
        assertEquals(emptySet<Long>(), phone.keys)
    }

    @Test
    fun `a contact that changes meanwhile is kept as it was last`() = runTest {
        add(1, "Anna")
        instead = { if (deleted.size == 1) WriteResult.Conflict.also { rename(1, "Anna Neu") } else null }

        assertTrue(trash.delete(listOf(1)) is WriteResult.Done)

        assertEquals(listOf("Anna Neu"), trash.entries().map { it.title })
    }

    @Test
    fun `after three conflicts it stays and there is no entry`() = runTest {
        add(1, "Anna")
        instead = { WriteResult.Conflict }

        assertEquals(WriteResult.Conflict, trash.delete(listOf(1)))

        assertEquals(3, deleted.size)
        assertEquals(emptyList<Kept>(), store.list())
    }

    @Test
    fun `if nobody knows whether it was deleted the entry stays`() = runTest {
        add(1, "Anna")
        instead = { phone.clear(); WriteResult.Failed(IOException()) }

        assertTrue(trash.delete(listOf(1)) is WriteResult.Failed)

        assertEquals(1, trash.entries().size)
    }

    @Test
    fun `whoever is gone already counts as deleted`() = runTest {
        assertEquals(WriteResult.Done(1), trash.delete(listOf(1)))

        assertEquals(emptyList<Kept>(), store.list())
        assertEquals(emptyList<Any>(), deleted)
    }

    @Test
    fun `a contact that cannot be read is not deleted`() = runTest {
        add(1, "Anna")
        isUnreadable = true

        val result = trash.delete(listOf(1)) as WriteResult.Failed

        assertTrue(result.cause is UnreadableContactException)
        assertEquals(emptyList<Any>(), deleted)
    }

    @Test
    fun `an entry whose contact is still there is removed`() = runTest {
        add(1, "Anna")
        store.add(Cause.DELETE, Contact(1, null, null, null, phone.values.toList())).getOrThrow()

        assertEquals(emptyList<TrashEntry>(), trash.entries())
        assertEquals(emptyList<Kept>(), store.list())
    }

    @Test
    fun `an entry of which one part is gone stays`() = runTest {
        listOf(1L, 2L).forEach { add(it, "Anna $it") }
        store.add(Cause.DELETE, Contact(1, null, null, null, phone.values.toList())).getOrThrow()
        phone -= 2

        assertEquals(1, trash.entries().size)
    }

    @Test
    fun `an entry stays if nobody can tell whether its contact is there`() = runTest {
        add(1, "Anna")
        store.add(Cause.DELETE, Contact(1, null, null, null, phone.values.toList())).getOrThrow()
        isUnreadable = true

        assertEquals(1, trash.entries().size)
    }

    @Test
    fun `a damaged file is listed as not readable`() = runTest {
        add(1, "Anna")
        trash.delete(listOf(1))
        val file = store.list().single().file
        file.writeText(file.readText().substringBefore("END:VCARD"))

        val entry = trash.entries().single()

        assertFalse(entry.isReadable)
        assertEquals("", entry.title)
    }

    @Test
    fun `what has expired is not listed`() = runTest {
        add(1, "Anna")
        trash.delete(listOf(1))
        time += Duration.ofDays(30)

        assertEquals(emptyList<TrashEntry>(), trash.entries())
    }

    @Test
    fun `an entry stays if its id belongs to somebody else by now`() = runTest {
        add(1, "Anna")
        trash.delete(listOf(1))
        // Android has numbered the contacts anew.
        add(1, "Ben")

        assertEquals(listOf("Anna"), trash.entries().map { it.title })
    }

    @Test
    fun `an entry stays if its id is in another account by now`() = runTest {
        add(1, "Anna")
        trash.delete(listOf(1))
        add(1, "Anna")
        phone[1] = phone.getValue(1).copy(account = AccountRef("me", "com.example"))

        assertEquals(1, trash.entries().size)
    }
}
