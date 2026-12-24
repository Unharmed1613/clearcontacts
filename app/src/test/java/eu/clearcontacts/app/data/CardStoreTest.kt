package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.photoHash
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CardStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val dir by lazy { File(folder.root, "trash") }
    private val device = AccountRef(null, null)
    private val cloud = AccountRef("someone@example.org", "com.example")
    private var time = Instant.parse("2026-12-24T10:00:00Z")
    private val anna = jpeg(1)
    private val ben = jpeg(2)

    private fun jpeg(seed: Int) = byteArrayOf(-1, -40, -1, -32) + ByteArray(50) { (it * seed).toByte() }

    private fun store(
        fullPhoto: suspend (RawContact) -> ByteArray? = { raw -> raw.rows.firstOrNull { it.mimeType == MimeTypes.PHOTO }?.blob },
        through: (OutputStream) -> OutputStream = { it },
    ) = CardStore(dir, CardFiles({ it }, fullPhoto, { _, _ -> }, through), { time })

    private fun raw(id: Long, name: String, photo: ByteArray? = null, account: AccountRef = device, starred: Boolean = false) = RawContact(
        id, account, null, 1, starred,
        listOf(DataRow(id * 10, MimeTypes.NAME, mapOf(1 to name))) + listOfNotNull(photo?.let { DataRow(id * 10 + 1, MimeTypes.PHOTO, emptyMap(), blob = it) }),
    )

    private fun contact(vararg raws: RawContact) = Contact(7, null, null, null, raws.toList())
    private fun fileNames() = dir.list().orEmpty().toList()
    private suspend fun CardStore.keep(rawId: Long, cause: Cause = Cause.EDIT) = add(cause, contact(raw(rawId, "Anna"))).getOrThrow()

    @Test
    fun `what is added can be read again with photo, account, favorite and link`() = runTest {
        val kept = store().add(Cause.DELETE, contact(raw(11, "Anna", anna, cloud, starred = true), raw(12, "Anna Arbeit"))).getOrThrow()

        // As after a restart.
        val store = store()
        assertEquals(listOf(kept), store.list())
        assertEquals(listOf(Cause.DELETE, 11L, time), listOf(kept.cause, kept.key, kept.at))
        val content = store.files.read(kept.file)
        assertEquals(0, content.broken)
        val metas = content.cards.map { it.card.meta!! }
        assertEquals(listOf(cloud, device), metas.map { it.account })
        assertEquals(listOf(true, false), metas.map { it.starred })
        assertEquals(listOf(11L, 12L), metas.map { it.rawId })
        assertTrue(metas[0].linkGroup != null && metas[0].linkGroup == metas[1].linkGroup)
        assertArrayEquals(anna, store.files.photos(kept.file, setOf(0, 1)).toList().single().second)
    }

    @Test
    fun `nothing is left if writing fails`() = runTest {
        val full = store(through = { object : OutputStream() { override fun write(b: Int) = throw IOException("No space left") } })

        assertTrue(full.add(Cause.DELETE, contact(raw(11, "Anna"))).exceptionOrNull() is IOException)
        assertEquals(emptyList<String>(), fileNames())
    }

    @Test
    fun `a file that was damaged while writing is not kept`() = runTest {
        val damaging = store(through = { out ->
            object : ByteArrayOutputStream() {
                override fun close() = out.use { it.write(toString("UTF-8").replace("Anna", "Anne").toByteArray()) }
            }
        })

        assertTrue(damaging.add(Cause.DELETE, contact(raw(11, "Anna"))).isFailure)
        assertEquals(emptyList<String>(), fileNames())
    }

    @Test
    fun `the newest comes first, also if the clock was set back`() = runTest {
        val store = store()
        val first = store.keep(1)
        time -= Duration.ofDays(3)
        val second = store.keep(2)

        assertEquals(listOf(second, first), store.list())
    }

    @Test
    fun `goes after 30 days, not before`() = runTest {
        val store = store()
        val kept = store.keep(1)
        time += Duration.ofDays(30) - Duration.ofMillis(1)
        assertEquals(emptyList<Kept>(), store.tidyUp())
        assertEquals(listOf(kept), store.list())

        time += Duration.ofMillis(1)
        assertEquals(listOf(kept), store.tidyUp())
        assertEquals(emptyList<String>(), fileNames())
    }

    @Test
    fun `what is dated in the future stays`() = runTest {
        val store = store()
        val kept = store.keep(1)
        time -= Duration.ofDays(400)

        assertEquals(emptyList<Kept>(), store.tidyUp())
        assertEquals(listOf(kept), store.list())
    }

    @Test
    fun `follow gives the entries of one raw contact to another`() = runTest {
        val store = store()
        listOf(1L, 11L, 1L).forEach { store.keep(it) }

        store.follow(1, 5)

        assertEquals(listOf(5L, 11L, 5L), store.list().map { it.key })
        assertEquals(1, store.files.read(store.list()[0].file).cards.size)
    }

    @Test
    fun `keepOnly leaves the other part with its photo and raw id`() = runTest {
        // The phone has no photos any more.
        val kept = store().add(Cause.DELETE, contact(raw(11, "Anna", anna, starred = true), raw(12, "Ben", ben, cloud, starred = true))).getOrThrow()
        val store = store(fullPhoto = { error("not to be asked") })

        val left = store.keepOnly(kept, setOf(1)).getOrThrow()

        assertEquals(listOf(left), store.list())
        assertEquals(kept.at, left.at)
        val card = store.files.read(left.file).cards.single()
        assertEquals(ben.photoHash(), card.photo)
        assertEquals(listOf(12L, cloud, true), card.card.meta!!.run { listOf(rawId, account, starred) })
        assertEquals("Ben", card.card.rows.single().values[1])
    }

    @Test
    fun `keepOnly still knows that a photo is not whole`() = runTest {
        val store = store(fullPhoto = { null })
        val kept = store.add(Cause.DELETE, contact(raw(11, "Anna"), raw(12, "Ben", ben))).getOrThrow()

        val left = store.keepOnly(kept, setOf(1)).getOrThrow()

        assertTrue(store.files.read(left.file).cards.single().card.meta!!.photoIncomplete)
    }

    @Test
    fun `files with other names are left alone`() = runTest {
        val store = store()
        dir.mkdirs()
        val others = listOf("notes.txt", "1-2-UNKNOWN-3.vcf", "x-2-EDIT-3.vcf", "1-2-EDIT.vcf")
        (others + "kept.tmp").forEach { File(dir, it).writeText("x") }

        assertEquals(emptyList<Kept>(), store.list())
        time += Duration.ofDays(1000)
        store.tidyUp()

        assertEquals("only what is unfinished goes", others.toSet(), fileNames().toSet())
    }
}
