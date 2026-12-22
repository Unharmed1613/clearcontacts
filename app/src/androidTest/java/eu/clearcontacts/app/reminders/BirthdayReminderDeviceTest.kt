package eu.clearcontacts.app.reminders

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.notification.StatusBarNotification
import android.view.accessibility.AccessibilityNodeInfo
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.MainActivity
import eu.clearcontacts.app.R
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.data.Settings
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real notifications about "ZZ Test" contacts of the Device account. Everybody else's birthdays are left out by the ids, and
 * the settings are the test's own except where the receiver is called.
 */
@RunWith(AndroidJUnit4::class)
class BirthdayReminderDeviceTest {
    @get:Rule
    val permissions: GrantPermissionRule = GrantPermissionRule.grant(
        *listOfNotNull(
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.WRITE_CONTACTS,
            Manifest.permission.POST_NOTIFICATIONS.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU },
        ).toTypedArray(),
    )

    private val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as ClearContactsApp
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private val folder = File(app.cacheDir, "reminder-test-${UUID.randomUUID()}")
    private val settings = Settings(store("settings"), store("phone"))
    private val own = mutableSetOf<Long>()
    private var activity: Activity? = null

    private fun store(name: String) = PreferenceDataStoreFactory.create(scope = scope) { File(folder, "$name.preferences_pb") }

    private val phone = AndroidReminderPhone(
        app,
        load = { app.reader.loadNow().filter { contact -> contact.raws.any { it.id in own } } },
        displayOrder = { settings.displayOrder.first() },
    )

    /** Does not touch the alarm of the app. */
    private val reminder = BirthdayReminder(settings, object : ReminderPhone by phone {
        override fun schedule(at: ZonedDateTime?) = Unit
        override fun scheduleRetry(at: ZonedDateTime, count: Int) = Unit
    }, app.scope)

    @Before
    fun prepare() {
        TestContacts.deleteAll()
        notifications.cancel(BirthdayNotifier.NOTIFICATION_ID)
        runBlocking {
            settings.setBirthdayReminder(true)
            // Reached at any time of the day.
            settings.setReminderTime(LocalTime.MIDNIGHT)
        }
    }

    @After
    fun tearDown() {
        notifications.cancel(BirthdayNotifier.NOTIFICATION_ID)
        instrumentation.runOnMainSync { activity?.finish() }
        TestContacts.deleteAll()
        scope.cancel()
        folder.deleteRecursively()
    }

    @Test
    fun oneBirthdayNamesThePersonAndOpensTheContact() {
        // 28 years, so that 29 February exists then as well.
        create("ZZ Test Anna", LocalDate.now().minusYears(28).toString())
        create("ZZ Test Morgen", LocalDate.now().plusDays(1).toString())
        runBlocking { reminder.onAlarm() }

        val shown = awaitNotification().notification
        assertEquals("ZZ Test Anna (28)", shown.text())
        assertEquals(Notification.VISIBILITY_PRIVATE, shown.visibility)
        assertNull("the locked screen names nobody", shown.publicVersion.text())
        assertEquals(BirthdayNotifier.CHANNEL_ID, shown.channelId)

        tap(shown)
        await("ZZ Test Anna")
        await(app.getString(R.string.edit))
    }

    @Test
    fun severalBirthdaysComeTogetherAndOpenTheList() {
        val day = "%02d-%02d".format(LocalDate.now().monthValue, LocalDate.now().dayOfMonth)
        create("ZZ Test Bert", "--$day")
        create("ZZ Test Anna", LocalDate.now().minusYears(28).toString())
        runBlocking { reminder.onAlarm() }

        val shown = awaitNotification().notification
        val text = shown.text()!!
        assertTrue(text, text.startsWith("ZZ Test Anna (28)") && text.endsWith("ZZ Test Bert"))

        tap(shown)
        await(app.getString(R.string.birthdays))
        await("ZZ Test Anna")
        await("ZZ Test Bert")
    }

    @Test
    fun aSecondAlarmOnTheSameDayShowsNothing() {
        create("ZZ Test Anna", LocalDate.now().toString())
        runBlocking { reminder.onAlarm() }
        awaitNotification()
        notifications.cancel(BirthdayNotifier.NOTIFICATION_ID)
        runBlocking {
            reminder.onAlarm()
            reminder.rescheduleAndCatchUp()
        }
        Thread.sleep(1_000)
        assertNull(current())
    }

    /** With the settings of the app, but as if it had reminded today, so that nobody's contacts are read. */
    @Test
    fun theAlarmIsSetAgainAfterBooting() {
        val (before, phoneBefore) = runBlocking { app.settings.store.data.first() to app.settings.phone.data.first() }
        try {
            runBlocking {
                app.settings.setRemindedOn(LocalDate.now())
                app.settings.setBirthdayReminder(true)
            }
            DailyAlarm.set(app, null)
            assertNull(alarm())

            instrumentation.runOnMainSync { BootReceiver().onReceive(app, Intent("eu.clearcontacts.app.OTHER")) }
            Thread.sleep(1_000)
            assertNull("only what Android sends", alarm())

            instrumentation.runOnMainSync { BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED)) }
            val end = System.currentTimeMillis() + 5_000
            while (alarm() == null && System.currentTimeMillis() < end) Thread.sleep(50)
            assertNotNull(alarm())
        } finally {
            runBlocking {
                // Exactly as they were, also what was not set at all.
                app.settings.store.updateData { before }
                app.settings.phone.updateData { phoneBefore }
                app.birthdayReminder.rescheduleAndCatchUp()
            }
        }
    }

    private fun alarm(): PendingIntent? =
        PendingIntent.getBroadcast(app, 0, Intent(app, AlarmReceiver::class.java), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)

    private fun create(name: String, birthday: String) {
        own += TestContacts.createRaw(name, DataRow(0, MimeTypes.EVENT, mapOf(1 to birthday, 2 to MimeTypes.EVENT_TYPE_BIRTHDAY)))
    }

    private fun Notification.text(): String? = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    private fun current(): StatusBarNotification? = notifications.activeNotifications.firstOrNull { it.id == BirthdayNotifier.NOTIFICATION_ID }

    private fun awaitNotification(): StatusBarNotification {
        val end = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < end) {
            current()?.let { return it }
            Thread.sleep(50)
        }
        throw AssertionError("No notification")
    }

    private fun tap(shown: Notification) {
        val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
        shown.contentIntent.send()
        activity = instrumentation.waitForMonitorWithTimeout(monitor, 5_000)
        assertNotNull("the app has not opened", activity)
    }

    /** Waits for [text] on the screen, also as a description. */
    private fun await(text: String) {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            val isThere = nodes(instrumentation.uiAutomation.rootInActiveWindow)
                .any { it.isVisibleToUser && (it.text?.toString() == text || it.contentDescription?.toString() == text) }
            if (isThere) return
            Thread.sleep(50)
        }
        throw AssertionError("Not on the screen: $text")
    }

    private fun nodes(node: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> = sequence {
        if (node == null) return@sequence
        yield(node)
        for (index in 0 until node.childCount) yieldAll(nodes(node.getChild(index)))
    }
}
