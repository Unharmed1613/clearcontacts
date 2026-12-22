package eu.clearcontacts.app.data

import android.os.TransactionTooLargeException
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MergeObstacle
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.mergePlan
import java.io.File
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MergeBulkTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val log = mutableListOf<String>()
    private var makeCopy: suspend () -> Result<SafetyCopy> = { Result.success(copy()) }
    private var merge: (List<RowChange>) -> WriteResult = { WriteResult.Done(1) }
    private val bulk = BulkActions(
        makeCopy = { reason, _ -> makeCopy().also { log += "copy for $reason" } },
        create = { _, _, _ -> error("not used") },
        takesNew = { true },
        phone = FakePhone(),
        mergeInto = { keep, changes, remove ->
            log += "merge ${remove.id} into ${keep.id}"
            merge(changes)
        },
        onProblem = { _, _ -> },
    )

    private fun copy() = SafetyCopy(File.createTempFile("safety", ".vcf", temporary.root), Instant.EPOCH, Reason.MERGE, 2)
    private fun name(id: Long, name: String) = DataRow(id, MimeTypes.NAME, mapOf(1 to name))
    private fun raw(id: Long, name: String = "Anna", version: Int = 1, account: AccountRef = AccountRef(null, null)) =
        RawContact(id, account, null, version, false, listOf(name(id * 10, name)))
    private val plan = mergePlan(raw(1), raw(2, "Ben"), "49")

    // --- Merging ---

    @Test
    fun `one safety copy per session, before the first merge`() = runTest {
        val session = CleanupSession()
        assertEquals(emptyList<String>(), log)

        repeat(4) { assertEquals(WriteResult.Done(1), bulk.merge(plan, emptyMap(), session)) }

        assertEquals(listOf("copy for MERGE") + List(4) { "merge 2 into 1" }, log)
        bulk.merge(plan, emptyMap(), CleanupSession())
        assertEquals("another session has its own", 2, log.count { it == "copy for MERGE" })
    }

    @Test
    fun `a copy deleted in the meantime is made anew`() = runTest {
        val session = CleanupSession()
        var last: SafetyCopy? = null
        makeCopy = { Result.success(copy().also { last = it }) }
        bulk.merge(plan, emptyMap(), session)
        last!!.file.delete()

        bulk.merge(plan, emptyMap(), session)

        assertEquals(listOf("copy for MERGE", "merge 2 into 1", "copy for MERGE", "merge 2 into 1"), log)
    }

    @Test
    fun `nothing is merged without a safety copy, and the next attempt makes one`() = runTest {
        val session = CleanupSession()
        makeCopy = { Result.failure(IOException("full")) }

        val result = bulk.merge(plan, emptyMap(), session)

        assertTrue("$result", result is WriteResult.Failed && result.cause is NoSafetyCopyException)
        assertEquals(listOf("copy for MERGE"), log)
        makeCopy = { Result.success(copy()) }
        assertEquals(WriteResult.Done(1), bulk.merge(plan, emptyMap(), session))
    }

    @Test
    fun `writes what was chosen, and nothing for a wrong choice`() = runTest {
        var written = emptyList<RowChange>()
        merge = { changes -> WriteResult.Done(1).also { written = changes } }
        bulk.merge(plan, mapOf(MimeTypes.NAME to plan.choices.single().b), CleanupSession())
        assertEquals(listOf(RowChange.Update(name(10, "Ben"))), written)

        log.clear()
        assertTrue(bulk.merge(plan, mapOf(MimeTypes.NAME to name(5, "Carl")), CleanupSession()) is WriteResult.Failed)
        assertEquals(emptyList<String>(), log)
    }

    @Test
    fun `a conflict and too many operations reach the caller`() = runTest {
        merge = { WriteResult.Conflict }
        assertEquals(WriteResult.Conflict, bulk.merge(plan, emptyMap(), CleanupSession()))
        merge = { WriteResult.Failed(TransactionTooLargeException()) }
        assertTrue((bulk.merge(plan, emptyMap(), CleanupSession()) as WriteResult.Failed).cause is TransactionTooLargeException)
        merge = { throw IllegalStateException() }
        assertTrue(bulk.merge(plan, emptyMap(), CleanupSession()) is WriteResult.Failed)
    }

    @Test
    fun `only one bulk change at a time`() = runTest {
        val goOn = CompletableDeferred<Unit>()
        makeCopy = {
            goOn.await()
            Result.success(copy())
        }
        val first = launch { bulk.merge(plan, emptyMap(), CleanupSession()) }
        runCurrent()

        val second = bulk.merge(plan, emptyMap(), CleanupSession())
        assertTrue((second as WriteResult.Failed).cause is BulkChangeRunningException)
        goOn.complete(Unit)
        first.join()
        assertEquals(1, log.count { it.startsWith("merge") })
    }

    // --- Reading a pair ---

    private val contacts = mutableListOf<Contact>()
    private var hidden = emptySet<Long>()
    private var unreadable = emptySet<Long>()
    private val google = AccountRef("me", "com.google")
    private val readOnly = AccountRef("me", "com.messenger")
    private val pairs = Pairs(
        load = { id -> contacts.firstOrNull { contact -> contact.raws.any { it.id == id } }?.let(ContactRead::Found) ?: ContactRead.Gone },
        forMerging = { raw -> raw.takeIf { it.id !in unreadable } },
        accounts = {
            listOf(
                AccountInfo(google, AccountKind.SYNCED, "me", writable = true, acceptsNew = true),
                AccountInfo(readOnly, AccountKind.SYNCED, "me", writable = false, acceptsNew = false),
            )
        },
        hidden = { hidden },
        countryCode = { "49" },
    )

    private fun add(vararg raws: RawContact) { contacts += Contact(raws.first().id + 100, "key", null, null, null, raws.toList()) }
    private suspend fun obstacle() = (pairs.read(1, 2) as PairRead.Found).also { assertEquals(it.obstacle == null, it.plan != null) }.obstacle

    @Test
    fun `a pair is read with its plan, which tells whether something has changed`() = runTest {
        add(raw(1, account = google))
        add(raw(2, account = google))
        val before = pairs.read(1, 2) as PairRead.Found
        assertEquals(1L to 2L, before.plan!!.keep.id to before.plan.remove.id)
        assertEquals(before, pairs.read(1, 2))

        contacts.removeAt(1)
        add(raw(2, "Anne", version = 2, account = google))
        assertTrue(before != pairs.read(1, 2))
    }

    @Test
    fun `a contact with two parts gives no merge, also if one of them is in a hidden account`() = runTest {
        add(raw(1, account = google))
        add(raw(2, account = google), raw(3, account = readOnly))
        assertEquals(MergeObstacle.LINKED, obstacle())
        // Unless that part is about to be deleted.
        hidden = setOf(3)
        assertEquals(null, obstacle())
    }

    @Test
    fun `read-only accounts and what cannot be read give no merge`() = runTest {
        add(raw(1, account = readOnly))
        add(raw(2, account = readOnly))
        assertEquals(MergeObstacle.READ_ONLY, obstacle())
        contacts.clear()
        add(raw(1, account = google))
        add(raw(2, account = google))
        unreadable = setOf(2)
        assertEquals(MergeObstacle.UNREADABLE, obstacle())
    }

    @Test
    fun `a pair is gone if one is deleted, about to be, or linked with the other`() = runTest {
        add(raw(1))
        assertEquals(PairRead.Gone, pairs.read(1, 2))
        add(raw(2))
        assertTrue(pairs.read(1, 2) is PairRead.Found)
        hidden = setOf(2)
        assertEquals(PairRead.Gone, pairs.read(1, 2))
        hidden = emptySet()
        contacts.clear()
        add(raw(1), raw(2))
        assertEquals(PairRead.Gone, pairs.read(1, 2))
    }
}
