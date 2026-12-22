package eu.clearcontacts.app.reminders

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.Upcoming
import eu.clearcontacts.app.data.MemoryStore
import eu.clearcontacts.app.data.Settings
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings that cannot be read while there is a [problem], and not be written while there is a [writeProblem] or it [hangs]. */
private class FlakyStore(private val store: DataStore<Preferences> = MemoryStore()) : DataStore<Preferences> by store {
    var problem: Exception? = null
    var writeProblem: Exception? = null
    var hangs = false
    override val data = flow {
        problem?.let { throw it }
        emitAll(store.data)
    }

    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
        writeProblem?.let { throw it }
        if (hangs) awaitCancellation()
        // A real store writes to a file, during which the caller can be cancelled.
        delay(100)
        return store.updateData(transform)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class BirthdayReminderTest {
    private val device = AccountRef(null, null)
    private val cloud = AccountRef("me@example.org", "com.example")
    private val berlin = ZoneId.of("Europe/Berlin")
    private val store = FlakyStore()
    private val phoneStore = FlakyStore()
    private val settings = Settings(store, phoneStore)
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

        /** The other alarm, and as which try it comes. */
        var retry: Pair<ZonedDateTime, Int>? = null
        var clearDaysProblem: Exception? = null

        /** The contacts provider does not answer, and cannot be interrupted either. */
        var hangs = false

        /** How long reading the contacts takes, in milliseconds. */
        var readingTakes = 0L

        override fun now() = time
        override fun hasClearDays(): Boolean {
            clearDaysProblem?.let { throw it }
            return clearDays
        }

        override fun schedule(at: ZonedDateTime?) {
            alarm = at
            if (at == null) retry = null
        }

        override fun scheduleRetry(at: ZonedDateTime, count: Int) {
            retry = at to count
        }

        override fun canNotify() = isAllowed
        override suspend fun contacts(): List<Contact> {
            reads++
            yield()
            delay(readingTakes)
            if (hangs) withContext(NonCancellable) { CompletableDeferred<Unit>().await() }
            problem?.let { throw it }
            return contacts
        }

        override suspend fun notify(birthdays: List<Upcoming>): Boolean {
            if (isAllowed) shown += birthdays
            return isAllowed
        }
    }

