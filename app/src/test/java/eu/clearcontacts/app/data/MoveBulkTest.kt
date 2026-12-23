package eu.clearcontacts.app.data

import android.os.DeadObjectException
import android.os.TransactionTooLargeException
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.CallOptions
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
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
    /** Which copy was not needed after each move; null for none. */
    private val tidied = mutableListOf<SafetyCopy?>()
    private val bulk = BulkActions(
        makeCopy = { reason, _ ->
            phone.log += "copy for $reason"
            makeCopy()
        },
        create = phone::create,
        takesNew = { account -> phone.accounts.any { it.ref == account && it.acceptsNew } },
        phone = phone, merging = NoMerging, moving = phone,
        onProblem = { _, _ -> },
        tidyUp = { unneeded, _ -> tidied += unneeded },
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
    fun `the copy goes if nothing was created, and stays if something was, also if that is gone again`() = runTest {
        val id = anna()
        phone.createResult = { WriteResult.Rejected }
        move(id).getOrThrow()
        val seen = phone.raws.getValue(id)
        phone.edit(id) { it.copy(starred = true) }
        bulk.move(listOf(seen), phone.cloud).getOrThrow()
        assertEquals("refused, and changed meanwhile", listOf(phone.copy, phone.copy), tidied)

        tidied.clear()
        phone.createResult = { null }
        phone.deleteResult = { WriteResult.Conflict }
        assertEquals(0, move(id).getOrThrow().done)
        assertTrue("remove" in phone.log)
        phone.deleteResult = { null }
        phone.createResult = { WriteResult.Failed(DeadObjectException()) }
        move(id).getOrThrow()
        phone.createResult = { null }
        assertEquals(1, move(id).getOrThrow().done)

        assertEquals(listOf(null, null, null), tidied)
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

    // --- What Android does to default marks ---

    @Test
    fun `default marks that joining has cleared come back if the move fails, every time`() = runTest {
        val id = phone.add(phone.name("Anna"), default("0421 1"))
        val namesake = phone.add(phone.name("Anna"), default("0421 1"), account = phone.cloud)
        phone.deleteResult = { WriteResult.Conflict }
        repeat(2) {
            val result = move(id).getOrThrow()
            assertEquals(listOf(Failure("Anna", WriteResult.Conflict)), result.failed)
            assertEquals(emptyList<String>(), result.withoutDefault)
            assertEquals(listOf("0421 1"), phone.defaultsOf(id))
            assertEquals(listOf("0421 1"), phone.defaultsOf(namesake))
            assertEquals(2, phone.raws.size)
        }
    }

    @Test
    fun `default marks that cannot be set again are told, for each of them`() = runTest {
        val id = phone.add(phone.name("Anna"), default("0421 1"))
        phone.add(phone.name("Anna"), default("0421 1"), account = phone.cloud)
        phone.updateResult = { _, _ -> WriteResult.Failed(IOException()) }
        phone.deleteResult = { WriteResult.Conflict }
        val result = move(id).getOrThrow()
        assertEquals(1, result.failed.size)
        assertEquals(listOf("Anna", "Anna"), result.withoutDefault)
    }

    @Test
    fun `the default mark of a namesake also comes back if the move works`() = runTest {
        val id = anna()
        val part = phone.add(phone.name("Anna Arbeit"), default("0421 8"))
        phone.join(id, part)
        val namesake = phone.add(phone.name("Anna"), default("0421 1"), account = phone.cloud)

        assertEquals(BulkResult(1, emptyList()), move(id).getOrThrow())

        assertEquals(listOf("0421 8"), phone.defaultsOf(part))
        assertEquals(listOf("0421 1"), phone.defaultsOf(namesake))
    }

    @Test
    fun `a default number that somebody else has chosen meanwhile stays`() = runTest {
        val id = phone.add(phone.name("Anna"), default("0421 1"), phone.phone("0421 2"))
        phone.afterCreate = {
            phone.edit(id) { raw -> raw.copy(rows = raw.rows.map { it.copy(isSuperPrimary = it.values[1] == "0421 2") }) }
        }
        val result = move(id).getOrThrow()
        assertEquals(listOf("0421 2"), phone.defaultsOf(id))
        assertEquals(emptyList<String>(), result.withoutDefault)
    }

    private fun mark(id: Long, number: String?) = phone.edit(id) { raw -> raw.copy(rows = raw.rows.map { it.copy(isSuperPrimary = number != null && it.values[1] == number) }) }

    @Test
    fun `a default number that somebody has chosen in a linked contact meanwhile stays the only one`() = runTest {
        val id = phone.add(phone.name("Anna"), default("0421 1"))
        val part = phone.add(phone.name("Anna Arbeit"), phone.phone("0421 8"))
        phone.join(id, part)
        phone.afterCreate = { mark(part, "0421 8") }

        assertEquals(BulkResult(1, emptyList()), move(id).getOrThrow())

        assertEquals(listOf("0421 8"), phone.defaultsOf(part))
        assertEquals(emptyList<String>(), phone.defaultsOf(phone.moved.getValue(id)))
    }

    @Test
    fun `a default mark that somebody has removed meanwhile is not set again`() = runTest {
        val id = phone.add(phone.name("Anna"), default("0421 1"))
        val part = phone.add(phone.name("Anna Arbeit"), DataRow(0, MimeTypes.EMAIL, mapOf(1 to "a@example.org"), isSuperPrimary = true))
        phone.join(id, part)
        phone.afterCreate = {
            mark(id, null)
            mark(part, null)
        }

        assertEquals(BulkResult(1, emptyList()), move(id).getOrThrow())

        assertEquals(emptyList<String>(), phone.defaultsOf(phone.moved.getValue(id)))
        assertEquals(emptyList<String>(), phone.defaultsOf(part))
    }

    @Test
    fun `cleared default marks of the original are no conflict, and go along`() = runTest {
        val id = phone.add(phone.name("Anna"), default("0421 1"))
        val namesake = phone.add(phone.name("Anna"), default("0421 1"), account = phone.cloud)

        assertEquals(BulkResult(1, emptyList()), move(id).getOrThrow())

        assertEquals(listOf("0421 1"), phone.defaultsOf(phone.moved.getValue(id)))
        assertEquals(listOf("0421 1"), phone.defaultsOf(namesake))
    }

    @Test
    fun `cleared default marks do not hide another change`() = runTest {
        val id = phone.add(phone.name("Anna"), default("0421 1"))
        // Only a namesake makes Android clear them.
        phone.add(phone.name("Anna"), default("0421 1"), account = phone.cloud)
        phone.afterCreate = { phone.edit(id) { it.copy(starred = true) } }
        val result = move(id).getOrThrow()
        assertEquals(listOf(Failure("Anna", WriteResult.Conflict)), result.failed)
        assertEquals(listOf("0421 1"), phone.defaultsOf(id))
        assertTrue(phone.raws.getValue(id).starred)
    }

    @Test
    fun `whoever has nothing to do with it is not named if Android does not answer`() = runTest {
        repeat(5) { phone.add(phone.name("Berta $it"), default("0421 5$it")) }
        val id = phone.add(phone.name("Anna"), default("0421 1"))
        for (result in listOf(WriteResult.Failed(DeadObjectException()), null)) {
            phone.createResult = {
                if (result != null) phone.deadProblem = IOException()
                result
            }
            phone.afterCreate = { phone.deadProblem = IOException() }
            val moved = move(id).getOrThrow()
            phone.deadProblem = null
            assertEquals("the original may have lost it", listOf("Anna"), moved.withoutDefault.distinct())
            assertTrue("said once for all others", moved.hasUncheckedDefaults)
            if (id !in phone.raws) return@runTest
        }
    }

    @Test
    fun `nothing is said about others who can be checked`() = runTest {
        val other = phone.add(phone.name("Berta"), default("0421 5"))
        val id = anna()
        phone.createResult = { WriteResult.Failed(DeadObjectException()) }
        val result = move(id).getOrThrow()
        assertEquals(emptyList<String>(), result.withoutDefault)
        assertFalse(result.hasUncheckedDefaults)
        assertEquals(listOf("0421 5"), phone.defaultsOf(other))
    }

    @Test
    fun `two others whom Android has joined with each other through the new one are separated again`() = runTest {
        val (first, second) = List(2) { phone.add(phone.name("Anna"), phone.phone("0421 1"), account = phone.cloud) }
        val linked = phone.add(phone.name("Praxis"))
        phone.join(second, linked)
        val id = anna()

        assertEquals(BulkResult(1, emptyList()), move(id).getOrThrow())

        assertEquals(setOf(first), phone.linkedWith(first))
        assertEquals("linked before", setOf(second, linked), phone.linkedWith(second))
        assertEquals(1, phone.linkedWith(phone.moved.getValue(id)).size)
    }

    @Test
    fun `two others who stay joined with each other are named`() = runTest {
        val others = List(2) { phone.add(phone.name("Anna"), phone.phone("0421 1"), account = phone.cloud) }
        val id = anna()
        // Only from the new one.
        phone.separateOnly = { rawId -> rawId !in others }

        val result = move(id).getOrThrow()

        assertEquals(1, result.done)
        assertEquals(others.toSet(), phone.linkedWith(others[0]))
        assertEquals(listOf("Anna", "Anna"), result.maybeLinked)
    }

    // --- When nobody can tell any more ---

    @Test
    fun `a new one that a sync has replaced may be there twice`() = runTest {
        val id = anna()
        phone.afterCreate = { phone.replaceId(it) }
        val result = move(id).getOrThrow()
        assertTrue(failsWith(UnclearMoveException::class.java)(result.failed.single().reason))
        assertEquals(listOf("Anna"), result.maybeTwice)
        assertEquals(emptyList<String>(), result.twice)
        assertEquals(2, phone.raws.size)
    }

    @Test
    fun `also if that happens after it was compared`() = runTest {
        val id = anna()
        phone.deleteResult = {
            phone.replaceId(phone.raws.keys.last())
            WriteResult.Conflict
        }
        val result = move(id).getOrThrow()
        assertEquals(listOf(Failure("Anna", WriteResult.Conflict)), result.failed)
        assertEquals(listOf("Anna"), result.maybeTwice)
    }

    @Test
    fun `a namesake who cannot be separated is also told if the move fails`() = runTest {
        val id = anna()
        anna(account = phone.cloud)
        phone.separateResult = WriteResult.Failed(IOException())
        phone.deleteResult = { WriteResult.Conflict }
        val result = move(id).getOrThrow()
        assertEquals(1, result.failed.size)
        assertEquals(listOf("Anna"), result.maybeLinked)
    }

    @Test
    fun `a contact that is too large stays with its photo as it is`() = runTest {
        phone.createResult = { WriteResult.Failed(TransactionTooLargeException()) }
        assertStays(anna(phone.photo(3)), failsWith(TransactionTooLargeException::class.java))
    }

    @Test
    fun `the first difference is told`() = runTest {
        phone.afterCreate = { id -> phone.setNumber(id, "0421 999") }
        val result = move(anna()).getOrThrow()
        assertEquals(MimeTypes.PHONE, ((result.failed.single().reason as WriteResult.Failed).cause as IncompleteMoveException).kind)
    }

    // --- Interrupted ---

    @Test
    fun `each step is noted before the next one`() = runTest {
        val id = anna()
        var atCreate = emptyList<UnfinishedMove>()
        var atDelete = emptyList<UnfinishedMove>()
        phone.createResult = {
            atCreate = phone.unfinished.all()
            null
        }
        phone.deleteResult = {
            atDelete = phone.unfinished.all()
            null
        }
        move(id).getOrThrow()
        assertEquals(listOf(UnfinishedMove(id, null, "com.example")), atCreate)
        assertEquals(listOf(UnfinishedMove(id, phone.moved.getValue(id), "com.example")), atDelete)
        assertEquals(emptyList<UnfinishedMove>(), phone.unfinished.all())
    }

    @Test
    fun `the note goes as well if the move fails, but not if it is killed`() = runTest {
        phone.deleteResult = { WriteResult.Conflict }
        assertStays(anna()) { it == WriteResult.Conflict }
        assertEquals(emptyList<UnfinishedMove>(), phone.unfinished.all())

        phone.afterCreate = { throw CancellationException() }
        val id = phone.raws.keys.single()
        launch { move(id) }.join()
        assertEquals(listOf(id), phone.unfinished.all().map { it.from })
        assertEquals(id, phone.unfinished.findTwice { phone.contacts() }?.move?.from)
    }

    // --- Whatever happens ---

    @Test
    fun `nothing is ever lost without a word`() = runTest {
        val random = Random(15)
        repeat(1_000) { round ->
            phone.raws.clear()
            phone.contactOf.clear()
            fun number(value: String) = if (random.nextInt(2) == 0) default(value) else phone.phone(value)
            // Whoever is called Anna and has this number can be joined by Android.
            val ids = List(5) { index ->
                val name = if (random.nextInt(3) > 0) "Anna" else "Anna $index"
                phone.add(phone.name(name), number(if (random.nextInt(3) > 0) "0421 1" else "0421 2$index"), account = listOf(phone.device, phone.cloud).random(random))
            }
            if (random.nextBoolean()) phone.link(ids.take(2))
            phone.clearDefaultsOf(ids[0])
            if (random.nextBoolean()) phone.keepApart(*ids.toLongArray())
            val fails = { random.nextInt(8) == 0 }
            val failed = WriteResult.Failed(IOException())
            phone.updateResult = { _, _ -> failed.takeIf { fails() } }
            phone.separateResult = failed.takeIf { fails() }
            phone.linkResult = failed.takeIf { fails() }
            phone.removeResult = failed.takeIf { fails() }
            phone.deleteResult = { failed.takeIf { fails() } }
            phone.afterCreate = { if (fails()) phone.replaceId(it) else if (fails()) phone.setNumber(it, "0421 9") }
            val before = phone.raws.toMap()
            val marks = ids.associateWith(phone::defaultsOf)
            val links = ids.associateWith { phone.linkedWith(it) }
            val id = ids.first { before.getValue(it).account == phone.device || it == ids.last() }
            val target = if (before.getValue(id).account == phone.device) phone.cloud else phone.device

            val result = move(id, target = target).getOrThrow()

            val message = "round $round: $result"
            val new = phone.moved.remove(id)
            assertEquals(message, result.done == 1, new != null)
            fun now(old: Long) = if (old == id && new != null) new else old
            for (old in ids) assertEquals(message, phone.number(now(old)), before.getValue(old).rows.first { it.mimeType == MimeTypes.PHONE }.values[1])
            val hasMore = phone.raws.size > ids.size
            assertEquals(message, hasMore, (result.twice + result.maybeTwice).isNotEmpty())
            for (old in ids) if (phone.defaultsOf(now(old)) != marks.getValue(old)) {
                assertTrue("$message: mark of $old", phone.titleOf(now(old)) in result.withoutDefault)
            }
            for (old in ids) {
                val isLinked = phone.linkedWith(now(old)).filter { it in ids.map(::now) }.toSet() == links.getValue(old).map(::now).toSet()
                if (!isLinked) assertTrue("$message: links of $old", old == id && result.withoutLink.isNotEmpty() || id in links.getValue(old) && result.withoutLink.isNotEmpty() || phone.titleOf(now(old)) in result.maybeLinked)
            }
            assertEquals(message, emptyList<UnfinishedMove>(), phone.unfinished.all())
        }
    }
}
