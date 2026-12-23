package eu.clearcontacts.app

import android.Manifest
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.Difference
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.SearchIndex
import eu.clearcontacts.app.core.sortedByTitle
import eu.clearcontacts.app.core.titleOf
import eu.clearcontacts.app.core.upcoming
import eu.clearcontacts.app.data.BulkActions
import eu.clearcontacts.app.data.ContactReader
import eu.clearcontacts.app.data.ContactsState
import eu.clearcontacts.app.data.PhotoOrigins
import eu.clearcontacts.app.data.Reason
import eu.clearcontacts.app.data.Restoring
import eu.clearcontacts.app.data.SafetyCopies
import eu.clearcontacts.app.data.WriteResult
import eu.clearcontacts.app.data.account
import eu.clearcontacts.app.ui.list.listContent
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.util.Locale
import java.util.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.ClassRule
import org.junit.Test
import org.junit.runner.RunWith

private const val CONTACTS = 2_000

/** Restoring all of them would take very long; the time for each depends on how many there are on the phone. */
private const val RESTORED = 200

/**
 * How long things take with 2,000 "ZZ Test" contacts of the Device account, every tenth of them with a photo. Skipped unless
 * asked for with `am instrument -w -e class eu.clearcontacts.app.BigListTest -e big true …`, for a single measurement with
 * `BigListTest#name`. The times are printed.
 *
 * Only for a phone without real contacts: the Safety copies hold everybody's, although they stay in the app's cache, are
 * deleted at the end, and only cards of the test contacts are restored. The contacts are deleted by their ids, those of a
 * run that was killed by the next one.
 */
@RunWith(AndroidJUnit4::class)
class BigListTest {
    private val copies = SafetyCopies(File(dir, "safety"), app.reader)
    private val phone = Restoring(copies, app.reader, app.writer, app.accounts, PhotoOrigins(File(dir, "origins"))) { "49" }
    private val bulk = BulkActions(
        makeCopy = copies::add,
        // Whoever is restored has a new id, which has to be known at once as well.
        create = { account, rows, starred -> app.writer.create(account, rows, starred).also { if (it is WriteResult.Done) kept.appendText("${it.rawId}\n") } },
        takesNew = { true },
        phone = phone,
        merging = app.merging,
        moving = app.moving,
        tidyUp = copies::tidyUp,
    )

    @After
    fun deleteCopies() {
        dir.deleteRecursively()
    }

    @Test
    fun theListIsReadyInTime() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + Job())
        try {
            // Everything between opening the app and the list: a reader of its own, as the app's may have read already.
            val (shown, millis) = timed("List") {
                val reader = ContactReader(app, scope)
                reader.refresh()
                val contacts = reader.state.filterIsInstance<ContactsState.Ready>().first().contacts
                SearchIndex(contacts, "49")
                listContent(contacts, NameOrder.FIRST_LAST, Locale.getDefault())
                contacts
            }
            assertTrue("${shown.size} contacts", shown.size >= CONTACTS)
            assertTrue("$millis ms", millis < 3_000)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun safetyCopyAndComparison() = runBlocking {
        val (copy) = timed("Safety copy") { copies.create(Reason.MERGE).getOrThrow() }
        val (comparison) = timed("Comparison with photos") { phone.compare(copy, withPhotos = true) }
        // Among all contacts of the phone; the message must not name them.
        assertEquals(0, comparison.diff.differences.size)
        assertEquals(0, comparison.broken)
    }

    @Test
    fun restoring() = runBlocking {
        val copy = copies.create(Reason.MERGE).getOrThrow()
        val chosen = TestContacts.ids().take(RESTORED)
        for (part in chosen.chunked(100)) assertTrue(app.writer.delete(part) is WriteResult.Done)
        val missing = phone.compare(copy, withPhotos = true).offered.filter {
            it is Difference.Missing && it.account == AccountRef(null, null) && it.card.meta?.rawId in chosen && titleOf(it.card.rows)?.startsWith("ZZ Test") == true
        }
        assertEquals(RESTORED, missing.size)

        val (result) = timed("Restoring $RESTORED, with a new safety copy") { bulk.restore(missing, copy, null).getOrThrow() }

        assertEquals(RESTORED, result.done)
        assertEquals(0, result.failed.size)
    }

    @Test
    fun backgroundCheckForBirthdays() = runBlocking {
        val (_, millis) = timed("Check for birthdays") {
            upcoming(app.reader.loadNow().sortedByTitle(NameOrder.FIRST_LAST, Locale.getDefault()), LocalDate.now())
        }
        assertTrue("The reminder gives up after 8 s, this took $millis ms", millis < 8_000)
    }

    /** Runs [block] and returns what it gives and how many milliseconds it took. */
    private inline fun <T> timed(what: String, block: () -> T): Pair<T, Long> {
        val start = SystemClock.elapsedRealtime()
        val result = block()
        val millis = SystemClock.elapsedRealtime() - start
        tell("$what: $millis ms")
        return result to millis
    }

    companion object {
        @JvmField
        @ClassRule
        val permissions: GrantPermissionRule =
            GrantPermissionRule.grant(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

        private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
        private val app get() = instrumentation.targetContext.applicationContext as ClearContactsApp
        private val dir get() = File(app.cacheDir, "big-test")

        /** Which contacts there are, in case the run is killed. */
        private val kept get() = File(app.filesDir, "zz-test-big-ids")

        private val isWanted get() = InstrumentationRegistry.getArguments().getString("big") == "true"

        private fun tell(line: String) = instrumentation.sendStatus(0, Bundle().apply { putString("stream", "\n$line") })

        @JvmStatic
        @BeforeClass
        fun create() {
            assumeTrue("Creates 2,000 contacts, only with -e big true", isWanted)
            TestContacts.deleteKept(kept)
            dir.deleteRecursively()
            val photos = List(20) { photo(it.toLong()) }
            repeat(CONTACTS) { index ->
                val rows = buildList {
                    add(DataRow(0, MimeTypes.PHONE, mapOf(1 to "0421 ${1_000_000 + index}", 2 to "2")))
                    add(DataRow(0, MimeTypes.EMAIL, mapOf(1 to "zz.test$index@example.org", 2 to "1")))
                    add(DataRow(0, MimeTypes.EVENT, mapOf(1 to LocalDate.of(1980, 1, 1).plusDays(index.toLong()).toString(), 2 to MimeTypes.EVENT_TYPE_BIRTHDAY)))
                    if (index % 10 == 0) add(DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = photos[index / 10 % photos.size]))
                }
                val id = TestContacts.createRaw("ZZ Test %04d".format(Locale.ROOT, index), *rows.toTypedArray())
                kept.appendText("$id\n")
            }
        }

        /** Also after a failure, and if only some of them were created. */
        @JvmStatic
        @AfterClass
        fun delete() {
            if (!isWanted) return
            TestContacts.deleteAll()
            assertEquals("All deleted again", 0, TestContacts.count())
            kept.delete()
            dir.deleteRecursively()
        }

        private fun photo(seed: Long): ByteArray {
            val random = Random(seed)
            val bitmap = Bitmap.createBitmap(IntArray(400 * 400) { random.nextInt() }, 400, 400, Bitmap.Config.ARGB_8888)
            return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        }
    }
}
