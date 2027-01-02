package eu.clearcontacts.app.ui.edit

import eu.clearcontacts.app.core.AddressParts
import eu.clearcontacts.app.core.FoundAddress
import eu.clearcontacts.app.data.AddressLookup
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AddressSearchTest {
    private val typed = AddressParts("am markt 21 bremen")
    private val market = FoundAddress("Am Markt", "21", "28195", "Bremen", "Bremen", "Deutschland", "Am Markt 21, 28195 Bremen")
    private val whole = AddressParts("Am Markt 21", "28195", "Bremen", "", "Deutschland")

    private class FakeLookup(override val isAvailable: Boolean = true, var answer: suspend () -> List<FoundAddress>?) : AddressLookup {
        val asked = mutableListOf<String>()
        override suspend fun find(query: String): List<FoundAddress>? {
            asked += query
            return answer()
        }
    }

    private val choice = MutableStateFlow<Boolean?>(null)
    private val lookup = FakeLookup { listOf(market) }

    private fun TestScope.search(lookup: AddressLookup = this@AddressSearchTest.lookup) =
        AddressSearch(backgroundScope, lookup, choice) { choice.value = it }.also { runCurrent() }

    @Test
    fun `it asks when somebody begins to type an address, and sends nothing`() = runTest {
        val search = search()
        assertEquals(AddressHelp.None, search.help(1, typed))

        search.typed(1)

        assertEquals(AddressHelp.Ask, search.help(1, typed))
        assertEquals("only there", AddressHelp.None, search.help(2, typed))
        search.search(1, typed)
        runCurrent()
        assertEquals(emptyList<String>(), lookup.asked)
    }

    @Test
    fun `agreeing alone sends nothing, only the button does`() = runTest {
        val search = search()
        search.typed(1)
        search.answer(true)
        runCurrent()
        assertEquals(true, choice.value)
        assertEquals(AddressHelp.Offer, search.help(1, typed))
        assertEquals(emptyList<String>(), lookup.asked)

        search.search(1, typed)
        assertEquals(AddressHelp.Searching, search.help(1, typed))
        runCurrent()

        assertEquals(listOf("am markt 21 bremen"), lookup.asked)
        assertEquals(AddressHelp.Found(listOf(market)), search.help(1, typed))
    }

    @Test
    fun `after a no it neither asks nor offers again`() = runTest {
        val search = search()
        search.typed(1)
        search.answer(false)
        runCurrent()
        for (form in listOf(search, search())) {
            form.typed(1)
            form.search(1, typed)
            runCurrent()
            assertEquals(AddressHelp.None, form.help(1, typed))
        }
        assertEquals(emptyList<String>(), lookup.asked)
    }

    @Test
    fun `without a service there is no question and no button`() = runTest {
        for (answer in listOf(null, true)) {
            choice.value = answer
            val search = search(FakeLookup(isAvailable = false) { error("asked") })
            search.typed(1)
            assertEquals(AddressHelp.None, search.help(1, typed))
        }
    }

    @Test
    fun `there is nothing to look for without a street`() = runTest {
        choice.value = true
        assertEquals(AddressHelp.None, search().help(1, AddressParts(" ", city = "Bremen")))
    }

    @Test
    fun `says if nothing was found or the search failed`() = runTest {
        choice.value = true
        val search = search()
        lookup.answer = { emptyList() }
        search.search(1, typed)
        runCurrent()
        assertEquals(AddressHelp.NotFound, search.help(1, typed))

        lookup.answer = { null }
        search.search(1, typed)
        runCurrent()
        assertEquals(AddressHelp.Failed, search.help(1, typed))
    }

    @Test
    fun `gives up after ten seconds`() = runTest {
        choice.value = true
        lookup.answer = { awaitCancellation() }
        val search = search()
        search.search(1, typed)
        advanceTimeBy(9_999)
        assertEquals(AddressHelp.Searching, search.help(1, typed))
        advanceTimeBy(2)
        assertEquals(AddressHelp.Failed, search.help(1, typed))
    }

    @Test
    fun `what was found for an older input is not shown`() = runTest {
        choice.value = true
        val answer = CompletableDeferred<List<FoundAddress>?>()
        lookup.answer = { answer.await() }
        val search = search()
        search.search(1, typed)
        runCurrent()
        val changed = typed.copy(street = "am markt 22 bremen")
        assertEquals(AddressHelp.Offer, search.help(1, changed))

        answer.complete(listOf(market))
        runCurrent()

        assertEquals(AddressHelp.Offer, search.help(1, changed))
        assertEquals("nor for another address", AddressHelp.Offer, search.help(2, typed))
    }

    @Test
    fun `a taken address can be given back until it is changed`() = runTest {
        choice.value = true
        val search = search()
        assertEquals(whole, search.take(1, typed, market))
        assertEquals(AddressHelp.Taken(typed), search.help(1, whole))
        assertEquals(AddressHelp.Offer, search.help(1, whole.copy(city = "Bremerhaven")))
        assertEquals(AddressHelp.Offer, search.help(2, whole))
    }

    @Test
    fun `the same address is offered once`() = runTest {
        choice.value = true
        lookup.answer = { listOf(market, market.copy(text = "Am Markt 21, Bremen")) }
        val search = search()
        search.search(1, typed)
        runCurrent()
        assertEquals(AddressHelp.Found(listOf(market)), search.help(1, typed))
    }
}
