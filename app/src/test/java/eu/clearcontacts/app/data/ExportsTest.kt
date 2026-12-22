package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.VCards
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExportsTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val folder by lazy { File(temporary.root, "shared") }
    private val whole = byteArrayOf(-1, -40, -1, -32) + ByteArray(3_000) { it.toByte() }
    private val thumbnail = byteArrayOf(-1, -40, -1, -32, 1)

    private var withThumbnails: suspend (Contact) -> Contact = { contact ->
        contact.copy(raws = contact.raws.map { raw -> raw.copy(rows = raw.rows.map { if (it.mimeType == MimeTypes.PHOTO) it.copy(blob = thumbnail) else it }) })
    }
    private var find: suspend (Contact) -> ContactRead = { ContactRead.Failed }
    private var fullPhoto: suspend (RawContact) -> ByteArray? = { whole }
    private val exports by lazy {
        Exports(scope, ShareFiles(folder), { withThumbnails(it) }, { find(it) }, { fullPhoto(it) }, { "49" }, onProblem = { _, _ -> })
    }

    private class Target(private val canDelete: Boolean = true, private val room: Int = Int.MAX_VALUE) : ExportTarget {
        val bytes = ByteArrayOutputStream()
        var isDeleted = false
        override fun open(): OutputStream = object : OutputStream() {
            override fun write(byte: Int) {
                if (bytes.size() >= room) throw IOException("No space left on device")
                bytes.write(byte)
            }
        }

        override fun delete(): Boolean = canDelete.also { isDeleted = it }
        fun cards() = VCards.read(bytes.toByteArray().inputStream()).cards
    }

    @After
    fun tearDown() = scope.cancel()

    private fun raw(id: Long, name: String, photo: Boolean = false) = RawContact(
        id, AccountRef("me@example.org", "com.example"), null, 1, starred = true,
        rows = listOfNotNull(DataRow(id * 10, MimeTypes.NAME, mapOf(1 to name)), if (photo) DataRow(id * 10 + 1, MimeTypes.PHOTO, mapOf(14 to "$id")) else null),
    )

    private fun contact(id: Long, vararg raws: RawContact) = Contact(id, "key$id", raws.first().rows.first().values[1], null, null, raws.toList())
    private fun names(target: Target) = target.cards().map { it.rows.first().values[1] }

    private suspend inline fun <reified T : ExportState> await(): T = withTimeout(10_000) { exports.state.first { it is T } as T }

    @Test
    fun `saves one card for each contact with its whole photo`() = runBlocking {
        val target = Target()

        assertTrue(exports.save(listOf(contact(1, raw(1, "Anna", photo = true), raw(2, "Anna")), contact(2, raw(3, "Ben"))), target))

        assertEquals(ExportState.Done(contacts = 2, photosLost = 0), await<ExportState.Done>())
        assertEquals(listOf("Anna", "Ben"), names(target))
        assertArrayEquals(whole, target.cards()[0].rows.single { it.mimeType == MimeTypes.PHOTO }.blob)
        val text = target.bytes.toString("UTF-8")
        assertFalse("X-CLEARCONTACTS" in text || "me@example.org" in text || "com.example" in text)
        exports.close()
        assertEquals(ExportState.Idle, exports.state.value)
    }

    @Test
    fun `a photo that cannot be read whole is counted`() = runBlocking {
        val target = Target()
        fullPhoto = { null }

        exports.save(listOf(contact(1, raw(1, "Anna", photo = true))), target)

        assertEquals(1, await<ExportState.Done>().photosLost)
        assertArrayEquals(thumbnail, target.cards()[0].rows.single { it.mimeType == MimeTypes.PHOTO }.blob)
    }

    @Test
    fun `a file that cannot be finished is deleted or named`() = runBlocking {
        listOf(true, false).forEach { canDelete ->
            val target = Target(canDelete, room = 100)

            exports.save(List(50) { contact(it + 1L, raw(it + 1L, "Anna")) }, target)

            assertEquals(ExportState.Failed(stopped = false, leftover = !canDelete), await<ExportState.Failed>())
            assertEquals(canDelete, target.isDeleted)
            exports.close()
        }
    }

    @Test
    fun `stopping deletes the file and says so`() = runBlocking {
        val target = Target()
        val reached = CompletableDeferred<Unit>()
        fullPhoto = {
            reached.complete(Unit)
            awaitCancellation()
        }
        exports.save(listOf(contact(1, raw(1, "Anna")), contact(2, raw(2, "Ben", photo = true))), target)
        reached.await()
        assertEquals(ExportState.Running(1, 2), exports.state.value)
        assertFalse("one at a time", exports.share(listOf(contact(1, raw(1, "Anna"))), "a.vcf"))

        exports.stop()

        assertEquals(ExportState.Failed(stopped = true, leftover = false), await<ExportState.Failed>())
        assertTrue(target.isDeleted)
    }

    @Test
    fun `shares a complete file or none`() = runBlocking {
        exports.share(listOf(contact(1, raw(1, "Anna"))), "Anna.vcf")

        val done = await<ExportState.Done>()
        assertEquals(File(folder, "Anna.vcf"), done.toShare)
        assertTrue("FN:Anna" in done.toShare!!.readText())
        exports.shared()
        assertEquals("offered only once", ExportState.Done(1, 0), exports.state.value)

        withThumbnails = { throw IOException("provider down") }
        exports.share(listOf(contact(2, raw(2, "Ben", photo = true))), "Ben.vcf")
        assertEquals(ExportState.Failed(stopped = false, leftover = false), await<ExportState.Failed>())
        assertEquals(listOf("Anna.vcf"), folder.list()!!.toList())
    }

    @Test
    fun `a contact that changes meanwhile is read again, but only its shown parts`() = runBlocking {
        val target = Target()
        withThumbnails = { if (it.id == 3L) it else throw ContactsChangedException() }
        find = {
            when (it.id) {
                1L -> ContactRead.Found(contact(9, raw(8, "Verborgen"), raw(1, "Anna neu")))
                else -> ContactRead.Gone
            }
        }

        exports.save(listOf(contact(1, raw(1, "Anna", photo = true)), contact(2, raw(2, "Gelöscht", photo = true)), contact(3, raw(3, "Carl"))), target)

        assertEquals(2, await<ExportState.Done>().contacts)
        assertEquals(listOf("Anna neu", "Carl"), names(target))
        assertFalse("Verborgen" in target.bytes.toString("UTF-8"))
    }
}
