package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DataRow
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MovesTest {
    private val phone = FakePhone()
    private var copying: CompletableDeferred<Unit>? = null
    private val bulk = BulkActions(
        makeCopy = { _, _ ->
            copying?.await()
            Result.success(phone.copy)
        },
        create = phone::create,
        takesNew = { true },
        phone = phone, merging = NoMerging, moving = phone,
        onProblem = { _, _ -> },
    )

    private fun TestScope.moves() = Moves(this, phone, bulk, onProblem = { _, _ -> })
    private val other = DataRow(0, "vnd.example/x", mapOf(1 to "x"))

    @Test
    fun `parts say where they go or why they stay`() = runTest {
        val here = phone.add(phone.name("Anna"))
        val there = phone.add(phone.name("Anna"), account = phone.cloud)
        val fixed = phone.add(phone.name("Anna"), account = phone.readOnly)
        val empty = phone.add(other)
        val gone = phone.add(phone.name("Anna"), account = AccountRef("gone", "com.gone"))
        val parts = listOf(here, there, fixed, empty, gone).map(phone.raws::getValue)

        val plan = movePlan(parts, phone.cloud, phone.accounts)
        assertEquals(listOf(here), plan.going.map { it.id })
        assertEquals(
            mapOf(there to Staying.THERE_ALREADY, fixed to Staying.READ_ONLY, empty to Staying.NOTHING_TO_MOVE, gone to Staying.READ_ONLY),
            plan.staying.associate { it.first.id to it.second },
        )
        assertEquals("before an account is chosen", listOf(here, there), movePlan(parts, null, phone.accounts).going.map { it.id })
    }

    @Test
    fun `targets are where something can move to, also locked ones`() {
        phone.isLocked = true
        val inCloud = phone.raws.getValue(phone.add(phone.name("Anna"), account = phone.cloud))
        val fixed = phone.raws.getValue(phone.add(phone.name("Anna"), account = phone.readOnly))
        assertEquals(listOf(phone.device, phone.readOnly), moveTargets(listOf(inCloud), phone.accounts).map { it.ref })
        assertEquals("only the other part can go", listOf(phone.device), moveTargets(listOf(inCloud, fixed), phone.accounts).map { it.ref } - phone.readOnly)
        assertEquals(emptyList<AccountInfo>(), moveTargets(listOf(fixed), phone.accounts))
    }

    @Test
    fun `from the preview to the result`() = runTest {
        val id = phone.add(phone.name("Anna"))
        val moves = moves()
        assertTrue(moves.open(id))
        assertTrue(moves.state.value is MoveState.Reading)
        advanceUntilIdle()
        val preview = moves.state.value as MoveState.Preview
        assertEquals(listOf(id), preview.parts.map { it.id })

        copying = CompletableDeferred()
        assertTrue(moves.start(preview, phone.cloud))
        assertFalse("a second tap", moves.start(preview, phone.cloud))
        runCurrent()
        assertEquals(MoveState.Running("Anna", 1), moves.state.value)
        assertFalse(moves.open(id))
        moves.close(moves.state.value)
        assertEquals("a running move goes on", MoveState.Running("Anna", 1), moves.state.value)
        copying!!.complete(Unit)
        advanceUntilIdle()

        val finished = moves.state.value as MoveState.Finished
        assertEquals(1, finished.total)
        assertEquals(BulkResult(1, emptyList()), finished.result.getOrThrow())
        assertFalse("not seen yet", moves.open(id))
        moves.close(finished)
        assertEquals(MoveState.Idle, moves.state.value)
    }

    @Test
    fun `a linked contact is called after the part it was opened for`() = runTest {
        val anna = phone.add(phone.name("Anna"))
        val bernd = phone.add(phone.name("Bernd"))
        phone.link(listOf(anna, bernd))
        val moves = moves()

        for ((id, name) in listOf(bernd to "Bernd", anna to "Anna")) {
            moves.open(id)
            advanceUntilIdle()
            assertEquals(name, (moves.state.value as MoveState.Preview).title)
        }
        moves.open(bernd)
        advanceUntilIdle()
        assertTrue(moves.start(moves.state.value as MoveState.Preview, phone.cloud))
        assertEquals(MoveState.Running("Bernd", 2), moves.state.value)
        advanceUntilIdle()
        assertEquals("Bernd", (moves.state.value as MoveState.Finished).title)
    }

    @Test
    fun `if the part it was opened for is about to be deleted, the others are not moved instead`() = runTest {
        val anna = phone.add(phone.name("Anna"))
        phone.link(listOf(anna, phone.add(phone.name("Bernd"))))
        phone.hidden += anna
        val moves = moves()

        moves.open(anna)
        advanceUntilIdle()

        assertTrue((moves.state.value as MoveState.Unusable).isGone)
    }

    @Test
    fun `nothing starts if nothing would move or the account takes nobody`() = runTest {
        phone.isLocked = true
        val moves = moves()
        moves.open(phone.add(phone.name("Anna"), account = phone.cloud))
        advanceUntilIdle()
        val preview = moves.state.value as MoveState.Preview
        assertFalse(moves.start(preview, phone.cloud))
        assertFalse(moves.start(preview, phone.device))
        assertFalse(moves.start(preview, AccountRef("gone", "com.gone")))
        assertEquals(preview, moves.state.value)
    }

    @Test
    fun `stops, also while the copy is being made`() = runTest {
        val moves = moves()
        val id = phone.add(phone.name("Anna"))
        moves.open(id)
        advanceUntilIdle()
        copying = CompletableDeferred()
        moves.start(moves.state.value as MoveState.Preview, phone.cloud)
        runCurrent()
        moves.stop()
        assertEquals(MoveState.Running("Anna", 1, stopping = true), moves.state.value)
        advanceUntilIdle()
        assertEquals(BulkEnd.Stopped, (moves.state.value as MoveState.Finished).result.getOrThrow().end)
        assertEquals(setOf(id), phone.raws.keys)
    }

    @Test
    fun `whoever is gone or cannot be read is told apart`() = runTest {
        val moves = moves()
        moves.open(77)
        advanceUntilIdle()
        assertTrue((moves.state.value as MoveState.Unusable).isGone)

        phone.readProblem = { IOException() }
        assertTrue(moves.open(77))
        advanceUntilIdle()
        assertFalse((moves.state.value as MoveState.Unusable).isGone)
        moves.close(moves.state.value)
        assertEquals(MoveState.Idle, moves.state.value)
    }

    @Test
    fun `a contact opened later takes the place of the first`() = runTest {
        val moves = moves()
        val second = phone.add(phone.name("Berta"))
        moves.open(phone.add(phone.name("Anna")))
        moves.open(second)
        advanceUntilIdle()
        assertEquals(listOf(second), (moves.state.value as MoveState.Preview).parts.map { it.id })
    }

    @Test
    fun `a SIM card is shown, but nothing moves there`() = runTest {
        val sim = AccountInfo(AccountRef("sim", "com.sim"), AccountKind.SIM, "SIM", writable = true, acceptsNew = true)
        phone.moreAccounts = listOf(sim)
        val moves = moves()
        val id = phone.add(phone.name("Anna"))
        moves.open(id)
        advanceUntilIdle()
        val preview = moves.state.value as MoveState.Preview
        assertTrue(sim in moveTargets(preview.parts, preview.accounts))
        assertFalse(moves.start(preview, sim.ref))
        assertEquals(1, bulk.move(preview.parts, sim.ref).getOrThrow().failed.size)
        assertEquals(setOf(id), phone.raws.keys)
    }

    @Test
    fun `a part whose photo cannot be read does not hold up the others`() = runTest {
        val broken = phone.add(phone.name("Anna"), phone.photo(3))
        val other = phone.add(phone.name("Anna Arbeit"))
        phone.join(broken, other)
        phone.gaps[broken] = Gap.PHOTO
        val moves = moves()
        moves.open(other)
        advanceUntilIdle()
        val preview = moves.state.value as MoveState.Preview
        val plan = movePlan(preview.parts, phone.cloud, preview.accounts, preview.gaps)
        assertEquals(listOf(broken to Staying.PHOTO_UNREADABLE), plan.staying.map { it.first.id to it.second })

        assertTrue(moves.start(preview, phone.cloud))
        advanceUntilIdle()
        assertEquals(1, (moves.state.value as MoveState.Finished).result.getOrThrow().done)
        assertEquals(phone.device, phone.raws.getValue(broken).account)
    }
}