    /** The app is started anew each time. */
    private val reminder get() = BirthdayReminder(settings, phone, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)) { _, problem -> problems += problem }

    /** The same with the time of a test. */
    private fun reminderIn(scheduler: TestCoroutineScheduler) =
        BirthdayReminder(settings, phone, CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))) { _, problem -> problems += problem }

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

    /** The other alarm fires. */
    private suspend fun retryAt(local: String) {
        val count = phone.retry!!.second
        phone.retry = null
        phone.time = at(local)
        reminder.onAlarm(count)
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
        settings.setReminderTime(LocalTime.of(22, 0))
        phone.contacts = listOf(contact("Gestern", "--05-03"), contact("Heute", "--05-04"))
        alarmAt("2026-05-04T00:03")
        assertEquals(0, phone.shown.size)
        assertEquals(at("2026-05-04T22:00"), phone.alarm)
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

    // --- Trying again ---

    @Test
    fun `contacts that cannot be read are tried again three times on the same day`() = test {
        phone.problem = IllegalStateException()
        alarmAt("2026-05-03T09:00")
        assertEquals(at("2026-05-03T09:15") to 1, phone.retry)
        retryAt("2026-05-03T09:20")
        assertEquals(at("2026-05-03T09:35") to 2, phone.retry)
        retryAt("2026-05-03T09:35")
        assertEquals(at("2026-05-03T09:50") to 3, phone.retry)
        retryAt("2026-05-03T09:50")
        assertNull("that was the last one", phone.retry)
        assertEquals(4, phone.reads)
        assertEquals(at("2026-05-04T09:00"), phone.alarm)

        startAt("2026-05-03T12:00")
        assertNull("nor for opening the app", phone.retry)
        alarmAt("2026-05-04T09:00")
        assertEquals("the next day begins anew", at("2026-05-04T09:15") to 1, phone.retry)
    }

    @Test
    fun `another try reminds as soon as it works`() = test {
        phone.problem = IllegalStateException()
        startAt("2026-05-03T09:30")
        phone.problem = null
        retryAt("2026-05-03T09:45")
        assertEquals(listOf(anna), shown)
        assertNull(phone.retry)
    }

    @Test
    fun `not tried again without access, nor beyond midnight`() = test {
        phone.problem = SecurityException()
        alarmAt("2026-05-03T09:00")
        assertNull(phone.retry)
        phone.problem = IllegalStateException()
        alarmAt("2026-05-03T23:50")
        assertNull(phone.retry)
        assertEquals(at("2026-05-04T09:00"), phone.alarm)
    }

    @Test
    fun `settings that cannot be read do not end the chain`() = test {
        store.problem = IOException()
        alarmAt("2026-05-03T09:00")
        for (count in 1..3) {
            val (time, number) = phone.retry!!
            assertEquals(phone.time.plusMinutes(15) to count, time to number)
            retryAt(time.toLocalDateTime().toString())
        }
        assertEquals("then tomorrow", at("2026-05-04T09:00") to 0, phone.retry)
        assertEquals(0, phone.shown.size)

        store.problem = null
        settings.setReminderTime(LocalTime.of(18, 0))
        retryAt("2026-05-04T09:00")
        assertEquals(at("2026-05-04T18:00"), phone.alarm)
    }

    @Test
    fun `cleardays that cannot be looked for does not end the chain`() = test {
        phone.clearDaysProblem = IllegalStateException()
        alarmAt("2026-05-03T09:00")
        assertEquals(at("2026-05-03T09:15") to 1, phone.retry)
    }

    @Test
    fun `contacts that do not answer are given up in time and tried again`() = runTest(timeout = 5.seconds) {
        settings.setBirthdayReminder(true)
        val reminder = reminder
        phone.hangs = true
        // Not part of the test, which would wait for it forever.
        val alarm = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).launch { reminder.onAlarm() }
        advanceTimeBy(9_500)
        assertTrue("Android allows 10 seconds", alarm.isCompleted)
        assertEquals(at("2026-05-03T09:15") to 1, phone.retry)
        assertEquals(at("2026-05-04T09:00"), phone.alarm)

        phone.hangs = false
        reminder.onAlarm(retries = 1)
        assertEquals("nobody is locked out", listOf(anna), shown)
    }

    // --- When it cannot be noted down ---

    @Test
    fun `a reminder that was shown is not tried again if that cannot be noted down`() = test {
        phoneStore.writeProblem = IOException()
        alarmAt("2026-05-03T09:00")
        assertEquals(listOf(anna), shown)
        assertEquals("it is told", 1, problems.size)
        assertNull(phone.retry)
        assertEquals(at("2026-05-04T09:00"), phone.alarm)
    }

    @Test
    fun `a store that hangs neither brings another try nor takes longer than Android allows`() = runTest {
        settings.setBirthdayReminder(true)
        val reminder = reminderIn(testScheduler)
        phoneStore.hangs = true
        phone.readingTakes = 7_900
        val alarm = launch { reminder.onAlarm() }
        advanceTimeBy(9_500)
        assertTrue("Android allows 10 seconds", alarm.isCompleted)
        assertEquals(listOf(anna), shown)
        assertNull(phone.retry)

        phoneStore.hangs = false
        phone.readingTakes = 0
        reminder.onAlarm()
        assertEquals("the same process still knows", listOf(anna), shown)
    }

    @Test
    fun `it is noted down even if the time is up right after it was shown`() = runTest {
        settings.setBirthdayReminder(true)
        phone.readingTakes = 7_950
        reminderIn(testScheduler).onAlarm()
        assertEquals(listOf(anna), shown)
        assertEquals(LocalDate.parse("2026-05-03"), settings.remindedOn.first())
        assertNull(phone.retry)

        phone.readingTakes = 0
        reminderIn(testScheduler).onAlarm()
        assertEquals("nor by a new process", listOf(anna), shown)
    }

    // --- Day after day ---

    @Test
    fun `at every time that can be chosen it comes on every day once, however late Android is`() = runTest(timeout = 60.seconds) {
        settings.setBirthdayReminder(true)
        phone.contacts = listOf(contact("Immer", "--05-03"))
        val random = Random(16)
        // The clocks change in the night, in Santiago at midnight itself.
        for ((zone, start) in listOf("Europe/Berlin" to "2026-03-20", "Europe/Berlin" to "2026-10-16", "America/Santiago" to "2026-03-27", "America/Santiago" to "2026-08-28")) {
            for (minute in 0 until 24 * 60) {
                val settings = Settings(MemoryStore(), MemoryStore())
                settings.setBirthdayReminder(true)
                settings.setReminderTime(LocalTime.of(minute / 60, minute % 60))
                val reminder = BirthdayReminder(settings, phone, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)) { _, problem -> throw problem }
                phone.shown.clear()
                phone.time = LocalDate.parse(start).atStartOfDay(ZoneId.of(zone)).minusMinutes(1)
                phone.alarm = nextTriggerAt(phone.time, settings.reminderTime.first())
                val days = List(16) {
                    phone.time = phone.alarm!!.plusSeconds(listOf(0L, 3_600L, random.nextLong(3_601)).random(random))
                    val day = phone.time.toLocalDate()
                    phone.contacts = listOf(contact("Immer", "--%02d-%02d".format(day.monthValue, day.dayOfMonth)))
                    reminder.onAlarm()
                    day
                }
                val expected = List(16) { LocalDate.parse(start).plusDays(it.toLong()) }
                assertEquals("$zone, minute $minute", expected, days)
                assertEquals("$zone, minute $minute", expected, phone.shown.map { it.single().date })
            }
        }
    }
}
