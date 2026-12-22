package eu.clearcontacts.app.data

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.provider.ContactsContract
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.contact
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.SafetyCard
import eu.clearcontacts.app.core.photoHash
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Random
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Copies made here hold everybody's contacts: they stay in the app's cache, are deleted at the end, and
 * assertions about them only tell yes, no or a number.
 */
@RunWith(AndroidJUnit4::class)
class SafetyCopiesDeviceTest {
    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ClearContactsApp
    private val dir = File(app.cacheDir, "safety-test")
    private val shared = File(app.cacheDir, "shared/zz-test.vcf")
    private val copies = SafetyCopies(dir, app.reader)

    @Before
    fun clean() {
        TestContacts.deleteAll()
        dir.deleteRecursively()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
        shared.delete()
        TestContacts.deleteAll()
    }

    /** Noise, so that the whole photo is much larger than its thumbnail. */
    private fun photo(seed: Long = 1, side: Int = 400): ByteArray {
        val random = Random(seed)
        val bitmap = Bitmap.createBitmap(IntArray(side * side) { random.nextInt() }, side, side, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    private fun rawContactCount(): Int =
        app.contentResolver.query(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID), "${RawContacts.DELETED}=0 AND ${RawContacts.CONTACT_ID} IS NOT NULL", null, null)!!
            .use { it.count }

    @Test
    fun copy_holds_all_accounts_with_whole_photo_and_link_even_if_hidden() = runBlocking {
        val first = TestContacts.create("ZZ Test Link A", DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = photo()))
        val second = TestContacts.create("ZZ Test Link B", DataRow(0, MimeTypes.PHONE, mapOf(1 to "0421 111", 2 to "2")))
        val ids = listOf(first, second).map { app.reader.load(it).contact!!.raws.single().id }
        TestContacts.link(first, second)
        val withPhoto = app.reader.loadByRaw(ids[0]).contact!!.raws.single { it.id == ids[0] }
        val whole = app.reader.fullPhoto(withPhoto)!!
        val hiddenBefore = app.settings.hiddenAccounts.first()
        val copy = try {
            app.settings.setHiddenAccounts(hiddenBefore + AccountRef(null, null).key)
            copies.create(Reason.MERGE).getOrThrow()
        } finally {
            app.settings.setHiddenAccounts(hiddenBefore)
        }

        val content = copies.read(copy)
        assertEquals(0, content.broken)
        assertEquals(rawContactCount(), content.cards.size)
        val own = ids.map { id -> content.cards.single { it.card.meta?.rawId == id } }
        assertTrue("one Link", own[0].card.meta!!.linkGroup != null && own[0].card.meta!!.linkGroup == own[1].card.meta!!.linkGroup)
        assertTrue("the whole photo", whole.size > 20_000 && own[0].photo == whole.photoHash())
        val index = content.cards.indexOf(own[0])
        assertTrue("the photo itself", copies.photos(copy, setOf(index)).first().second.contentEquals(whole))
    }

    private fun load(contactId: Long): RawContact = runBlocking { app.reader.load(contactId).contact!!.raws.single() }

    private suspend fun SafetyCopies.cardOf(copy: SafetyCopy, rawId: Long): SafetyCard = read(copy).cards.single { it.card.meta?.rawId == rawId }

    @Test
    fun the_primary_one_of_two_photos_counts_even_if_it_is_the_second() = runBlocking {
        val raw = load(
            TestContacts.create(
                "ZZ Test Zwei Fotos",
                DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = photo(1)),
                DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = photo(2), isPrimary = true),
            ),
        )
        val rows = raw.rows.filter { it.mimeType == MimeTypes.PHOTO }
        assertEquals("the second one is primary", listOf(false, true), rows.map { it.isPrimary })

        val copy = copies.create(Reason.MERGE).getOrThrow()

        assertTrue(copies.cardOf(copy, raw.id).photo == app.reader.fullPhoto(raw)!!.photoHash())
    }

    @Test
    fun a_small_photo_without_a_file_is_in_the_copy() = runBlocking {
        val raw = load(TestContacts.create("ZZ Test Klein", DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = photo(side = 40))))
        val row = raw.rows.single { it.mimeType == MimeTypes.PHOTO }
        assertTrue("only a blob", row.blob != null && row.values[14] == null)

        val copy = copies.create(Reason.MERGE).getOrThrow()

        assertTrue(copies.cardOf(copy, raw.id).photo == row.blob!!.photoHash())
    }

    @Test
    fun a_raw_contact_without_rows_is_in_the_copy() = runBlocking {
        // It has no name by which TestContacts could find it.
        val values = ContentValues().apply {
            putNull(RawContacts.ACCOUNT_NAME)
            putNull(RawContacts.ACCOUNT_TYPE)
        }
        val uri = app.contentResolver.insert(RawContacts.CONTENT_URI, values)!!
        try {
            val copy = copies.create(Reason.MERGE).getOrThrow()

            assertEquals(emptyList<DataRow>(), copies.cardOf(copy, ContentUris.parseId(uri)).card.rows)
        } finally {
            val forGood = uri.buildUpon().appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true").build()
            assertEquals(1, app.contentResolver.delete(forGood, null, null))
        }
    }

    @Test
    fun a_photo_deleted_while_copying_is_noticed_and_the_contacts_are_read_again() = runBlocking {
        val raw = load(TestContacts.create("ZZ Test Foto weg", DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = photo())))
        val photoRow = raw.rows.single { it.mimeType == MimeTypes.PHOTO }
        var loads = 0
        val copies = SafetyCopies(
            dir,
            load = { app.reader.loadAll().also { loads++ } },
            withThumbnails = { contact ->
                if (loads == 1 && contact.raws.any { it.id == raw.id }) {
                    assertEquals(1, app.contentResolver.delete(ContentUris.withAppendedId(Data.CONTENT_URI, photoRow.id), null, null))
                }
                app.reader.withThumbnails(contact)
            },
            fullPhoto = app.reader::fullPhoto,
        )

        val copy = copies.create(Reason.MERGE).getOrThrow()

        assertEquals(2, loads)
        assertEquals(null, copies.cardOf(copy, raw.id).photo)
        assertEquals(listOf(copy.file.name), dir.list()!!.toList())
    }

    @Test
    fun other_apps_can_read_a_shared_copy_without_our_lines() = runBlocking {
        TestContacts.create("ZZ Test Teilen")
        val copy = copies.create(Reason.IMPORT).getOrThrow()

        val file = app.shareFiles.create(shared.name) { copies.export(copy, it) }
        val text = app.contentResolver.openInputStream(shareUri(app, file))!!.use { it.readBytes().decodeToString() }

        assertTrue("ZZ Test Teilen" in text)
        assertTrue("X-CLEARCONTACTS" !in text)
    }
}
