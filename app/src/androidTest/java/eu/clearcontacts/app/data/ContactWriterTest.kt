package eu.clearcontacts.app.data

import android.Manifest
import android.content.ContentProvider
import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.OperationApplicationException
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.TransactionTooLargeException
import android.provider.ContactsContract
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.DefaultAccountRule
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.contact
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.photoWrite
import java.io.ByteArrayOutputStream
import kotlin.random.Random
import java.io.FileNotFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val UNKNOWN = "vnd.android.cursor.item/vnd.eu.clearcontacts.test"

// Assertions look at the test's own contacts and at counts only: nothing about the others may show up in a report.
@RunWith(AndroidJUnit4::class)
class ContactWriterTest {
    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    @get:Rule
    val defaultAccount = DefaultAccountRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val scope = CoroutineScope(Job())
    private val reader = ContactReader(context, scope)
    private val accounts = Accounts(context)
    private val writer = ContactWriter(resolver, accounts)
    private val device = AccountRef(null, null)

    @Before
    fun clean() = TestContacts.deleteAll()

    @After
    fun tearDown() {
        scope.cancel()
        TestContacts.deleteAll()
    }

    // --- Creating ---

    @Test
    fun createsInDeviceAccountOnly() = runBlocking {
        val before = rawCount()
        val rows = listOf(
            name("ZZ Test Neu"),
            DataRow(0, MimeTypes.PHONE, mapOf(1 to "0421 123456", 2 to "0", 3 to "Werkstatt"), isPrimary = true),
            DataRow(0, UNKNOWN, mapOf(1 to "first", 14 to "fourteenth"), blob = byteArrayOf(1, 2, 3)),
        )

        val rawId = done(writer.create(device, rows, starred = true))

        val raw = raw(rawId)
        assertEquals(device, raw.account)
        assertTrue(raw.starred)
        assertEquals("ZZ Test Neu", raw.only(MimeTypes.NAME).values[1])
        val phone = raw.only(MimeTypes.PHONE)
        assertEquals(listOf("0421 123456", "0", "Werkstatt"), listOf(1, 2, 3).map { phone.values[it] })
        assertTrue(phone.isPrimary)
        assertEquals(rows[2], raw.only(UNKNOWN).copy(id = 0))
        assertEquals(before + 1, rawCount())
    }

    @Test
    fun createKeepsALongNoteTogetherWithAPhoto() = runBlocking {
        val note = "Zeile\n" + "lang ".repeat(79_998) + "Ende"
        val picture = jpeg(Color.RED)

        val raw = raw(done(writer.create(device, listOf(name("ZZ Test Foto"), note(note), photo(picture)))))

        assertTrue(note == raw.only(MimeTypes.NOTE).values[1])
        assertColor(Color.RED, raw.id)
        assertEquals(720, displayPhoto(raw.id)!!.width)
        assertFalse(raw.starred)
    }

    @Test
    fun createWritesNothingWhenThePhotoCannotBeStored() = runBlocking {
        val before = rawCount()
        // Has a size, but no picture, so only Android finds out.
        val broken = undecodable(jpeg(Color.RED))

        val result = writer.create(device, listOf(name("ZZ Test Halb"), photo(broken)))

        assertTrue("$result", result is WriteResult.Failed && result.cause is OperationApplicationException)
        assertEquals(before, rawCount())
    }

    @Test
    fun createCompressesAPhotoMoreIfOtherwiseItIsTooMuchAtOnce() = runBlocking {
        val noise = noise()
        val note = note("x".repeat((1024 * 1024 - noise.size) / 2 + 20_000))

        val rawId = done(writer.create(device, listOf(name("ZZ Test Viel Neu"), note, photo(noise))))

        assertTrue(note.values[1] == raw(rawId).only(MimeTypes.NOTE).values[1])
        assertWhole(rawId)
    }

