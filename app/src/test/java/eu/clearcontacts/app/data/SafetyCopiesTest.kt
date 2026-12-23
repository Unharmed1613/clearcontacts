package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Card
import eu.clearcontacts.app.core.CardMeta
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.photoHash
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private val PHONE_ACCOUNT = AccountRef(null, null)
private val CLOUD = AccountRef("someone@example.org", "com.example")

class SafetyCopiesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val dir by lazy { File(folder.root, "safety") }
    private val problems = mutableListOf<String>()
    private var contacts = listOf(contact(1, raw(11, "Anna")), contact(2, raw(12, "Ben")))
    private var time = Instant.parse("2026-12-22T10:00:00Z")

    private fun jpeg(size: Int, seed: Int) = byteArrayOf(-1, -40, -1, -32) + ByteArray(size) { (it * seed).toByte() }
    private fun photo(blob: ByteArray?, file: String? = "7") = DataRow(90, MimeTypes.PHOTO, if (file == null) emptyMap() else mapOf(14 to file), blob = blob)
    private fun raw(id: Long, name: String, account: AccountRef = PHONE_ACCOUNT, vararg rows: DataRow) =
        RawContact(id, account, null, 1, false, listOf(DataRow(id * 10, MimeTypes.NAME, mapOf(1 to name, 2 to name))) + rows)
    private fun contact(id: Long, vararg raws: RawContact) = Contact(id, "key$id", null, null, null, raws.toList())

    private fun copies(
        load: suspend () -> List<Contact> = { contacts },
        withThumbnails: suspend (Contact) -> Contact = { it },
        fullPhoto: suspend (RawContact) -> ByteArray? = { null },
        through: (OutputStream) -> OutputStream = { it },
    ) = SafetyCopies(dir, load, withThumbnails, fullPhoto, { what, _ -> problems += what }, { time.also { time = it.plusSeconds(60) } }, through)

    private fun files() = dir.list().orEmpty().sorted()

    /** Hands the whole text on at the end, as [change] makes it. */
    private fun changed(change: (String) -> String): (OutputStream) -> OutputStream = { out ->
        object : ByteArrayOutputStream() {
            override fun close() = out.use { it.write(change(toString("UTF-8")).toByteArray()) }
        }
    }

    // --- Which copies stay ---

    @Test
    fun `keeps the last three`() = runTest {
        val copies = copies()
        val made = Reason.entries.map { copies.create(it).getOrThrow() }

        assertEquals(made.drop(1).reversed(), copies.list())
        assertEquals(3, files().size)
    }

    @Test
    fun `keeps the copy being restored even if it is the oldest`() = runTest {
        val copies = copies()
        val old = List(3) { copies.create(Reason.MOVE).getOrThrow() }

        val new = copies.create(Reason.RESTORE, keep = listOf(old[0])).getOrThrow()
        assertEquals(listOf(new, old[2], old[1], old[0]), copies.list())

        val next = copies.create(Reason.RESTORE, keep = listOf(old[0])).getOrThrow()
        assertEquals(listOf(next, new, old[2], old[0]), copies.list())

        val last = copies.create(Reason.IMPORT).getOrThrow()
        assertEquals("not kept for good", listOf(last, next, new), copies.list())
    }

    @Test
    fun `a copy that turns out not to be needed has pushed out none`() = runTest {
        val copies = copies()
        val old = List(3) { copies.create(Reason.MERGE).getOrThrow() }.reversed()

        val new = copies.add(Reason.IMPORT).getOrThrow()
        assertEquals("until it is known", listOf(new) + old, copies.list())
        copies.tidyUp(unneeded = new)
        assertEquals(old, copies.list())

        val needed = copies.add(Reason.IMPORT).getOrThrow()
        copies.tidyUp(unneeded = null)
        assertEquals(listOf(needed) + old.take(2), copies.list())
    }

    @Test
    fun `a clock that was set back does not cost the new copy`() = runTest {
        val copies = copies()
        repeat(3) { copies.create(Reason.MERGE).getOrThrow() }
        time = Instant.parse("2020-01-01T00:00:00Z")

        val new = copies.create(Reason.IMPORT).getOrThrow()

        assertEquals(new, copies.list().first())
        assertEquals(3, copies.list().size)
    }

    @Test
    fun `list is the same after a restart`() = runTest {
        contacts = listOf(contact(1, raw(11, "Anna"), raw(12, "Anna")), contact(2, raw(13, "Ben")))
        val made = copies().run { listOf(create(Reason.IMPORT).getOrThrow(), create(Reason.MERGE).getOrThrow()) }

        assertEquals(made.reversed(), copies().list())
        assertEquals("a Link is one Contact", 2, made[0].contacts)
        assertEquals(Instant.parse("2026-12-22T10:00:00Z"), made[0].createdAt)
    }

    @Test
    fun `other files in the folder are ignored and stay`() = runTest {
        dir.mkdirs()
        val others = listOf("notes.txt", "1-2-UNKNOWN-3.vcf", "x-2-IMPORT-3.vcf", "99999999999999999999-2-IMPORT-3.vcf", "contacts.vcf")
        others.forEach { File(dir, it).writeText("x") }
        File(dir, "1-2-IMPORT-3.vcf.d").mkdirs()
        val copies = copies()
        assertEquals(emptyList<SafetyCopy>(), copies.list())

        repeat(4) { copies.create(Reason.IMPORT).getOrThrow() }

        assertEquals(3, copies.list().size)
        assertTrue(files().containsAll(others))
    }

    @Test
    fun `copies of the first version are found and can be read`() = runTest {
        dir.mkdirs()
        val names = listOf("4-1766397600000-RESTORE-2.vcf", "3-1766397600000-MOVE-2.vcf", "2-1766397600000-MERGE-2.vcf", "1-1766397600000-IMPORT-2.vcf")
        val bytes = checkNotNull(javaClass.getResourceAsStream("/vcf/safety-copy-1.vcf")).use { it.readBytes() }
        names.forEach { File(dir, it).writeBytes(bytes) }
        val copies = copies()

        assertEquals(names, copies.list().map { it.file.name })
        assertEquals(listOf(Reason.RESTORE, Reason.MOVE, Reason.MERGE, Reason.IMPORT), copies.list().map { it.reason })
        val content = copies.read(copies.list().first())
        assertEquals(0, content.broken)
        assertEquals(listOf(7L, 8L), content.cards.map { it.card.meta?.rawId })
    }

    @Test
    fun `list is empty before the first copy`() = assertEquals(emptyList<SafetyCopy>(), copies().list())

    // --- What fails leaves everything as it was ---

    @Test
    fun `failed write leaves no file and no copy lost`() = runTest {
        repeat(3) { copies().create(Reason.IMPORT).getOrThrow() }
        val before = files()
        val full = copies(through = { out ->
            object : FilterOutputStream(out) {
                private var room = 100
                override fun write(byte: Int) {
                    if (room-- == 0) throw IOException("No space left on device")
                    out.write(byte)
                }
            }
        })

        assertTrue(full.create(Reason.MERGE).isFailure)

        assertEquals(before, files())
        assertEquals(1, problems.size)
    }

    @Test
    fun `a photo that breaks off the writing leaves no file`() = runTest {
        contacts = listOf(contact(1, raw(11, "Anna")), contact(2, raw(12, "Ben", rows = arrayOf(photo(null)))))

        assertTrue(copies(withThumbnails = { if (it.id == 2L) throw IllegalStateException("provider down") else it }).create(Reason.MOVE).isFailure)

        assertEquals(emptyList<String>(), files())
    }

    @Test
    fun `failing to read the contacts makes no copy`() = runTest {
        copies().create(Reason.IMPORT).getOrThrow()
        val before = files()
        val problem = SecurityException("no permission")

        assertEquals(problem, copies(load = { throw problem }).create(Reason.MERGE).exceptionOrNull())

        assertEquals(before, files())
    }

    @Test
    fun `cancelling leaves the older copies as they were`() = runTest {
        repeat(3) { copies().create(Reason.IMPORT).getOrThrow() }
        val before = files()
        val begun = CompletableDeferred<Unit>()
        val copies = copies(withThumbnails = {
            if (it.id == 2L) {
                begun.complete(Unit)
                awaitCancellation()
            }
            it
        })

        val job = launch { copies.create(Reason.MERGE) }
        begun.await()
        assertEquals("written under another name first", 4, files().size)
        job.cancelAndJoin()

        assertEquals(before, files())
        assertEquals("not a problem", emptyList<String>(), problems)
    }

    @Test
    fun `what an earlier run left behind is removed`() = runTest {
        dir.mkdirs()
        File(dir, "unfinished.tmp").writeText("BEGIN:VCARD")
        val copies = copies()
        assertEquals(emptyList<SafetyCopy>(), copies.list())

        copies.removeUnfinished()

        assertEquals(emptyList<String>(), files())
    }

    @Test
    fun `two calls at once do not disturb each other`() = runTest {
        val running = AtomicInteger()
        val most = AtomicInteger()
        val copies = copies(load = {
            most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            delay(50)
            contacts.also { running.decrementAndGet() }
        })

        val made = listOf(Reason.IMPORT, Reason.MERGE).map { async(Dispatchers.Default) { copies.create(it).getOrThrow() } }.awaitAll()

        assertEquals(1, most.get())
        assertEquals(made.toSet(), copies.list().toSet())
        made.forEach { assertEquals(listOf(11L, 12L), copies.read(it).cards.map { read -> read.card.meta?.rawId }) }
    }

    // --- Checking ---

    private suspend fun assertRejected(what: String, change: (String) -> String) {
        val result = copies(through = changed(change)).create(Reason.MERGE)
        assertTrue(what, result.exceptionOrNull() is IOException)
        assertEquals(what, emptyList<String>(), files())
    }

    private val lastCard = Regex("BEGIN:VCARD(?:(?!BEGIN:VCARD)[\\s\\S])*$")

    @Test
    fun `copy with a wrong contact count is rejected`() = runTest {
        assertRejected("one is missing") { it.replace(lastCard, "") }
        assertRejected("all are missing") { "" }
        assertRejected("one is there twice") { it + lastCard.find(it)!!.value }
    }

    @Test
    fun `a damaged copy is rejected`() = runTest {
        contacts = listOf(contact(1, raw(11, "Anna", rows = arrayOf(photo(jpeg(500, 3), file = null)))), contact(2, raw(12, "Ben", CLOUD)))
        assertTrue("nothing wrong without damage", copies(fullPhoto = { jpeg(500, 3) }, through = changed { it }).create(Reason.MERGE).isSuccess)
        dir.deleteRecursively()

        assertRejected("cut off") { it.dropLast(15) }
        assertRejected("another id") { it.replace("RAWID:12", "RAWID:13") }
        assertRejected("another Account") { it.replace("someone@example.org", "other@example.org") }
        assertRejected("no Account") { text -> text.lines().filterNot { "ACCOUNT" in it }.joinToString("\r\n") }
        assertRejected("another order") { lastCard.find(it)!!.value + it.replace(lastCard, "") }
        assertRejected("no photo") { it.replace(Regex("PHOTO[^:]*:.*\r\n(?: .*\r\n)*"), "") }
        assertRejected("another photo") { it.replace(Regex("(PHOTO[^:]*:.*\r\n )...."), "$1AAAA") }
    }

    // --- What is in it ---

    @Test
    fun `no contacts make a valid copy`() = runTest {
        contacts = emptyList()

        val copy = copies().create(Reason.IMPORT).getOrThrow()

        assertEquals(0, copy.contacts)
        assertEquals(listOf(copy), copies().list())
        assertEquals(SafetyContent(emptyList(), 0), copies().read(copy))
    }

    @Test
    fun `a link survives and all accounts are in it`() = runTest {
        contacts = listOf(contact(5, raw(11, "Anna"), raw(12, "Anna", CLOUD)), contact(6, raw(13, "Ben", CLOUD)))
        val copies = copies()

        val metas = copies.read(copies.create(Reason.MERGE).getOrThrow()).cards.map { it.card.meta!! }

        assertEquals(listOf(PHONE_ACCOUNT, CLOUD, CLOUD), metas.map { it.account })
        assertEquals(metas[0].linkGroup, metas[1].linkGroup)
        assertTrue(metas[0].linkGroup != null)
        assertNull("alone", metas[2].linkGroup)
    }

    @Test
    fun `photos are whole, told apart by their hash and only handed out when asked for`() = runTest {
        val thumbnail = jpeg(10, 1)
        val whole = mapOf(11L to jpeg(20_000, 3), 13L to jpeg(20_000, 5))
        contacts = listOf(contact(1, raw(11, "Anna", rows = arrayOf(photo(null)))), contact(2, raw(12, "Ben")), contact(3, raw(13, "Cem", rows = arrayOf(photo(null)))))
        val copies = copies(
            withThumbnails = { contact -> contact.copy(raws = contact.raws.map { raw -> raw.copy(rows = raw.rows.map { if (it.mimeType == MimeTypes.PHOTO) it.copy(blob = thumbnail) else it }) }) },
            fullPhoto = { whole[it.id] },
        )
        val copy = copies.create(Reason.MOVE).getOrThrow()

        val cards = copies.read(copy).cards
        assertEquals(listOf(whole.getValue(11).photoHash(), null, whole.getValue(13).photoHash()), cards.map { it.photo })
        assertTrue("all are whole", cards.none { it.card.meta!!.photoIncomplete })
        assertTrue(cards.all { read -> read.card.rows.none { it.mimeType == MimeTypes.PHOTO } })

        val (index, bytes) = copies.photos(copy, setOf(1, 2)).toList().single()
        assertEquals(2, index)
        assertArrayEquals(whole.getValue(13), bytes)
        assertEquals("may stop early", 0, copies.photos(copy, setOf(0, 2)).first().first)
        assertEquals(emptyList<String>(), problems)
    }

    /** With real threads, because a reader that blocks its own would not end with the test. */
    @Test(timeout = 20_000)
    fun `nobody has to take the photo that is waiting`() = runBlocking {
        val thumbnail = jpeg(10, 1)
        contacts = (1L..5L).map { contact(it, raw(10 + it, "Name $it", rows = arrayOf(photo(thumbnail)))) }
        val copies = copies(fullPhoto = { thumbnail })
        val copy = copies.create(Reason.MOVE).getOrThrow()

        withContext(Dispatchers.Default) {
            val reading = launch { copies.photos(copy, (0..4).toSet()).collect { awaitCancellation() } }
            delay(300)
            reading.cancelAndJoin()
        }
    }

    @Test
    fun `a contact is written before the photo of the next one is loaded`() = runTest {
        contacts = (1L..3L).map { contact(it, raw(it, "Anna", rows = arrayOf(photo(null)))) }
        val written = AtomicInteger()
        val atLoading = mutableListOf<Int>()
        copies(
            fullPhoto = {
                atLoading += written.get()
                jpeg(20_000, 3)
            },
            through = { out ->
                object : FilterOutputStream(out) {
                    override fun write(bytes: ByteArray, from: Int, count: Int) {
                        written.addAndGet(count)
                        out.write(bytes, from, count)
                    }
                }
            },
        ).create(Reason.MOVE).getOrThrow()

        assertEquals(0, atLoading[0])
        assertTrue(atLoading[1] > 20_000 && atLoading[2] > 40_000)
    }

    @Test
    fun `an unreadable photo is replaced by its thumbnail and does not block the copy`() = runTest {
        val thumbnail = jpeg(10, 1)
        contacts = listOf(contact(1, raw(11, "Anna", rows = arrayOf(photo(thumbnail)))), contact(2, raw(12, "Ben", rows = arrayOf(photo(null)))))
        val copies = copies(fullPhoto = { if (it.id == 11L) null else "no picture".toByteArray() })

        val cards = copies.read(copies.create(Reason.MERGE).getOrThrow()).cards

        assertEquals(listOf(thumbnail.photoHash(), null), cards.map { it.photo })
        assertEquals("neither is whole", listOf(true, true), cards.map { it.card.meta!!.photoIncomplete })
        assertEquals("both are logged", 2, problems.size)
    }

    @Test
    fun `an exported copy has the contacts but nothing of ours`() = runTest {
        contacts = listOf(contact(5, raw(11, "Anna", CLOUD, photo(null)), raw(12, "Änne")), contact(6, raw(13, "Ben", CLOUD)))
        val copies = copies(fullPhoto = { jpeg(500, 3) })
        val copy = copies.create(Reason.MERGE).getOrThrow()
        val out = ByteArrayOutputStream()

        copies.export(copy, out)

        val text = out.toString("UTF-8")
        assertTrue("CLEARCONTACTS" in copy.file.readText())
        assertFalse(text.contains("CLEARCONTACTS", ignoreCase = true))
        assertFalse("someone@example.org" in text)
        assertFalse("com.example" in text)
        assertEquals(listOf("Anna", "Änne", "Ben"), Regex("FN:(.*)\r\n").findAll(text).map { it.groupValues[1] }.toList())
        assertEquals(1, Regex("PHOTO").findAll(text).count())
    }

    @Test
    fun `a copy that was damaged later is not exported as if it were whole`() = runTest {
        val copies = copies()
        val copy = copies.create(Reason.MERGE).getOrThrow()
        copy.file.writeText(copy.file.readText().dropLast(15))

        assertTrue(runCatching { copies.export(copy, ByteArrayOutputStream()) }.exceptionOrNull() is IOException)
        assertEquals(1, copies.read(copy).broken)
    }

    // --- Fix round 1 ---

    @Test
    fun `a photo row that is not the first one can be the one shown`() = runTest {
        val other = photo(jpeg(500, 3), file = null).copy(id = 91)
        val shown = photo(jpeg(500, 5), file = null).copy(id = 92, isPrimary = true)
        contacts = listOf(contact(1, raw(11, "Anna", rows = arrayOf(other, shown))))
        val copies = copies(fullPhoto = { shown.blob })

        val copy = copies.create(Reason.MERGE).getOrThrow()

        assertEquals(listOf(shown.blob!!.photoHash()), copies.read(copy).cards.map { it.photo })
        assertArrayEquals(shown.blob, copies.photos(copy, setOf(0)).first().second)
    }

    @Test
    fun `damage to any value is found`() = runTest {
        contacts = listOf(contact(1, raw(11, "Anna", rows = arrayOf(DataRow(1, MimeTypes.PHONE, mapOf(1 to "0421 123"))))), contact(2, raw(12, "Ben"), raw(13, "Ben")))

        assertRejected("another number") { it.replace("0421 123", "0421 124") }
        assertRejected("a line is missing") { it.replace("TEL:0421 123\r\n", "") }
        assertRejected("another name") { it.replace("Anna", "Anne") }
        assertRejected("Favorite") { it.replaceFirst("STARRED:0", "STARRED:1") }
        assertRejected("no Link") { it.replace(Regex("X-CLEARCONTACTS-LINK:.*\r\n"), "") }
        assertRejected("something behind the last card") { "$it\r\n" }
    }

    @Test
    fun `a card is only the written one if all we know about it is the same`() {
        val raw = raw(11, "Anna", CLOUD, photo(jpeg(50, 3))).copy(starred = true)
        val meta = CardMeta(CLOUD, starred = true, linkGroup = "5", rawId = 11)
        val card = Card(raw.rows, meta)
        val written = WrittenCard(raw, "5")

        assertTrue(written.isIn(card))
        assertFalse(written.isIn(card.copy(meta = null)))
        assertFalse(written.isIn(card.copy(meta = meta.copy(account = PHONE_ACCOUNT))))
        assertFalse(written.isIn(card.copy(meta = meta.copy(rawId = 12))))
        assertFalse(written.isIn(card.copy(meta = meta.copy(starred = false))))
        assertFalse(written.isIn(card.copy(meta = meta.copy(linkGroup = null))))
        assertFalse(written.isIn(card.copy(rows = raw.rows.dropLast(1))))
        assertFalse(written.isIn(card.copy(rows = raw.rows.dropLast(1) + photo(jpeg(50, 4)))))
    }

    @Test
    fun `a photo that is too large for the reader is replaced by its thumbnail`() = runTest {
        val thumbnail = jpeg(10, 1)
        contacts = listOf(contact(1, raw(11, "Anna", rows = arrayOf(photo(thumbnail)))), contact(2, raw(12, "Ben", rows = arrayOf(photo(thumbnail)))))
        val large = jpeg(5_700_000, 5)
        val copies = copies(fullPhoto = { if (it.id == 11L) jpeg(9_500_000, 3) else large })

        val cards = copies.read(copies.create(Reason.MERGE).getOrThrow()).cards

        assertEquals(listOf(thumbnail.photoHash(), large.photoHash()), cards.map { it.photo })
        assertEquals(1, problems.size)
    }

    @Test
    fun `contacts that change while they are copied are read once more`() = runTest {
        var loads = 0
        var changes = 1
        val copies = copies(
            load = { if (loads++ == 0) contacts else contacts.dropLast(1) },
            withThumbnails = { if (changes-- > 0) throw ContactsChangedException() else it },
        )

        val copy = copies.create(Reason.MERGE).getOrThrow()
        assertEquals("from the second read", 1, copy.contacts)
        assertEquals(listOf(11L), copies.read(copy).cards.map { it.card.meta?.rawId })
        assertEquals(2, loads)

        loads = 0
        changes = 2
        assertTrue(copies.create(Reason.MERGE).exceptionOrNull() is ContactsChangedException)
        assertEquals("only once more", 2, loads)
        assertEquals(listOf(copy), copies.list())
    }

    @Test
    fun `empty copies push out none with contacts and only the newest of all stays`() = runTest {
        val copies = copies()
        val good = List(4) { copies.create(Reason.MERGE).getOrThrow() }.takeLast(3)
        val filled = contacts
        contacts = emptyList()

        val empty = List(5) { copies.create(Reason.IMPORT).getOrThrow() }

        assertEquals(listOf(empty.last()) + good.reversed(), copies.list())

        contacts = filled
        val next = copies.create(Reason.MOVE).getOrThrow()
        assertEquals("three with contacts", listOf(next) + good.drop(1).reversed(), copies.list())
    }

    @Test
    fun `an empty copy that is still needed stays`() = runTest {
        val copies = copies()
        contacts = emptyList()
        val used = copies.create(Reason.IMPORT).getOrThrow()

        val newest = copies.create(Reason.RESTORE, keep = listOf(used)).getOrThrow()

        assertEquals(listOf(newest, used), copies.list())
    }
}
