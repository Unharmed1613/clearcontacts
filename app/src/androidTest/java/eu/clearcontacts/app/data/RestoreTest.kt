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
    private val bulk = BulkActions(copies, app.writer, app.accounts, phone)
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
    private fun create(name: String, vararg rows: DataRow): Long = runBlocking { app.reader.load(TestContacts.create(name, *rows)).contact!!.raws.single().id }

    private fun raw(id: Long): RawContact = runBlocking { app.reader.loadByRaw(id) }.contact!!.raws.single { it.id == id }

    private suspend fun setNumber(id: Long, value: String) {
        val raw = raw(id)
        val row = raw.rows.single { it.mimeType == MimeTypes.PHONE }
        assertTrue(app.writer.update(raw, listOf(RowChange.Update(row.copy(values = row.values + (1 to value))))) is WriteResult.Done)
    }

    private suspend fun copy(): SafetyCopy = copies.create(Reason.MERGE).getOrThrow()

    /** Only the differences of the test contacts. The others must have none, but that is not looked at here. */
    private suspend fun differences(copy: SafetyCopy): List<Difference> =
        phone.compare(copy, withPhotos = true).offered.filter { it.account == device && titleOf(it.card.rows)?.startsWith("ZZ Test") == true }

    private fun rawsNamed(name: String): List<RawContact> = app.contentResolver.query(
        RawContacts.CONTENT_URI, arrayOf(RawContacts._ID), "${RawContacts.DELETED}=0 AND ${RawContacts.DISPLAY_NAME_PRIMARY}=?", arrayOf(name), null,
    )!!.use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) } }.map(::raw)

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

    @Test
    fun aRestoredContactIsLinkedAgainWithoutItsNamesake() = runBlocking { linksAgainWithoutNamesake(otherNumber = "0421 9") }

    @Test
    fun aRestoredContactIsLinkedAgainWithoutItsNamesakeWithTheSameNumber() = runBlocking { linksAgainWithoutNamesake(otherNumber = "0421 1") }

    /** Android could link the new contact with somebody of the same name before the app links it with the right one. */
    private suspend fun linksAgainWithoutNamesake(otherNumber: String) {
        fun note(text: String) = DataRow(0, MimeTypes.NOTE, mapOf(1 to text))
        fun named(note: String) = rawsNamed("ZZ Test Hans").single { raw -> raw.rows.any { it.mimeType == MimeTypes.NOTE && it.values[1] == note } }.id
        suspend fun linkedWith(id: Long) = app.reader.loadByRaw(id).contact!!.raws.map { it.id }.toSet()
        TestContacts.create("ZZ Test Hans", number("0421 1"), note("Vater"))
        TestContacts.create("ZZ Test Hans", number(otherNumber), note("Sohn"))
        val father = named("Vater")
        val son = named("Sohn")
        val work = create("ZZ Test Werkstatt", number("0421 2"))
        assertTrue(app.writer.setLinked(listOf(father, son), linked = false) is WriteResult.Done)
        assertTrue(app.writer.setLinked(listOf(father, work), linked = true) is WriteResult.Done)
        assertEquals("before", setOf(son), linkedWith(son))
        val copy = copy()
        assertTrue(app.writer.delete(listOf(father)) is WriteResult.Done)

        val result = bulk.restore(differences(copy), copy, null).getOrThrow()

        val again = named("Vater")
        assertEquals(setOf(again, work), linkedWith(again))
        assertEquals("the namesake stays alone", setOf(son), linkedWith(son))
        assertEquals(BulkResult(1, emptyList()), result)
    }

    /** If this fails, a new contact can also be linked with a namesake of its own Account, see `link` in [BulkActions]. */
    @Test
    fun androidDoesNotLinkNamesakesOfOneAccountByItself() {
        repeat(2) { TestContacts.create("ZZ Test Hans", number("0421 1")) }

        val contacts = rawsNamed("ZZ Test Hans").map { raw -> runBlocking { app.reader.loadByRaw(raw.id) }.contact!!.id }

        assertEquals(2, contacts.distinct().size)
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
}
