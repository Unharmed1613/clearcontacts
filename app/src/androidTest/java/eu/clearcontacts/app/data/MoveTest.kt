package eu.clearcontacts.app.data

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.TransactionTooLargeException
import android.provider.ContactsContract
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.DefaultAccountRule
import eu.clearcontacts.app.TestAccounts
import eu.clearcontacts.app.TestContacts
import eu.clearcontacts.app.contact
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.CallOptions
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.PreferredSim
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.copiedTo
import eu.clearcontacts.app.core.lostLocks
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Moves "ZZ Test" contacts, each found by its id, between the Device account and an account that only the tests have. The
 * Safety copies hold everybody's contacts: they stay in the app's cache and are deleted at the end.
 */
@RunWith(AndroidJUnit4::class)
class MoveTest {
    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    @get:Rule
    val defaultAccount = DefaultAccountRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ClearContactsApp
    private val dir = File(app.cacheDir, "move-test")
    private val copies = SafetyCopies(dir, app.reader)
    private val phone = Restoring(copies, app.reader, app.writer, app.accounts, PhotoOrigins(File(dir, "origins"))) { "49" }
    private val target = TestAccounts.syncing

    @Before
    fun prepare() {
        TestContacts.deleteAll()
        dir.deleteRecursively()
        TestAccounts.remove()
        TestAccounts.add()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
        TestAccounts.remove()
        TestContacts.deleteAll()
    }

    private fun bulk(moving: MoveAccess = app.moving) = BulkActions(copies, app.writer, app.accounts, phone, app.merging, moving)

