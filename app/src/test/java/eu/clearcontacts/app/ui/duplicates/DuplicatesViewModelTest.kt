package eu.clearcontacts.app.ui.duplicates

import androidx.lifecycle.ViewModelStore
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.CallOptions
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.data.MergePhone
import eu.clearcontacts.app.data.PairRead
import eu.clearcontacts.app.data.WriteResult
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The two view models together, as the screens use them. */
@OptIn(ExperimentalCoroutinesApi::class)
class DuplicatesViewModelTest {
    @get:Rule
    val temporary = TemporaryFolder()
    private val main = StandardTestDispatcher()

    /** What the navigation keeps: one for the visit, one for the view of a pair. */
    private val visit = ViewModelStore()
    private var view = ViewModelStore()
    private lateinit var phone: MergePhone
    private lateinit var duplicates: DuplicatesViewModel
    private lateinit var pair: PairViewModel
    private var a = 0L
    private var b = 0L
    private val results = mutableListOf<WriteResult>()

    /** What had to be told outside of the view. */
    private val told = mutableListOf<Int?>()

    @Before
    fun prepare() = Dispatchers.setMain(main)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun test(block: suspend TestScope.() -> Unit) = runTest(main) {
        phone = MergePhone(File(temporary.root, "safety"), backgroundScope)
        a = phone.add(phone.name("Anna"), phone.phone("0421 100001"))
        b = phone.add(phone.name("Anna"))
        duplicates = visit(backgroundScope)
        open()
        block()
    }

    private fun visit(scope: CoroutineScope) = DuplicatesViewModel(
        found = MutableStateFlow(DuplicatesState.Searching),
        scope = scope,
        doLink = { linked ->
            phone.log += "link"
            phone.link(linked.a.raws.first().id, linked.b.raws.first().id)
            WriteResult.Done(linked.a.raws.first().id)
        },
        doMerge = phone.bulk::merge,
        restorePairs = {},
    ).also { visit.put("visit", it) }

    /** The user taps the pair. */
    private suspend fun open() {
        view.clear()
        view = ViewModelStore()
        duplicates.onOpen()
        pair = PairViewModel({ phone.pairs.read(a, b) }, { NameOrder.FIRST_LAST }).also { view.put("pair", it) }
        refresh()
    }

    private suspend fun TestScope.settle() {
        duplicates.isBusy.first { !it }
        runCurrent()
    }

    private suspend fun refresh() {
        pair.refresh()
        main.scheduler.runCurrent()
    }

    private fun merge() {
        val shown = pair
        duplicates.merge(shown.state.value.found!!, shown.state.value.chosen) { result ->
            results += result
            told += shown.onResult(result, mergeProblem(result))
        }
    }

    @Test
    fun `another language is no change, but its words are shown`() = test {
        pair.choose(MimeTypes.NAME, isOther = true)
        phone.accountLabel = "ich"

        pair.refresh()
        runCurrent()

        assertFalse(pair.state.value.hasChanged)
        assertEquals("ich", pair.state.value.found!!.accounts.single().label)
        assertEquals("what was chosen stays", setOf(MimeTypes.NAME), pair.state.value.takenFromOther)
    }

    @Test
    fun `a pair that changes while the copy is made is shown anew with a sentence`() = test {
        phone.afterCopy = { phone.editSilently(b) { it.copy(calls = CallOptions("content://ring/1")) } }

        merge()
        settle()

        assertEquals(listOf<WriteResult>(WriteResult.Conflict), results)
        assertTrue(pair.state.value.hasChanged)
        assertNull(pair.state.value.problem)
        assertEquals("content://ring/1", pair.state.value.found!!.plan!!.remove.calls.ringtone)
        assertEquals(listOf<Int?>(null), told)
    }

    @Test
    fun `a second tap does not merge again`() = test {
        merge()
        merge()
        settle()

        assertEquals(1, results.size)
        assertEquals(1, phone.log.count { it.startsWith("merge") })
    }

    @Test
    fun `leaving while a merge runs neither stops nor hides it`() = test {
        val goOn = CompletableDeferred<Unit>()
        phone.afterCopy = { goOn.await() }
        merge()
        runCurrent()

        view.clear()
        visit.clear()
        goOn.complete(Unit)
        settle()

        assertTrue(results.single() is WriteResult.Done)
        assertEquals(1, phone.raws.size)
    }

    @Test
    fun `after leaving, a failure is told elsewhere`() = test {
        for ((result, text) in listOf(WriteResult.Conflict to R.string.pair_conflict, WriteResult.Failed(IOException()) to R.string.merge_failed)) {
            open()
            told.clear()
            phone.writeResult = result
            val goOn = CompletableDeferred<Unit>()
            phone.beforeWrite = { goOn.await() }
            merge()
            runCurrent()
            view.clear()
            goOn.complete(Unit)
            settle()

            assertEquals(listOf<Int?>(text), told)
        }
    }

