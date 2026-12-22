package eu.clearcontacts.app.data

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TodayTest {
    private val changes = MutableSharedFlow<Unit>()
    private val seen = mutableListOf<LocalDate>()

    /** What the clock showed when the test began. */
    private var start = ZonedDateTime.parse("2026-12-30T23:59:00+01:00[Europe/Berlin]")

    private fun TestScope.watch() {
        backgroundScope.launch { today(changes) { start.plus(currentTime, ChronoUnit.MILLIS) }.collect { seen += it } }
        runCurrent()
    }

    private fun days(vararg days: String) = days.map(LocalDate::parse)

    @Test
    fun `the day changes at midnight, also at the end of the year`() = runTest {
        watch()
        advanceTimeBy(59_000)
        assertEquals(days("2026-12-30"), seen)
        advanceTimeBy(2_000)
        assertEquals(days("2026-12-30", "2026-12-31"), seen)
        advanceTimeBy(24 * 3_600_000)
        assertEquals(days("2026-12-30", "2026-12-31", "2027-01-01"), seen)
    }

    @Test
    fun `a day can have 23 or 25 hours`() = runTest {
        for (day in listOf("2026-03-29", "2026-10-25")) {
            seen.clear()
            start = LocalDate.parse(day).atStartOfDay(ZoneId.of("Europe/Berlin")).minus(currentTime, ChronoUnit.MILLIS)
            watch()
            val hours = if (day == "2026-03-29") 23L else 25L
            advanceTimeBy(hours * 3_600_000 - 1_000)
            assertEquals(days(day), seen.distinct())
            advanceTimeBy(2_000)
            assertEquals(LocalDate.parse(day).plusDays(1), seen.last())
        }
    }

    @Test
    fun `another time zone or time counts at once`() = runTest {
        watch()
        start = start.withZoneSameInstant(ZoneId.of("Asia/Tokyo"))
        changes.emit(Unit)
        runCurrent()
        start = start.minusDays(7)
        changes.emit(Unit)
        runCurrent()
        assertEquals(days("2026-12-30", "2026-12-31", "2026-12-24"), seen)
    }
}