    private fun row(mimeType: String, vararg values: Pair<Int, String>) = DataRow(0, mimeType, mapOf(*values))
    private fun number(value: String) = row(MimeTypes.PHONE, 1 to value, 2 to "2")
    private fun photo(): DataRow {
        val bitmap = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        return DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = jpeg)
    }

    private fun read(id: Long): RawContact = checkNotNull(runBlocking { app.moving.read(id) })
    private fun isGone(id: Long) = runBlocking { !app.reader.exists(id) }
    private fun linkedWith(id: Long) = runBlocking { app.reader.loadByRaw(id) }.contact!!.raws.map { it.id }.toSet()

    /** A move of [id] that fails leaves it as it is, and nothing in the other account. */
    private fun assertStays(id: Long, moving: MoveAccess, isReason: (WriteResult) -> Boolean) {
        val result = runBlocking { bulk(moving).move(listOf(read(id)), target) }.getOrThrow()
        assertEquals(0, result.done)
        assertTrue("$result", isReason(result.failed.single().reason))
        assertEquals(emptyList<String>(), result.twice)
        assertEquals(emptyList<Long>(), TestAccounts.rawIds(target))
        assertEquals(setOf(id), linkedWith(id))
    }

    @Test
    fun moveKeepsAllKnownFieldsAndThePhoto() = runBlocking {
        val rows = listOf(
            row(MimeTypes.NAME, 1 to "Dr. ZZ Test Anna Alt", 2 to "Anna", 3 to "Alt", 4 to "Dr. ZZ Test", 7 to "Ana"),
            number("0421 100001"), number("+49 421 100002").copy(isPrimary = true, isSuperPrimary = true),
            row(MimeTypes.EMAIL, 1 to "zz@example.org", 2 to "0", 3 to "Verein"),
            row(MimeTypes.ADDRESS, 1 to "Weg 1\n28195 Bremen", 4 to "Weg 1", 7 to "Bremen", 9 to "28195"),
            row(MimeTypes.ORGANIZATION, 1 to "Firma", 4 to "Chefin", 5 to "Einkauf"),
            row(MimeTypes.WEBSITE, 1 to "https://example.org"), row(MimeTypes.NOTE, 1 to " Eins\r\n\n[clearcontacts]\nKunde: 1 "),
            row(MimeTypes.EVENT, 1 to "1985-05-03", 2 to MimeTypes.EVENT_TYPE_BIRTHDAY), row(MimeTypes.NICKNAME, 1 to "Anni"),
            row(MimeTypes.RELATION, 1 to "Ben", 2 to "2"), row(MimeTypes.MESSENGER, 1 to "anna", 5 to "-1", 6 to "Matrix"),
            row(MimeTypes.SIP, 1 to "sip:anna@example.org"), photo(),
        )
        val created = app.writer.create(target, rows, starred = true, calls = CallOptions("content://settings/system/ringtone", toVoicemail = true))
        val id = (created as WriteResult.Done).rawId
        val before = read(id)
        assertEquals(CallOptions("content://settings/system/ringtone", toVoicemail = true), before.calls)

        // There and back, so that both kinds of account are the source once.
        assertEquals(BulkResult(1, emptyList()), bulk().move(listOf(before), app.accounts.all().first().ref).getOrThrow())
        val onDevice = app.moving.newIds.value.getValue(id)
        assertTrue(isGone(id))
        assertNotNull(before.copiedTo(read(onDevice), app.moving::sizeOf))

        assertEquals(BulkResult(1, emptyList()), bulk().move(listOf(read(onDevice)), target).getOrThrow())
        val back = app.moving.newIds.value.getValue(onDevice)
        assertTrue(isGone(onDevice))
        assertEquals(listOf(back), TestAccounts.rawIds(target))
        assertTrue("the default number", before.copiedTo(read(back), app.moving::sizeOf)!!.hasDefaults)
        assertEquals(listOf(Reason.MOVE, Reason.MOVE), copies.list().map { it.reason })
    }

    @Test
    fun originalStaysWhenVerificationFails() {
        val id = TestContacts.createRaw("ZZ Test Anna", number("0421 100001"))
        val before = read(id)
        val damaging = object : MoveAccess by app.moving {
            override suspend fun create(account: AccountRef, rows: List<DataRow>, starred: Boolean, calls: CallOptions) =
                app.moving.create(account, rows.filter { it.mimeType != MimeTypes.PHONE }, starred, calls)
        }
        assertStays(id, damaging) { it is WriteResult.Failed && it.cause is IncompleteMoveException }
        assertEquals(before, read(id))
    }

    @Test
    fun originalStaysWhenItChangedMeanwhile() {
        val id = TestContacts.createRaw("ZZ Test Anna", number("0421 100001"))
        val slow = object : MoveAccess by app.moving {
            override suspend fun create(account: AccountRef, rows: List<DataRow>, starred: Boolean, calls: CallOptions) =
                app.moving.create(account, rows, starred, calls).also {
                    assertTrue(app.writer.update(this@MoveTest.read(id), listOf(RowChange.Insert(row(MimeTypes.NOTE, 1 to "neu")))) is WriteResult.Done)
                }
        }
        assertStays(id, slow) { it == WriteResult.Conflict }
        assertEquals("neu", read(id).rows.single { it.mimeType == MimeTypes.NOTE }.values[1])
    }

    @Test
    fun moveToLockedDeviceChangesNothing() {
        val created = runBlocking { app.writer.create(target, listOf(row(MimeTypes.NAME, 1 to "ZZ Test Anna"), number("0421 100001"))) }
        val id = (created as WriteResult.Done).rawId
        defaultAccount.setCloud()
        val before = read(id)
        val device = runBlocking { app.accounts.all() }.first { it.kind == AccountKind.DEVICE }

        val result = runBlocking { bulk().move(listOf(before), device.ref) }.getOrThrow()

        assertEquals(BulkResult(0, emptyList(), end = BulkEnd.Refused(WriteResult.DeviceLocked)), result)
        assertEquals(before, read(id))
        assertEquals(0, TestContacts.count())
    }

    @Test
    fun theNewPartIsLinkedInsteadOfTheOldOne() = runBlocking {
        val id = TestContacts.createRaw("ZZ Test Anna", number("0421 100001"))
        val other = TestContacts.createRaw("ZZ Test Berta", number("0421 100002"))
        assertTrue(app.writer.link(listOf(id), listOf(other)) is WriteResult.Done)

        assertEquals(BulkResult(1, emptyList()), bulk().move(listOf(read(id)), target).getOrThrow())

        val new = app.moving.newIds.value.getValue(id)
        assertEquals(setOf(new, other), linkedWith(new))
    }

    @Test
    fun aNamesakeStaysSeparate() = runBlocking {
        val id = TestContacts.createRaw("ZZ Test Anna", number("0421 100001"))
        val namesake = TestContacts.createRaw("ZZ Test Anna", number("0421 100001"))
        assertTrue(app.writer.separate(listOf(id), listOf(namesake)) is WriteResult.Done)

        assertEquals(BulkResult(1, emptyList()), bulk().move(listOf(read(id)), target).getOrThrow())

        val new = app.moving.newIds.value.getValue(id)
        assertEquals(setOf(new), linkedWith(new))
        assertEquals(setOf(namesake), linkedWith(namesake))
    }

    @Test
    fun anAccountThatSendsNothingOnTakesNoNewContacts() = runBlocking {
        val result = app.writer.create(TestAccounts.silent, listOf(row(MimeTypes.NAME, 1 to "ZZ Test Anna")))

        assertEquals(WriteResult.Rejected, result)
        assertEquals(emptyList<Long>(), TestAccounts.rawIds(TestAccounts.silent))
    }

    @Test
    fun thePreferredSimCardGoesAlong() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
        val sim = PreferredSim("eu.clearcontacts.test/.NoSuchSim", "zz-test")
        val id = TestContacts.createRaw("ZZ Test Anna", number("0421 100001").copy(preferredSim = sim))
        assertEquals(sim, read(id).rows.single { it.mimeType == MimeTypes.PHONE }.preferredSim)

        assertEquals(BulkResult(1, emptyList()), bulk().move(listOf(read(id)), target).getOrThrow())

        assertEquals(sim, read(app.moving.newIds.value.getValue(id)).rows.single { it.mimeType == MimeTypes.PHONE }.preferredSim)
    }

    /** Only a sync can lock a row, so this one is written as one, in the account of the tests. */
    @Test
    fun aLockedRowIsRecognizedAndGoesAlong() = runBlocking {
        val id = (app.writer.create(target, listOf(row(MimeTypes.NAME, 1 to "ZZ Test Anna"))) as WriteResult.Done).rawId
        val asSync = Data.CONTENT_URI.buildUpon()
            .appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(RawContacts.ACCOUNT_NAME, target.name)
            .appendQueryParameter(RawContacts.ACCOUNT_TYPE, target.type)
            .build()
        val values = ContentValues().apply {
            put(Data.RAW_CONTACT_ID, id)
            put(Data.MIMETYPE, MimeTypes.PHONE)
            put(Data.DATA1, "0421 100001")
            put(Data.DATA2, 2)
            put(Data.IS_READ_ONLY, 1)
        }
        assertNotNull(app.contentResolver.insert(asSync, values))
        val before = read(id)
        assertEquals(listOf(MimeTypes.PHONE), before.lostLocks.map { it.mimeType })

        assertEquals(BulkResult(1, emptyList()), bulk().move(listOf(before), app.accounts.all().first().ref).getOrThrow())

        val moved = read(app.moving.newIds.value.getValue(id))
        assertNotNull(before.copiedTo(moved, app.moving::sizeOf))
        assertEquals(emptyList<DataRow>(), moved.lostLocks)
    }

    @Test
    fun defaultMarksComeBackWhenTheMoveFails() = runBlocking {
        fun marked() = number("0421 100001").copy(isPrimary = true, isSuperPrimary = true)
        val id = TestContacts.createRaw("ZZ Test Anna", marked())
        val namesake = (app.writer.create(target, listOf(row(MimeTypes.NAME, 1 to "ZZ Test Anna"), number("0421 100001"))) as WriteResult.Done).rawId
        app.writer.separate(listOf(id), listOf(namesake))
        // As if Android took the new one for the namesake and cleared the mark of the original by that, which it does not do
        // here: the two are kept separate.
        var isRefused = true
        val clearing = object : MoveAccess by app.moving {
            override suspend fun deleteIfUnchanged(raw: RawContact) = if (isRefused) WriteResult.Conflict else app.moving.deleteIfUnchanged(raw)

            override suspend fun create(account: AccountRef, rows: List<DataRow>, starred: Boolean, calls: CallOptions) =
                app.moving.create(account, rows, starred, calls).also { result ->
                    assertTrue(app.writer.link(listOf((result as WriteResult.Done).rawId), listOf(namesake)) is WriteResult.Done)
                    val raw = this@MoveTest.read(id)
                    val number = raw.rows.single { it.mimeType == MimeTypes.PHONE }
                    assertTrue(app.writer.update(raw, listOf(RowChange.Update(number.copy(isPrimary = false, isSuperPrimary = false)))) is WriteResult.Done)
                }
        }
        assertEquals(setOf(id), app.moving.defaults().keys intersect setOf(id, namesake))

        val result = bulk(clearing).move(listOf(read(id)), target).getOrThrow()

        assertEquals(1, result.failed.size)
        assertEquals(emptyList<String>(), result.withoutDefault)
        assertTrue(read(id).rows.single { it.mimeType == MimeTypes.PHONE }.isSuperPrimary)
        assertEquals("the namesake stays", listOf(namesake), TestAccounts.rawIds(target))

        // That alone is no reason to stop, and the new one has the mark.
        isRefused = false
        assertEquals(BulkResult(1, emptyList()), bulk(clearing).move(listOf(read(id)), target).getOrThrow())
        assertTrue(isGone(id))
        val new = app.moving.newIds.value.getValue(id)
        assertTrue(read(new).rows.single { it.mimeType == MimeTypes.PHONE }.isSuperPrimary)
        assertEquals("not linked with the namesake", setOf(new), linkedWith(new))
    }

    @Test
    fun othersJoinedThroughTheNewOneAreSeparatedAgain() = runBlocking {
        val id = TestContacts.createRaw("ZZ Test Anna", number("0421 100001"))
        val others = listOf(TestContacts.createRaw("ZZ Test Berta", number("0421 100002")), TestContacts.createRaw("ZZ Test Cleo", number("0421 100003")))
        val heads = app.reader.loadHeads()
        assertEquals(3, (others + id).map { heads.getValue(it).contactId }.toSet().size)
        assertEquals("ZZ Test Berta", heads.getValue(others[0]).title)
        // As if Android took them all for the same person.
        val joining = object : MoveAccess by app.moving {
            override suspend fun create(account: AccountRef, rows: List<DataRow>, starred: Boolean, calls: CallOptions) =
                app.moving.create(account, rows, starred, calls).also { result ->
                    assertTrue(app.writer.link(listOf((result as WriteResult.Done).rawId), others) is WriteResult.Done)
                }
        }

        assertEquals(BulkResult(1, emptyList()), bulk(joining).move(listOf(read(id)), target).getOrThrow())

        for (other in others) assertEquals(setOf(other), linkedWith(other))
    }

    @Test
    fun aContactThatIsTooLargeStaysWithItsPhoto() {
        val rows = List(480) { row(MimeTypes.NOTE, 1 to "ZZ $it") }
        val id = TestContacts.createRaw("ZZ Test Anna", *rows.toTypedArray(), photo())
        // Together with what the app checks this is more than one transaction takes.
        val large = object : MoveAccess by app.moving {
            override suspend fun create(account: AccountRef, rows: List<DataRow>, starred: Boolean, calls: CallOptions) =
                app.moving.create(account, rows + List(30) { row(MimeTypes.NOTE, 1 to "more $it") }, starred, calls)
        }
        assertStays(id, large) { it is WriteResult.Failed && it.cause is TransactionTooLargeException }
    }
}
