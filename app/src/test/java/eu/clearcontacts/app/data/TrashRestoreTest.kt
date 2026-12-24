package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class TrashRestoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val phone = FakePhone()
    private val files = CardFiles({ it }, { raw -> raw.rows.firstOrNull { it.mimeType == MimeTypes.PHOTO }?.blob }, { _, _ -> })
    private val store by lazy { CardStore(File(folder.root, "trash"), files) }
    private val historyStore by lazy { CardStore(File(folder.root, "history"), files) }
    private val history by lazy { History(historyStore, onProblem = { _, _ -> }) }
    private val trash by lazy {
        Trash(
            store,
            load = { id -> phone.contacts().firstOrNull { contact -> contact.raws.any { it.id == id } }?.let(ContactRead::Found) ?: ContactRead.Gone },
            deleteUnchanged = { raws -> WriteResult.Done(raws.first().id).also { raws.forEach { phone.raws -= it.id } } },
        )
    }
    private val bulk = BulkActions(
        makeCopy = { reason, _ -> Result.success(phone.copy).also { phone.log += "copy for $reason" } },
        create = phone::create, takesNew = { true }, phone = phone, merging = NoMerging, moving = phone, onProblem = { _, _ -> },
    )
    private val restore by lazy { TrashRestore(store, phone, { phone.accounts }, bulk, history, onProblem = { _, _ -> }) }

    /** Deletes [ids] and gives their entry. */
    private suspend fun deleted(vararg ids: Long): TrashEntry {
        assertTrue(trash.delete(ids.toList()) is WriteResult.Done)
        return trash.entries().first().also { entry -> phone.photoFlow = { files.photos(entry.kept.file, it) } }
    }

    private suspend fun putBack(entry: TrashEntry, target: AccountRef? = null) = restore.putBack(entry, target).getOrThrow()
    private fun raw(id: Long): RawContact = phone.raws.getValue(id)

    @Test
    fun `a deleted contact comes back with photo, favorite and account`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"), phone.photo(3), account = phone.cloud, starred = true)

        val back = putBack(deleted(anna))

        assertEquals(BulkResult(1, emptyList()), back.result)
        val raw = raw(back.firstRawId!!)
        assertNotEquals(anna, raw.id)
        assertEquals(listOf(phone.cloud, true), listOf(raw.account, raw.starred))
        assertEquals("0421 1", phone.number(raw.id))
        assertEquals(phone.photo(3).blob!!.toList(), raw.rows.single { it.mimeType == MimeTypes.PHOTO }.blob!!.dropLast(1))
    }

    @Test
    fun `a namesake with the same number is not changed`() = runTest {
        val gone = phone.add(phone.name("Anna"), phone.phone("0421 1"), phone.photo(3))
        val other = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        val before = raw(other)

        val back = putBack(deleted(gone))

        assertEquals(before, raw(other))
        assertEquals(setOf(other, back.firstRawId), phone.raws.keys)
    }

    @Test
    fun `both parts come back linked with each other`() = runTest {
        val private = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        val work = phone.add(phone.name("Arbeit"), phone.phone("0421 2"), account = phone.cloud)
        phone.join(private, work)

        val back = putBack(deleted(private, work))

        assertEquals(2, back.result.done)
        assertEquals(1, phone.contacts().size)
        assertEquals(listOf("Anna", "Arbeit"), phone.names())
    }

    @Test
    fun `a part that is still there is not created twice`() = runTest {
        val private = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        val work = phone.add(phone.name("Arbeit"), phone.phone("0421 2"))
        phone.join(private, work)
        val before = raw(work)
        val entry = deleted(private, work)
        phone.raws[work] = before

        val back = putBack(entry)

        assertEquals(1, back.result.done)
        assertEquals(setOf(work, back.firstRawId), phone.raws.keys)
        assertEquals("linked again", 1, phone.contacts().size)
        assertEquals(emptyList<Kept>(), store.list())
    }

    @Test
    fun `the entry is gone after that and the history belongs to the new one`() = runTest {
        val anna = phone.add(phone.name("Anna"))
        history.keeping(Cause.EDIT, raw(anna)) { WriteResult.Done(anna) }

        val back = putBack(deleted(anna))

        assertEquals(emptyList<Kept>(), store.list())
        assertEquals(listOf(back.firstRawId), historyStore.list().map { it.key })
    }

    @Test
    fun `what could not be restored stays in the trash alone`() = runTest {
        val private = phone.add(phone.name("Anna"), phone.photo(3))
        val work = phone.add(phone.name("Arbeit"), phone.photo(5))
        phone.join(private, work)
        val entry = deleted(private, work)
        fun isWork(rows: List<DataRow>) = rows.any { it.values[1] == "Arbeit" }
        phone.createResult = { rows -> if (isWork(rows)) WriteResult.Failed(IOException()) else null }

        val back = putBack(entry)

        assertEquals(listOf(1, 1), listOf(back.result.done, back.result.failed.size))
        val left = trash.entries().single()
        assertEquals(listOf(work), left.rawIds)
        assertEquals(entry.cards[1].photo, left.cards.single().photo)
    }

    @Test
    fun `if nothing works the entry stays as it is`() = runTest {
        val entry = deleted(phone.add(phone.name("Anna")))
        phone.createResult = { WriteResult.Failed(IOException()) }

        val back = putBack(entry)

        assertNull(back.firstRawId)
        assertEquals(listOf(entry), trash.entries())
    }

    @Test
    fun `another account can be chosen if the old one is gone`() = runTest {
        val old = AccountRef("old", "com.old")
        val entry = deleted(phone.add(phone.name("Anna"), account = old))

        assertTrue(restore.needsTarget(entry))
        assertNull("not by itself", putBack(entry).firstRawId)
        val back = putBack(entry, target = phone.cloud)

        assertEquals(phone.cloud, raw(back.firstRawId!!).account)
    }

    @Test
    fun `another account can be chosen while the device is locked`() = runTest {
        val entry = deleted(phone.add(phone.name("Anna")))
        phone.isLocked = true

        assertTrue(restore.needsTarget(entry))
        assertEquals(phone.cloud, raw(putBack(entry, target = phone.cloud).firstRawId!!).account)
    }

    @Test
    fun `an account that takes contacts is not replaced`() = runTest {
        val entry = deleted(phone.add(phone.name("Anna")))

        assertFalse(restore.needsTarget(entry))
        assertEquals(phone.device, raw(putBack(entry, target = phone.cloud).firstRawId!!).account)
    }

    @Test
    fun `not while another bulk change is running`() = runTest {
        val entry = deleted(phone.add(phone.name("Anna")))
        val end = CompletableDeferred<Unit>()
        launch { bulk.import(flow { end.await() }, phone.device) {} }
        runCurrent()

        assertTrue(restore.putBack(entry, null).exceptionOrNull() is BulkChangeRunningException)

        assertEquals(1, store.list().size)
        end.complete(Unit)
    }

    @Test
    fun `no safety copy is made`() = runTest {
        putBack(deleted(phone.add(phone.name("Anna"))))

        assertEquals(emptyList<String>(), phone.log.filter { it.startsWith("copy for") })
    }

    @Test
    fun `an entry that is gone cannot be restored once more`() = runTest {
        val entry = deleted(phone.add(phone.name("Anna")))
        putBack(entry)

        assertTrue(restore.putBack(entry, null).isFailure)

        assertEquals(1, phone.raws.size)
    }

    @Test
    fun `deleting for good forgets the history`() = runTest {
        val anna = phone.add(phone.name("Anna"))
        val ben = phone.add(phone.name("Ben"))
        for (id in listOf(anna, ben)) history.keeping(Cause.EDIT, raw(id)) { WriteResult.Done(id) }

        restore.deleteForGood(listOf(deleted(anna)))

        assertEquals(emptyList<Kept>(), store.list())
        assertEquals(listOf(ben), historyStore.list().map { it.key })
    }

    @Test
    fun `without its photo it comes back, and stays in the trash because of that`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.photo(3))
        val entry = deleted(anna)
        phone.createResult = { rows -> if (rows.any { it.mimeType == MimeTypes.PHOTO }) WriteResult.Failed(IllegalArgumentException()) else null }

        val back = putBack(entry)

        assertEquals(listOf("Anna"), back.result.withoutPhoto)
        assertEquals(1, phone.raws.size)
        assertEquals("the only whole photo", entry.cards, trash.entries().single().cards)
    }

    @Test
    fun `a part is not taken for somebody else who has its id by now`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        val entry = deleted(anna)
        val ben = phone.add(phone.name("Ben"), phone.phone("0421 9"))
        phone.raws[anna] = raw(ben).copy(id = anna)
        phone.contactOf[anna] = anna
        phone.raws -= ben

        val back = putBack(entry)

        assertEquals(1, back.result.done)
        assertEquals(setOf("Anna", "Ben"), phone.names().toSet())
    }
}
