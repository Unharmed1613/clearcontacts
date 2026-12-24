package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HistoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val photo = byteArrayOf(-1, -40, -1, -32) + ByteArray(50) { it.toByte() }
    private val anna = RawContact(
        5, AccountRef(null, null), null, 1, false,
        listOf(DataRow(51, MimeTypes.NAME, mapOf(1 to "Anna")), DataRow(52, MimeTypes.PHOTO, emptyMap(), blob = photo)),
    )
    private var isFull = false
    private val store by lazy {
        val full = object : OutputStream() {
            override fun write(b: Int) = throw IOException("No space left")
        }
        CardStore(
            File(folder.root, "history"),
            CardFiles({ it }, { raw -> raw.rows.firstOrNull { it.mimeType == MimeTypes.PHOTO }?.blob }, { _, _ -> }, { if (isFull) full else it }),
        )
    }
    private val history by lazy { History(store, onProblem = { _, _ -> }) }

    @Test
    fun `the old photo is kept before the new one is written`() = runTest {
        val result = history.keeping(Cause.EDIT, anna) {
            val kept = store.list().single()
            assertEquals(listOf(Cause.EDIT, 5L), listOf(kept.cause, kept.key))
            assertArrayEquals(photo, store.files.photos(kept.file, setOf(0)).first().second)
            WriteResult.Done(5)
        }

        assertEquals(WriteResult.Done(5), result)
        assertEquals(1, store.list().size)
    }

    @Test
    fun `nothing is kept of a change that was not made`() = runTest {
        assertEquals(WriteResult.Conflict, history.keeping(Cause.EDIT, anna) { WriteResult.Conflict })

        assertEquals(emptyList<Kept>(), store.list())
    }

    @Test
    fun `what may have been written stays`() = runTest {
        history.keeping(Cause.EDIT, anna) { WriteResult.Failed(IOException()) }

        assertEquals(1, store.list().size)
    }

    @Test
    fun `the change is made even if the old state cannot be kept`() = runTest {
        isFull = true
        var told = 0

        val result = history.keeping(Cause.EDIT, anna, onNotKept = { told++ }) { WriteResult.Done(5) }

        assertEquals(listOf(WriteResult.Done(5), 1), listOf(result, told))
        assertEquals(emptyList<Kept>(), store.list())
    }

    @Test
    fun `a cancelled change leaves what was kept`() = runTest {
        try {
            history.keeping(Cause.EDIT, anna) { throw CancellationException() }
            fail("cancelled")
        } catch (_: CancellationException) {
        }

        assertEquals(1, store.list().size)
    }

    @Test
    fun `forgets only whom it is asked to`() = runTest {
        for (id in listOf(5L, 6L, 7L)) history.keeping(Cause.EDIT, anna.copy(id = id)) { WriteResult.Done(id) }

        history.follow(5, 9)
        history.forget(listOf(9, 7))

        assertEquals(listOf(6L), store.list().map { it.key })
        assertTrue(store.list().single().file.exists())
    }
}
