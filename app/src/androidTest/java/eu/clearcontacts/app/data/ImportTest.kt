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
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.VCards
import eu.clearcontacts.app.core.withoutAccounts
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Imports "ZZ Test" contacts into the Device account. The Safety copies made for that hold everybody's contacts: they
 * stay in the app's cache and are deleted at the end.
 */
@RunWith(AndroidJUnit4::class)
class ImportTest {
    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    @get:Rule
    val defaultAccount = DefaultAccountRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ClearContactsApp
    private val dir = File(app.cacheDir, "import-test")
    private val copies = SafetyCopies(File(dir, "safety"), app.reader)
    private val phone = Restoring(copies, app.reader, app.writer, app.accounts, PhotoOrigins(File(dir, "origins"))) { "49" }
    private val bulk = BulkActions(copies, app.writer, app.accounts, phone, app.merging, app.moving)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val device = AccountRef(null, null)

    @Before
    fun clean() {
        TestContacts.deleteAll()
        dir.deleteRecursively()
    }

    @After
    fun tearDown() {
        scope.cancel()
        dir.deleteRecursively()
        TestContacts.deleteAll()
    }

    // --- Helpers ---

    private fun card(name: String, vararg lines: String) =
        (listOf("BEGIN:VCARD", "VERSION:3.0", "N:;$name;;;", "FN:$name") + lines + "END:VCARD").joinToString("\r\n", postfix = "\r\n")

    private suspend fun file(vararg cards: String): ImportFile =
        ImportFile(File(dir, "import.vcf")).also { it.fill(cards.joinToString("").byteInputStream()) }

