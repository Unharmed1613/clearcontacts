package eu.clearcontacts.app.ui.trash

import eu.clearcontacts.app.data.BulkEnd
import eu.clearcontacts.app.data.BulkResult
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrashLogicTest {
    private val now = Instant.parse("2026-12-24T12:00:00Z")

    @Test
    fun `a contact deleted just now has 30 days left`() = assertEquals(30, daysLeft(now, now))

    @Test
    fun `a day later it has 29 days left`() = assertEquals(29, daysLeft(now - Duration.ofDays(1), now))

    @Test
    fun `the last hours count as one day`() {
        assertEquals(1, daysLeft(now - Duration.ofDays(30) + Duration.ofHours(2), now))
        assertEquals("not tidied up yet", 1, daysLeft(now - Duration.ofDays(31), now))
    }

    @Test
    fun `a date in the future is 30 days`() = assertEquals(30, daysLeft(now + Duration.ofDays(400), now))

    @Test
    fun `if everything worked the result is clean`() = assertTrue(isClean(BulkResult(2, emptyList())))

    @Test
    fun `a lost photo is not a clean result`() = assertFalse(isClean(BulkResult(1, emptyList(), withoutPhoto = listOf("Anna"))))

    @Test
    fun `a link with somebody else is not a clean result`() {
        assertFalse(isClean(BulkResult(1, emptyList(), linkedToo = listOf("Anna"))))
        assertFalse(isClean(BulkResult(1, emptyList(), maybeLinked = listOf("Anna"))))
    }

    @Test
    fun `nothing done or an early end is not a clean result`() {
        assertFalse(isClean(BulkResult(0, emptyList())))
        assertFalse(isClean(BulkResult(1, emptyList(), end = BulkEnd.Unreadable)))
    }
}