    @Test
    fun createWritesNothingIfItIsTooMuchAtOnceInAnyCase() = runBlocking {
        val before = rawCount()
        listOf(listOf(note("x".repeat(600_000))), listOf(note("x".repeat(490_000)), photo(noise())), List(600) { phone("0421 $it") }).forEach { rows ->
            val result = writer.create(device, listOf(name("ZZ Test Zu Viel Neu")) + rows)
            assertTrue("$result", result is WriteResult.Failed && result.cause is TransactionTooLargeException)
        }
        assertEquals(before, rawCount())
    }

    @Test
    fun createMakesAPhotoWithVeryManyPixelsSmallerItself() = runBlocking {
        val huge = Bitmap.createBitmap(6_000, 6_000, Bitmap.Config.RGB_565).run {
            eraseColor(Color.GREEN)
            ByteArrayOutputStream().also { compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }

        val rawId = done(writer.create(device, listOf(name("ZZ Test Riesig"), photo(huge))))

        assertWhole(rawId)
        assertColor(Color.GREEN, rawId)
    }

    @Test
    fun createWritesNothingForAPhotoThatIsNone() = runBlocking {
        val before = rawCount()

        listOf(photo(byteArrayOf(1, 2, 3)), DataRow(0, MimeTypes.PHOTO, mapOf(14 to "7"))).forEach {
            val result = writer.create(device, listOf(name("ZZ Test Kein Foto"), it))
            assertTrue("$result", result is WriteResult.Failed)
        }

        assertEquals(before, rawCount())
    }

    @Test
    fun createInAnAccountThatDoesNotExistIsRejected() = runBlocking {
        val before = rawCount()

        val result = writer.create(AccountRef("ZZ Test", "eu.clearcontacts.missing"), listOf(name("ZZ Test Verloren")))

        assertEquals(WriteResult.Rejected, result)
        assertEquals(before, rawCount())
    }

    @Test
    fun createOnDeviceIsLockedWhileDefaultIsCloud() = whileCloud {
        val before = rawCount()
        assertTrue(accounts.deviceLocked())

        assertEquals(WriteResult.DeviceLocked, writer.create(device, listOf(name("ZZ Test Gesperrt"))))
        assertEquals(WriteResult.DeviceLocked, writer.create(device, listOf(name("ZZ Test Gesperrt"), photo(jpeg(Color.RED)))))

        assertEquals(before, rawCount())
    }

    // --- Updating ---

    @Test
    fun updateKeepsUnknownRows() = runBlocking {
        val raw = create(
            "ZZ Test Fremd",
            phone("0421 1"),
            DataRow(0, UNKNOWN, mapOf(1 to "first", 14 to "fourteenth"), blob = byteArrayOf(1, 2, 3)),
        )
        val before = raw.rows.filter { it.mimeType != MimeTypes.PHONE }

        val phone = raw.only(MimeTypes.PHONE)
        done(writer.update(raw, listOf(RowChange.Update(phone.copy(values = phone.values + (1 to "0421 2"))))))

        val after = raw(raw.id)
        assertEquals("0421 2", after.only(MimeTypes.PHONE).values[1])
        assertEquals(before, after.rows.filter { it.mimeType != MimeTypes.PHONE })
    }

    @Test
    fun updateInsertsChangesAndDeletesRowsTogether() = runBlocking {
        val raw = create("ZZ Test Alles", DataRow(0, MimeTypes.PHONE, mapOf(1 to "0421 1", 2 to "0", 3 to "Werkstatt")), note("alt"))
        val phone = raw.only(MimeTypes.PHONE)

        done(
            writer.update(
                raw,
                listOf(
                    // The own label goes with its type.
                    RowChange.Update(phone.copy(values = mapOf(1 to "0421 1", 2 to "2"), isPrimary = true)),
                    RowChange.Delete(raw.only(MimeTypes.NOTE).id),
                    RowChange.Insert(DataRow(0, MimeTypes.EMAIL, mapOf(1 to "zz.test@example.org", 2 to "1"))),
                ),
            ),
        )

        val after = raw(raw.id)
        assertEquals(phone.id, after.only(MimeTypes.PHONE).id)
        assertEquals("2", after.only(MimeTypes.PHONE).values[2])
        assertNull(after.only(MimeTypes.PHONE).values[3])
        assertTrue(after.only(MimeTypes.PHONE).isPrimary)
        assertEquals(emptyList<DataRow>(), after.rows.filter { it.mimeType == MimeTypes.NOTE })
        assertEquals("zz.test@example.org", after.only(MimeTypes.EMAIL).values[1])

        done(writer.update(after, listOf(RowChange.Update(after.only(MimeTypes.PHONE).copy(isPrimary = false)))))
        assertFalse(raw(raw.id).only(MimeTypes.PHONE).isPrimary)
    }

    @Test
    fun updateLeavesColumnsAloneThatWereNotRead() = runBlocking {
        val raw = create("ZZ Test Spalten", DataRow(0, UNKNOWN, mapOf(1 to "first", 2 to "second"), blob = byteArrayOf(1, 2, 3)))
        val row = raw.only(UNKNOWN)
        // A blob in a text column is not read either.
        val hidden = ContentValues().apply { put("data5", byteArrayOf(9)) }
        resolver.update(ContentUris.withAppendedId(Data.CONTENT_URI, row.id), hidden, null, null)
        val read = raw(raw.id)

        // As the list has it: without blobs.
        done(writer.update(read, listOf(RowChange.Update(read.only(UNKNOWN).copy(values = mapOf(1 to "changed"), blob = null)))))

        val after = raw(raw.id).only(UNKNOWN)
        assertEquals(mapOf(1 to "changed"), after.values)
        assertArrayEquals(byteArrayOf(1, 2, 3), after.blob)
        assertArrayEquals(byteArrayOf(9), blobOf(row.id, "data5"))
    }

    @Test
    fun updateOfNamePartsRenewsTheFullNameAndAGivenFullNameKeepsItsParts() = runBlocking {
        val raw = create("ZZ Test Muster")
        val name = raw.only(MimeTypes.NAME)
        assertEquals("Muster", name.values[3])

        done(writer.update(raw, listOf(RowChange.Update(name.copy(values = name.values + (3 to "Beispiel"))))))

        val renamed = raw(raw.id)
        assertEquals("ZZ Test Beispiel", renamed.only(MimeTypes.NAME).values[1])

        // Back again, the way "undo" writes it.
        done(writer.update(renamed, listOf(RowChange.Update(name))))
        assertEquals(name, raw(raw.id).only(MimeTypes.NAME))

        // Android alone would split this differently.
        val given = name.values + (1 to "ZZ Test Dr. Muster")
        done(writer.update(raw(raw.id), listOf(RowChange.Update(name.copy(values = given)))))
        assertEquals(given, raw(raw.id).only(MimeTypes.NAME).values)
    }

    @Test
    fun updateOfANumberRenewsItsInternationalForm() = runBlocking {
        val raw = create("ZZ Test Nummer", phone("+49 421 555011"))
        val phone = raw.only(MimeTypes.PHONE)
        assertEquals("+49421555011", phone.values[4])

        done(writer.update(raw, listOf(RowChange.Update(phone.copy(values = phone.values + (1 to "+49 421 555022"))))))

        assertEquals("+49421555022", raw(raw.id).only(MimeTypes.PHONE).values[4])
    }

    @Test
    fun updateAfterOutsideChangeIsConflict() = runBlocking {
        val raw = create("ZZ Test Konflikt", phone("0421 1"), note("alt"))
        val outside = ContentValues().apply { put("data1", "von außen") }
        resolver.update(ContentUris.withAppendedId(Data.CONTENT_URI, raw.only(MimeTypes.NOTE).id), outside, null, null)
        val before = raw(raw.id)

        val phone = raw.only(MimeTypes.PHONE)
        val result = writer.update(
            raw,
            listOf(
                RowChange.Update(phone.copy(values = mapOf(1 to "0421 2"))),
                RowChange.Insert(note("neu")),
                RowChange.Delete(raw.only(MimeTypes.NOTE).id),
            ),
        )

        assertEquals(WriteResult.Conflict, result)
        assertEquals(before, raw(raw.id))
    }

    @Test
    fun updateOfADeletedContactIsConflict() = runBlocking {
        val raw = create("ZZ Test Weg", phone("0421 1"))
        TestContacts.deleteAll()
        val before = rawCount()

        assertEquals(WriteResult.Conflict, writer.update(raw, listOf(RowChange.Insert(note("neu")))))

        assertEquals(before, rawCount())
        assertEquals(0, count(Data.CONTENT_URI, "${Data.RAW_CONTACT_ID}=${raw.id}"))
    }

    @Test
    fun updateNeverTouchesRowsOfAnotherContact() = runBlocking {
        val raw = create("ZZ Test Eigener", phone("0421 1"))
        val other = create("ZZ Test Anderer", phone("0421 2"))
        val foreign = other.only(MimeTypes.PHONE)
        val changed = foreign.copy(values = mapOf(1 to "0421 3"))

        listOf(
            raw to RowChange.Update(changed),
            raw to RowChange.Delete(foreign.id),
            // Even if the caller mixed up the rows before.
            raw.copy(rows = raw.rows + foreign) to RowChange.Update(changed),
            raw.copy(rows = raw.rows + foreign) to RowChange.Delete(foreign.id),
        ).forEach { (target, change) ->
            val result = writer.update(target, listOf(RowChange.Insert(note("neu")), change))
            assertTrue("$result", result is WriteResult.Failed)
        }

        assertEquals(raw, raw(raw.id))
        assertEquals(other, raw(other.id))
    }

    @Test
    fun updateWithoutChangesWritesNothing() = runBlocking {
        val raw = create("ZZ Test Gleich", phone("0421 1"))

        assertEquals(WriteResult.Done(raw.id), writer.update(raw, emptyList()))
        assertEquals(WriteResult.Done(raw.id), writer.update(raw, raw.rows.map { RowChange.Update(it) }))

        // The version is part of it.
        assertEquals(raw, raw(raw.id))
    }

    @Test
    fun updateThatDoesNotFitIntoOneTransactionWritesNothing() = runBlocking {
        val raw = create("ZZ Test Zu Viel", phone("0421 1"))

        val tooMany = writer.update(raw, List(600) { RowChange.Insert(note("$it")) })
        assertTrue("$tooMany", tooMany is WriteResult.Failed)
        assertEquals(raw, raw(raw.id))

        val tooLong = writer.update(raw, listOf(RowChange.Insert(note("kurz")), RowChange.Insert(note("x".repeat(2_000_000)))))
        assertTrue("$tooLong", tooLong is WriteResult.Failed)
        assertEquals(raw, raw(raw.id))
    }

    @Test
    fun updateInsertsAPhotoOrNothing() = runBlocking {
        val raw = create("ZZ Test Fotozeile")

        val failed = writer.update(raw, listOf(RowChange.Insert(note("neu")), RowChange.Insert(photo(undecodable(jpeg(Color.RED))))))
        assertTrue("$failed", failed is WriteResult.Failed && failed.cause is OperationApplicationException)
        assertEquals(raw, raw(raw.id))

        done(writer.update(raw, listOf(RowChange.Insert(note("neu")), RowChange.Insert(photo(jpeg(Color.RED))))))
        assertColor(Color.RED, raw.id)
    }

    // --- Deleting, Favorite, Link, photo ---

    @Test
    fun deleteRemovesTheGivenContactsOnly() = runBlocking {
        val (first, second, kept) = listOf("Eins", "Zwei", "Drei").map { create("ZZ Test $it") }
        val before = rawCount()

        done(writer.delete(listOf(first.id, second.id)))

        assertEquals(before - 2, rawCount())
        assertEquals(kept, raw(kept.id))
        // Already gone is as good as deleted.
        done(writer.delete(listOf(first.id)))
        assertTrue(writer.delete(emptyList()) is WriteResult.Failed)
        assertEquals(before - 2, rawCount())
    }

    @Test
    fun setStarredReachesAllPartsOfALinkedContact() = runBlocking {
        val ids = listOf("ZZ Test Stern A", "ZZ Test Stern B").map { TestContacts.create(it) }
        val raws = ids.map { rawIn(it) }
        TestContacts.link(ids[0], ids[1])
        val contactId = contactIdOf(raws[0].id)

        done(writer.setStarred(contactId, true))
        assertEquals(listOf(true, true), raws.map { raw(it.id).starred })

        done(writer.setStarred(contactId, false))
        assertEquals(listOf(false, false), raws.map { raw(it.id).starred })
    }

    @Test
    fun changesToAContactThatIsGoneAreConflicts() = runBlocking {
        val contactId = TestContacts.create("ZZ Test Weg")
        val gone = rawIn(contactId)
        TestContacts.deleteAll()
        val kept = create("ZZ Test Da")

        assertEquals(WriteResult.Conflict, writer.setStarred(contactId, true))
        assertEquals(WriteResult.Conflict, writer.setLinked(listOf(kept.id, gone.id), true))

        assertEquals(kept, raw(kept.id))
        assertEquals(0, count(Data.CONTENT_URI, "${Data.RAW_CONTACT_ID}=${gone.id}"))
    }

    @Test
    fun setLinkedMakesOneContactOfSeveral() = runBlocking {
        val raws = listOf("ZZ Test Link A", "ZZ Test Link B", "ZZ Test Link C").map { create(it) }

        done(writer.setLinked(raws.map { it.id }, true))

        assertEquals(1, raws.map { contactIdOf(it.id) }.distinct().size)
        assertTrue(writer.setLinked(listOf(raws[0].id, raws[0].id), true) is WriteResult.Failed)
    }

    @Test
    fun unlinkSeparatesLinkedContactsAgain() = runBlocking {
        // Equal names, which Android may link by itself.
        repeat(2) { TestContacts.create("ZZ Test Gleicher Name") }
        val raws = rawIdsNamed("ZZ Test Gleicher Name")
        val contacts = raws.map { contactIdOf(it) }
        if (contacts[0] != contacts[1]) TestContacts.link(contacts[0], contacts[1])
        assertEquals(contactIdOf(raws[0]), contactIdOf(raws[1]))
        val before = raws.map { raw(it).rows }

        done(writer.setLinked(raws, false))

        assertNotEquals(contactIdOf(raws[0]), contactIdOf(raws[1]))
        assertEquals(before, raws.map { raw(it).rows })
    }

    @Test
    fun updateStoresAWholePhotoReplacesAndRemovesIt() = runBlocking {
        val before = create("ZZ Test Bild", phone("0421 1"))

        storePhoto(before.id, jpeg(Color.RED))
        assertColor(Color.RED, before.id)
        assertWhole(before.id)

        // Like a motion photo: the picture ends long before the file.
        storePhoto(before.id, jpeg(Color.BLUE) + ByteArray(500_000))
        assertColor(Color.BLUE, before.id)
        assertWhole(before.id)

        // The size of a thumbnail: Android keeps no file for it, and none of the old one may stay.
        storePhoto(before.id, jpeg(Color.GREEN, size = 64))
        assertColor(Color.GREEN, before.id)
        assertNull(raw(before.id).only(MimeTypes.PHOTO).values[14])

        storePhoto(before.id, jpeg(Color.RED))
        assertWhole(before.id)

        val raw = raw(before.id)
        done(writer.update(raw, listOf(RowChange.Delete(raw.only(MimeTypes.PHOTO).id))))
        assertEquals(before.rows, raw(before.id).rows)

        // As the first photo, too.
        assertColor(Color.BLUE, done(writer.create(device, listOf(name("ZZ Test Klein Neu"), photo(jpeg(Color.BLUE, size = 64))))))
    }

    @Test
    fun updateChangesNothingIfThePhotoCannotBeStored() = runBlocking {
        val id = create("ZZ Test Kaputt").id
        storePhoto(id, jpeg(Color.RED))
        val raw = raw(id)

        // The first is no picture at all, the second only turns out to be none when it is decoded.
        listOf(byteArrayOf(1, 2, 3), undecodable(jpeg(Color.BLUE))).forEach {
            val result = writer.update(raw, listOf(RowChange.Insert(note("neu")), raw.photoWrite(it)))
            assertTrue("$result", result is WriteResult.Failed)
            assertEquals(raw, raw(id))
        }
        assertColor(Color.RED, id)
    }

    @Test
    fun updateCompressesAPhotoMoreIfOtherwiseItIsTooMuchAtOnce() = runBlocking {
        val raw = create("ZZ Test Viel")
        val noise = noise()
        // A letter takes two bytes. Together a little more than the megabyte Android allows.
        val note = note("x".repeat((1024 * 1024 - noise.size) / 2 + 20_000))

        done(writer.update(raw, listOf(RowChange.Insert(note), raw.photoWrite(noise))))

        assertTrue(note.values[1] == raw(raw.id).only(MimeTypes.NOTE).values[1])
        assertWhole(raw.id)
    }

    @Test
    fun updateChangesNothingIfItIsTooMuchAtOnceInAnyCase() = runBlocking {
        val raw = create("ZZ Test Zu Viel")
        listOf(listOf(note("x".repeat(490_000)), photo(noise())), listOf(note("x".repeat(600_000)))).forEach { rows ->
            val result = writer.update(raw, rows.map { RowChange.Insert(it) })
            assertTrue("$result", result is WriteResult.Failed && result.cause is TransactionTooLargeException)
            assertTrue(raw == raw(raw.id))
        }
    }

    private suspend fun storePhoto(rawId: Long, data: ByteArray) = raw(rawId).let { done(writer.update(it, listOf(it.photoWrite(data)))) }

    private fun assertWhole(rawId: Long) {
        assertTrue("not only a thumbnail", raw(rawId).only(MimeTypes.PHOTO).values[14] != null)
        assertEquals(720, displayPhoto(rawId)!!.width)
    }

    /** A photo that JPEG cannot make small. */
    private fun noise(): ByteArray {
        val random = Random(1)
        val bitmap = Bitmap.createBitmap(IntArray(720 * 720) { random.nextInt() or 0xFF000000.toInt() }, 720, 720, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    @Test
    fun editAndDeleteOnDeviceWorkWhileDefaultIsCloud() {
        val raw = create("ZZ Test Cloud", phone("0421 1"), note("alt"))
        val other = create("ZZ Test Cloud Zwei")
        val before = rawCount()
        whileCloud {
            val phone = raw.only(MimeTypes.PHONE)
            done(
                writer.update(
                    raw,
                    listOf(
                        RowChange.Update(phone.copy(values = phone.values + (1 to "0421 2"))),
                        RowChange.Delete(raw.only(MimeTypes.NOTE).id),
                        RowChange.Insert(DataRow(0, MimeTypes.EMAIL, mapOf(1 to "zz.test@example.org"))),
                    ),
                ),
            )
            assertEquals(WriteResult.Conflict, writer.update(raw, listOf(RowChange.Insert(note("neu")))))
            raw(raw.id).let { done(writer.update(it, listOf(it.photoWrite(jpeg(Color.RED))))) }
            done(writer.setStarred(contactIdOf(raw.id), true))

            val after = raw(raw.id)
            assertEquals(device, after.account)
            assertEquals("0421 2", after.only(MimeTypes.PHONE).values[1])
            assertEquals("zz.test@example.org", after.only(MimeTypes.EMAIL).values[1])
            assertEquals(0, after.rows.count { it.mimeType == MimeTypes.NOTE })
            assertTrue(after.starred)
            assertColor(Color.RED, raw.id)

            done(writer.setLinked(listOf(raw.id, other.id), true))
            assertEquals(contactIdOf(raw.id), contactIdOf(other.id))
            done(writer.setLinked(listOf(raw.id, other.id), false))
            assertNotEquals(contactIdOf(raw.id), contactIdOf(other.id))

            assertEquals(before, rawCount())
            done(writer.delete(listOf(raw.id, other.id)))
            assertEquals(before - 2, rawCount())
        }
    }

    // --- Errors ---

    @Test
    fun aMissingPermissionIsAFailureAndCancellationPassesThrough() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val raw = RawContact(1, device, null, 1, false, listOf(name("ZZ Test")))
        val jpeg = jpeg(Color.RED)
        val calls: List<suspend (ContactWriter) -> WriteResult> = listOf(
            { it.create(device, raw.rows) },
            { it.update(raw, listOf(RowChange.Delete(0))) },
            { it.delete(listOf(1)) },
            { it.setStarred(1, true) },
            { it.setLinked(listOf(1, 2), true) },
            { it.update(raw, listOf(raw.photoWrite(jpeg))) },
        )
        val refused = ContactWriter(throwing { SecurityException("refused") }, accounts)
        val cancelled = ContactWriter(throwing { CancellationException("cancelled") }, accounts)
        calls.forEach { call ->
            val result = runBlocking { call(refused) }
            assertTrue("$result", result is WriteResult.Failed && result.cause is SecurityException)
            assertThrows(CancellationException::class.java) { runBlocking { call(cancelled) } }
        }
    }

    @Test
    fun aRefusalOnTheDeviceIsOnlyCalledLockedIfItIs() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        assertFalse(accounts.deviceLocked())

        val result = ContactWriter(throwing { IllegalArgumentException("other reason") }, accounts).create(device, listOf(name("ZZ Test")))

        assertTrue("$result", result is WriteResult.Failed && result.cause is IllegalArgumentException)
    }

    // --- Accounts ---

    @Test
    fun accountsListTheDeviceAndSyncedAccounts() = runBlocking {
        val all = accounts.all()

        // Without names in the messages: some belong to a person.
        val own = all.first()
        assertTrue(own.ref == device && own.kind == AccountKind.DEVICE && own.writable && own.acceptsNew)
        val google = all.filter { it.ref.type == "com.google" }
        assertTrue("One Google account", google.size == 1)
        google.single().run {
            assertTrue(kind == AccountKind.SYNCED && writable && acceptsNew && label == ref.name)
            assertTrue(accounts.kindOf(ref) == AccountKind.SYNCED)
        }
        assertTrue("Each only once", all.map { it.ref }.toSet().size == all.size)
        assertFalse(accounts.deviceLocked())
        assertTrue(accounts.defaultForNew() == null)
    }

    @Test
    fun accountsTellTheCloudDefaultAndTheLock() = whileCloud {
        val all = accounts.all()

        val own = all.first()
        assertTrue(own.kind == AccountKind.DEVICE && own.writable && !own.acceptsNew)
        val default = accounts.defaultForNew()
        assertTrue(all.single { it.ref == default }.run { kind == AccountKind.SYNCED && acceptsNew })
    }

    // --- Helpers ---

    /** Runs [block] with a cloud account as Android's default. */
    private fun whileCloud(block: suspend () -> Unit) {
        defaultAccount.setCloud()
        runBlocking { block() }
    }

    private fun name(name: String) = DataRow(0, MimeTypes.NAME, mapOf(1 to name))
    private fun phone(number: String) = DataRow(0, MimeTypes.PHONE, mapOf(1 to number, 2 to "2"))
    private fun note(text: String) = DataRow(0, MimeTypes.NOTE, mapOf(1 to text))
    private fun photo(data: ByteArray) = DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = data)

