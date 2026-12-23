package eu.clearcontacts.app.ui.contact

import eu.clearcontacts.app.data.WriteResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StarSwitchTest {
    private val written = mutableListOf<Boolean>()

    /** What the phone has. */
    private var phone = false
    private var result: WriteResult = WriteResult.Done(1)
    private var isLocked = false
    private var isUnreadable = false
    private var writing = CompletableDeferred(Unit)
    private var showing = CompletableDeferred(Unit)

    private val star = StarSwitch(
        write = { star ->
            written += star
            writing.await()
            if (result is WriteResult.Done && !isLocked) phone = star
            result
        },
        read = { phone.takeUnless { isUnreadable } },
        awaitShown = { showing.await() },
    )

    private fun TestScope.tap(shown: Boolean) = if (star.tap(shown)) async { star.run() } else null

    @Test
    fun `the star stays as the user wants it until the contact is shown with it`() = runTest {
        showing = CompletableDeferred()

        val run = tap(shown = false)!!
        assertEquals("at once", true, star.wish.value)
        runCurrent()
        assertTrue("read, but not on the screen yet", phone)
        assertEquals(true, star.wish.value)

        showing.complete(Unit)
        assertTrue(run.await())
        assertNull(star.wish.value)
    }

    @Test
    fun `a tap while it is written is not lost`() = runTest {
        writing = CompletableDeferred()
        val run = tap(shown = false)!!
        runCurrent()

        assertNull("the first one goes on", tap(shown = false))
        assertEquals(false, star.wish.value)
        writing.complete(Unit)

        assertTrue(run.await())
        assertEquals(listOf(true, false), written)
        assertFalse(phone)
        assertNull(star.wish.value)
    }

    @Test
    fun `neither is one while the contact is not shown with it yet`() = runTest {
        showing = CompletableDeferred()
        val run = tap(shown = false)!!
        runCurrent()
        tap(shown = true)
        showing.complete(Unit)

        assertTrue(run.await())
        assertEquals(listOf(true, false), written)
        assertNull(star.wish.value)
    }

    @Test
    fun `a failure is told, and the star is as it was`() = runTest {
        result = WriteResult.Conflict

        assertFalse(tap(shown = false)!!.await())
        assertNull(star.wish.value)

        result = WriteResult.Done(1)
        assertTrue("and can be tried again", tap(shown = false)!!.await())
    }

    @Test
    fun `a star that the phone does not take is told as well`() = runTest {
        isLocked = true

        assertFalse(tap(shown = false)!!.await())
        assertNull(star.wish.value)

        isUnreadable = true
        assertTrue("nobody knows", tap(shown = false)!!.await())
    }
}
