package eu.clearcontacts.app.reminders

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.Upcoming
import eu.clearcontacts.app.data.MemoryStore
import eu.clearcontacts.app.data.Settings
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BirthdayReminderTest {
    private val device = AccountRef(null, null)
    private val cloud = AccountRef("me@example.org", "com.example")
    private val berlin = ZoneId.of("Europe/Berlin")
    private val settings = Settings(MemoryStore(), MemoryStore())
    private val problems = mutableListOf<Exception>()
    private val phone = object : ReminderPhone {
        var time: ZonedDateTime = at("2026-05-03T09:00")
        var clearDays = false
        var alarm: ZonedDateTime? = null
        var isAllowed = true
        var contacts = listOf(contact("Anna", "1985-05-03"))
        var problem: Exception? = null
        var reads = 0
        val shown = mutableListOf<List<Upcoming>>()

        override fun now() = time
        override fun hasClearDays() = clearDays
        override fun schedule(at: ZonedDateTime?) {
            alarm = at
        }

        override fun canNotify() = isAllowed
        override suspend fun contacts(): List<Contact> {
            reads++
            yield()
            problem?.let { throw it }
            return contacts
        }

        override suspend fun notify(birthdays: List<Upcoming>): Boolean {
            if (isAllowed) shown += birthdays
            return isAllowed
        }
    }

    /** The app is started anew each time. */
    private val reminder get() = BirthdayReminder(settings, phone) { _, problem -> problems += problem }

    private fun at(local: String, zone: ZoneId = berlin) = ZonedDateTime.of(LocalDateTime.parse(local), zone)

    private var nextId = 1L

    private fun contact(name: String, birthday: String, account: AccountRef = device) = Contact(
        nextId++, "", name, name, null,
        listOf(
            RawContact(nextId++, account, null, 1, false, listOf(DataRow(nextId++, MimeTypes.EVENT, mapOf(1 to birthday, 2 to MimeTypes.EVENT_TYPE_BIRTHDAY)))),
        ),
    )

    /** Who was named with which age, for each notification. */
    private val shown get() = phone.shown.map { all -> all.map { it.contact.displayName to it.turns } }
    private val anna = listOf("Anna" to 41)

    private suspend fun alarmAt(local: String, zone: ZoneId = berlin) {
        phone.time = at(local, zone)
        reminder.onAlarm()
    }

    private suspend fun startAt(local: String, zone: ZoneId = berlin) {
        phone.time = at(local, zone)
        reminder.rescheduleAndCatchUp()
    }

    private fun test(block: suspend () -> Unit) = runTest {
        settings.setBirthdayReminder(true)
        block()
    }

    // --- On and off ---

    @Test
    fun `without a choice there is no alarm and nobody looks at the contacts`() = runTest {
        phone.alarm = phone.time
        startAt("2026-05-03T10:00")
        alarmAt("2026-05-03T10:01")
        assertNull(phone.alarm)
        assertEquals(0, phone.reads)
        assertEquals(0, phone.shown.size)
    }

    @Test
    fun `cleardays changes nothing about what the user has chosen, before or after`() = runTest {
        phone.clearDays = true
        startAt("2026-05-03T10:00")
        assertNull("no choice yet", phone.alarm)

        settings.setBirthdayReminder(true)
        startAt("2026-05-03T10:00")
        assertEquals(listOf(anna), shown)
        phone.clearDays = false
        startAt("2026-05-03T10:01")
        assertEquals(at("2026-05-04T09:00"), phone.alarm)
        phone.clearDays = true
        startAt("2026-05-03T10:02")
        assertEquals(at("2026-05-04T09:00"), phone.alarm)

        settings.setBirthdayReminder(false)
        startAt("2026-05-03T10:03")
        assertNull(phone.alarm)
        phone.clearDays = false
        startAt("2026-05-03T10:04")
        assertNull("off stays off without cleardays", phone.alarm)
    }

    // --- The alarm ---

    @Test
    fun `reminds at the time and sets the next alarm`() = test {
        startAt("2026-05-03T08:00")
        assertEquals(at("2026-05-03T09:00"), phone.alarm)
        assertEquals("not before", 0, phone.shown.size)
        alarmAt("2026-05-03T09:04")
        assertEquals(listOf(anna), shown)
        assertEquals(at("2026-05-04T09:00"), phone.alarm)
    }

    @Test
    fun `without a birthday there is no notification`() = test {
        alarmAt("2026-05-04T09:00")
        assertEquals(1, phone.reads)
        assertEquals(0, phone.shown.size)
    }

    @Test
    fun `several people on one day come in one notification, sorted by name`() = test {
        phone.contacts = listOf(contact("Österreich", "--05-03"), contact("Zoe", "2000-05-03"), contact("Morgen", "--05-04")) + phone.contacts
        alarmAt("2026-05-03T09:00")
        assertEquals(listOf(listOf("Anna" to 41, "Österreich" to null, "Zoe" to 26)), shown)
    }

    @Test
    fun `a leapling is named on the 28th`() = test {
        phone.contacts = listOf(contact("Anna", "2000-02-29"))
        alarmAt("2027-02-28T09:00")
        assertEquals(listOf(listOf("Anna" to 27)), shown)
    }

    @Test
    fun `hidden accounts are left out`() = test {
        phone.contacts = listOf(contact("Versteckt", "--05-03", cloud))
        settings.setHiddenAccounts(setOf(cloud.key))
        alarmAt("2026-05-03T09:00")
        assertEquals(0, phone.shown.size)
    }

    // --- Once a day ---

    @Test
    fun `not twice a day, whatever happens`() = test {
        alarmAt("2026-05-03T09:00")
        startAt("2026-05-03T09:01")
        settings.setReminderTime(LocalTime.of(18, 0))
        startAt("2026-05-03T12:00")
        assertEquals(at("2026-05-03T18:00"), phone.alarm)
        alarmAt("2026-05-03T18:00")
        settings.setBirthdayReminder(false)
        startAt("2026-05-03T18:01")
        settings.setBirthdayReminder(true)
        startAt("2026-05-03T18:02")
        assertEquals(listOf(anna), shown)

        alarmAt("2027-05-03T18:00")
        assertEquals("but again next year", 2, phone.shown.size)
    }

    @Test
    fun `not twice if the alarm and a start come at the same moment`() = runTest {
        settings.setBirthdayReminder(true)
        val reminder = reminder
        listOf(async { reminder.onAlarm() }, async { reminder.rescheduleAndCatchUp() }, async { reminder.onAlarm() }).awaitAll()
        assertEquals(1, phone.shown.size)
    }

    @Test
    fun `the contacts are only read again for a new alarm, not for every start`() = test {
        phone.contacts = emptyList()
        alarmAt("2026-05-03T09:00")
        startAt("2026-05-03T09:30")
        startAt("2026-05-03T10:00")
        assertEquals(1, phone.reads)

        phone.contacts = listOf(contact("Neu", "--05-03"))
        settings.setReminderTime(LocalTime.of(18, 0))
        alarmAt("2026-05-03T18:00")
        assertEquals("the alarm sees what is there by now", 1, phone.shown.size)
    }

    // --- Late ---

    @Test
    fun `comes late on the same day if the phone was off`() = test {
        startAt("2026-05-02T20:00")
        startAt("2026-05-03T21:30")
        assertEquals(listOf(anna), shown)
        assertEquals(at("2026-05-04T09:00"), phone.alarm)
    }

    @Test
    fun `never comes on the next day`() = test {
        startAt("2026-05-02T20:00")
        startAt("2026-05-04T08:00")
        startAt("2026-05-04T10:00")
        assertEquals(0, phone.shown.size)
    }

    @Test
    fun `an alarm that is delayed beyond midnight neither reminds of yesterday nor too early of today`() = test {
        settings.setReminderTime(LocalTime.of(23, 59))
        phone.contacts = listOf(contact("Gestern", "--05-03"), contact("Heute", "--05-04"))
        alarmAt("2026-05-04T00:03")
        assertEquals(0, phone.shown.size)
        assertEquals(at("2026-05-04T23:59"), phone.alarm)
    }

    @Test
    fun `a time that was moved to earlier today is made up for`() = test {
        settings.setReminderTime(LocalTime.of(20, 0))
        startAt("2026-05-03T12:00")
        assertEquals(0, phone.shown.size)
        settings.setReminderTime(LocalTime.of(9, 0))
        startAt("2026-05-03T12:01")
        assertEquals(listOf(anna), shown)
    }

    // --- Time zones ---

    @Test
    fun `another time zone moves the alarm`() = test {
        startAt("2026-05-02T20:00")
        startAt("2026-05-02T14:00", ZoneId.of("America/New_York"))
        assertEquals(at("2026-05-03T09:00", ZoneId.of("America/New_York")), phone.alarm)
    }

    @Test
    fun `flying back to yesterday brings nothing twice`() = test {
        phone.contacts = listOf(contact("Zweiter", "--05-02"), contact("Dritter", "--05-03"))
        val tokyo = ZoneId.of("Asia/Tokyo")
        alarmAt("2026-05-02T09:00", tokyo)
        alarmAt("2026-05-03T09:00", tokyo)
        assertEquals(2, phone.shown.size)
        val honolulu = ZoneId.of("Pacific/Honolulu")
        startAt("2026-05-02T14:30", honolulu)
        alarmAt("2026-05-03T09:00", honolulu)
        assertEquals(2, phone.shown.size)
    }

    // --- When something is missing ---

    @Test
    fun `without access to the contacts there is neither a crash nor a text, and it is made up for`() = test {
        phone.problem = SecurityException()
        alarmAt("2026-05-03T09:00")
        assertEquals(0, phone.shown.size)
        assertEquals(1, problems.size)
        assertEquals("the chain goes on", at("2026-05-04T09:00"), phone.alarm)

        phone.problem = null
        startAt("2026-05-03T11:00")
        assertEquals(listOf(anna), shown)
    }

    @Test
    fun `while notifications are off it does not count as reminded`() = test {
        phone.isAllowed = false
        alarmAt("2026-05-03T09:00")
        assertEquals("no need to read them", 0, phone.reads)
        phone.isAllowed = true
        startAt("2026-05-03T11:00")
        assertEquals(listOf(anna), shown)
    }
}
