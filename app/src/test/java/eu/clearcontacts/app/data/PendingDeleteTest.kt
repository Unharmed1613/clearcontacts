package eu.clearcontacts.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PendingDeleteTest {
    private val deleted = mutableListOf<List<Long>>()
    private val failed = WriteResult.Failed(Exception("no"))

    private fun TestScope.pendingDelete(result: suspend () -> WriteResult = { WriteResult.Done(1) }) = PendingDelete(backgroundScope) {
        deleted += it
        result()
    }

    @Test
    fun `deletes after 8 seconds, not before`() = runTest {
        val pending = pendingDelete()

        pending.request(listOf(1, 2))
        assertEquals("hidden at once", setOf(1L, 2L), pending.hidden.value)
        advanceTimeBy(8_000)
        assertEquals(emptyList<List<Long>>(), deleted)

        runCurrent()
        assertEquals(listOf(listOf(1L, 2L)), deleted)
    }

    @Test
    fun `undo deletes nothing`() = runTest {
        val pending = pendingDelete()
        pending.request(listOf(1))
        advanceTimeBy(7_999)

        assertTrue(pending.undo())

        assertEquals(emptySet<Long>(), pending.hidden.value)
        pending.commitNow()
        advanceTimeBy(60_000)
        assertEquals(emptyList<List<Long>>(), deleted)
    }

    @Test
    fun `commitNow deletes at once and only once`() = runTest {
        val pending = pendingDelete()
        pending.request(listOf(1))

        pending.commitNow()
        pending.commitNow()
        runCurrent()
        assertEquals(listOf(listOf(1L)), deleted)

        advanceTimeBy(60_000)
        assertEquals(listOf(listOf(1L)), deleted)
    }

    @Test
    fun `a second request commits the first`() = runTest {
        val pending = pendingDelete()
        pending.request(listOf(1))
        advanceTimeBy(5_000)

        pending.request(listOf(2))
        runCurrent()
        assertEquals(listOf(listOf(1L)), deleted)

        // The time of the first one must not end the second.
        advanceTimeBy(7_999)
        assertEquals(listOf(listOf(1L)), deleted)
        assertTrue(pending.undo())
        advanceTimeBy(60_000)
        assertEquals(listOf(listOf(1L)), deleted)
    }

    @Test
    fun `failed delete shows the contact again`() = runTest {
        val told = mutableListOf<WriteResult>()
        val pending = pendingDelete { failed }
        backgroundScope.launch { pending.failures.collect { told += it } }
        pending.request(listOf(1))

        pending.commitNow()
        runCurrent()

        assertEquals(emptySet<Long>(), pending.hidden.value)
        assertEquals(listOf(failed), told)
    }

    @Test
    fun `a failure is kept until somebody can tell the user`() = runTest {
        val pending = pendingDelete { failed }
        pending.request(listOf(1))
        pending.commitNow()
        runCurrent()

        val told = mutableListOf<WriteResult>()
        backgroundScope.launch { pending.failures.collect { told += it } }
        runCurrent()

        assertEquals(listOf(failed), told)
    }

    @Test
    fun `undo does nothing once the deletion has begun`() = runTest {
        val finish = CompletableDeferred<Unit>()
        val pending = pendingDelete {
            finish.await()
            WriteResult.Done(1)
        }
        pending.request(listOf(1))
        // Not even started, only decided.
        pending.commitNow()

        assertFalse(pending.undo())
        runCurrent()
        assertFalse(pending.undo())
        assertEquals("hidden while it is being deleted", setOf(1L), pending.hidden.value)

        finish.complete(Unit)
        runCurrent()
        assertEquals("ids are not kept for good", emptySet<Long>(), pending.hidden.value)
        assertEquals(listOf(listOf(1L)), deleted)
    }

    @Test
    fun `the same contact again does not cut its time short`() = runTest {
        val pending = pendingDelete()
        pending.request(listOf(1))

        pending.request(listOf(1))
        advanceTimeBy(7_999)

        assertEquals(emptyList<List<Long>>(), deleted)
        assertTrue(pending.undo())
        assertEquals(emptySet<Long>(), pending.hidden.value)
    }

    @Test
    fun `an extended time holds for the deletion and for the wait`() = runTest {
        val pending = pendingDelete()
        pending.request(listOf(1), delayMs = 30_000)
        var decidedAt = -1L
        backgroundScope.launch {
            pending.awaitDecision()
            decidedAt = currentTime
        }

        advanceTimeBy(30_000)
        assertEquals(emptyList<List<Long>>(), deleted)
        assertEquals(-1L, decidedAt)
        runCurrent()

        assertEquals(1, deleted.size)
        assertEquals(30_000L, decidedAt)
    }

    @Test
    fun `the wait ends with undo, with commitNow and at once if nothing is pending`() = runTest {
        val pending = pendingDelete()
        var ended = 0
        fun await() = backgroundScope.launch {
            pending.awaitDecision()
            ended++
        }

        await()
        runCurrent()
        assertEquals(1, ended)

        pending.request(listOf(1))
        await()
        runCurrent()
        assertEquals(1, ended)
        pending.undo()
        runCurrent()
        assertEquals(2, ended)

        pending.request(listOf(1))
        await()
        runCurrent()
        pending.commitNow()
        runCurrent()
        assertEquals(3, ended)
    }
}
