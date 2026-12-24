package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.RawContact
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MergingTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val phone by lazy { MergePhone(File(folder.root, "safety"), TestScope()) }
    private var isTrashFull = false
    private val trashStore by lazy { store("trash") { isTrashFull } }
    private val historyStore by lazy { store("history") { false } }
    private val merging by lazy {
        val trash = Trash(trashStore, load = { ContactRead.Failed }, exists = { it in phone.raws }, deleteUnchanged = { error("not used") }, onProblem = { _, _ -> })
        Merging(phone.pairs, phone.pendingDelete, trash, History(historyStore, onProblem = { _, _ -> }), phone::merge)
    }
    private val keep: RawContact by lazy { phone.raws.getValue(phone.add(phone.name("Anna"), phone.phone("0421 1"))) }
    private val remove: RawContact by lazy { phone.raws.getValue(phone.add(phone.name("Anna"), phone.phone("0421 2"))) }

    private fun store(name: String, isFull: () -> Boolean): CardStore {
        val full = object : OutputStream() {
            override fun write(b: Int) = throw IOException("No space left")
        }
        return CardStore(File(folder.root, name), CardFiles({ it }, { null }, { _, _ -> }, { if (isFull()) full else it }))
    }

    @Test
    fun `merging puts one into the trash and the other into the history`() = runTest {
        assertEquals(WriteResult.Done(keep.id), merging.merge(keep, emptyList(), remove))

        assertEquals(setOf(keep.id), phone.raws.keys)
        assertEquals(listOf(Cause.MERGE to remove.id), trashStore.list().map { it.cause to it.key })
        assertEquals(listOf(Cause.MERGE to keep.id), historyStore.list().map { it.cause to it.key })
    }

    @Test
    fun `without the trash nothing is merged`() = runTest {
        isTrashFull = true

        val result = merging.merge(keep, emptyList(), remove) as WriteResult.Failed

        assertTrue(result.cause is NoTrashException)
        assertEquals(setOf(keep.id, remove.id), phone.raws.keys)
        assertEquals(emptyList<Kept>(), historyStore.list())
    }

    @Test
    fun `a conflict leaves neither`() = runTest {
        listOf(keep, remove)
        phone.edit(remove.id) { it }

        // As it was before that.
        assertEquals(WriteResult.Conflict, merging.merge(keep, emptyList(), remove.copy(version = 1)))

        assertEquals(emptyList<Kept>(), trashStore.list() + historyStore.list())
    }
}
