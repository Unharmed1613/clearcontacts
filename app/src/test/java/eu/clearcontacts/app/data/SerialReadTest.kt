package eu.clearcontacts.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SerialReadTest {
    @Test
    fun `a failed read is reported and the next one runs`() = runTest {
        val problems = mutableListOf<Exception>()
        var count = 0
        val reads = SerialRead(problems::add) { if (count++ == 0) throw IllegalStateException() }

        reads.tryOnce()
        reads.tryOnce()

        assertEquals(2, count)
        assertEquals(1, problems.size)
    }

    @Test
    fun `a read that began earlier does not count`() = runTest {
        val running = CompletableDeferred<Unit>()
        var count = 0
        val reads = SerialRead({}) {
            when (++count) {
                1 -> running.await()
                2 -> throw IllegalStateException()
            }
        }
        var done = false
        launch { reads.tryOnce() }
        runCurrent()
        val waiting = launch {
            reads.untilRead()
            done = true
        }
        runCurrent()

        running.complete(Unit)
        runCurrent()
        assertEquals("only the earlier one succeeded", listOf(2, false), listOf(count, done))

        reads.tryOnce()
        waiting.join()
        assertEquals(3, count)
    }
}
