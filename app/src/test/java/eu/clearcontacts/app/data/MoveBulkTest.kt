package eu.clearcontacts.app.data

import android.os.DeadObjectException
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.CallOptions
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveBulkTest {
    private val phone = FakePhone()
    private var makeCopy: suspend () -> Result<SafetyCopy> = { Result.success(phone.copy) }
    private val bulk = BulkActions(
        makeCopy = { reason, _, _ ->
            phone.log += "copy for $reason"
            makeCopy()
        },
        create = phone::create,
        takesNew = { account -> phone.accounts.any { it.ref == account && it.acceptsNew } },
        phone = phone, merging = NoMerging, moving = phone,
        onProblem = { _, _ -> },
    )

    private suspend fun move(
        vararg ids: Long, target: AccountRef = phone.cloud, stop: MutableStateFlow<Boolean> = MutableStateFlow(false), onProgress: (Int) -> Unit = {},
    ) = bulk.move(ids.map(phone.raws::getValue), target, stop, onProgress)

    private fun anna(vararg more: DataRow, account: AccountRef = phone.device, starred: Boolean = false) =
        phone.add(phone.name("Anna"), phone.phone("0421 1"), *more, account = account, starred = starred)

    private fun default(number: String) = phone.phone(number).copy(isPrimary = true, isSuperPrimary = true)
    private fun new(target: AccountRef = phone.cloud): RawContact = phone.raws.values.single { it.account == target }

    /** The move of [id] has failed, and everything is as before. */
    private suspend fun assertStays(id: Long, reason: (WriteResult) -> Boolean) {
        val before = phone.raws.toMap()
        val result = move(id).getOrThrow()
        assertEquals(0, result.done)
        assertEquals(listOf("Anna"), result.failed.map { it.title })
        assertTrue("${result.failed}", reason(result.failed.single().reason))
        assertEquals(before, phone.raws)
        assertEquals(emptyList<String>(), result.twice)
        assertEquals(emptyMap<Long, Long>(), phone.moved)
        assertEquals(emptySet<Long>(), phone.protected)
    }

    private fun failsWith(type: Class<out Exception>): (WriteResult) -> Boolean = { it is WriteResult.Failed && type.isInstance(it.cause) }

    // --- When everything works ---

    @Test
    fun `everything goes along, in the right order`() = runTest {
        val id = anna(phone.photo(3), DataRow(0, MimeTypes.NOTE, mapOf(1 to "Text")), starred = true)
        phone.edit(id) { it.copy(calls = CallOptions("content://ring", toVoicemail = true)) }

        assertEquals(BulkResult(1, emptyList()), move(id).getOrThrow())

        assertEquals(listOf("copy for MOVE", "create", "delete", "photo written"), phone.log)
        val new = phone.raws.values.single()
        assertEquals(phone.cloud, new.account)
        assertTrue(new.starred)
        assertEquals(CallOptions("content://ring", toVoicemail = true), new.calls)
        assertEquals(listOf("Anna", "0421 1", null, "Text"), new.rows.filter { it.mimeType != MimeTypes.GROUP }.sortedBy { it.id }.map { it.values[1] })
        assertEquals("whoever refers to it", mapOf(id to new.id), phone.moved)
        assertEquals(emptySet<Long>(), phone.protected)
    }

    @Test
    fun `the photo counts as the same when restoring`() = runTest {
        val id = anna(phone.photo(3))
        val before = phone.photo(phone.raws.getValue(id))!!.stored
        move(id).getOrThrow()
        assertTrue(phone.photo(new())!!.isSame(before))
    }

    @Test
    fun `groups and rows of other apps stay behind`() = runTest {
        val id = anna(DataRow(0, MimeTypes.GROUP, mapOf(1 to "77")), DataRow(0, "vnd.example/x", mapOf(1 to "x")))
        assertEquals(1, move(id).getOrThrow().done)
        assertEquals("the group is one of the new account", listOf("1"), new().rows.filter { it.mimeType !in listOf(MimeTypes.NAME, MimeTypes.PHONE) }.map { it.values[1] })
    }

    @Test
    fun `the default number stays the default one`() = runTest {
        val id = phone.add(phone.name("Anna"), phone.phone("0421 1"), default("0421 2"))
        assertEquals(BulkResult(1, emptyList()), move(id).getOrThrow())
        assertEquals("0421 2", new().rows.single { it.isSuperPrimary }.values[1])
    }

    @Test
    fun `a default number that is lost is told`() = runTest {
        val id = phone.add(phone.name("Anna"), default("0421 2"))
        phone.updateResult = { _, _ -> WriteResult.Failed(IOException()) }
        assertEquals(BulkResult(1, emptyList(), withoutDefault = listOf("Anna")), move(id).getOrThrow())
    }

    @Test
    fun `a sync since the preview does not matter`() = runTest {
        val id = anna()
        val seen = phone.raws.getValue(id)
        phone.edit(id) { it.copy(sourceId = "new") }
        assertEquals(1, bulk.move(listOf(seen), phone.cloud).getOrThrow().done)
    }

    // --- Links ---

    @Test
    fun `the new part takes the place of the old one`() = runTest {
        val id = anna()
        val other = phone.add(phone.name("Anna Arbeit"), default("0421 9"), account = phone.cloud)
        val third = phone.add(phone.name("Anna Verein"), account = phone.device)
        phone.join(id, other, third)

        assertEquals(BulkResult(1, emptyList()), move(id).getOrThrow())

        val new = phone.moved.getValue(id)
        assertEquals(setOf(new, other, third), phone.linkedWith(new))
        assertTrue("its default number stays", phone.raws.getValue(other).rows.any { it.isSuperPrimary })
    }

    @Test
    fun `several parts move one after the other and stay together`() = runTest {
        val first = anna()
        val second = phone.add(phone.name("Anna Arbeit"), account = AccountRef("b", "com.example"))
        phone.join(first, second)
        val tried = mutableListOf<Int>()

        val accounts = phone.accounts + AccountInfo(AccountRef("b", "com.example"), AccountKind.SYNCED, "b", writable = true, acceptsNew = true)
        phone.moreAccounts = accounts.takeLast(1)
        assertEquals(BulkResult(2, emptyList()), move(first, second) { tried += it }.getOrThrow())

        assertEquals(listOf(0, 1, 2), tried)
        assertEquals(1, phone.log.count { it.startsWith("copy") })
        assertEquals(phone.moved.values.toSet(), phone.linkedWith(phone.moved.getValue(first)))
        assertEquals(2, phone.raws.size)
    }

    @Test
    fun `a namesake whom Android has joined is separated again`() = runTest {
        val id = anna()
        val namesake = anna(account = phone.cloud)
        val friend = phone.add(phone.name("Berta"))
        phone.join(namesake, friend)

        assertEquals(BulkResult(1, emptyList()), move(id).getOrThrow())

        val new = phone.moved.getValue(id)
        assertEquals(setOf(new), phone.linkedWith(new))
        assertEquals(setOf(namesake, friend), phone.linkedWith(namesake))
    }

    @Test
    fun `also from the original, if the move fails after that`() = runTest {
        val id = anna()
        val namesake = anna(account = phone.cloud)
        phone.deleteResult = { WriteResult.Conflict }
        assertStays(id) { it == WriteResult.Conflict }
        assertEquals(setOf(id), phone.linkedWith(id))
        assertEquals(setOf(namesake), phone.linkedWith(namesake))
    }

    @Test
    fun `a namesake who cannot be separated is told`() = runTest {
        val id = anna()
        anna(account = phone.cloud)
        phone.separateResult = WriteResult.Failed(IOException())
        assertEquals(BulkResult(1, emptyList(), maybeLinked = listOf("Anna")), move(id).getOrThrow())
    }

    @Test
    fun `a link that cannot be renewed is told`() = runTest {
        val id = anna()
        val other = phone.add(phone.name("Arbeit"), account = phone.cloud)
        phone.join(id, other)
        phone.linkResult = WriteResult.Failed(IOException())
        phone.afterCreate = { phone.contactOf[it] = 1000 + it }
        assertEquals(BulkResult(1, emptyList(), withoutLink = listOf("Anna")), move(id).getOrThrow())
    }

    // --- When something fails ---

    @Test
    fun `without a safety copy nothing is moved`() = runTest {
        val id = anna()
        makeCopy = { Result.failure(IOException("full")) }
        assertTrue(move(id).exceptionOrNull() is IOException)
        assertEquals(listOf("copy for MOVE"), phone.log)
        assertEquals(setOf(id), phone.raws.keys)
    }

    @Test
    fun `only one bulk change at a time`() = runTest {
        val id = anna()
        val goOn = CompletableDeferred<Unit>()
        makeCopy = { goOn.await(); Result.success(phone.copy) }
        val first = launch { move(id).getOrThrow() }
        testScheduler.runCurrent()
        assertTrue(move(id).exceptionOrNull() is BulkChangeRunningException)
        goOn.complete(Unit)
        first.join()
        assertEquals(1, phone.raws.size)
    }

    @Test
    fun `the original stays if creating fails`() = runTest {
        phone.createResult = { WriteResult.Failed(IOException()) }
        assertStays(anna(), failsWith(IOException::class.java))
        assertFalse("delete" in phone.log)
    }

    @Test
    fun `a refused photo stops the move instead of being left out`() = runTest {
        phone.createResult = { rows -> if (rows.any { it.mimeType == MimeTypes.PHOTO }) WriteResult.Failed(IllegalArgumentException("Not a picture")) else null }
        assertStays(anna(phone.photo(3)), failsWith(IllegalArgumentException::class.java))
        assertEquals("not tried without it", 1, phone.log.count { it == "create" })
    }

    @Test
    fun `nobody knows whether it was created if the provider dies`() = runTest {
        val id = anna()
        phone.createResult = { WriteResult.Failed(DeadObjectException()) }
        val result = move(id).getOrThrow()
        assertTrue(failsWith(UnclearMoveException::class.java)(result.failed.single().reason))
        assertTrue(id in phone.raws)
    }

    @Test
    fun `the new one goes if it cannot be read back`() = runTest {
        val id = anna()
        phone.readProblem = { if (it == id) null else IOException() }
        assertStays(id, failsWith(IOException::class.java))
        assertEquals(listOf("create", "remove"), phone.log.drop(1))
    }

    @Test
    fun `the new one goes if it is not like the original`() = runTest {
        phone.afterCreate = { id -> phone.setNumber(id, "0421 999") }
        assertStays(anna(), failsWith(IncompleteMoveException::class.java))
        assertFalse("delete" in phone.log)
    }

    @Test
    fun `the new one goes if the star or the photo is lost`() = runTest {
        val id = anna(phone.photo(3), starred = true)
        phone.afterCreate = { new -> phone.edit(new) { it.copy(starred = false) } }
        assertStays(id, failsWith(IncompleteMoveException::class.java))
        phone.afterCreate = { new -> phone.edit(new) { raw -> raw.copy(rows = raw.rows.filter { it.mimeType != MimeTypes.PHOTO }) } }
        assertStays(id, failsWith(IncompleteMoveException::class.java))
    }

    @Test
    fun `whoever was edited since the preview stays`() = runTest {
        val id = anna()
        val seen = phone.raws.getValue(id)
        phone.setNumber(id, "0421 2")
        val result = bulk.move(listOf(seen), phone.cloud).getOrThrow()
        assertEquals(listOf(Failure("Anna", WriteResult.Conflict)), result.failed)
        assertEquals(listOf("copy for MOVE"), phone.log)
        assertEquals("0421 2", phone.number(id))
    }

    @Test
    fun `whoever is edited while being moved stays, with the edit`() = runTest {
        val id = anna()
        phone.afterCreate = { phone.setNumber(id, "0421 2") }
        val result = move(id).getOrThrow()
        assertEquals(listOf(Failure("Anna", WriteResult.Conflict)), result.failed)
        assertEquals(setOf(id), phone.raws.keys)
        assertEquals("0421 2", phone.number(id))
    }

    @Test
    fun `whoever is about to be deleted is left out`() = runTest {
        val id = anna()
        phone.hidden += id
        assertStays(id) { it == WriteResult.Conflict }
        assertFalse("create" in phone.log)
    }

    @Test
    fun `nobody can ask for deleting either of them meanwhile`() = runTest {
        val id = anna()
        var seen = emptySet<Long>()
        phone.deleteResult = {
            seen = phone.protected.toSet()
            null
        }
        move(id).getOrThrow()
        assertEquals(setOf(id, phone.moved.getValue(id)), seen)
    }

    @Test
    fun `the new one goes if the original cannot be deleted`() = runTest {
        phone.deleteResult = { WriteResult.Failed(IOException()) }
        assertStays(anna(), failsWith(IOException::class.java))
        assertEquals(listOf("create", "delete", "remove"), phone.log.drop(1))
    }

    @Test
    fun `the new one stays if the original is gone after all`() = runTest {
        val id = anna()
        phone.deleteResult = {
            phone.raws -= id
            WriteResult.Failed(DeadObjectException())
        }
        assertEquals(BulkResult(1, emptyList()), move(id).getOrThrow())
        assertEquals(phone.cloud, phone.raws.values.single().account)
    }

    @Test
    fun `the only one is never removed, also not if somebody else has deleted the original`() = runTest {
        val id = anna()
        phone.afterCreate = { phone.raws -= id }
        assertEquals(1, move(id).getOrThrow().done)
        assertEquals(phone.cloud, phone.raws.values.single().account)
    }

    @Test
    fun `a copy that was not checked is no success, but stays if it is the only one`() = runTest {
        val id = anna()
        phone.afterCreate = { phone.raws -= id }
        phone.readProblem = { if (it == id) null else IOException() }
        val result = move(id).getOrThrow()
        assertEquals(0, result.done)
        assertTrue(failsWith(UnclearMoveException::class.java)(result.failed.single().reason))
        assertEquals("there is only one", emptyList<String>(), result.twice)
        assertEquals(phone.cloud, phone.raws.values.single().account)
    }

    @Test
    fun `both stay if nobody knows whether the original is gone`() = runTest {
        val id = anna()
        phone.deleteResult = { WriteResult.Failed(DeadObjectException()) }
        phone.existsProblem = IOException()
        val result = move(id).getOrThrow()
        assertEquals(0, result.done)
        assertTrue(failsWith(UnclearMoveException::class.java)(result.failed.single().reason))
        assertEquals(listOf("Anna"), result.twice)
        assertEquals(2, phone.raws.size)
    }

    @Test
    fun `whoever is there twice is named`() = runTest {
        val id = anna()
        phone.deleteResult = { WriteResult.Conflict }
        phone.removeResult = WriteResult.Failed(IOException())
        val result = move(id).getOrThrow()
        assertEquals(listOf(Failure("Anna", WriteResult.Conflict)), result.failed)
        assertEquals(listOf("Anna"), result.twice)
        assertEquals(2, phone.raws.size)
    }

    @Test
    fun `whoever is there twice is also named if all others would fail as well`() = runTest {
        val id = anna()
        phone.deleteResult = { WriteResult.Failed(SecurityException()) }
        phone.removeResult = WriteResult.Failed(SecurityException())
        val result = move(id).getOrThrow()
        assertTrue(result.end is BulkEnd.Refused)
        assertEquals(listOf("Anna"), result.twice)
    }

    @Test
    fun `stops between two`() = runTest {
        val ids = List(3) { phone.add(phone.name("Anna $it")) }
        val stop = MutableStateFlow(false)
        val result = move(*ids.toLongArray(), stop = stop) { if (it == 1) stop.value = true }.getOrThrow()
        assertEquals(BulkResult(1, emptyList(), end = BulkEnd.Stopped), result)
        assertEquals(listOf(phone.device, phone.device, phone.cloud), phone.raws.values.map { it.account })
    }

    @Test
    fun `the locked device takes nobody, and one refusal is enough`() = runTest {
        val ids = List(3) { phone.add(phone.name("Anna $it"), account = phone.cloud) }
        phone.isLocked = true
        val result = move(*ids.toLongArray(), target = phone.device).getOrThrow()
        assertEquals(BulkResult(0, emptyList(), end = BulkEnd.Refused(WriteResult.DeviceLocked)), result)
        assertEquals(ids, phone.raws.keys.toList())
        assertEquals(1, phone.log.count { it == "create" })
    }

    @Test
    fun `an account that takes no changes keeps its contacts`() = runTest {
        assertStays(anna(account = phone.readOnly), failsWith(ReadOnlySourceException::class.java))
        assertFalse("create" in phone.log)
    }

    @Test
    fun `nobody moves to where they are, or without anything to move`() = runTest {
        assertStays(anna(account = phone.cloud), failsWith(IllegalArgumentException::class.java))
        val empty = phone.add(DataRow(0, "vnd.example/x", mapOf(1 to "x")))
        assertEquals(1, move(empty).getOrThrow().failed.size)
        assertTrue(empty in phone.raws)
        assertNull(phone.moved[empty])
    }
}
