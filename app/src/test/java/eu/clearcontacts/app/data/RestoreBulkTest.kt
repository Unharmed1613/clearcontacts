package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.Difference
import eu.clearcontacts.app.core.MimeTypes
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoreBulkTest {
    private val phone = FakePhone()
    private var makeCopy: () -> Result<SafetyCopy> = { Result.success(phone.copy) }
    private val bulk = BulkActions(
        makeCopy = { reason, keep ->
            phone.log += "copy for $reason, keeping ${keep?.file?.name}"
            makeCopy()
        },
        create = phone::create,
        takesNew = { true },
        phone = phone,
        onProblem = { _, _ -> },
    )

    private suspend fun preview() = phone.compare(phone.copy, withPhotos = true)

    private suspend fun restore(
        chosen: List<Difference>, target: AccountRef? = null, stop: MutableStateFlow<Boolean> = MutableStateFlow(false), onProgress: (Int) -> Unit = {},
    ) = bulk.restore(chosen, phone.copy, target, stop, onProgress)

    private fun photoOf(id: Long): DataRow? = phone.raws.getValue(id).rows.firstOrNull { it.mimeType == MimeTypes.PHOTO }

    @Test
    fun `after deleting, editing and separating everything is as before`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"), phone.photo(3), starred = true)
        val work = phone.add(phone.name("Anna Arbeit"), phone.phone("0421 2"), account = phone.cloud)
        val ben = phone.add(phone.name("Ben"), phone.phone("0421 3"))
        val carl = phone.add(phone.name("Carl"), phone.phone("0421 4"), phone.photo(5))
        phone.join(anna, work)
        phone.takeCopy()
        phone.raws -= anna
        phone.setNumber(ben, "0421 999")
        phone.edit(ben) { it.copy(starred = true, rows = it.rows + phone.photo(9).copy(id = 900)) }
        phone.edit(carl) { it.copy(rows = it.rows.filter { row -> row.mimeType != MimeTypes.PHOTO }) }
        val new = phone.add(phone.name("Neu"), phone.phone("0421 5"))

        val result = restore(preview().offered).getOrThrow()

        assertEquals(BulkResult(3, emptyList()), result)
        assertEquals(emptyList<Difference>(), preview().diff.differences)
        val again = phone.raws.values.single { it.rows.first().values[1] == "Anna" }
        assertTrue("a Favorite again", again.starred)
        assertEquals("linked again", phone.contactOf[work], phone.contactOf[again.id])
        assertEquals(phone.photo(3).blob!!.toList(), photoOf(again.id)!!.blob!!.toList())
        assertEquals(null, photoOf(ben))
        assertEquals("0421 5", phone.number(new))
    }

    @Test
    fun `only the chosen contacts are written`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        val ben = phone.add(phone.name("Ben"), phone.phone("0421 2"))
        phone.takeCopy()
        listOf(anna, ben).forEach { id -> phone.edit(id) { it.copy(rows = it.rows + phone.phone("0421 $id$id").copy(id = 900 + id)) } }

        restore(preview().offered.take(1)).getOrThrow()

        assertEquals(listOf(2, 3), listOf(anna, ben).map { phone.raws.getValue(it).rows.size })
    }

    @Test
    fun `makes a new copy first, which spares the one in use`() = runTest {
        phone.setNumber(phone.add(phone.name("Anna"), phone.phone("0421 1")).also { phone.takeCopy() }, "0421 9")

        restore(preview().offered) { phone.log += "progress $it" }

        assertEquals(listOf("copy for RESTORE, keeping copy", "progress 0", "update", "progress 1"), phone.log)
    }

    @Test
    fun `writes nothing without a safety copy or a comparison`() = runTest {
        phone.setNumber(phone.add(phone.name("Anna"), phone.phone("0421 1")).also { phone.takeCopy() }, "0421 9")
        val chosen = preview().offered
        val full = IOException("full")
        makeCopy = { Result.failure(full) }
        assertEquals(full, restore(chosen).exceptionOrNull())

        makeCopy = { Result.success(phone.copy) }
        phone.compareProblem = IOException("gone")
        assertTrue(restore(chosen).exceptionOrNull() is ComparisonFailedException)

        assertFalse("update" in phone.log)
    }

    @Test
    fun `a contact changed after the preview is not overwritten`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        val ben = phone.add(phone.name("Ben"), phone.phone("0421 2"))
        val gone = phone.add(phone.name("Weg"), phone.phone("0421 3"))
        phone.takeCopy()
        listOf(anna, ben, gone).forEach { phone.setNumber(it, "0421 9$it") }
        val chosen = preview().offered
        phone.setNumber(anna, "0421 777")
        phone.edit(ben) { it }
        phone.raws -= gone

        val result = restore(chosen).getOrThrow()

        assertEquals(listOf("Anna", "Weg"), result.failed.map { it.title })
        assertTrue(result.failed.all { it.reason == WriteResult.Conflict })
        assertEquals("0421 777", phone.number(anna))
        assertEquals("only another version of the same", "0421 2", phone.number(ben))
        assertFalse("not created either", "create" in phone.log)
    }

    @Test
    fun `a missing contact that came back is not created twice`() = runTest {
        phone.raws -= phone.add(phone.name("Anna"), phone.phone("0421 1")).also { phone.takeCopy() }
        val chosen = preview().offered
        phone.add(phone.name("Anna"), phone.phone("0421 1"))

        assertEquals(listOf(Failure("Anna", WriteResult.Conflict)), restore(chosen).getOrThrow().failed)
        assertEquals(listOf("Anna"), phone.names())
    }

    @Test
    fun `stops between two contacts`() = runTest {
        val ids = (1..5).map { phone.add(phone.name("Name $it"), phone.phone("0421 $it")) }
        phone.takeCopy()
        ids.forEach { phone.setNumber(it, "0421 9$it") }
        val stop = MutableStateFlow(false)

        val result = restore(preview().offered, stop = stop) { if (it == 2) stop.value = true }

        assertEquals(BulkResult(2, emptyList(), end = BulkEnd.Stopped), result.getOrThrow())
        assertEquals(3, preview().offered.size)
    }

    @Test
    fun `while the device is locked missing contacts need another account, and the others are restored`() = runTest {
        val gone = (1..25).map { phone.add(phone.name("Weg $it"), phone.phone("0421 $it")) }
        val changed = phone.add(phone.name("Anna"), phone.phone("0421 100"))
        phone.takeCopy()
        phone.raws -= gone.toSet()
        phone.setNumber(changed, "0421 9")
        phone.isLocked = true

        val without = restore(preview().offered).getOrThrow()
        assertEquals(1, without.done)
        assertEquals(25, without.failed.count { it.reason == WriteResult.DeviceLocked })
        assertEquals(BulkEnd.Complete, without.end)
        assertEquals("not moved silently", listOf("Anna"), phone.names())

        val with = restore(preview().offered, target = phone.cloud).getOrThrow()
        assertEquals(25, with.done)
        assertEquals(25, phone.raws.values.count { it.account == phone.cloud })
    }

    @Test
    fun `the other account is not used as long as the device takes contacts`() = runTest {
        phone.raws -= phone.add(phone.name("Anna"), phone.phone("0421 1")).also { phone.takeCopy() }

        restore(preview().offered, target = phone.cloud).getOrThrow()

        assertEquals(phone.device, phone.raws.values.single().account)
    }

    @Test
    fun `an account that is gone is a reason of its own, one that is read-only is not offered`() = runTest {
        val gone = phone.add(phone.name("Alt"), phone.phone("0421 1"), account = AccountRef("old", "com.example"))
        val kept = phone.add(phone.name("Fest"), phone.phone("0421 2"), account = phone.readOnly)
        phone.takeCopy()
        phone.raws -= gone
        phone.setNumber(kept, "0421 9")

        val preview = preview()
        assertEquals(1, preview.notWritable)
        assertEquals(1, preview.offered.size)
        val failure = restore(preview.offered).getOrThrow().failed.single()

        assertTrue((failure.reason as WriteResult.Failed).cause is AccountGoneException)
        assertFalse("create" in phone.log)
    }

    @Test
    fun `a photo that cannot be used does not cost the rest`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"), phone.photo(3))
        val ben = phone.add(phone.name("Ben"), phone.phone("0421 2"), phone.photo(5))
        phone.takeCopy()
        phone.raws -= anna
        phone.setNumber(ben, "0421 9")
        phone.edit(ben) { it.copy(rows = it.rows.filter { row -> row.mimeType != MimeTypes.PHOTO }) }
        val noPicture = WriteResult.Failed(IllegalArgumentException())
        phone.createResult = { rows -> noPicture.takeIf { rows.any { it.blob != null } } }
        phone.updateResult = { _, changes -> noPicture.takeIf { changes.toString().contains(MimeTypes.PHOTO) } }

        val result = restore(preview().offered).getOrThrow()

        assertEquals(BulkResult(2, emptyList(), withoutPhoto = listOf("Anna", "Ben")), result)
        assertEquals("0421 2", phone.number(ben))
    }

    @Test
    fun `a copy that breaks off ends it, and the wrong photo is never used`() = runTest {
        val ids = (1..3).map { phone.add(phone.name("Name $it"), phone.phone("0421 $it"), phone.photo(it)) }
        phone.takeCopy()
        phone.raws -= ids.toSet()
        phone.photoFlow = {
            flow {
                emit(0 to phone.photo(8).blob!!)
                throw IOException("gone")
            }
        }

        val result = restore(preview().offered).getOrThrow()

        assertEquals(BulkResult(1, emptyList(), withoutPhoto = listOf("Name 1"), end = BulkEnd.Unreadable), result)
        assertEquals(null, photoOf(phone.raws.keys.single()))
    }

    @Test
    fun `a link that cannot be restored is named`() = runTest {
        val anna = phone.add(phone.name("Anna"))
        val work = phone.add(phone.name("Anna Arbeit"))
        phone.join(anna, work)
        phone.takeCopy()
        phone.contactOf[work] = work
        phone.linkResult = WriteResult.Conflict

        val result = restore(preview().offered.take(1)).getOrThrow()

        assertEquals(BulkResult(1, emptyList(), withoutLink = listOf("Anna")), result)
        assertFalse("nothing else to write", "update" in phone.log)
    }

    @Test
    fun `without access it ends at once`() = runTest {
        val ids = (1..5).map { phone.add(phone.name("Name $it"), phone.phone("0421 $it")) }
        phone.takeCopy()
        ids.forEach { phone.setNumber(it, "0421 9$it") }
        val reason = WriteResult.Failed(SecurityException())
        phone.updateResult = { _, _ -> reason }

        assertEquals(BulkResult(0, emptyList(), end = BulkEnd.Refused(reason)), restore(preview().offered).getOrThrow())
    }
}
