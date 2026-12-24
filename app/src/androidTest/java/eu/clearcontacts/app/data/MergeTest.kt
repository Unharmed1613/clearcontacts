package eu.clearcontacts.app.data

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.os.TransactionTooLargeException
import android.provider.ContactsContract.AggregationExceptions
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MergeObstacle
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.conflictingDefaults
import eu.clearcontacts.app.core.photoWrite
import eu.clearcontacts.app.core.shownPhoto
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Merges and links "ZZ Test" contacts of the Device account, each found by its id. The Safety copies hold everybody's
 * contacts: they stay in the app's cache and are deleted at the end.
 */
@RunWith(AndroidJUnit4::class)
class MergeTest {
    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ClearContactsApp
    private val dir = File(app.cacheDir, "merge-test")
    private val copies = SafetyCopies(dir, app.reader)
    private val phone = Restoring(copies, app.reader, app.writer, app.accounts, PhotoOrigins(File(dir, "origins"))) { "49" }
    private val pairs = Pairs(app.reader::loadByRaw, app.reader::forMerging, app.accounts::all, { app.pendingDelete.hidden.value }, { "49" })
    private val merging = Merging(
        pairs, app.pendingDelete,
        Trash(CardStore(File(dir, "trash"), CardFiles(app.reader)), app.reader::loadByRaw, app.reader::exists, { app.writer.deleteIfUnchanged(it) }),
        History(CardStore(File(dir, "history"), CardFiles(app.reader))),
        app.writer::merge,
    )
    private val bulk = BulkActions(copies, app.writer, app.accounts, phone, merging, app.moving)

    @Before
    fun clean() {
        TestContacts.deleteAll()
        dir.deleteRecursively()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
        TestContacts.deleteAll()
    }