    @Test
    fun `each failure has its own message`() = test {
        phone.isFull = true
        merge()
        settle()
        assertEquals(R.string.merge_no_copy, pair.state.value.problem)
        assertFalse(pair.state.value.hasChanged)

        phone.isFull = false
        phone.afterCopy = { phone.isUnreadable = true }
        pair.tell(null)
        merge()
        settle()
        assertEquals("not that it was changed", R.string.pair_unreadable, pair.state.value.problem)
        assertFalse(pair.state.value.hasChanged)
    }

    @Test
    fun `a failed re-read says so until it works again`() = test {
        val before = pair.state.value.pair
        phone.isUnreadable = true
        refresh()
        assertEquals(before, pair.state.value.pair)
        assertEquals(listOf(R.string.pair_unreadable), pair.state.value.problems)
        assertFalse(pair.state.value.hasChanged)

        // Refused, but why can only be told later.
        pair.onResult(WriteResult.Conflict, R.string.merge_failed)
        runCurrent()
        assertFalse(pair.state.value.hasChanged)
        phone.isUnreadable = false
        refresh()
        assertEquals(emptyList<Int>(), pair.state.value.problems)
        assertTrue(pair.state.value.hasChanged)
    }

    @Test
    fun `why a merge was refused stays until the next attempt`() = test {
        for (reason in listOf(R.string.merge_no_copy, R.string.pair_unreadable)) {
            pair.onResult(WriteResult.Failed(IOException()), reason)
            refresh()
            assertEquals("read again", listOf(reason), pair.state.value.problems)

            phone.edit(b) { it.copy(starred = !it.starred) }
            refresh()
            assertEquals("something else has changed", listOf(reason), pair.state.value.problems)

            phone.isUnreadable = true
            refresh()
            assertEquals("and cannot be read now", setOf(reason, R.string.pair_unreadable), pair.state.value.problems.toSet())
            assertEquals(pair.state.value.problems.distinct(), pair.state.value.problems)
            phone.isUnreadable = false
            refresh()
            assertEquals(listOf(reason), pair.state.value.problems)

            pair.tell(null)
            assertEquals(emptyList<Int>(), pair.state.value.problems)
        }
    }

    @Test
    fun `the copies of a visit are only kept until it ends`() = test {
        merge()
        settle()
        val copy = phone.copies.list().single()
        repeat(4) { phone.importOne() }
        assertTrue(copy in phone.copies.list())

        visit.clear()
        phone.importOne()
        assertFalse(copy in phone.copies.list())
    }

    @Test
    fun `a choice stays only as long as nothing changes`() = test {
        pair.choose("name", isOther = true)
        refresh()
        assertEquals(setOf("name"), pair.state.value.takenFromOther)

        phone.edit(b) { it.copy(starred = true) }
        refresh()
        assertEquals(emptySet<String>(), pair.state.value.takenFromOther)
        assertTrue(pair.state.value.hasChanged)
    }

    @Test
    fun `a new screen with the same view models closes silently after a merge`() = test {
        merge()
        settle()

        // The old screen is gone and did not leave; the new one reads the pair.
        refresh()

        assertEquals(PairRead.Gone, pair.state.value.pair)
        assertTrue(duplicates.hasSettled(a, b))
        assertTrue(duplicates.hasSettled(b, a))
    }

    @Test
    fun `a stale pair says why it closes, also if one of the two was worked on`() = test {
        merge()
        settle()
        val c = phone.add(phone.name("Anna"))

        assertFalse("another pair with the same contact", duplicates.hasSettled(a, c))
        open()
        assertEquals(PairRead.Gone, pair.state.value.pair)
        assertFalse("opened again", duplicates.hasSettled(a, b))
    }

    @Test
    fun `linking works on the pair once and is not a merge`() = test {
        repeat(2) { duplicates.link(pair.state.value.found!!) { results += it } }
        settle()

        assertEquals(listOf("link"), phone.log)
        assertTrue(results.single() is WriteResult.Done)
        assertTrue(duplicates.hasSettled(a, b))
    }

    @Test
    fun `a problem that nobody expected is a failure and not a crash`() = test {
        duplicates = DuplicatesViewModel(MutableStateFlow(DuplicatesState.Searching), backgroundScope, { throw IllegalStateException() }, phone.bulk::merge, {})
        duplicates.link(pair.state.value.found!!) { results += it }
        settle()
        assertTrue(results.single() is WriteResult.Failed)
        assertFalse(duplicates.isBusy.value)
    }
}
