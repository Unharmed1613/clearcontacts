package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.inverse
import eu.clearcontacts.app.core.photoHash
import eu.clearcontacts.app.core.photoWrite
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HistoryRestoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private var now = Instant.parse("2026-12-24T12:00:00Z")
    private val phone = FakePhone()
    private var isFull = false

    private object Full : OutputStream() {
        override fun write(b: Int) = throw IOException("No space left")
    }

    private val files = CardFiles({ it }, { raw -> raw.rows.firstOrNull { it.mimeType == MimeTypes.PHOTO }?.blob }, { _, _ -> }, { if (isFull) Full else it })
    private val store by lazy { CardStore(File(folder.root, "history"), files, { now }) }
    private val history by lazy { History(store, onProblem = { _, _ -> }) }
    private val pendingDelete = PendingDelete(TestScope()) { error("not used") }
    private val restore by lazy { HistoryRestore(store, phone, pendingDelete, history, onProblem = { _, _ -> }) }

    private fun raw(id: Long): RawContact = phone.raws.getValue(id)

    /** Changes the Raw contact [id] as the form does. */
    private suspend fun edit(id: Long, vararg changes: RowChange) =
        assertEquals(WriteResult.Done(id), history.keeping(Cause.EDIT, raw(id)) { phone.update(raw(id), changes.toList(), null) })

    private fun numberTo(id: Long, number: String) =
        RowChange.Update(raw(id).rows.first { it.mimeType == MimeTypes.PHONE }.let { it.copy(values = it.values + (1 to number)) })

    private suspend fun versions(vararg ids: Long) = restore.versions(ids.toList())
    private suspend fun putBack(version: Version) = restore.putBack(version) as VersionResult.Done

    @Test
    fun `shows what would change compared with now`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        edit(anna, numberTo(anna, "0421 2"))

        val change = versions(anna).single().change.changes.single() as RowChange.Update

        assertEquals("0421 1", change.row.values[1])
    }

    @Test
    fun `the newest is the first, also among several parts`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        val work = phone.add(phone.name("Anna"), phone.phone("0421 7"))
        edit(anna, numberTo(anna, "0421 2"))
        edit(work, numberTo(work, "0421 8"))
        edit(anna, numberTo(anna, "0421 3"))

        assertEquals(listOf(anna, work, anna), versions(anna, work).map { it.kept.key })
    }

    @Test
    fun `a state like the present one is not listed`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        edit(anna, numberTo(anna, "0421 2"))
        phone.setNumber(anna, "0421 1")

        assertEquals(emptyList<Version>(), versions(anna))
    }

    @Test
    fun `the favorite is neither shown nor changed`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        edit(anna, numberTo(anna, "0421 2"))
        phone.edit(anna) { it.copy(starred = true) }

        val version = versions(anna).single()
        assertNull(version.change.starred)
        putBack(version)
        assertTrue(raw(anna).starred)

        // Nothing but the star is different from the first one now.
        assertEquals(listOf("0421 2"), versions(anna).map { ((it.change.changes.single()) as RowChange.Update).row.values[1] })
    }

    @Test
    fun `brings back values and photo and leaves unknown rows`() = runTest {
        val group = DataRow(0, MimeTypes.GROUP, mapOf(1 to "3"))
        val foreign = DataRow(0, "vnd.example/app", mapOf(1 to "x"))
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"), phone.photo(3), group, foreign)
        val photo = raw(anna).rows.single { it.mimeType == MimeTypes.PHOTO }.blob!!
        edit(anna, numberTo(anna, "0421 2"), raw(anna).photoWrite(phone.photo(5).blob!!))
        val others = raw(anna).rows.filter { it.mimeType == MimeTypes.GROUP || it.mimeType == foreign.mimeType }

        val result = putBack(versions(anna).single())

        assertFalse(result.hasLostPhoto)
        assertEquals("0421 1", phone.number(anna))
        assertEquals(photo.toList(), raw(anna).rows.single { it.mimeType == MimeTypes.PHOTO }.blob!!.dropLast(1))
        assertEquals(others, raw(anna).rows.filter { it in others })
        assertEquals(listOf("0421 2", "0421 1"), listOf(result.before, result.after).map { raw -> raw!!.rows.single { it.mimeType == MimeTypes.PHONE }.values[1] })
    }

    @Test
    fun `a photo that was added is taken away again`() = runTest {
        val anna = phone.add(phone.name("Anna"))
        edit(anna, raw(anna).photoWrite(phone.photo(5).blob!!))

        putBack(versions(anna).single())

        assertEquals(listOf(MimeTypes.NAME), raw(anna).rows.map { it.mimeType })
    }

    @Test
    fun `the state before that is kept as well`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        edit(anna, numberTo(anna, "0421 2"))
        putBack(versions(anna).single())

        val version = versions(anna).single()

        assertEquals(Cause.RESTORE, version.kept.cause)
        putBack(version)
        assertEquals("0421 2", phone.number(anna))
    }

    @Test
    fun `a photo brought back does not count as another one`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.photo(3))
        edit(anna, raw(anna).photoWrite(phone.photo(5).blob!!))
        val old = versions(anna).single()
        putBack(old)

        assertTrue(old.change.photo!!.then != raw(anna).rows.single { it.mimeType == MimeTypes.PHOTO }.blob!!.photoHash())
        assertEquals(listOf(Cause.RESTORE), versions(anna).map { it.kept.cause })
    }

    @Test
    fun `nothing is written if the contact has changed since`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        edit(anna, numberTo(anna, "0421 2"))
        val version = versions(anna).single()
        phone.setNumber(anna, "0421 3")

        assertEquals(VersionResult.NotDone(WriteResult.Conflict), restore.putBack(version))

        assertEquals("0421 3", phone.number(anna))
        assertEquals(1, store.list().size)
    }

    @Test
    fun `a contact that is about to be deleted is left alone`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        edit(anna, numberTo(anna, "0421 2"))
        val version = versions(anna).single()
        pendingDelete.request(listOf(anna))

        assertEquals(VersionResult.NotDone(WriteResult.Conflict), restore.putBack(version))

        assertEquals("0421 2", phone.number(anna))
    }

    @Test
    fun `without its photo the rest still comes back`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"), phone.photo(3))
        edit(anna, numberTo(anna, "0421 2"), raw(anna).photoWrite(phone.photo(5).blob!!))
        val version = versions(anna).single()
        phone.updateResult = { _, changes ->
            if (changes.any { it is RowChange.Update && it.row.mimeType == MimeTypes.PHOTO }) WriteResult.Failed(IllegalArgumentException()) else null
        }

        assertTrue(putBack(version).hasLostPhoto)

        assertEquals("0421 1", phone.number(anna))
        assertEquals("only one for what was written", listOf(Cause.RESTORE, Cause.EDIT), store.list().map { it.cause })
    }

    @Test
    fun `a damaged file is left out`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        edit(anna, numberTo(anna, "0421 2"))
        edit(anna, numberTo(anna, "0421 3"))
        store.list().first().file.writeText("BEGIN:VCARD")

        assertEquals(1, versions(anna).size)
    }

    @Test
    fun `a file that is gone brings nothing back`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        edit(anna, numberTo(anna, "0421 2"))
        val version = versions(anna).single()
        store.remove(listOf(version.kept))

        assertTrue((restore.putBack(version) as VersionResult.NotDone).reason is WriteResult.Failed)
    }

    @Test
    fun `what has expired is not listed`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        edit(anna, numberTo(anna, "0421 2"))
        now += Duration.ofDays(31)

        assertEquals(emptyList<Version>(), versions(anna))
    }

    @Test
    fun `parts that are gone have no versions`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        edit(anna, numberTo(anna, "0421 2"))
        phone.raws -= anna

        assertEquals(emptyList<Version>(), versions(anna))
    }

    @Test
    fun `undoing brings back the whole photo`() = runTest {
        val anna = phone.add(phone.name("Anna"))
        edit(anna, raw(anna).photoWrite(phone.photo(5).blob!!))
        val photo = raw(anna).rows.single { it.mimeType == MimeTypes.PHOTO }.blob!!

        val done = putBack(versions(anna).single())
        phone.update(done.after!!, inverse(done.before!!, done.after), null)

        assertEquals(photo.toList(), raw(anna).rows.single { it.mimeType == MimeTypes.PHOTO }.blob!!.dropLast(1))
    }

    @Test
    fun `an older photo is never offered for undoing`() = runTest {
        val anna = phone.add(phone.name("Anna"))
        edit(anna, raw(anna).photoWrite(phone.photo(5).blob!!))
        val version = versions(anna).single()
        putBack(version)
        edit(anna, raw(anna).photoWrite(phone.photo(7).blob!!))
        isFull = true

        val done = putBack(versions(anna).first { it.kept == version.kept })

        assertFalse(done.isKept)
        assertNull(done.before)
        assertNull(done.after)
    }

    @Test
    fun `an id that is in another account by now is somebody else`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        edit(anna, numberTo(anna, "0421 2"))
        phone.edit(anna) { it.copy(account = phone.cloud) }

        assertEquals(emptyList<Version>(), versions(anna))
    }

    @Test
    fun `versions go along when a contact is moved to another account`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        edit(anna, numberTo(anna, "0421 2"))
        val moved = phone.add(phone.name("Anna"), phone.phone("0421 2"), account = phone.cloud)
        history.follow(anna, moved)

        assertEquals(1, versions(moved).size)
    }
}
