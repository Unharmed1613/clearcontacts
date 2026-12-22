package eu.clearcontacts.app.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InOrderTest {
    @Test
    fun `what comes later waits for what came before`() = runTest {
        val done = mutableListOf<Int>()
        val changes = InOrder(backgroundScope)
        for (tap in 1..5) changes.launch {
            delay(100L - tap * 10)
            done += tap
        }
        testScheduler.advanceTimeBy(1_000)
        assertEquals(listOf(1, 2, 3, 4, 5), done)
    }

    @Test
    fun `one that fails does not stop the others`() = runTest {
        val done = mutableListOf<Int>()
        val problems = mutableListOf<Exception>()
        val changes = InOrder(backgroundScope) { _, problem -> problems += problem }
        changes.launch { throw IllegalStateException() }
        changes.launch { done += 2 }
        testScheduler.advanceTimeBy(1_000)
        assertEquals(listOf(2), done)
        assertEquals(1, problems.size)
    }
}
