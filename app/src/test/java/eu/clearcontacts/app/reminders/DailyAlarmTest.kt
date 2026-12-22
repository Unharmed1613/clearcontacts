package eu.clearcontacts.app.reminders

import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyAlarmTest {
    private val nine = LocalTime.of(9, 0)
    private fun berlin(local: String) = ZonedDateTime.of(LocalDateTime.parse(local), ZoneId.of("Europe/Berlin"))

    @Test
    fun `today if the time is still to come, otherwise tomorrow`() {
        assertEquals(berlin("2026-12-22T09:00"), nextTriggerAt(berlin("2026-12-22T08:59:59"), nine))
        assertEquals(berlin("2026-12-23T09:00"), nextTriggerAt(berlin("2026-12-22T09:00"), nine))
        assertEquals(berlin("2027-01-01T09:00"), nextTriggerAt(berlin("2026-12-31T23:59"), nine))
        assertEquals(berlin("2026-12-23T00:00"), nextTriggerAt(berlin("2026-12-22T12:00"), LocalTime.MIDNIGHT))
    }

    @Test
    fun `is reached from then on until midnight`() {
        assertFalse(isReminderTimeReached(berlin("2026-12-22T08:59:59"), nine))
        assertTrue(isReminderTimeReached(berlin("2026-12-22T09:00"), nine))
        assertTrue(isReminderTimeReached(berlin("2026-12-22T23:59:59"), nine))
        assertFalse(isReminderTimeReached(berlin("2026-12-23T00:00"), nine))
    }

    @Test
    fun `9 stays 9 when the clocks change in the night`() {
        assertEquals(23 * 3_600L, nextTriggerAt(berlin("2026-03-28T09:00"), nine).toEpochSecond() - berlin("2026-03-28T09:00").toEpochSecond())
        assertEquals(25 * 3_600L, nextTriggerAt(berlin("2026-10-24T09:00"), nine).toEpochSecond() - berlin("2026-10-24T09:00").toEpochSecond())
    }

    @Test
    fun `a time that is left out comes an hour later, once`() {
        val half = LocalTime.of(2, 30)
        val trigger = nextTriggerAt(berlin("2026-03-29T01:59"), half)
        assertEquals(berlin("2026-03-29T03:30"), trigger)
        assertFalse("the clock shows 3:00", isReminderTimeReached(berlin("2026-03-29T03:00"), half))
        assertTrue(isReminderTimeReached(trigger, half))
        assertEquals(berlin("2026-03-30T02:30"), nextTriggerAt(trigger, half))
    }

    @Test
    fun `a time that comes twice counts once`() {
        val half = LocalTime.of(2, 30)
        val first = berlin("2026-10-25T02:30").withEarlierOffsetAtOverlap()
        assertEquals(first, nextTriggerAt(berlin("2026-10-25T01:00"), half))
        val second = first.withLaterOffsetAtOverlap()
        assertTrue("2:10 for the second time", isReminderTimeReached(second.minusMinutes(20), half))
        assertEquals(berlin("2026-10-26T02:30"), nextTriggerAt(second.minusMinutes(20), half))
    }
}
