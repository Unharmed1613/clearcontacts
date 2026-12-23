package eu.clearcontacts.app.data

import android.os.TransactionTooLargeException
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.CallOptions
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MergeObstacle
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import java.io.File
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class MergeBulkTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private fun TestScope.phone() = MergePhone(File(temporary.root, "safety"), backgroundScope)
    private fun MergePhone.three() = List(3) { add(name("Anna"), phone("0421 10000$it")) }
    private fun raw(id: Long, name: String = "Anna", version: Int = 1, account: AccountRef = AccountRef(null, null)) =
        RawContact(id, account, null, version, false, listOf(DataRow(id * 10, MimeTypes.NAME, mapOf(1 to name))))

    // --- The Safety copy ---

    @Test
    fun `one safety copy per session, before the first merge`() = runTest {
        val phone = phone()
        val pairs = List(4) { phone.add(phone.name("Anna $it")) to phone.add(phone.name("Anna $it"), phone.phone("0421 1")) }
        val session = CleanupSession()

        pairs.forEach { (a, b) -> assertTrue(phone.mergeTwo(a, b, session) is WriteResult.Done) }

        assertEquals("copy", phone.log.first())
        assertEquals(1, phone.log.count { it == "copy" })
        val (a, b) = List(2) { phone.add(phone.name("Ben")) }
        phone.mergeTwo(a, b, CleanupSession())
        assertEquals("another session has its own", 2, phone.log.count { it == "copy" })
    }

    @Test
    fun `what was merged can be merged again without another copy`() = runTest {
        val phone = phone()
        val (a, b, c) = phone.three()
        val session = CleanupSession()
        phone.mergeTwo(a, b, session)
        val merged = phone.raws.keys.first()

        assertTrue(phone.mergeTwo(merged, c, session) is WriteResult.Done)

        assertEquals(1, phone.log.count { it == "copy" })
        assertEquals(1, phone.raws.size)
    }

    @Test
    fun `whoever was edited or created after the copy gets into a new one first`() = runTest {
        val phone = phone()
        val (a, b, c) = phone.three()
        val d = phone.add(phone.name("Anna"))
        val session = CleanupSession()
        phone.mergeTwo(a, b, session)
        phone.edit(c) { it.copy(rows = it.rows + phone.phone("0421 555555")) }
        phone.mergeTwo(c, d, session)
        assertEquals("edited", 2, phone.log.count { it == "copy" })

        val (e, f) = List(2) { phone.add(phone.name("Neu")) }
        phone.mergeTwo(e, f, session)
        assertEquals("created", 3, phone.log.count { it == "copy" })
        assertEquals("each one of the visit stays", listOf(1, 2, 3), phone.kept.map { it.size })

        val (g, h) = phone.raws.keys.toList()
        phone.mergeTwo(g, h, session)
        assertEquals("the new copy counts from then on", 3, phone.log.count { it == "copy" })
    }

    @Test
    fun `a star without a new version is a change as well`() = runTest {
        val phone = phone()
        val (a, b, c) = phone.three()
        val session = CleanupSession()
        phone.mergeTwo(a, b, session)

        phone.editSilently(c) { it.copy(starred = true) }
        phone.mergeTwo(phone.raws.keys.first(), c, session)

        assertEquals(2, phone.log.count { it == "copy" })
    }

    @Test
    fun `an edit right after an own merge is not taken for its result`() = runTest {
        for (edit in listOf<(MergePhone, RawContact) -> RawContact>(
            { phone, raw -> raw.copy(rows = raw.rows + phone.phone("0421 555555")) },
            { _, raw -> raw.copy(rows = raw.rows.map { if (it.id == raw.rows.last().id) it.copy(values = it.values + (1 to "0421 777777")) else it }) },
            { _, raw -> raw.copy(rows = raw.rows.dropLast(1)) },
            { _, raw -> raw.copy(rows = raw.rows.map { if (it.mimeType == MimeTypes.NAME) it.copy(values = it.values + (7 to "Aenna")) else it }) },
            { _, raw -> raw.copy(starred = true) },
        )) {
            val phone = phone()
            val (a, b, c) = phone.three()
            val session = CleanupSession()
            phone.afterWrite = { phone.edit(phone.raws.keys.first()) { edit(phone, it) } }
            phone.mergeTwo(a, b, session)
            phone.afterWrite = {}

            phone.mergeTwo(phone.raws.keys.first(), c, session)

            assertEquals(2, phone.log.count { it == "copy" })
        }
    }

    @Test
    fun `an edit while the copy is written is not in it, so nothing is merged`() = runTest {
        val phone = phone()
        val (a, b) = phone.three()
        phone.afterReadForCopy = { phone.edit(b) { it.copy(starred = true) } }
        val session = CleanupSession()

        assertEquals(WriteResult.Conflict, phone.mergeTwo(a, b, session))
        assertEquals(listOf("copy"), phone.log)

        phone.afterReadForCopy = {}
        assertTrue(phone.mergeTwo(a, b, session) is WriteResult.Done)
        assertEquals("not covered by the first copy", 2, phone.log.count { it == "copy" })
    }

    /** Merges two that no copy holds yet, which makes one. */
    private suspend fun MergePhone.mergeNew(session: CleanupSession): SafetyCopy {
        mergeTwo(add(name("Neu")), add(name("Neu")), session)
        return copies.list().first()
    }

    @Test
    fun `no copy of a visit goes while it lasts, also not for that of another bulk change`() = runTest {
        val phone = phone()
        val session = CleanupSession()

        val made = List(5) { phone.mergeNew(session) }
        repeat(4) { phone.importOne() }
        assertTrue("$made", phone.copies.list().containsAll(made))

        session.close()
        phone.importOne()
        assertEquals("the usual limit", 3, phone.copies.list().size)
        assertTrue(phone.copies.list().all { it.reason == Reason.IMPORT })
    }

    @Test
    fun `an import of nothing costs no copy, and neither does a merge that changes nothing`() = runTest {
        val phone = phone()
        phone.three()
        repeat(3) { phone.importOne() }
        val before = phone.copies.list()

        phone.bulk.import(emptyFlow(), phone.account) {}.getOrThrow()
        assertEquals(before, phone.copies.list())

        for (nothing in listOf(WriteResult.Conflict, WriteResult.Failed(SecurityException()))) {
            phone.writeResult = nothing
            phone.mergeNew(CleanupSession())
            assertEquals("$nothing", before, phone.copies.list())
        }
        phone.writeResult = null
        val (a, b) = List(2) { phone.add(phone.name("Neu")) }
        phone.afterCopy = { phone.edit(a) { it.copy(starred = true) } }
        assertEquals("changed before it was written", WriteResult.Conflict, phone.mergeTwo(a, b, CleanupSession()))
        assertEquals(before, phone.copies.list())
    }

    @Test
    fun `the copy of a merge stays if nobody knows whether it has changed something`() = runTest {
        val phone = phone()
        phone.three()
        repeat(3) { phone.importOne() }
        phone.writeResult = WriteResult.Failed(IllegalStateException("provider died"))

        phone.mergeNew(CleanupSession())

        assertEquals(listOf(Reason.MERGE, Reason.IMPORT, Reason.IMPORT), phone.copies.list().map { it.reason })
    }

    @Test
    fun `after a merge that changed nothing, the visit goes on with the copy it had`() = runTest {
        val phone = phone()
        val (a, b, c) = phone.three()
        val session = CleanupSession()
        phone.mergeTwo(a, b, session)
        val first = phone.copies.list()

        phone.writeResult = WriteResult.Conflict
        phone.mergeNew(session)
        assertEquals("the new one is gone again", first, phone.copies.list())
        phone.writeResult = null
        assertTrue(phone.mergeTwo(phone.raws.keys.first(), c, session) is WriteResult.Done)

        assertEquals("what the first one holds needs no other", first, phone.copies.list())
        phone.mergeNew(session)
        assertEquals("what it does not hold still does", 2, phone.copies.list().size)
    }

    @Test
    fun `the copy of a restore that was cut off goes only after that was told`() = runTest {
        val phone = phone()
        phone.three()
        phone.importOne()
        val cutOff = phone.copies.list().single()
        phone.cutOffCopy = cutOff.file.name

        repeat(4) { phone.importOne() }
        assertTrue(cutOff in phone.copies.list())
        assertEquals("in addition to the usual ones", 4, phone.copies.list().size)

        phone.cutOffCopy = null
        phone.importOne()
        assertEquals(3, phone.copies.list().size)
        assertFalse(cutOff in phone.copies.list())
    }

    @Test
    fun `a merge that is still running when its visit ends does not prolong it`() = runTest {
        val phone = phone()
        val session = CleanupSession()
        phone.afterCopy = { session.close() }
        phone.mergeNew(session)
        phone.afterCopy = {}

        repeat(4) { phone.importOne() }

        assertEquals(3, phone.copies.list().size)
    }

    @Test
    fun `a copy deleted in the meantime is made anew`() = runTest {
        val phone = phone()
        val (a, b, c) = phone.three()
        val session = CleanupSession()
        phone.mergeTwo(a, b, session)
        phone.copies.list().single().file.delete()

        phone.mergeTwo(phone.raws.keys.first(), c, session)

        assertEquals(2, phone.log.count { it == "copy" })
    }

    @Test
    fun `nothing is merged without a safety copy, and the next attempt makes one`() = runTest {
        val phone = phone()
        val (a, b) = phone.three()
        val session = CleanupSession()
        phone.isFull = true

        val result = phone.mergeTwo(a, b, session)

        assertTrue("$result", result is WriteResult.Failed && result.cause is NoSafetyCopyException)
        assertEquals(listOf("no copy"), phone.log)
        phone.isFull = false
        assertTrue(phone.mergeTwo(a, b, session) is WriteResult.Done)
    }

    @Test
    fun `every contact that was merged away is in a copy as it was last`() = runTest {
        val random = Random(14)
        fun texts(raw: RawContact) = raw.rows.map { it.mimeType to it.values[1] }.toSet() to raw.starred
        repeat(12) { round ->
            val phone = MergePhone(File(temporary.root, "round $round"), backgroundScope)
            repeat(9) { phone.add(phone.name("Anna"), phone.phone("0421 10000$it")) }
            val session = CleanupSession()
            // What a merged Contact was made of, until something else changes it.
            val parts = mutableMapOf<Long, List<RawContact>>()
            val results = mutableMapOf<Long, RawContact>()

            repeat(6) { step ->
                repeat(random.nextInt(3)) {
                    val id = phone.raws.keys.random(random)
                    when (random.nextInt(4)) {
                        0 -> phone.editSilently(id) { it.copy(starred = !it.starred) }
                        1 -> phone.add(phone.name("Anna"), phone.phone("0421 2$round$step$it"))
                        else -> phone.edit(id) { raw -> raw.copy(rows = raw.rows + phone.phone("0421 3$round$step$it")) }
                    }
                }
                parts.keys.retainAll { phone.raws[it] == results[it] }
                val (a, b) = phone.raws.keys.shuffled(random)
                val plan = phone.plan(a, b)
                assertEquals(WriteResult.Done(plan.keep.id), phone.bulk.merge(plan, emptyMap(), session))

                val held = phone.copies.list().flatMap { phone.copies.read(it).cards }.map { it.card.meta!!.rawId to (it.card.rows.map { row -> row.mimeType to row.values[1] }.toSet() to it.card.meta.starred) }.toSet()
                for (raw in listOf(plan.remove, plan.keep)) {
                    val states = parts[raw.id] ?: listOf(raw)
                    assertTrue("round $round, step $step", raw.id to texts(raw) in held || states.all { it.id to texts(it) in held })
                }
                parts[plan.keep.id] = (parts[plan.keep.id] ?: listOf(plan.keep)) + (parts[plan.remove.id] ?: listOf(plan.remove))
                parts -= plan.remove.id
                results[plan.keep.id] = phone.raws.getValue(plan.keep.id)
            }
        }
    }

    // --- The last check ---

    private suspend fun TestScope.changedDuringCopy(change: (MergePhone, Long, Long) -> Unit): Pair<MergePhone, WriteResult> {
        val phone = phone()
        val (a, b, _) = phone.three()
        phone.afterCopy = { change(phone, a, b) }
        val result = phone.mergeTwo(a, b, CleanupSession())
        assertTrue("nothing is written", phone.log.none { it.startsWith("merge") })
        return phone to result
    }

    @Test
    fun `what changed while the copy was made is a conflict`() = runTest {
        for (change in listOf<(MergePhone, Long, Long) -> Unit>(
            { phone, a, _ -> phone.pendingDelete.request(listOf(a)) },
            { phone, _, b -> phone.pendingDelete.request(listOf(b)) },
            { phone, a, _ -> phone.link(a, phone.raws.keys.last()) },
            { phone, a, b -> phone.link(a, b) },
            { phone, a, _ -> phone.editSilently(a) { it.copy(starred = true) } },
            { phone, _, b -> phone.editSilently(b) { it.copy(calls = CallOptions("content://ring/1")) } },
            { phone, _, _ -> phone.hiddenAccounts = setOf(phone.account.key) },
        )) assertEquals(WriteResult.Conflict, changedDuringCopy(change).second)
    }

    @Test
    fun `what cannot be read once more is not merged, and called that`() = runTest {
        val (_, result) = changedDuringCopy { phone, _, _ -> phone.isUnreadable = true }
        assertTrue("$result", result is WriteResult.Failed && result.cause is UnreadablePairException)
    }

    @Test
    fun `a deletion asked for during the merge does not delete the merged contact`() = runTest {
        val phone = phone()
        val (a, b) = phone.three()
        val accepted = mutableListOf<Boolean>()
        phone.beforeWrite = { listOf(a, b).forEach { accepted += phone.pendingDelete.request(listOf(it)) } }

        val result = phone.mergeTwo(a, b, CleanupSession())
        advanceTimeBy(60_000)

        assertTrue(result is WriteResult.Done)
        assertEquals("the user is told", listOf(false, false), accepted)
        assertEquals(emptySet<Long>(), phone.pendingDelete.hidden.value)
        assertTrue(phone.log.none { it.startsWith("delete") })
        assertEquals(2, phone.raws.size)
        assertTrue("later it can be deleted", phone.pendingDelete.request(listOf((result as WriteResult.Done).rawId)))
    }

    // --- Writing ---

    @Test
    fun `a wrong choice writes nothing`() = runTest {
        val phone = phone()
        val plan = phone.plan(phone.add(phone.name("Anna"), phone.phone("1")), phone.add(phone.name("Ben")))

        assertTrue(phone.bulk.merge(plan, mapOf(MimeTypes.NAME to phone.name("Carl")), CleanupSession()) is WriteResult.Failed)
        assertEquals(emptyList<String>(), phone.log)

        phone.bulk.merge(plan, mapOf(MimeTypes.NAME to plan.choices.single().b), CleanupSession())
        assertEquals("Ben", phone.raws.values.single().rows.first().values[1])
    }

    @Test
    fun `a conflict and too many operations reach the caller`() = runTest {
        val phone = phone()
        val (a, b) = phone.three()
        for (expected in listOf(WriteResult.Conflict, WriteResult.Failed(TransactionTooLargeException()))) {
            phone.writeResult = expected
            assertEquals(expected, phone.mergeTwo(a, b, CleanupSession()))
        }
    }

    @Test
    fun `only one bulk change at a time`() = runTest {
        val phone = phone()
        val (a, b) = phone.three()
        val plan = phone.plan(a, b)
        val goOn = CompletableDeferred<Unit>()
        val isCopying = CompletableDeferred<Unit>()
        phone.afterReadForCopy = {
            isCopying.complete(Unit)
            goOn.await()
        }
        val first = launch { phone.bulk.merge(plan, emptyMap(), CleanupSession()) }
        isCopying.await()

        val second = phone.bulk.merge(plan, emptyMap(), CleanupSession())
        assertTrue((second as WriteResult.Failed).cause is BulkChangeRunningException)
        goOn.complete(Unit)
        first.join()
        assertEquals(1, phone.log.count { it.startsWith("merge") })
    }

    // --- Reading a pair ---

    private val contacts = mutableListOf<Contact>()
    private var hidden = emptySet<Long>()
    private var unreadable = emptySet<Long>()
    private val google = AccountRef("me", "com.google")
    private val readOnly = AccountRef("me", "com.messenger")
    private var onLoad = {}
    private var full: (RawContact) -> RawContact = { it }
    private val pairs = Pairs(
        load = { id -> onLoad(); contacts.firstOrNull { contact -> contact.raws.any { it.id == id } }?.let(ContactRead::Found) ?: ContactRead.Gone },
        forMerging = { raw -> raw.takeIf { it.id !in unreadable }?.let(full) },
        accounts = {
            listOf(
                AccountInfo(google, AccountKind.SYNCED, "me", writable = true, acceptsNew = true),
                AccountInfo(readOnly, AccountKind.SYNCED, "me", writable = false, acceptsNew = false),
            )
        },
        hidden = { hidden },
        countryCode = { "49" },
        onProblem = { _, _ -> },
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

    @Test
    fun `obstacle and plan come from the same contacts, read in full`() = runTest {
        // Without its whole photo the second is no fuller than the first.
        fun photo(id: Long, blob: ByteArray?) = DataRow(id, MimeTypes.PHOTO, mapOf(14 to "7"), blob = blob)
        val partial = DataRow(90, "vnd.example/x", mapOf(1 to "1"), isPartial = true)
        val number = DataRow(91, MimeTypes.PHONE, mapOf(1 to "0421 1"))
        add(raw(1, account = google).let { it.copy(rows = it.rows + partial) })
        add(raw(2, account = google).let { it.copy(rows = it.rows + photo(92, null)) })
        full = { raw -> raw.copy(rows = raw.rows.map { if (it.mimeType == MimeTypes.PHOTO) it.copy(blob = byteArrayOf(1)) else it } + if (raw.id == 2L) listOf(number) else emptyList()) }

        assertEquals(MergeObstacle.UNKNOWN_DATA, obstacle())
    }

    @Test
    fun `a problem with reading never gets out`() = runTest {
        add(raw(1, account = google))
        add(raw(2, account = google))
        onLoad = { throw IllegalStateException("provider down") }
        assertEquals(PairRead.Failed, pairs.read(1, 2))
        onLoad = {}
        full = { throw SecurityException() }
        assertEquals(PairRead.Failed, pairs.read(1, 2))
    }

    @Test
    fun `what no copy can hold does not keep two from being merged`() = runTest {
        val phone = phone()
        phone.locksRows = true
        val (a, b, _) = phone.three()
        assertTrue(phone.mergeTwo(a, b, CleanupSession()) is WriteResult.Done)
    }

    @Test
    fun `without knowing the locks two can still be merged`() = runTest {
        val phone = phone()
        phone.knowsLocks = false
        val (a, b, _) = phone.three()
        assertFalse(phone.plan(a, b).knowsLocks)
        assertTrue(phone.mergeTwo(a, b, CleanupSession()) is WriteResult.Done)
    }

    @Test
    fun `merging is not offered if a locked row would have to change`() = runTest {
        val phone = phone()
        phone.locksRows = true
        val a = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        val b = phone.add(phone.name("Anna B"))
        val read = phone.pairs.read(a, b) as PairRead.Found
        assertEquals(MergeObstacle.LOCKED, read.obstacle)
        assertNull(read.plan)
    }
}
