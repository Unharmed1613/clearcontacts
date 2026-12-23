package eu.clearcontacts.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class MessagesTest {
    private val offer = Message(1)
    private val failure = Message(2)
    private val latest = Message(3)
    private val runs = listOf(Message(4), Message(5))

    /** The texts in the order in which they are shown if each is shown to its end. */
    private fun shown(messages: Messages) = generateSequence(messages) { it.without(it.first!!) }.takeWhile { it.first != null }.take(10).map { it.first!!.text }.toList()

    @Test
    fun `two runs that end together are both told`() = assertEquals(listOf(4, 5), shown(Messages(notices = runs)))

    @Test
    fun `everything else comes first, an undo before all`() =
        assertEquals(listOf(1, 2, 3, 4, 5), shown(Messages(offer, failure, latest, runs)))

    @Test
    fun `a deletion is offered at once and discards no notice`() {
        val messages = Messages(latest = latest, notices = runs).deleting(offer)

        assertSame(offer, messages.first)
        assertEquals("the older message may be about that contact", listOf(1, 4, 5), shown(messages))
    }

    @Test
    fun `a notice that was pushed aside comes again`() {
        val messages = Messages(notices = runs).copy(latest = latest)

        assertSame(latest, messages.first)
        assertSame(runs[0], messages.without(latest).first)
    }

    @Test
    fun `a notice only has its turn while the user can see it, everything else as before`() {
        val messages = Messages(latest = latest, notices = runs)

        assertSame(latest, messages.toShow(isVisible = false))
        val waiting = messages.without(latest)
        assertNull(waiting.toShow(isVisible = false))
        assertSame("anew and for its whole time", runs[0], waiting.toShow(isVisible = true))
        assertSame(offer, waiting.deleting(offer).toShow(isVisible = false))
    }

    @Test
    fun `a run is not told twice while its message waits, but anew if that was never shown`() {
        val run = Any()
        val first = Message(6, about = run)
        val again = Message(6, about = run)
        val messages = Messages(latest = latest).telling(first).telling(again).telling(Message(7, about = Any()))

        assertEquals("rotated meanwhile", listOf(3, 6, 7), shown(messages))
        assertSame(first, messages.without(latest).first)
        assertSame("the activity was closed and opened again", again, Messages().telling(again).first)
        assertSame("and once it is over", again, messages.without(first).telling(again).notices.last())
        assertEquals("nothing says that these are the same", listOf(4, 4), shown(Messages().telling(Message(4)).telling(Message(4))))
    }
}