    /** Noise, so that the whole photo is much larger than its thumbnail. */
    private fun photo(): ByteArray {
        val random = Random(1)
        val bitmap = Bitmap.createBitmap(IntArray(400 * 400) { random.nextInt() }, 400, 400, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    private fun vCard(vararg rows: DataRow): String = ByteArrayOutputStream().also {
        VCards.write(listOf(RawContact(0, device, null, 0, false, rows.toList())), it, withMeta = false)
    }.toString("UTF-8")

    /** The imported Raw contacts, by name. */
    private fun imported(): Map<String, RawContact> = app.contentResolver.query(
        RawContacts.CONTENT_URI, arrayOf(RawContacts._ID),
        "${RawContacts.DELETED}=0 AND ${RawContacts.DISPLAY_NAME_PRIMARY} LIKE 'ZZ Test%'", null, RawContacts._ID,
    )!!.use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) } }
        .map { id -> runBlocking { app.reader.loadByRaw(id) }.contact!!.raws.single { it.id == id } }
        .associateBy { raw -> raw.rows.single { it.mimeType == MimeTypes.NAME }.values.getValue(1) }

    private fun rawCount(): Int = app.contentResolver.query(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID), null, null, null)!!.use { it.count }

    // --- Import ---

    @Test
    fun importWritesNothingWhenSafetyCopyFails() = runBlocking {
        val before = rawCount()
        val failing = SafetyCopies(File(dir, "safety"), { throw IOException("no space") }, { it }, { null })

        val result = BulkActions(failing, app.writer, app.accounts, phone, app.merging, app.moving).import(file(card("ZZ Test Nie")).cards(), device) {}

        assertTrue(result.isFailure)
        assertEquals(before, rawCount())
    }

    @Test
    fun importReportsPartialFailure() = runBlocking {
        // More than Android takes in one transaction.
        val file = file(card("ZZ Test Eins"), card("ZZ Test Zu Viel", "NOTE:" + "x".repeat(600_000)), card("ZZ Test Zwei"))
        val progress = mutableListOf<Int>()

        val result = bulk.import(file.cards(), device) { progress += it }.getOrThrow()

        assertEquals(2, result.done)
        assertEquals(listOf("ZZ Test Zu Viel"), result.failed.map { it.title })
        assertEquals(BulkEnd.Complete, result.end)
        assertEquals(listOf(0, 1, 2, 3), progress)
        assertEquals(setOf("ZZ Test Eins", "ZZ Test Zwei"), imported().keys)
        assertEquals(Reason.IMPORT, copies.list().single().reason)
    }

    @Test
    fun importedContactsGoToTheChosenAccount() = runBlocking {
        val before = rawCount()
        val foreign = arrayOf(
            "X-CLEARCONTACTS-ACCOUNT:[\"zz\"\\,\"com.google\"\\,null]", "X-CLEARCONTACTS-STARRED:1", "X-CLEARCONTACTS-LINK:1", "X-CLEARCONTACTS-RAWID:1",
        )

        val result = bulk.import(file(card("ZZ Test Fremd A", *foreign), card("ZZ Test Fremd B", *foreign)).cards(), device) {}

        assertEquals(BulkResult(2, emptyList()), result.getOrThrow())
        assertEquals(before + 2, rawCount())
        val raws = imported().values
        assertEquals(listOf(device, device), raws.map { it.account })
        assertTrue("no Favorites", raws.none { it.starred })
        val contacts = raws.map { app.reader.loadByRaw(it.id).contact!! }
        assertTrue("not linked", contacts.all { it.raws.size == 1 })
    }

    @Test
    fun aPhotoIsImportedWholeAndABrokenOneDoesNotCostTheContact() = runBlocking {
        val photo = photo()
        val name = { name: String -> DataRow(0, MimeTypes.NAME, mapOf(1 to name)) }
        val file = file(
            vCard(name("ZZ Test Foto"), DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = photo)),
            // Starts like a picture and is none.
            vCard(name("ZZ Test Kaputt"), DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = photo.copyOf(12))),
            card("ZZ Test Kein Bild", "PHOTO;ENCODING=b;TYPE=JPEG:AAAA"),
        )

        val result = bulk.import(file.cards(), device) {}.getOrThrow()

        assertEquals(BulkResult(3, emptyList(), withoutPhoto = listOf("ZZ Test Kaputt", "ZZ Test Kein Bild")), result)
        val raws = imported()
        assertTrue("the whole photo", app.reader.fullPhoto(raws.getValue("ZZ Test Foto"))!!.size > 20_000)
        assertEquals(0, raws.getValue("ZZ Test Kaputt").rows.count { it.mimeType == MimeTypes.PHOTO })
    }

    @Test
    fun stopsBetweenTwoContacts() = runBlocking {
        val stop = MutableStateFlow(false)

        val result = bulk.import(file(*Array(5) { card("ZZ Test Halt $it") }).cards(), device, stop) { if (it == 2) stop.value = true }

        assertEquals(BulkResult(2, emptyList(), end = BulkEnd.Stopped), result.getOrThrow())
        assertEquals(setOf("ZZ Test Halt 0", "ZZ Test Halt 1"), imported().keys)
    }

    @Test
    fun endsAtOnceWhileTheDeviceIsLocked() {
        defaultAccount.setCloud()
        runBlocking {
            val before = rawCount()

            val result = bulk.import(file(*Array(50) { card("ZZ Test Gesperrt $it") }).cards(), device) {}

            assertEquals(BulkResult(0, emptyList(), end = BulkEnd.Refused(WriteResult.DeviceLocked)), result.getOrThrow())
            assertEquals(before, rawCount())
        }
    }

    @Test
    fun aSecondStartIsRefused() = runBlocking {
        val copying = CompletableDeferred<Unit>()
        val goOn = CompletableDeferred<Unit>()
        val slow = BulkActions(
            makeCopy = { reason, onRead ->
                copying.complete(Unit)
                goOn.await()
                copies.add(reason, onRead)
            },
            create = app.writer::create,
            takesNew = { true },
            phone = phone,
            merging = app.merging,
            moving = app.moving,
        )
        val file = file(card("ZZ Test Einmal"))
        val first = async(Dispatchers.Default) { slow.import(file.cards(), device) {} }
        copying.await()

        assertTrue(slow.import(file.cards(), device) {}.exceptionOrNull() is BulkChangeRunningException)

        goOn.complete(Unit)
        assertEquals(1, first.await().getOrThrow().done)
        assertEquals(1, imported().size)
    }

    // --- Export ---

    private class MemoryTarget : ExportTarget {
        val bytes = ByteArrayOutputStream()
        override fun isNew() = true
        override fun open(): OutputStream = bytes
        override fun delete() = true
    }

    private fun exports() =
        Exports(scope, ShareFiles(File(dir, "shared")), app.reader::withThumbnails, { contact -> app.reader.loadByFirst(contact.raws.map { it.id }) }, app.reader::fullPhoto, { "49" })

    private suspend fun export(contacts: List<Contact>): String {
        val target = MemoryTarget()
        val exports = exports()
        val request = ExportRequest(ExportScope.All)
        assertTrue(exports.save(request, target) { contacts })
        val end = withTimeout(60_000) { exports.state.first { it.finishedRequest != null } }
        assertEquals(ExportState.Done(request, contacts.size), end)
        return target.bytes.toString("UTF-8")
    }

    @Test
    fun aLinkIsExportedAsOneCardWithItsWholePhotoAndImportedAgain() = runBlocking {
        val first = TestContacts.create(
            "ZZ Test Hin", DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = photo()), DataRow(0, MimeTypes.PHONE, mapOf(1 to "0421 111", 2 to "2")),
        )
        val second = TestContacts.create("ZZ Test Hin", DataRow(0, MimeTypes.PHONE, mapOf(1 to "+49 421 111", 2 to "7")), DataRow(0, MimeTypes.NOTE, mapOf(1 to "Notiz")))
        val rawId = app.reader.load(first).contact!!.raws.single().id
        TestContacts.link(first, second)
        val contact = app.reader.loadByRaw(rawId).contact!!
        assertEquals(2, contact.raws.size)

        val text = export(listOf(contact))
        TestContacts.deleteAll()
        val file = ImportFile(File(dir, "import.vcf")).also { it.fill(text.byteInputStream()) }
        assertEquals(ImportCount(contacts = 1, broken = 0), file.count())
        assertEquals(1, bulk.import(file.cards(), device) {}.getOrThrow().done)

        val raw = imported().values.single()
        assertEquals(listOf("0421 111"), raw.rows.filter { it.mimeType == MimeTypes.PHONE }.map { it.values[1] })
        assertEquals(listOf("Notiz"), raw.rows.filter { it.mimeType == MimeTypes.NOTE }.map { it.values[1] })
        assertTrue("the whole photo", app.reader.fullPhoto(raw)!!.size > 20_000)
    }

    @Test
    fun theExportHoldsNeitherHiddenAccountsNorTheirNames() = runBlocking {
        TestContacts.create("ZZ Test Sichtbar")
        app.reader.reload()
        val all = (app.reader.state.value as ContactsState.Ready).contacts
        val others = all.flatMap { contact -> contact.raws.map { it.account } }.toSet() - device

        // Only the test contacts are left, so nothing of anybody else is written.
        val visible = all.withoutAccounts(others.map { it.key }.toSet()).filter { it.displayName?.startsWith("ZZ Test") == true }
        val text = export(visible)

        assertEquals(1, Regex("BEGIN:VCARD").findAll(text).count())
        assertTrue("ZZ Test Sichtbar" in text)
        // Without the names in the message: they belong to a person.
        assertFalse("an account name", others.any { account -> account.name?.let { it in text } == true })
        assertFalse("X-CLEARCONTACTS" in text)
    }
}
