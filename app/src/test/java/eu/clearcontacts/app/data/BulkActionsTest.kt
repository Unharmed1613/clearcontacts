package eu.clearcontacts.app.data

import android.os.TransactionTooLargeException
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Card
import eu.clearcontacts.app.core.CardMeta
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import java.io.File
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BulkActionsTest {
    private val target = AccountRef("me", "com.example")
    private val copy = SafetyCopy(File("copy"), Instant.EPOCH, Reason.IMPORT, 1)
    private val log = mutableListOf<String>()
    private val written = mutableListOf<Pair<AccountRef, List<DataRow>>>()
    private var takesNew = true

    /** Which copy was not needed after each Bulk change; null for none. */
    private val tidied = mutableListOf<SafetyCopy?>()
    private var accountsProblem: Exception? = null

    private fun name(name: String) = DataRow(0, MimeTypes.NAME, mapOf(1 to name))
    private fun photo(size: Int = 3) = DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = ByteArray(size))
    private fun card(name: String, vararg more: DataRow) = Card(listOf(name(name)) + more, meta = null)
    private fun cards(count: Int) = (1..count).map { card("$it") }.asFlow()

    private fun bulk(
        makeCopy: suspend (Reason) -> Result<SafetyCopy> = { Result.success(copy) },
        openCopy: SafetyCopy? = null,
        create: (List<DataRow>) -> WriteResult = { WriteResult.Done(1) },
    ) = BulkActions(
        makeCopy = { reason, _ -> makeCopy(reason).also { log += "copy for $reason" } },
        create = { account, rows, _ ->
            log += "write ${rows.first().values[1]}"
            create(rows).also { if (it is WriteResult.Done) written += account to rows }
        },
        takesNew = { accountsProblem?.let { throw it } ?: takesNew },
        phone = FakePhone(),
        merging = NoMerging, moving = FakePhone(),
        onProblem = { _, _ -> },
        tidyUp = { unneeded, _ -> tidied += unneeded },
        openCopy = { openCopy },
    )

    @Test
    fun `copies first and then writes one contact after the other`() = runTest {
        val result = bulk().import(cards(2), target) { log += "progress $it" }

        assertEquals(BulkResult(2, emptyList()), result.getOrThrow())
        assertEquals(listOf("copy for IMPORT", "progress 0", "write 1", "progress 1", "write 2", "progress 2"), log)
        assertEquals(listOf(target, target), written.map { it.first })
    }

    @Test
    fun `writes nothing without a safety copy`() = runTest {
        val problem = IOException("full")

        val result = bulk(makeCopy = { Result.failure(problem) }).import(cards(2), target) { log += "progress $it" }

        assertEquals(problem, result.exceptionOrNull())
        assertEquals(listOf("copy for IMPORT"), log)
    }

    @Test
    fun `a copy is not kept for an import that surely changed nothing`() = runTest {
        val refusals = listOf(WriteResult.Rejected, WriteResult.DeviceLocked, WriteResult.Failed(SecurityException()), WriteResult.Failed(TransactionTooLargeException()))
        refusals.forEach { refusal -> bulk { refusal }.import(cards(2), target) {}.getOrThrow() }
        assertEquals(refusals.map { copy }, tidied)

        tidied.clear()
        val stop = MutableStateFlow(false)
        bulk().import(cards(2), target, stop) { stop.value = true }.getOrThrow()
        bulk().import(flow { throw IOException("gone") }, target) {}.getOrThrow()
        assertEquals("stopped before the first one, or nothing to read", listOf(copy, copy), tidied)
        assertEquals(0, written.size)
    }

    @Test
    fun `a copy is kept if anything was written, or if nobody knows`() = runTest {
        bulk { if (it.first().values[1] == "1") WriteResult.Done(1) else WriteResult.Rejected }.import(cards(3), target) {}.getOrThrow()
        bulk { WriteResult.Failed(IllegalStateException("provider died")) }.import(cards(1), target) {}.getOrThrow()

        assertEquals(listOf(null, null), tidied)
    }

    @Test
    fun `a copy that the user is looking at is kept, also if nothing was changed`() = runTest {
        bulk(openCopy = copy) { WriteResult.Rejected }.import(cards(1), target) {}.getOrThrow()

        assertEquals(listOf(null), tidied)
    }

    @Test
    fun `names whose photo was compressed further`() = runTest {
        val result = bulk { WriteResult.Done(1, hasLighterPhoto = it.first().values[1] == "2") }.import(cards(3), target) {}

        assertEquals(BulkResult(3, emptyList(), withLighterPhoto = listOf("2")), result.getOrThrow())
    }

    @Test
    fun `names what failed and goes on`() = runTest {
        val failure = WriteResult.Failed(IllegalStateException())

        val result = bulk { if (it.first().values[1] == "2") failure else WriteResult.Done(1) }.import(cards(3), target) {}

        assertEquals(BulkResult(2, listOf(Failure("2", failure))), result.getOrThrow())
    }

    @Test
    fun `what a foreign file claims is ignored`() = runTest {
        val foreign = Card(listOf(name("Anna")), CardMeta(AccountRef("other", "com.other"), starred = true, linkGroup = "1", rawId = 7))

        bulk().import(flowOf(foreign, foreign), target) {}.getOrThrow()

        assertEquals(List(2) { target to listOf(name("Anna")) }, written)
    }

    @Test
    fun `a photo that cannot be used does not cost the contact`() = runTest {
        val broken = card("Zwei", photo())
        val cards = flowOf(card("Eins").copy(photoDropped = true), broken, card("Drei", photo(9)), card("Vier", photo(9)).copy(photoDropped = true))

        val result = bulk { rows -> if (rows.any { it.blob?.size == 3 }) WriteResult.Failed(IllegalArgumentException()) else WriteResult.Done(1) }.import(cards, target) {}

        assertEquals(BulkResult(4, emptyList(), withoutPhoto = listOf("Eins", "Zwei")), result.getOrThrow())
        assertEquals(listOf(name("Zwei")), written[1].second)
    }

    @Test
    fun `nothing is created twice if it is unclear whether the first attempt worked`() = runTest {
        val unclear = WriteResult.Failed(IllegalStateException("provider died"))

        val result = bulk { unclear }.import(flowOf(card("Eins", photo())), target) {}

        assertEquals(1, result.getOrThrow().failed.size)
        assertEquals(1, log.count { it == "write Eins" })
    }

    @Test
    fun `a card with nothing but an unusable photo does not become an empty contact`() = runTest {
        val result = bulk { WriteResult.Failed(IllegalArgumentException()) }.import(flowOf(Card(listOf(photo()), null)), target) {}

        assertEquals(listOf(""), result.getOrThrow().failed.map { it.title })
        assertEquals(2, log.size)
    }

    @Test
    fun `stops between two contacts`() = runTest {
        val stop = MutableStateFlow(false)

        val result = bulk().import(cards(5), target, stop) { if (it == 2) stop.value = true }

        assertEquals(BulkResult(2, emptyList(), end = BulkEnd.Stopped), result.getOrThrow())
        assertEquals(2, written.size)
    }

    @Test
    fun `stopping during the safety copy cancels it and writes nothing`() = runTest {
        val stop = MutableStateFlow(false)
        val copying = CompletableDeferred<Unit>()
        val running = async {
            bulk(makeCopy = {
                copying.complete(Unit)
                awaitCancellation()
            }).import(cards(5), target, stop) { log += "progress" }
        }
        copying.await()
        stop.value = true

        assertEquals(BulkResult(0, emptyList(), end = BulkEnd.Stopped), running.await().getOrThrow())
        assertEquals(emptyList<String>(), log)
    }

    @Test
    fun `stops at once if the device is locked, the permission is gone or the account takes nothing any more`() = runTest {
        takesNew = false
        listOf(WriteResult.DeviceLocked, WriteResult.Rejected, WriteResult.Failed(SecurityException())).forEach { reason ->
            log.clear()
            written.clear()

            val result = bulk { if (it.first().values[1] == "3") reason else WriteResult.Done(1) }.import(cards(1_000), target) {}

            assertEquals(BulkResult(2, emptyList(), end = BulkEnd.Refused(reason)), result.getOrThrow())
            assertEquals(3, log.count { it.startsWith("write") })
        }
    }

    @Test
    fun `one contact that an account does not take is no reason to stop`() = runTest {
        val result = bulk { if (it.first().values[1] == "3") WriteResult.Rejected else WriteResult.Done(1) }.import(cards(5), target) {}

        assertEquals(BulkResult(4, listOf(Failure("3", WriteResult.Rejected))), result.getOrThrow())
    }

    @Test
    fun `stops if one contact after the other fails for the same reason`() = runTest {
        val result = bulk { WriteResult.Failed(IllegalStateException(it.first().values[1])) }.import(cards(1_000), target) {}.getOrThrow()

        assertEquals(20, result.failed.size)
        assertTrue(result.end is BulkEnd.Refused)

        val changing = bulk { WriteResult.Failed(if (it.first().values.getValue(1).toInt() % 15 == 0) IOException() else IllegalStateException()) }
        assertEquals(BulkEnd.Complete, changing.import(cards(100), target) {}.getOrThrow().end)
    }

    @Test
    fun `a file that breaks off still gives a result`() = runTest {
        val cards = flow {
            emit(card("Eins"))
            throw IOException("gone")
        }

        assertEquals(BulkResult(1, emptyList(), end = BulkEnd.Unreadable), bulk().import(cards, target) {}.getOrThrow())
    }

    @Test
    fun `a second bulk change is refused while one is running`() = runTest {
        val copying = CompletableDeferred<Unit>()
        val goOn = CompletableDeferred<Unit>()
        val bulk = bulk(makeCopy = {
            copying.complete(Unit)
            goOn.await()
            Result.success(copy)
        })
        val first = async { bulk.import(cards(1), target) {} }
        copying.await()

        assertTrue(bulk.import(cards(1), target) {}.exceptionOrNull() is BulkChangeRunningException)

        goOn.complete(Unit)
        assertEquals(1, first.await().getOrThrow().done)
        assertEquals(1, bulk.import(cards(1), target) {}.getOrThrow().done)
        assertEquals(2, written.size)
    }

    @Test
    fun `contacts that fail for a reason of their own do not end it`() = runTest {
        listOf(WriteResult.Rejected, WriteResult.Failed(TransactionTooLargeException())).forEach { reason ->
            val result = bulk { if (it.first().values[1] in setOf("1", "60")) WriteResult.Done(1) else reason }.import(cards(60), target) {}.getOrThrow()

            assertEquals(2, result.done)
            assertEquals(58, result.failed.size)
            assertEquals(BulkEnd.Complete, result.end)
        }
    }

    @Test
    fun `an account that has not taken a single contact is given up`() = runTest {
        val result = bulk { WriteResult.Rejected }.import(cards(1_000), target) {}.getOrThrow()

        assertEquals(BulkEnd.Refused(WriteResult.Rejected), result.end)
        assertEquals(20, result.failed.size)
    }

    @Test
    fun `contacts that fail for a reason of their own do not hide one that concerns all`() = runTest {
        val broken = WriteResult.Failed(IllegalStateException())

        val result = bulk {
            val number = it.first().values.getValue(1).toInt()
            if (number == 1) WriteResult.Done(1) else if (number % 10 == 0) WriteResult.Rejected else broken
        }.import(cards(1_000), target) {}.getOrThrow()

        assertEquals(BulkEnd.Refused(broken), result.end)
        assertEquals(22, result.failed.size)
    }

    @Test
    fun `a problem that does not come from the file is not blamed on it`() = runTest {
        accountsProblem = SecurityException("accounts")
        val rejected = bulk { if (it.first().values[1] == "2") WriteResult.Rejected else WriteResult.Done(1) }.import(cards(3), target) {}
        assertEquals(BulkResult(2, listOf(Failure("2", WriteResult.Rejected))), rejected.getOrThrow())

        val problem = IllegalStateException("writer")
        val thrown = bulk { if (it.first().values[1] == "2") throw problem else WriteResult.Done(1) }.import(cards(3), target) {}
        assertEquals(BulkResult(2, listOf(Failure("2", WriteResult.Failed(problem)))), thrown.getOrThrow())
    }
}
