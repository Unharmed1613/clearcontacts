package eu.clearcontacts.app.data

import android.Manifest
import android.graphics.Bitmap
import android.provider.ContactsContract.RawContacts
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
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
    private fun photo(): ByteArray {
        val random = Random(1)
        val bitmap = Bitmap.createBitmap(IntArray(400 * 400) { random.nextInt() }, 400, 400, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    private fun rawContactCount(): Int =
        app.contentResolver.query(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID), "${RawContacts.DELETED}=0 AND ${RawContacts.CONTACT_ID} IS NOT NULL", null, null)!!
            .use { it.count }

    @Test
    fun copy_holds_all_accounts_with_whole_photo_and_link_even_if_hidden() = runBlocking {
        val first = TestContacts.create("ZZ Test Link A", DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = photo()))
        val second = TestContacts.create("ZZ Test Link B", DataRow(0, MimeTypes.PHONE, mapOf(1 to "0421 111", 2 to "2")))
        val ids = listOf(first, second).map { app.reader.load(it)!!.raws.single().id }
        TestContacts.link(first, second)
        val withPhoto = app.reader.loadByRaw(ids[0])!!.raws.single { it.id == ids[0] }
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