    private fun done(result: WriteResult): Long {
        assertTrue("$result", result is WriteResult.Done)
        return (result as WriteResult.Done).rawId
    }

    /** Creates a contact without the writer under test. */
    private fun create(name: String, vararg rows: DataRow): RawContact = rawIn(TestContacts.create(name, *rows))

    private fun rawIn(contactId: Long): RawContact = runBlocking { reader.load(contactId).contact!!.raws.single() }

    private fun raw(rawId: Long): RawContact = runBlocking { reader.load(contactIdOf(rawId)).contact!!.raws.single { it.id == rawId } }

    private fun RawContact.only(mimeType: String): DataRow = rows.single { it.mimeType == mimeType }

    private fun contactIdOf(rawId: Long): Long =
        resolver.query(ContentUris.withAppendedId(RawContacts.CONTENT_URI, rawId), arrayOf(RawContacts.CONTACT_ID), null, null, null)!!.use {
            check(it.moveToFirst())
            it.getLong(0)
        }

    private fun rawIdsNamed(name: String): List<Long> = resolver.query(
        RawContacts.CONTENT_URI,
        arrayOf(RawContacts._ID),
        "${RawContacts.ACCOUNT_TYPE} IS NULL AND ${RawContacts.DELETED}=0 AND ${RawContacts.DISPLAY_NAME_PRIMARY}=?",
        arrayOf(name),
        RawContacts._ID,
    )!!.use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) } }

    /** Raw contacts of all accounts, also those waiting for their deletion to sync. */
    private fun rawCount(): Int = count(RawContacts.CONTENT_URI, null)

    private fun count(uri: Uri, where: String?): Int = resolver.query(uri, arrayOf("_id"), where, null, null)!!.use { it.count }

    private fun blobOf(rowId: Long, column: String): ByteArray? =
        resolver.query(ContentUris.withAppendedId(Data.CONTENT_URI, rowId), arrayOf(column), null, null, null)!!.use {
            check(it.moveToFirst())
            it.getBlob(0)
        }

    /** The large photo, or the thumbnail if Android has no large one. */
    private fun displayPhoto(rawId: Long): Bitmap? {
        val uri = Uri.withAppendedPath(ContentUris.withAppendedId(RawContacts.CONTENT_URI, rawId), RawContacts.DisplayPhoto.CONTENT_DIRECTORY)
        return try {
            resolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }
        } catch (_: FileNotFoundException) {
            raw(rawId).only(MimeTypes.PHOTO).blob!!.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        }
    }

    private fun assertColor(expected: Int, rawId: Long) {
        val pixel = displayPhoto(rawId)!!.let { it.getPixel(it.width / 2, it.height / 2) }
        val close = listOf<(Int) -> Int>(Color::red, Color::green, Color::blue).all { kotlin.math.abs(it(expected) - it(pixel)) < 16 }
        assertTrue("Color ${Integer.toHexString(pixel)}", close)
    }

    private fun jpeg(color: Int, size: Int = 720): ByteArray {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    /** [jpeg] without its quantization tables (marker FF DB): its size is readable, its picture is not. */
    private fun undecodable(jpeg: ByteArray): ByteArray {
        val out = ByteArrayOutputStream().apply { write(jpeg, 0, 2) }
        var start = 2
        // Up to the picture data (marker FF DA), every segment tells its length.
        while (jpeg[start + 1] != 0xDA.toByte()) {
            val length = 2 + (jpeg[start + 2].toInt() and 0xFF) * 256 + (jpeg[start + 3].toInt() and 0xFF)
            if (jpeg[start + 1] != 0xDB.toByte()) out.write(jpeg, start, length)
            start += length
        }
        out.write(jpeg, start, jpeg.size - start)
        return out.toByteArray().also {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(it, 0, it.size, bounds)
            check(bounds.outWidth == 720 && BitmapFactory.decodeByteArray(it, 0, it.size) == null)
        }
    }

    /** A contacts provider that answers everything with an exception. */
    private fun throwing(exception: () -> RuntimeException): ContentResolver {
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = throw exception()
            override fun getType(uri: Uri): String? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri? = throw exception()
            override fun delete(uri: Uri, s: String?, a: Array<String>?): Int = throw exception()
            override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<String>?): Int = throw exception()
            override fun applyBatch(authority: String, operations: ArrayList<ContentProviderOperation>): Array<ContentProviderResult> =
                throw exception()
        }
        provider.attachInfo(context, ProviderInfo().apply { authority = ContactsContract.AUTHORITY })
        return ContentResolver.wrap(provider)
    }
}
