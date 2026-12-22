package eu.clearcontacts.app.data

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoresTest {
    private val phone = FakePhone()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var beforeCopy: suspend () -> Unit = {}
    private var settle: suspend () -> Unit = {}
    private val bulk = BulkActions(
        makeCopy = { _, _ ->
            beforeCopy()
            Result.success(phone.copy)
        },
        create = phone::create, takesNew = { true }, phone = phone, mergeInto = { _, _, _ -> error("not used") }, onProblem = { _, _ -> },
    )
    private val restores = Restores(scope, phone, bulk, settle = { settle() }, onProblem = { _, _ -> })

    @After
    fun tearDown() = scope.cancel()

    private suspend inline fun <reified T : RestoreState> await(): T = withTimeout(10_000) { restores.state.first { it is T } as T }

    /** Two contacts with other numbers than in the copy. */
    private fun change(): List<Long> {
        val ids = listOf(phone.add(phone.name("Anna"), phone.phone("0421 1")), phone.add(phone.name("Ben"), phone.phone("0421 2")))
        phone.takeCopy()
        ids.forEach { phone.setNumber(it, "0421 9$it") }
        return ids
    }

    @Test
    fun `compares first and writes only what is chosen`() = runBlocking {
        val (anna, ben) = change()
        assertTrue(restores.open(phone.copy))
        val preview = await<RestoreState.Preview>()
        assertEquals(2, preview.comparison.offered.size)
        assertEquals(emptyList<String>(), phone.log)

        assertFalse("nothing chosen", restores.start(preview, emptySet(), null))
        assertTrue(restores.start(preview, setOf(1), null))
        assertFalse("a second tap", restores.start(preview, setOf(0), null))

        val finished = await<RestoreState.Finished>()
        assertEquals(1, finished.total)
        assertEquals(BulkResult(1, emptyList()), finished.result.getOrThrow())
        assertEquals(listOf("0421 9$anna", "0421 2"), listOf(anna, ben).map(phone::number))
        assertFalse("the result has not been seen yet", restores.open(phone.copy))
        restores.close(finished)
        assertTrue(restores.open(phone.copy))
        assertEquals(1, await<RestoreState.Preview>().comparison.offered.size)
    }

    @Test
    fun `waits for contacts that are still being deleted`() = runBlocking {
        val (anna) = change()
        settle = { phone.raws -= anna }

        restores.open(phone.copy)

        assertEquals(1, await<RestoreState.Preview>().comparison.offered.count { it is eu.clearcontacts.app.core.Difference.Missing })
    }

    @Test
    fun `what cannot be compared is said with its reason`() = runBlocking {
        listOf(SecurityException() to true, IOException() to false).forEach { (problem, isNoAccess) ->
            phone.compareProblem = problem
            assertTrue(restores.open(phone.copy))
            val state = await<RestoreState.Unusable>()
            assertEquals(isNoAccess, state.isNoAccess)
            restores.close(state)
            assertEquals(RestoreState.Idle, restores.state.value)
        }
    }

    @Test
    fun `leaving while it compares ends that`() = runBlocking {
        settle = { CompletableDeferred<Unit>().await() }
        restores.open(phone.copy)
        val comparing = restores.state.value as RestoreState.Comparing

        restores.close(comparing)

        comparing.job.join()
        assertTrue(comparing.job.isCancelled)
        assertEquals(RestoreState.Idle, restores.state.value)
    }

    @Test
    fun `leaving while it runs changes nothing, and it can be stopped`() = runBlocking {
        change()
        val goOn = CompletableDeferred<Unit>()
        val copying = CompletableDeferred<Unit>()
        beforeCopy = {
            copying.complete(Unit)
            goOn.await()
        }
        restores.open(phone.copy)
        restores.start(await(), setOf(0, 1), null)
        copying.await()
        val running = restores.state.value as RestoreState.Running
        assertNull("still copying", running.tried)
        restores.close(running)
        assertTrue(restores.state.value is RestoreState.Running)
        assertFalse(restores.open(phone.copy))

        restores.stop()

        assertEquals(BulkResult(0, emptyList(), end = BulkEnd.Stopped), await<RestoreState.Finished>().result.getOrThrow())
        assertEquals(emptyList<String>(), phone.log)
    }
}
