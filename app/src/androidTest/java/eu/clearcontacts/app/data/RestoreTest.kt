package eu.clearcontacts.app.data

import android.Manifest
import android.graphics.Bitmap
import android.provider.ContactsContract.RawContacts
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.DefaultAccountRule
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.contact
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.Difference
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.titleOf
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Random
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Restores "ZZ Test" contacts of the Device account. The Safety copies hold everybody's contacts: they stay in the app's
 * cache and are deleted at the end, only the cards of the test contacts are ever restored, and assertions tell nothing
 * about others but their number.
 */
@RunWith(AndroidJUnit4::class)
class RestoreTest {
    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    @get:Rule
    val defaultAccount = DefaultAccountRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ClearContactsApp
    private val dir = File(app.cacheDir, "restore-test")
    private val copies = SafetyCopies(File(dir, "safety"), app.reader)
    private val phone = Restoring(copies, app.reader, app.writer, app.accounts, PhotoOrigins(File(dir, "origins"))) { "49" }
    private val bulk = BulkActions(copies, app.writer, app.accounts, phone, app.merging, app.moving)
    private val device = AccountRef(null, null)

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

    /** Noise, so that the whole photo is much larger than its thumbnail. */
    private fun photo(seed: Long): DataRow {
        val random = Random(seed)
        val bitmap = Bitmap.createBitmap(IntArray(400 * 400) { random.nextInt() }, 400, 400, Bitmap.Config.ARGB_8888)
        val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        return DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = jpeg)
    }

    private fun number(value: String) = DataRow(0, MimeTypes.PHONE, mapOf(1 to value, 2 to "2"))

    /** Creates a test contact and returns the id of its Raw contact. */
    private fun create(name: String, vararg rows: DataRow): Long = TestContacts.createRaw(name, *rows)

    private fun raw(id: Long): RawContact = runBlocking { app.reader.loadByRaw(id) }.contact!!.raws.single { it.id == id }

    private suspend fun setNumber(id: Long, value: String) {
        val raw = raw(id)
        val row = raw.rows.single { it.mimeType == MimeTypes.PHONE }
        assertTrue(app.writer.update(raw, listOf(RowChange.Update(row.copy(values = row.values + (1 to value))))) is WriteResult.Done)
    }

    private suspend fun copy(): SafetyCopy = copies.create(Reason.MERGE).getOrThrow()

    /** Only the differences of the contacts that this test has created. Those of others are not looked at here, and never restored. */
    private suspend fun differences(copy: SafetyCopy): List<Difference> = phone.compare(copy, withPhotos = true).offered.filter {
        it.account == device && titleOf(it.card.rows)?.startsWith("ZZ Test") == true && it.card.meta?.rawId?.let(TestContacts::isOwn) == true
    }

    private fun rawsNamed(name: String): List<RawContact> = app.contentResolver.query(
        RawContacts.CONTENT_URI, arrayOf(RawContacts._ID), "${RawContacts.DELETED}=0 AND ${RawContacts.DISPLAY_NAME_PRIMARY}=?", arrayOf(name), null,
    )!!.use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) } }.filter(TestContacts::isOwn).map(::raw)

    @Test
    fun anUntouchedPhoneShowsNoDifference() = runBlocking {
        create("ZZ Test Gleich", number("0421 1"), photo(1), DataRow(0, MimeTypes.NOTE, mapOf(1 to "Zeile 1\nZeile 2; mit, Zeichen\\n")))

        val comparison = phone.compare(copy(), withPhotos = true)

        // Among all contacts of the phone; the message must not name them.
        assertEquals(0, comparison.diff.differences.size)
        assertEquals(0, comparison.broken)
        assertEquals(0, comparison.unclear.size)
    }

    @Test
    fun restoresADeletedContact() = runBlocking {
        val id = create("ZZ Test Weg", number("0421 1"), photo(1))
        TestContacts.star(app.reader.loadByRaw(id).contact!!.id)
        val copy = copy()
        assertTrue(app.writer.delete(listOf(id)) is WriteResult.Done)

        assertEquals(BulkResult(1, emptyList()), bulk.restore(differences(copy), copy, null).getOrThrow())

        val raw = rawsNamed("ZZ Test Weg").single()
        assertEquals(device, raw.account)
        assertTrue("a Favorite", raw.starred)
        assertEquals("0421 1", raw.rows.single { it.mimeType == MimeTypes.PHONE }.values[1])
        assertTrue("the whole photo", app.reader.fullPhoto(raw)!!.size > 20_000)
        assertTrue("the copy in use is kept", copies.list().any { it.file == copy.file })
        assertEquals(Reason.RESTORE, copies.list().first().reason)
    }

    @Test
    fun afterDeletingEditingAndSeparatingNothingIsLeftToRestore() = runBlocking {
        val anna = create("ZZ Test Anna", number("0421 1"), photo(1))
        val work = create("ZZ Test Anna Arbeit", number("0421 2"))
        val ben = create("ZZ Test Ben", number("0421 3"), photo(2))
        assertTrue(app.writer.setLinked(listOf(anna, work), linked = true) is WriteResult.Done)
        val copy = copy()
        assertTrue(app.writer.delete(listOf(anna)) is WriteResult.Done)
        setNumber(ben, "0421 999")
        val before = raw(ben)
        assertTrue(app.writer.update(before, listOf(RowChange.Update(before.rows.single { it.mimeType == MimeTypes.PHOTO }.copy(blob = photo(3).blob)))) is WriteResult.Done)

        assertEquals(BulkResult(2, emptyList()), bulk.restore(differences(copy), copy, null).getOrThrow())

        assertEquals(0, differences(copy).size)
        val again = rawsNamed("ZZ Test Anna").single()
        assertEquals("linked again", setOf(again.id, work), app.reader.loadByRaw(work).contact!!.raws.map { it.id }.toSet())
        assertEquals("0421 3", raw(ben).rows.single { it.mimeType == MimeTypes.PHONE }.values[1])
    }

    @Test
    fun theStarOfOnePartAloneIsRestored() = runBlocking {
        val id = create("ZZ Test Stern", number("0421 1"))
        val copy = copy()
        assertTrue(app.writer.update(raw(id), emptyList(), starred = true) is WriteResult.Done)
        assertTrue(raw(id).starred)

        assertEquals(1, bulk.restore(differences(copy), copy, null).getOrThrow().done)

        assertEquals(false, raw(id).starred)
    }

    @Test
    fun aStarAfterwardsIsTakenFromAllPartsOfALinkedContact() = runBlocking {
        val anna = create("ZZ Test Stern A", number("0421 1"))
        val work = create("ZZ Test Stern B", number("0421 2"))
        assertTrue(app.writer.setLinked(listOf(anna, work), linked = true) is WriteResult.Done)
        val copy = copy()
        // As every contacts app does it: for the whole contact.
        TestContacts.star(app.reader.loadByRaw(anna).contact!!.id)
        assertEquals(listOf(true, true), listOf(anna, work).map { raw(it).starred })

        assertEquals(BulkResult(2, emptyList()), bulk.restore(differences(copy), copy, null).getOrThrow())

        assertEquals(listOf(false, false), listOf(anna, work).map { raw(it).starred })
        assertEquals(false, app.reader.loadByRaw(anna).contact!!.isStarred)
        assertEquals(0, differences(copy).size)
    }

    @Test
    fun restoringTwiceCreatesNoDuplicates() = runBlocking {
        val ids = listOf(
            create("ZZ Test Zweimal", number("0421 1"), photo(1)),
            create("ZZ Test Nur Name"),
            create("ZZ Test Notiz", DataRow(0, MimeTypes.NOTE, mapOf(1 to "Zeile 1\nZeile 2"))),
        )
        val copy = copy()
        assertTrue(app.writer.delete(ids) is WriteResult.Done)
        val chosen = differences(copy)
        assertEquals(3, bulk.restore(chosen, copy, null).getOrThrow().done)

        assertEquals("nothing left", 0, differences(copy).size)
        val again = bulk.restore(chosen, copy, null).getOrThrow()

        assertEquals(List(3) { WriteResult.Conflict }, again.failed.map { it.reason })
        assertEquals(3, TestContacts.count())
    }

    @Test
    fun aRestoredPhotoIsTheSameInTheOldAndInANewCopy() = runBlocking {
        val id = create("ZZ Test Foto", number("0421 1"), photo(1))
        val old = copy()
        assertTrue(app.writer.delete(listOf(id)) is WriteResult.Done)
        assertEquals(BulkResult(1, emptyList()), bulk.restore(differences(old), old, null).getOrThrow())

        val new = copy()

        // As after a restart of the app: only the file knows.
        val restarted = Restoring(copies, app.reader, app.writer, app.accounts, PhotoOrigins(File(dir, "origins"))) { "49" }
        listOf(old, new).forEach { copy ->
            val own = restarted.compare(copy, withPhotos = true).offered.count { titleOf(it.card.rows)?.startsWith("ZZ Test") == true }
            assertEquals(0, own)
        }
    }

    private fun note(text: String) = DataRow(0, MimeTypes.NOTE, mapOf(1 to text))
    private suspend fun linkedWith(id: Long) = app.reader.loadByRaw(id).contact!!.raws.map { it.id }.toSet()

    /** The only test contact called [name] that has the note [note], if there is one. */
    private fun find(name: String, note: String? = null): Long =
        rawsNamed(name).single { raw -> note == null || raw.rows.any { it.mimeType == MimeTypes.NOTE && it.values[1] == note } }.id

    @Test
    fun aRestoredContactIsLinkedAgainWithoutItsNamesake() = runBlocking { linksAgainWithoutNamesake(otherNumber = "0421 9") }

    @Test
    fun aRestoredContactIsLinkedAgainWithoutItsNamesakeWithTheSameNumber() = runBlocking { linksAgainWithoutNamesake(otherNumber = "0421 1") }

    @Test
    fun aRestoredLinkIsWithoutTheNamesakeIfNoPartOfItWasLeft() = runBlocking { linksAgainWithoutNamesake(otherNumber = "0421 1", isAllDeleted = true) }

    /** Android links a new contact by itself with one of the same name and number, before the app links it with the right one. */
    private suspend fun linksAgainWithoutNamesake(otherNumber: String, isAllDeleted: Boolean = false) {
        val father = create("ZZ Test Hans", number("0421 1"), note("Vater"))
        val son = create("ZZ Test Hans", number(otherNumber), note("Sohn"))
        val work = create("ZZ Test Werkstatt", number("0421 2"))
        val sonsWork = create("ZZ Test Praxis", number("0421 3"))
        assertTrue(app.writer.setLinked(listOf(father, son), linked = false) is WriteResult.Done)
        assertTrue(app.writer.setLinked(listOf(father, work), linked = true) is WriteResult.Done)
        assertTrue(app.writer.setLinked(listOf(son, sonsWork), linked = true) is WriteResult.Done)
        assertEquals("before", setOf(son, sonsWork), linkedWith(son))
        val copy = copy()
        val deleted = if (isAllDeleted) listOf(father, work) else listOf(father)
        assertTrue(app.writer.delete(deleted) is WriteResult.Done)

        val result = bulk.restore(differences(copy), copy, null).getOrThrow()

        val again = find("ZZ Test Hans", "Vater")
        assertEquals(setOf(again, find("ZZ Test Werkstatt")), linkedWith(again))
        assertEquals("the namesake keeps his own link", setOf(son, sonsWork), linkedWith(son))
        assertEquals(BulkResult(deleted.size, emptyList()), result)
    }

    @Test
    fun separatingKeepsAnAutomaticLinkOfTwoOthers() = runBlocking {
        val father = create("ZZ Test Hans", number("0421 1"), note("Vater"))
        val sons = listOf("a", "b").map { create("ZZ Test Hans", number("0421 1"), note(it)) }
        sons.forEach { assertTrue(app.writer.setLinked(listOf(father, it), linked = false) is WriteResult.Done) }
        // Nobody has linked these two but Android.
        assumeTrue("Android does not link them", linkedWith(sons[0]) == sons.toSet())
        val copy = copy()
        assertTrue(app.writer.delete(listOf(father)) is WriteResult.Done)

        val result = bulk.restore(differences(copy), copy, null).getOrThrow()

        val again = find("ZZ Test Hans", "Vater")
        assertEquals(setOf(again), linkedWith(again))
        assertEquals(sons.toSet(), linkedWith(sons[0]))
        assertEquals(BulkResult(1, emptyList()), result)
    }

    /** Two of one name with different numbers stay apart for Android, until there is a third one with both numbers. */
    @Test
    fun restoringANamesakeDoesNotLinkTwoOthersWithEachOther() = runBlocking {
        val others = listOf("8", "9").map { create("ZZ Test Hans", number("0421 $it"), note(it)) }
        val father = create("ZZ Test Vater", number("0421 8"), number("0421 9"), note("Vater"))
        // Only then he gets their name, so that nobody has ever been linked.
        for (id in others) assertTrue(app.writer.setLinked(listOf(father, id), linked = false) is WriteResult.Done)
        val raw = raw(father)
        val name = raw.rows.single { it.mimeType == MimeTypes.NAME }
        assertTrue(app.writer.update(raw, listOf(RowChange.Update(name.copy(values = mapOf(1 to "ZZ Test Hans"))))) is WriteResult.Done)
        assertEquals("apart before", (others + father).map { setOf(it) }, (others + father).map { linkedWith(it) })
        val copy = copy()
        assertTrue(app.writer.delete(listOf(father)) is WriteResult.Done)

        val result = bulk.restore(differences(copy), copy, null).getOrThrow()

        val again = find("ZZ Test Hans", "Vater")
        assertEquals("each for itself, as in the copy", (others + again).map { setOf(it) }, (others + again).map { linkedWith(it) })
        assertEquals(BulkResult(1, emptyList()), result)
    }

    @Test
    fun aContactChangedAfterThePreviewIsNotOverwritten() = runBlocking {
        val id = create("ZZ Test Neuer", number("0421 1"))
        val copy = copy()
        setNumber(id, "0421 2")
        val chosen = differences(copy)
        setNumber(id, "0421 3")

        val result = bulk.restore(chosen, copy, null).getOrThrow()

        assertEquals(listOf(Failure("ZZ Test Neuer", WriteResult.Conflict)), result.failed)
        assertEquals("0421 3", raw(id).rows.single { it.mimeType == MimeTypes.PHONE }.values[1])
    }

    @Test
    fun stopsBetweenTwoContacts() = runBlocking {
        val ids = (1..4).map { create("ZZ Test Halt $it", number("0421 $it")) }
        val copy = copy()
        assertTrue(app.writer.delete(ids) is WriteResult.Done)
        val stop = MutableStateFlow(false)

        val result = bulk.restore(differences(copy), copy, null, stop) { if (it == 2) stop.value = true }.getOrThrow()

        assertEquals(BulkResult(2, emptyList(), end = BulkEnd.Stopped), result)
        assertEquals(2, TestContacts.count())
    }

    @Test
    fun lockedDeviceContactIsNotMovedSilently() {
        val id = create("ZZ Test Gesperrt", number("0421 1"))
        val copy = runBlocking { copy() }
        runBlocking { assertTrue(app.writer.delete(listOf(id)) is WriteResult.Done) }
        defaultAccount.setCloud()
        runBlocking {
            val result = bulk.restore(differences(copy), copy, missingDeviceTarget = null).getOrThrow()

            assertEquals(BulkResult(0, listOf(Failure("ZZ Test Gesperrt", WriteResult.DeviceLocked))), result)
            assertEquals("in no account", 0, rawsNamed("ZZ Test Gesperrt").size)
        }
    }

    /** More photos than lie between the reader and the restore, so that one is waiting when it stops. */
    @Test(timeout = 120_000)
    fun aRestoreWithPhotosCanBeStopped() = runBlocking {
        val photos = List(5) { photo(it + 1L) }
        val ids = List(80) { create("ZZ Test Halt $it", number("0421 ${100 + it}"), photos[it % 5]) }
        val copy = copy()
        assertTrue(app.writer.delete(ids) is WriteResult.Done)
        val chosen = differences(copy)
        assertEquals(80, chosen.size)
        val stop = MutableStateFlow(false)

        val result = bulk.restore(chosen, copy, null, stop) { if (it == 2) stop.value = true }.getOrThrow()

        assertEquals(BulkResult(2, emptyList(), end = BulkEnd.Stopped), result)
        assertEquals(2, TestContacts.count())
        assertEquals("the next one is not blocked", 1, bulk.restore(differences(copy).take(1), copy, null).getOrThrow().done)
    }
}
