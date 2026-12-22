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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    private class Target(private val canDelete: Boolean = true, private val room: Int = Int.MAX_VALUE, private val isNew: Boolean? = true) : ExportTarget {
        val bytes = ByteArrayOutputStream()

        @Volatile
        var isDeleted = false
        var isOpened = false
        override fun isNew() = isNew
        override fun open(): OutputStream = object : OutputStream() {
            init {
                isOpened = true
            }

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

    private val all = ExportRequest(ExportScope.All)
    private fun save(contacts: List<Contact>, target: ExportTarget) = exports.save(all, target) { contacts }

    private suspend inline fun <reified T : ExportState> await(): T = withTimeout(10_000) { exports.state.first { it is T } as T }

    @Test
    fun `saves one card for each contact with its whole photo`() = runBlocking {
        val target = Target()

        assertTrue(save(listOf(contact(1, raw(1, "Anna", photo = true), raw(2, "Anna")), contact(2, raw(3, "Ben"))), target))

        assertEquals(ExportState.Done(all, contacts = 2), await<ExportState.Done>())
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

        save(listOf(contact(1, raw(1, "Anna", photo = true))), target)

        assertEquals(1, await<ExportState.Done>().photosLost)
        assertArrayEquals(thumbnail, target.cards()[0].rows.single { it.mimeType == MimeTypes.PHOTO }.blob)
    }

    @Test
    fun `a file that cannot be finished is deleted or named`() = runBlocking {
        listOf(true, false).forEach { canDelete ->
            val target = Target(canDelete, room = 100)

            save(List(50) { contact(it + 1L, raw(it + 1L, "Anna")) }, target)

            assertEquals(ExportState.Failed(all, ExportProblem.NOT_WRITTEN, if (canDelete) Leftover.NOTHING else Leftover.INCOMPLETE), await<ExportState.Failed>())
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
        save(listOf(contact(1, raw(1, "Anna")), contact(2, raw(2, "Ben", photo = true))), target)
        reached.await()
        assertEquals(ExportState.Running(all, 1, 2), exports.state.value)
        assertFalse("one at a time", exports.share(all, "a.vcf", listOf(contact(1, raw(1, "Anna")))))

        exports.stop()

        assertEquals(ExportState.Failed(all, ExportProblem.STOPPED), await<ExportState.Failed>())
        assertTrue(target.isDeleted)
    }

    @Test
    fun `shares a complete file or none`() = runBlocking {
        exports.share(all, "Anna.vcf", listOf(contact(1, raw(1, "Anna"))))

        val done = await<ExportState.Done>()
        assertEquals(File(folder, "Anna.vcf"), done.toShare)
        assertTrue("FN:Anna" in done.toShare!!.readText())
        exports.shared()
        assertEquals("offered only once", ExportState.Done(all, 1), exports.state.value)

        withThumbnails = { throw IOException("provider down") }
        exports.share(all, "Ben.vcf", listOf(contact(2, raw(2, "Ben", photo = true))))
        assertEquals(ExportState.Failed(all, ExportProblem.NOT_WRITTEN), await<ExportState.Failed>())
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

        save(listOf(contact(1, raw(1, "Anna", photo = true)), contact(2, raw(2, "Gelöscht", photo = true)), contact(3, raw(3, "Carl"))), target)

        assertEquals(ExportState.Done(all, 2, leftOut = listOf("Gelöscht")), await<ExportState.Done>())
        assertEquals(listOf("Anna neu", "Carl"), names(target))
        assertFalse("Verborgen" in target.bytes.toString("UTF-8"))
    }

    // --- Whose export it is ---

    @Test
    fun `only the screen that asked for a file gets it without another tap`() = runBlocking {
        exports.share(all, "alle.vcf", listOf(contact(1, raw(1, "Anna"))))
        val done = await<ExportState.Done>()

        assertEquals(ExportScope.All, done.request.scope)
        assertEquals(done.toShare, done.fileToOffer(all))
        assertNull("another screen", done.fileToOffer(ExportRequest(ExportScope.One("Anna"))))
        assertNull("the same screen opened anew", done.fileToOffer(ExportRequest(ExportScope.All)))
        assertNull(done.fileToOffer(null))
    }

    // --- Contacts that leave nothing in the file ---

    private fun empty(id: Long) = RawContact(id, AccountRef(null, null), null, 1, false, listOf(DataRow(id, "vnd.example/other", mapOf(1 to "x"))))

    @Test
    fun `a contact without anything a card can hold is not counted as written but named`() = runBlocking {
        val target = Target()
        val nameless = Contact(2, "key2", "Nur Fremdes", null, null, listOf(empty(2)))

        save(listOf(contact(1, raw(1, "Anna")), nameless), target)

        assertEquals(ExportState.Done(all, 1, leftOut = listOf("Nur Fremdes")), await<ExportState.Done>())
        assertEquals(listOf("Anna"), names(target))
    }

    @Test
    fun `if nothing can be written there is no file`() = runBlocking {
        val target = Target()
        val nameless = Contact(2, "key2", null, null, null, listOf(empty(2)))
        val expected = ExportState.Failed(all, ExportProblem.NOTHING_WRITTEN, leftOut = listOf(""))

        save(listOf(nameless), target)
        assertEquals(expected, await<ExportState.Failed>())
        assertTrue(target.isDeleted)
        exports.close()

        exports.share(all, "leer.vcf", listOf(nameless))
        assertEquals(expected, await<ExportState.Failed>())
        assertEquals(emptyList<String>(), folder.list()!!.toList())
    }

    // --- Files that were there before ---

    @Test
    fun `an existing file is left alone until there is something to write`() = runBlocking {
        val nothing = Contact(2, "key2", null, null, null, listOf(empty(2)))
        val only: suspend () -> List<Contact> = { listOf(nothing) }
        val gone: suspend () -> List<Contact> = { throw ExportProblemException(ExportProblem.CONTACT_GONE) }
        listOf(only to ExportProblem.NOTHING_WRITTEN, gone to ExportProblem.CONTACT_GONE).forEach { (contacts, problem) ->
            listOf(false to Leftover.NOTHING, null to Leftover.PERHAPS_EMPTY).forEach { (isNew, leftover) ->
                val target = Target(isNew = isNew)
                exports.save(all, target, contacts)
                val failed = await<ExportState.Failed>()
                assertEquals(problem to leftover, failed.problem to failed.leftover)
                assertFalse("deleted", target.isDeleted)
                assertFalse("emptied", target.isOpened)
                exports.close()
            }
        }
    }

    @Test
    fun `stopping before anything is written does not touch an existing file`() = runBlocking {
        val target = Target(isNew = false)
        val reached = CompletableDeferred<Unit>()
        fullPhoto = {
            reached.complete(Unit)
            awaitCancellation()
        }
        save(listOf(contact(2, raw(2, "Ben", photo = true)), contact(1, raw(1, "Anna"))), target)
        reached.await()

        exports.stop()

        assertEquals(ExportState.Failed(all, ExportProblem.STOPPED), await<ExportState.Failed>())
        assertFalse(target.isDeleted || target.isOpened)
    }

    @Test
    fun `an existing file that was overwritten in part is named and not deleted`() = runBlocking {
        val target = Target(room = 10_000, isNew = false)

        save(List(500) { contact(it + 1L, raw(it + 1L, "Anna")) }, target)

        assertEquals(ExportState.Failed(all, ExportProblem.NOT_WRITTEN, Leftover.OVERWRITTEN), await<ExportState.Failed>())
        assertFalse(target.isDeleted)
    }

    @Test
    fun `while another export runs only a new document is deleted again`() = runBlocking {
        val reached = CompletableDeferred<Unit>()
        fullPhoto = {
            reached.complete(Unit)
            awaitCancellation()
        }
        save(listOf(contact(2, raw(2, "Ben", photo = true))), Target())
        reached.await()
        val new = Target()
        val existing = Target(isNew = false)

        assertFalse(save(listOf(contact(1, raw(1, "Anna"))), existing))
        assertFalse(save(listOf(contact(1, raw(1, "Anna"))), new))

        withTimeout(10_000) { while (!new.isDeleted) delay(5) }
        assertFalse(existing.isDeleted || existing.isOpened)
    }

    @Test
    fun `only a document that is surely new or surely in use is called so`() {
        val asked = 1_000_000L

        assertEquals(true, isNewDocument(size = 0, changed = asked - 1_000, asked))
        assertEquals(false, isNewDocument(size = 1, changed = asked + 1_000, asked))
        assertNull("empty, but older", isNewDocument(size = 0, changed = asked - 60_000, asked))
        assertNull(isNewDocument(size = null, changed = asked, asked))
        assertNull(isNewDocument(size = 0, changed = null, asked))
    }
}
