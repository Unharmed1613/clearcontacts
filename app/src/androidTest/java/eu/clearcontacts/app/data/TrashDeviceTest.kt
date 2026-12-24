package eu.clearcontacts.app.data

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.contact
import eu.clearcontacts.app.contactsAccess
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.asCardRows
import eu.clearcontacts.app.core.contentOf
import eu.clearcontacts.app.core.photoHash
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** Only touches contacts that it has created itself, on the device. */
@RunWith(AndroidJUnit4::class)
class TrashDeviceTest {
    @get:Rule
    val access: TestRule = contactsAccess()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ClearContactsApp
    private val dir = File(app.cacheDir, "trash-test")
    private val store = CardStore(dir, CardFiles(app.reader))
    private val trash = Trash(store, app.reader::loadByRaw, app.reader::exists, { app.writer.deleteIfUnchanged(it) })

    private val restore = TrashRestore(store, app.restoring, app.accounts::all, app.bulkActions, History(CardStore(File(dir, "history"), CardFiles(app.reader))))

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
    private fun photo(): DataRow {
        val random = Random(1)
        val bitmap = Bitmap.createBitmap(IntArray(400 * 400) { random.nextInt() }, 400, 400, Bitmap.Config.ARGB_8888)
        return DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray())
    }

    private fun number(number: String) = DataRow(0, MimeTypes.PHONE, mapOf(1 to number, 2 to "2"))
    private suspend fun load(rawId: Long): RawContact = app.reader.loadByRaw(rawId).contact!!.raws.single { it.id == rawId }

    @Test
    fun aDeletedContactIsInTheTrashWithItsPhoto() = runBlocking {
        val id = TestContacts.createRaw("ZZ Test Papierkorb", photo(), number("0421 555"))
        val hash = app.reader.fullPhoto(load(id))!!.photoHash()

        assertTrue(trash.delete(listOf(id)) is WriteResult.Done)

        assertFalse(app.reader.exists(id))
        val entry = trash.entries().single()
        assertEquals("ZZ Test Papierkorb", entry.title)
        assertEquals(hash, entry.cards.single().photo)
    }

    @Test
    fun aContactComesBackFromTheTrash() = runBlocking {
        val id = TestContacts.createRaw("ZZ Test Zurück", photo(), number("0421 777"))
        val before = load(id)
        trash.delete(listOf(id))

        val back = restore.putBack(trash.entries().single(), target = null).getOrThrow()

        assertEquals(1, back.result.done)
        val after = load(back.firstRawId!!)
        assertTrue(after.id != id)
        assertEquals(contentOf(before.asCardRows()), contentOf(after.asCardRows()))
        assertTrue(app.reader.fullPhoto(after)!!.size > 20_000)
        assertEquals(0, trash.entries().size)
    }

    @Test
    fun aContactChangedAfterReadingIsNotDeleted() = runBlocking {
        val a = load(TestContacts.createRaw("ZZ Test A"))
        val b = load(TestContacts.createRaw("ZZ Test B", number("0421 1")))
        val row = b.rows.first { it.mimeType == MimeTypes.PHONE }
        app.writer.update(b, listOf(RowChange.Update(row.copy(values = row.values + (1 to "0421 2")))))

        assertEquals(WriteResult.Conflict, app.writer.deleteIfUnchanged(listOf(a, b)))

        assertTrue(app.reader.exists(a.id) && app.reader.exists(b.id))
    }
}