    private fun number(value: String) = DataRow(0, MimeTypes.PHONE, mapOf(1 to value, 2 to "2"))
    private fun note(text: String) = DataRow(0, MimeTypes.NOTE, mapOf(1 to text))
    private fun photo(color: Int): DataRow {
        val bitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        return DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = jpeg)
    }

    private fun website(address: String) = DataRow(0, MimeTypes.WEBSITE, mapOf(1 to address))

    /**
     * Two that Android does not link by itself. The first one is the fuller, so it stays, whatever the [second] has. Several
     * pairs need other [names] and another [block] of numbers each, or Android links them with each other.
     */
    private fun createPair(vararg second: DataRow, names: Pair<String, String> = "Anna" to "Berta", block: Int = 1): Pair<Long, Long> {
        val websites = List(5) { website("https://zz$it.example.org") }
        val ids = TestContacts.createRaw(
            "ZZ Test ${names.first}", number("0421 ${block}00001"), number("0421 ${block}00002"), number("0421 ${block}00003"), note("Eins"), *websites.toTypedArray(),
        ) to TestContacts.createRaw("ZZ Test ${names.second}", number("+49 421 ${block}00001"), *second)
        assertTrue(runBlocking { app.writer.separate(listOf(ids.first), listOf(ids.second)) } is WriteResult.Done)
        return ids
    }

    private fun raw(id: Long): RawContact = runBlocking { app.reader.loadByRaw(id) }.contact!!.raws.single { it.id == id }
    private fun isGone(id: Long) = runBlocking { app.reader.loadByRaw(id) } == ContactRead.Gone
    private fun RawContact.texts(mimeType: String) = rows.filter { it.mimeType == mimeType }.map { it.values[1] }
    private suspend fun read(ids: Pair<Long, Long>) = pairs.read(ids.first, ids.second) as PairRead.Found
    private fun contactOf(id: Long) = runBlocking { app.reader.loadByRaw(id) }.contact!!.raws.map { it.id }.toSet()

    @Test
    fun mergeWritesAndDeletesTogether() = runBlocking {
        val ids = createPair(number("0421 100009"), note("Zwei\n\n[clearcontacts]\nKunde: 1"), photo(Color.RED), DataRow(0, "vnd.android.cursor.item/vnd.zz.test", mapOf(1 to "x"), blob = byteArrayOf(1, 2)))
        TestContacts.star(app.reader.loadByRaw(ids.second).contact!!.id)
        val plan = read(ids).plan!!
        assertEquals(ids, plan.keep.id to plan.remove.id)

        assertEquals(WriteResult.Done(ids.first), bulk.merge(plan, mapOf(MimeTypes.NAME to plan.choices.single().b), CleanupSession()))

        assertTrue(isGone(ids.second))
        val merged = raw(ids.first)
        assertEquals(listOf("ZZ Test Berta"), merged.texts(MimeTypes.NAME))
        assertEquals(listOf("0421 100001", "0421 100002", "0421 100003", "0421 100009"), merged.texts(MimeTypes.PHONE))
        assertEquals(listOf("Eins\n\nZwei\n\n[clearcontacts]\nKunde: 1"), merged.texts(MimeTypes.NOTE))
        assertTrue("a Favorite", merged.starred)
        assertEquals(listOf<Byte>(1, 2), merged.rows.single { it.mimeType.endsWith("vnd.zz.test") }.blob!!.toList())
        assertTrue("the whole photo", merged.shownPhoto!!.values[14] != null && app.reader.fullPhoto(merged) != null)
        assertEquals(1, TestContacts.count())
    }

    @Test
    fun mergeStopsWhenEitherContactChanged() = runBlocking {
        for (changed in listOf(0, 1)) {
            val ids = createPair(number("0421 100009"))
            val plan = read(ids).plan!!
            val other = if (changed == 0) ids.first else ids.second
            assertTrue(app.writer.update(raw(other), listOf(RowChange.Insert(note("neu")))) is WriteResult.Done)
            val before = listOf(raw(ids.first), raw(ids.second))

            assertEquals(WriteResult.Conflict, bulk.merge(plan, emptyMap(), CleanupSession()))
            assertEquals("also at the very last moment", WriteResult.Conflict, app.writer.merge(plan.keep, plan.changes, plan.remove))

            assertEquals(before, listOf(raw(ids.first), raw(ids.second)))
            // Android would link the next two with these.
            TestContacts.deleteAll()
        }
    }

    @Test
    fun mergeOfADeletedContactWritesNothing() = runBlocking {
        val ids = createPair(number("0421 100009"))
        val plan = read(ids).plan!!
        assertTrue(app.writer.delete(listOf(ids.second)) is WriteResult.Done)
        val before = raw(ids.first)

        assertEquals(WriteResult.Conflict, bulk.merge(plan, emptyMap(), CleanupSession()))

        assertEquals(before, raw(ids.first))
    }

    @Test
    fun oneSafetyCopyPerSession() = runBlocking {
        val session = CleanupSession()
        // All before the copy, as whoever is newer needs another one.
        val pairs = listOf("Anna" to "Berta", "Clara" to "Dieter", "Emil" to "Frieda", "Gustav" to "Helene")
            .mapIndexed { index, names -> createPair(number("0421 90000$index"), names = names, block = index + 1) }

        for (ids in pairs) assertTrue(bulk.merge(read(ids).plan!!, emptyMap(), session) is WriteResult.Done)

        assertEquals(listOf(Reason.MERGE), copies.list().map { it.reason })
        assertEquals(4, TestContacts.count())
    }

    @Test
    fun whoIsNewerThanTheCopyGetsIntoANewOne() = runBlocking {
        val session = CleanupSession()
        val (first, second) = createPair(number("0421 100009"), note("Zwei"), photo(Color.RED), DataRow(0, MimeTypes.EMAIL, mapOf(1 to "zz@example.org", 2 to "1")))
        assertTrue(bulk.merge(read(first to second).plan!!, emptyMap(), session) is WriteResult.Done)
        val third = TestContacts.createRaw("ZZ Test Clara", number("0421 100001"))
        assertTrue(app.writer.separate(listOf(first), listOf(third)) is WriteResult.Done)

        // The third is newer than the copy.
        assertTrue(bulk.merge(read(first to third).plan!!, emptyMap(), session) is WriteResult.Done)
        assertEquals(2, copies.list().size)
    }

    @Test
    fun anOwnMergeIsCoveredByTheCopyBefore() = runBlocking {
        val session = CleanupSession()
        val ids = createPair(number("0421 100009"), note("Zwei"), DataRow(0, MimeTypes.EMAIL, mapOf(1 to "zz@example.org", 2 to "1")))
        val third = TestContacts.createRaw("ZZ Test Clara", number("0421 100001"))
        assertTrue(app.writer.separate(ids.toList(), listOf(third)) is WriteResult.Done)

        assertTrue(bulk.merge(read(ids).plan!!, emptyMap(), session) is WriteResult.Done)
        assertTrue(bulk.merge(read(ids.first to third).plan!!, emptyMap(), session) is WriteResult.Done)

        assertEquals("Android has only added what isResult expects", 1, copies.list().size)
    }

    @Test
    fun linkingLeavesTheLinksOfEachContactLoose() = runBlocking {
        // Within one account a name alone is not enough for Android.
        val ids = listOf("Eins" to "0421 500001", "Eins" to "0421 500001", "Zwei" to "0421 500002").map { (name, value) -> TestContacts.createRaw("ZZ Test Lose $name", number(value)) }
        assertEquals("linked by Android", ids.take(2).toSet(), contactOf(ids[0]))

        assertTrue(app.writer.link(ids.take(2), ids.drop(2)) is WriteResult.Done)

        assertEquals(ids.toSet(), contactOf(ids[0]))
        val marks = app.contentResolver.query(
            AggregationExceptions.CONTENT_URI, arrayOf(AggregationExceptions.RAW_CONTACT_ID1, AggregationExceptions.RAW_CONTACT_ID2), null, null, null,
        )!!.use { cursor -> generateSequence { if (cursor.moveToNext()) setOf(cursor.getLong(0), cursor.getLong(1)) else null }.toList() }
        assertTrue("no mark between the first two", ids.take(2).toSet() !in marks)
    }

    @Test
    fun noMergeWithoutSafetyCopy() = runBlocking {
        val ids = createPair(number("0421 100009"))
        val plan = read(ids).plan!!
        val failing = SafetyCopies(dir, load = { throw IOException("cannot be read") }, withThumbnails = { it }, fullPhoto = { null })

        val result = BulkActions(failing, app.writer, app.accounts, phone, merging, app.moving).merge(plan, emptyMap(), CleanupSession())

        assertTrue("$result", result is WriteResult.Failed && result.cause is NoSafetyCopyException)
        assertEquals(listOf(plan.keep.version, plan.remove.version), listOf(raw(ids.first).version, raw(ids.second).version))
    }

    @Test
    fun tooManyOperationsWriteNothing() = runBlocking {
        val ids = createPair()
        val (keep, remove) = raw(ids.first) to raw(ids.second)

        val result = app.writer.merge(keep, List(500) { RowChange.Insert(number("0421 3000$it")) }, remove)

        assertTrue("$result", result is WriteResult.Failed && result.cause is TransactionTooLargeException)
        assertEquals(listOf(keep, remove), listOf(raw(ids.first), raw(ids.second)))
    }

    @Test
    fun aPhotoIsNotMadeWorseWithoutAWord() = runBlocking {
        val ids = createPair()
        val (keep, remove) = raw(ids.first) to raw(ids.second)
        val random = Random(1)
        val bitmap = Bitmap.createBitmap(IntArray(720 * 720) { random.nextInt() or 0xFF000000.toInt() }, 720, 720, Bitmap.Config.ARGB_8888)
        val noise = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        // Together a little more than the megabyte Android allows; with a photo compressed more it would be less.
        val text = "x".repeat((1024 * 1024 - noise.size) / 2 + 20_000)

        val result = app.writer.merge(keep, listOf(RowChange.Insert(note(text)), keep.photoWrite(noise)), remove)

        assertTrue("$result", result is WriteResult.Failed && result.cause is TransactionTooLargeException)
        assertEquals(listOf(keep, remove), listOf(raw(ids.first), raw(ids.second)))
    }

    @Test
    fun aPhotoThatCannotBeStoredDeletesNothing() = runBlocking {
        val ids = createPair(number("0421 100009"))
        val (keep, remove) = raw(ids.first) to raw(ids.second)

        val result = app.writer.merge(keep, listOf(RowChange.Insert(DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = byteArrayOf(1, 2, 3)))), remove)

        assertTrue("$result", result is WriteResult.Failed)
        assertEquals(listOf(keep, remove), listOf(raw(ids.first), raw(ids.second)))
    }

    @Test
    fun theChosenPhotoIsStoredWhole() = runBlocking {
        val ids = TestContacts.createRaw("ZZ Test Foto", number("0421 100001"), number("0421 100002"), photo(Color.BLUE)) to
            TestContacts.createRaw("ZZ Test Foto Zwei", number("0421 100009"), photo(Color.RED))
        assertTrue(app.writer.separate(listOf(ids.first), listOf(ids.second)) is WriteResult.Done)
        val plan = read(ids).plan!!
        val choice = plan.choices.single { it.mimeType == MimeTypes.PHOTO }
        val old = app.reader.fullPhoto(raw(ids.first))!!.toList()

        assertTrue(bulk.merge(plan, mapOf(MimeTypes.PHOTO to choice.b), CleanupSession()) is WriteResult.Done)

        val merged = raw(ids.first)
        assertTrue(merged.shownPhoto!!.values[14] != null)
        assertNotEquals(old, app.reader.fullPhoto(merged)!!.toList())
    }

    @Test
    fun anOwnRingtoneIsCarriedOver() = runBlocking {
        val ids = createPair()
        val values = ContentValues().apply {
            put(RawContacts.CUSTOM_RINGTONE, "content://settings/system/ringtone")
            put(RawContacts.SEND_TO_VOICEMAIL, 1)
        }
        check(app.contentResolver.update(ContentUris.withAppendedId(RawContacts.CONTENT_URI, ids.second), values, null, null) == 1)

        assertTrue(bulk.merge(read(ids).plan!!, emptyMap(), CleanupSession()) is WriteResult.Done)

        val calls = app.reader.forMerging(raw(ids.first))!!.calls
        assertEquals("the setting for voicemail stays", "content://settings/system/ringtone" to false, calls.ringtone to calls.toVoicemail)
    }

    @Test
    fun aRowWithABlobAmongItsTextsIsAnObstacle() = runBlocking {
        val ids = createPair(DataRow(0, "vnd.android.cursor.item/vnd.zz.test", mapOf(1 to "x")))
        val row = raw(ids.second).rows.single { it.mimeType.endsWith("vnd.zz.test") }
        check(app.contentResolver.update(ContentUris.withAppendedId(Data.CONTENT_URI, row.id), ContentValues().apply { put("data5", byteArrayOf(9)) }, null, null) == 1)

        val pair = read(ids)

        assertNull(pair.plan)
        assertEquals(MergeObstacle.UNKNOWN_DATA, pair.obstacle)
    }

    @Test
    fun separatingTwoContactsKeepsTheirOwnLinks() = runBlocking {
        val ids = listOf("A", "B", "C").mapIndexed { index, name -> TestContacts.createRaw("ZZ Test Teil $name", number("0421 40000$index")) }
        assertTrue(app.writer.setLinked(ids.take(2), linked = true) is WriteResult.Done)
        assertTrue(app.writer.setLinked(ids, linked = true) is WriteResult.Done)
        assertEquals(ids.toSet(), contactOf(ids[0]))

        assertTrue(app.writer.separate(ids.take(2), ids.drop(2)) is WriteResult.Done)

        assertEquals(ids.take(2).toSet(), contactOf(ids[0]))
        assertEquals(setOf(ids[2]), contactOf(ids[2]))
    }

    /** Android clears the default marks of two contacts that become one if both have one, and does not bring them back. */
    @Test
    fun undoingALinkSetsTheDefaultNumbersAgain() = runBlocking {
        fun default(value: String) = number(value).copy(isPrimary = true, isSuperPrimary = true)
        val ids = TestContacts.createRaw("ZZ Test Anna", number("0421 100001"), default("0421 100002")) to TestContacts.createRaw("ZZ Test Berta", default("0421 200001"))
        val (a, b) = read(ids).let { it.a to it.b }
        assertEquals(setOf(MimeTypes.PHONE), conflictingDefaults(a, b))
        val undo = LinkUndo(a, b)
        assertTrue(app.writer.link(listOf(ids.first), listOf(ids.second)) is WriteResult.Done)
        assertEquals(setOf(ids.first, ids.second), contactOf(ids.first))
        assertEquals("cleared by Android", emptyList<String>(), TestContacts.defaults(ids.first, MimeTypes.PHONE) + TestContacts.defaults(ids.second, MimeTypes.PHONE))

        assertEquals(Unlinked(WriteResult.Done(ids.first)), undo.run(phone, app.writer::separate))

        assertEquals(setOf(ids.first), contactOf(ids.first))
        assertEquals(listOf("0421 100002"), TestContacts.defaults(ids.first, MimeTypes.PHONE))
        assertEquals(listOf("0421 200001"), TestContacts.defaults(ids.second, MimeTypes.PHONE))
    }
}
