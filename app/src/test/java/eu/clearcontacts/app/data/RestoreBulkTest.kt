package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.Difference
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.shownPhoto
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** More than the photos that can lie between the reader and the restore. */
private const val COUNT = 150

class RestoreBulkTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val phone = FakePhone()
    private var makeCopy: () -> Result<SafetyCopy> = { Result.success(phone.copy) }
    /** Which copy was not needed after each restore; null for none. */
    private val tidied = mutableListOf<SafetyCopy?>()
    private val bulk = BulkActions(
        makeCopy = { reason, _ ->
            phone.log += "copy for $reason"
            makeCopy()
        },
        create = phone::create,
        takesNew = { true },
        phone = phone,
        merging = NoMerging, moving = phone,
        onProblem = { _, _ -> },
        tidyUp = { unneeded, keep ->
            phone.log += "keeping ${keep.single().file.name}"
            tidied += unneeded
        },
        keepVersion = { raw, write ->
            versions += raw
            write()
        },
    )

    /** What was kept before it was changed. */
    private val versions = mutableListOf<RawContact>()

    private suspend fun preview() = phone.compare(phone.copy, withPhotos = true)

    private suspend fun restore(
        chosen: List<Difference>, target: AccountRef? = null, stop: MutableStateFlow<Boolean> = MutableStateFlow(false), onProgress: (Int) -> Unit = {},
    ) = bulk.restore(chosen, phone.copy, target, stop, onProgress = onProgress)

    private fun photoOf(id: Long): DataRow? = phone.raws.getValue(id).rows.firstOrNull { it.mimeType == MimeTypes.PHOTO }

    @Test
    fun `after deleting, editing and separating everything is as before`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"), phone.photo(3), starred = true)
        val work = phone.add(phone.name("Anna Arbeit"), phone.phone("0421 2"), account = phone.cloud)
        val ben = phone.add(phone.name("Ben"), phone.phone("0421 3"))
        val carl = phone.add(phone.name("Carl"), phone.phone("0421 4"), phone.photo(5))
        phone.join(anna, work)
        phone.takeCopy()
        phone.raws -= anna
        phone.setNumber(ben, "0421 999")
        phone.edit(ben) { it.copy(starred = true, rows = it.rows + phone.photo(9).copy(id = 900)) }
        phone.edit(carl) { it.copy(rows = it.rows.filter { row -> row.mimeType != MimeTypes.PHOTO }) }
        val new = phone.add(phone.name("Neu"), phone.phone("0421 5"))

        val result = restore(preview().offered).getOrThrow()

        assertEquals(BulkResult(3, emptyList()), result)
        assertEquals(emptyList<Difference>(), preview().diff.differences)
        val again = phone.raws.values.single { it.rows.first().values[1] == "Anna" }
        assertTrue("a Favorite again", again.starred)
        assertEquals("linked again", phone.contactOf[work], phone.contactOf[again.id])
        assertEquals(phone.photo(3).blob!!.toList(), photoOf(again.id)!!.blob!!.dropLast(1))
        assertEquals(null, photoOf(ben))
        assertEquals("0421 5", phone.number(new))
    }

    @Test
    fun `only the chosen contacts are written`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        val ben = phone.add(phone.name("Ben"), phone.phone("0421 2"))
        phone.takeCopy()
        listOf(anna, ben).forEach { id -> phone.edit(id) { it.copy(rows = it.rows + phone.phone("0421 $id$id").copy(id = 900 + id)) } }

        restore(preview().offered.take(1)).getOrThrow()

        assertEquals(listOf(2, 3), listOf(anna, ben).map { phone.raws.getValue(it).rows.size })
    }

    @Test
    fun `makes a new copy first, which spares the one in use`() = runTest {
        phone.setNumber(phone.add(phone.name("Anna"), phone.phone("0421 1")).also { phone.takeCopy() }, "0421 9")

        restore(preview().offered) { phone.log += "progress $it" }

        assertEquals(listOf("copy for RESTORE", "progress 0", "update", "progress 1", "keeping copy"), phone.log)
    }

    @Test
    fun `a changed contact is kept before it is brought back`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1")).also { phone.takeCopy() }
        phone.setNumber(anna, "0421 9")
        val before = phone.raws.getValue(anna)

        restore(preview().offered).getOrThrow()

        assertEquals(listOf(before), versions)
        assertEquals("0421 1", phone.number(anna))
    }

    @Test
    fun `a missing contact is not kept`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1")).also { phone.takeCopy() }
        phone.raws -= anna

        assertEquals(1, restore(preview().offered).getOrThrow().done)

        assertEquals(emptyList<RawContact>(), versions)
    }

    @Test
    fun `writes nothing without a safety copy or a comparison`() = runTest {
        phone.setNumber(phone.add(phone.name("Anna"), phone.phone("0421 1")).also { phone.takeCopy() }, "0421 9")
        val chosen = preview().offered
        val full = IOException("full")
        makeCopy = { Result.failure(full) }
        assertEquals(full, restore(chosen).exceptionOrNull())

        makeCopy = { Result.success(phone.copy) }
        phone.compareProblem = IOException("gone")
        assertTrue(restore(chosen).exceptionOrNull() is ComparisonFailedException)

        assertFalse("update" in phone.log)
        assertEquals("the new copy is not needed", listOf(phone.copy), tidied)
    }

    @Test
    fun `the new copy goes if nothing was restored, and stays otherwise`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        phone.takeCopy()
        phone.setNumber(anna, "0421 9")
        val old = preview().offered
        phone.setNumber(anna, "0421 7")

        assertEquals(WriteResult.Conflict, restore(old).getOrThrow().failed.single().reason)
        restore(preview().offered).getOrThrow()

        assertEquals(listOf(phone.copy, null), tidied)
    }

    @Test
    fun `without the copy in use no new one is made`() = runTest {
        phone.setNumber(phone.add(phone.name("Anna"), phone.phone("0421 1")).also { phone.takeCopy() }, "0421 9")
        val chosen = preview().offered
        phone.copy.file.delete()

        assertTrue(restore(chosen).exceptionOrNull() is SafetyCopyGoneException)

        assertEquals(emptyList<String>(), phone.log)
        assertEquals(emptyList<SafetyCopy?>(), tidied)
    }

    @Test
    fun `a contact changed after the preview is not overwritten`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"))
        val ben = phone.add(phone.name("Ben"), phone.phone("0421 2"))
        val gone = phone.add(phone.name("Weg"), phone.phone("0421 3"))
        phone.takeCopy()
        listOf(anna, ben, gone).forEach { phone.setNumber(it, "0421 9$it") }
        val chosen = preview().offered
        phone.setNumber(anna, "0421 777")
        phone.edit(ben) { it }
        phone.raws -= gone

        val result = restore(chosen).getOrThrow()

        assertEquals(listOf("Anna", "Weg"), result.failed.map { it.title })
        assertTrue(result.failed.all { it.reason == WriteResult.Conflict })
        assertEquals("0421 777", phone.number(anna))
        assertEquals("only another version of the same", "0421 2", phone.number(ben))
        assertFalse("not created either", "create" in phone.log)
    }

    @Test
    fun `a missing contact that came back is not created twice`() = runTest {
        phone.raws -= phone.add(phone.name("Anna"), phone.phone("0421 1")).also { phone.takeCopy() }
        val chosen = preview().offered
        phone.add(phone.name("Anna"), phone.phone("0421 1"))

        assertEquals(listOf(Failure("Anna", WriteResult.Conflict)), restore(chosen).getOrThrow().failed)
        assertEquals(listOf("Anna"), phone.names())
    }

    @Test
    fun `stops between two contacts`() = runTest {
        val ids = (1..5).map { phone.add(phone.name("Name $it"), phone.phone("0421 $it")) }
        phone.takeCopy()
        ids.forEach { phone.setNumber(it, "0421 9$it") }
        val stop = MutableStateFlow(false)

        val result = restore(preview().offered, stop = stop) { if (it == 2) stop.value = true }

        assertEquals(BulkResult(2, emptyList(), end = BulkEnd.Stopped), result.getOrThrow())
        assertEquals(3, preview().offered.size)
    }

    @Test
    fun `while the device is locked missing contacts need another account, and the others are restored`() = runTest {
        val gone = (1..25).map { phone.add(phone.name("Weg $it"), phone.phone("0421 $it")) }
        val changed = phone.add(phone.name("Anna"), phone.phone("0421 100"))
        phone.takeCopy()
        phone.raws -= gone.toSet()
        phone.setNumber(changed, "0421 9")
        phone.isLocked = true

        val without = restore(preview().offered).getOrThrow()
        assertEquals(1, without.done)
        assertEquals(25, without.failed.count { it.reason == WriteResult.DeviceLocked })
        assertEquals(BulkEnd.Complete, without.end)
        assertEquals("not moved silently", listOf("Anna"), phone.names())

        val with = restore(preview().offered, target = phone.cloud).getOrThrow()
        assertEquals(25, with.done)
        assertEquals(25, phone.raws.values.count { it.account == phone.cloud })
    }

    @Test
    fun `the other account is not used as long as the device takes contacts`() = runTest {
        phone.raws -= phone.add(phone.name("Anna"), phone.phone("0421 1")).also { phone.takeCopy() }

        restore(preview().offered, target = phone.cloud).getOrThrow()

        assertEquals(phone.device, phone.raws.values.single().account)
    }

    @Test
    fun `an account that is gone is a reason of its own, one that is read-only is not offered`() = runTest {
        val gone = phone.add(phone.name("Alt"), phone.phone("0421 1"), account = AccountRef("old", "com.example"))
        val kept = phone.add(phone.name("Fest"), phone.phone("0421 2"), account = phone.readOnly)
        phone.takeCopy()
        phone.raws -= gone
        phone.setNumber(kept, "0421 9")

        val preview = preview()
        assertEquals(1, preview.notWritable)
        assertEquals(1, preview.offered.size)
        val failure = restore(preview.offered).getOrThrow().failed.single()

        assertTrue((failure.reason as WriteResult.Failed).cause is AccountGoneException)
        assertFalse("create" in phone.log)
    }

    @Test
    fun `a photo that cannot be used does not cost the rest`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"), phone.photo(3))
        val ben = phone.add(phone.name("Ben"), phone.phone("0421 2"), phone.photo(5))
        phone.takeCopy()
        phone.raws -= anna
        phone.setNumber(ben, "0421 9")
        phone.edit(ben) { it.copy(rows = it.rows.filter { row -> row.mimeType != MimeTypes.PHOTO }) }
        val noPicture = WriteResult.Failed(IllegalArgumentException())
        phone.createResult = { rows -> noPicture.takeIf { rows.any { it.blob != null } } }
        phone.updateResult = { _, changes -> noPicture.takeIf { changes.toString().contains(MimeTypes.PHOTO) } }

        val result = restore(preview().offered).getOrThrow()

        assertEquals(BulkResult(2, emptyList(), withoutPhoto = listOf("Anna", "Ben")), result)
        assertEquals("0421 2", phone.number(ben))
    }

    @Test
    fun `a copy that breaks off ends it, and the wrong photo is never used`() = runTest {
        val ids = (1..3).map { phone.add(phone.name("Name $it"), phone.phone("0421 $it"), phone.photo(it)) }
        phone.takeCopy()
        phone.raws -= ids.toSet()
        phone.photoFlow = {
            flow {
                emit(0 to phone.photo(8).blob!!)
                throw IOException("gone")
            }
        }

        val result = restore(preview().offered).getOrThrow()

        assertEquals(BulkResult(1, emptyList(), withoutPhoto = listOf("Name 1"), end = BulkEnd.Unreadable), result)
        assertEquals(null, photoOf(phone.raws.keys.single()))
    }

    /**
     * Deletes [COUNT] contacts, whose photos come from a real file while they are restored, and lets [end] do that in a
     * way that does not get to all of them. With real threads, because the reader blocks its own.
     */
    private fun endsEarly(end: suspend (chosen: List<Difference>) -> Unit) = runBlocking(Dispatchers.Default) {
        repeat(COUNT) { phone.add(phone.name("Name $it"), phone.phone("0421 $it"), phone.photo(it % 100 + 1)) }
        val copies = SafetyCopies(folder.newFolder(), { phone.contacts() }, { it }, { raw -> raw.shownPhoto?.blob }, { _, _ -> })
        val file = copies.create(Reason.IMPORT).getOrThrow()
        phone.takeCopy()
        phone.raws.clear()
        phone.photoFlow = { copies.photos(file, it) }
        val chosen = preview().offered
        assertEquals(COUNT, chosen.size)

        end(chosen)

        phone.createResult = { null }
        val rest = preview().offered
        assertEquals("the next one is not blocked", BulkResult(1, emptyList()), restore(rest.takeLast(1)).getOrThrow())
    }

    @Test(timeout = 30_000)
    fun `a restore with photos can be stopped`() = endsEarly { chosen ->
        val stop = MutableStateFlow(false)
        val result = restore(chosen, stop = stop) {
            // Gives the reader the time to fill all that lies between.
            if (it == 1) Thread.sleep(500)
            if (it == 2) stop.value = true
        }
        assertEquals(BulkResult(2, emptyList(), end = BulkEnd.Stopped), result.getOrThrow())
    }

    @Test(timeout = 30_000)
    fun `a restore with photos ends when it is refused`() = endsEarly { chosen ->
        phone.createResult = {
            Thread.sleep(500)
            WriteResult.Failed(SecurityException("no access"))
        }
        assertTrue(restore(chosen).getOrThrow().end is BulkEnd.Refused)
    }

    @Test(timeout = 30_000)
    fun `a restore with photos ends when the copy becomes unreadable`() = endsEarly { chosen ->
        val whole = phone.photoFlow!!
        phone.photoFlow = { indexes -> whole(indexes).onEach { if (it.first == 1) throw IOException("gone") } }
        assertEquals(BulkResult(1, emptyList(), end = BulkEnd.Unreadable), restore(chosen).getOrThrow())
        phone.photoFlow = whole
    }

    @Test(timeout = 30_000)
    fun `a restore with photos can be cancelled`() = endsEarly { chosen ->
        val begun = CompletableDeferred<Unit>()
        val restoring = CoroutineScope(Dispatchers.Default).launch {
            restore(chosen) {
                if (it == 1) {
                    Thread.sleep(500)
                    begun.complete(Unit)
                }
            }
        }
        begun.await()
        restoring.cancelAndJoin()
    }

    @Test
    fun `a link that cannot be restored is named`() = runTest {
        val anna = phone.add(phone.name("Anna"))
        val work = phone.add(phone.name("Anna Arbeit"))
        phone.join(anna, work)
        phone.takeCopy()
        phone.contactOf[work] = work
        phone.linkResult = WriteResult.Conflict

        val result = restore(preview().offered.take(1)).getOrThrow()

        assertEquals(BulkResult(1, emptyList(), withoutLink = listOf("Anna")), result)
        assertFalse("nothing else to write", "update" in phone.log)
    }

    @Test
    fun `without access it ends at once`() = runTest {
        val ids = (1..5).map { phone.add(phone.name("Name $it"), phone.phone("0421 $it")) }
        phone.takeCopy()
        ids.forEach { phone.setNumber(it, "0421 9$it") }
        val reason = WriteResult.Failed(SecurityException())
        phone.updateResult = { _, _ -> reason }

        assertEquals(BulkResult(0, emptyList(), end = BulkEnd.Refused(reason)), restore(preview().offered).getOrThrow())
    }

    // --- More than once ---

    /** With and without a number, a name and a photo. */
    private fun variousContacts() = listOf(
        phone.add(phone.name("Anna"), phone.phone("0421 1"), phone.photo(3)),
        phone.add(phone.name("Nur Name")),
        phone.add(phone.name("Hans"), phone.phone("1111")),
        phone.add(phone.name("Hans"), phone.phone("2222")),
        phone.add(DataRow(0, MimeTypes.NOTE, mapOf(1 to "Notiz"))),
    )

    @Test
    fun `restoring twice from the same copy changes nothing more`() = runTest {
        val ids = variousContacts()
        phone.takeCopy()
        phone.raws -= ids.toSet()

        restore(preview().offered).getOrThrow()

        assertEquals(5, phone.raws.size)
        assertEquals(emptyList<Difference>(), preview().diff.differences)
        phone.restartApp()
        assertEquals("after a restart", emptyList<Difference>(), preview().diff.differences)
        assertEquals(emptySet<Int>(), preview().diff.unclear)
    }

    @Test
    fun `restoring goes on where it was stopped`() = runTest {
        val ids = variousContacts()
        phone.takeCopy()
        phone.raws -= ids.toSet()
        val stop = MutableStateFlow(false)
        restore(preview().offered, stop = stop) { if (it == 2) stop.value = true }

        assertEquals(3, restore(preview().offered).getOrThrow().done)

        assertEquals(5, phone.raws.size)
        assertEquals(emptyList<Difference>(), preview().diff.differences)
    }

    @Test
    fun `a photo is the same in a copy made before and after it was restored`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"), phone.photo(3))
        phone.takeCopy()
        val old = phone.cards to phone.photosInCopy
        phone.raws -= anna
        restore(preview().offered).getOrThrow()

        phone.takeCopy()
        assertEquals("with the new copy", 0, preview().diff.differences.size)
        // Restored once more, this time from the new one.
        phone.raws.clear()
        restore(preview().offered).getOrThrow()
        phone.restartApp()
        assertEquals("with the new copy again", 0, preview().diff.differences.size)
        phone.cards = old.first
        phone.photosInCopy = old.second
        assertEquals("with the old copy", 0, preview().diff.differences.size)
    }

    @Test
    fun `somebody who turns up in another account after the preview is not created`() = runTest {
        phone.raws -= phone.add(phone.name("Anna"), phone.phone("0421 1")).also { phone.takeCopy() }
        val chosen = preview().offered
        phone.add(phone.name("Anna"), phone.phone("0421 1"), account = phone.cloud)

        assertEquals(WriteResult.Conflict, restore(chosen).getOrThrow().failed.single().reason)
        assertEquals("on purpose it can be", 1, restore(preview().offered).getOrThrow().done)
    }

    @Test
    fun `one restored into another account is found there, also if the copy knew it from both`() = runTest {
        val both = listOf(phone.device, phone.cloud).map { phone.add(phone.name("Anna"), phone.phone("0421 1"), account = it) }
        val ben = phone.add(phone.name("Ben"), phone.phone("0421 2"))
        phone.takeCopy()
        phone.raws -= setOf(both[0], ben)
        phone.isLocked = true
        fun existsIn(all: List<Difference>) = all.map { (it as Difference.Missing).existsIn }
        assertEquals("the part in the cloud is another one", listOf(emptyList<AccountRef>(), emptyList()), existsIn(preview().offered))

        assertEquals(2, restore(preview().offered, target = phone.cloud).getOrThrow().done)

        assertEquals(listOf(listOf(phone.cloud), listOf(phone.cloud)), existsIn(preview().offered))
    }

    // --- An honest result ---

    @Test
    fun `a photo that cannot be read any more is not reported as restored`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"), phone.photo(3))
        val ben = phone.add(phone.name("Ben"), phone.phone("0421 2"), phone.photo(5))
        phone.takeCopy()
        listOf(anna, ben).forEach { id ->
            phone.edit(id) { it.copy(rows = it.rows.map { row -> if (row.mimeType == MimeTypes.PHOTO) phone.photo(9).copy(id = row.id) else row }) }
        }
        phone.setNumber(ben, "0421 9")
        val chosen = preview().offered
        phone.unreadablePhotos += listOf(anna, ben)

        val result = restore(chosen).getOrThrow()

        assertEquals(listOf("Anna"), result.failed.map { it.title })
        assertEquals(1 to listOf("Ben"), result.done to result.withoutPhoto)
        assertEquals("0421 2", phone.number(ben))
        assertFalse("photo written" in phone.log)
    }

    @Test
    fun `a photo that is there again already was not written`() = runTest {
        val anna = phone.add(phone.name("Anna"), phone.phone("0421 1"), phone.photo(3))
        phone.takeCopy()
        phone.edit(anna) { it.copy(rows = it.rows.filter { row -> row.mimeType != MimeTypes.PHOTO }) }
        val chosen = preview().offered
        phone.edit(anna) { it.copy(rows = it.rows + phone.photo(3).copy(id = 900)) }

        assertEquals(BulkResult(1, emptyList()), restore(chosen).getOrThrow())
        assertFalse("photo written" in phone.log)
    }

    @Test
    fun `somebody linked after the preview is not pulled in`() = runTest {
        val anna = phone.add(phone.name("Anna"))
        val work = phone.add(phone.name("Anna Arbeit"))
        phone.join(anna, work)
        phone.takeCopy()
        phone.contactOf[work] = work
        val chosen = preview().offered.take(1)
        val new = phone.add(phone.name("Neu"))
        phone.join(work, new)

        assertEquals(listOf("Anna"), restore(chosen).getOrThrow().withoutLink)
        assertEquals(anna, phone.contactOf[anna])
        assertFalse("link" in phone.log)

        assertEquals("the preview names Neu now", BulkResult(1, emptyList()), restore(preview().offered.take(1)).getOrThrow())
    }

    // --- Links that Android makes by itself ---

    private fun hans(note: String, account: AccountRef = phone.device) =
        phone.add(phone.name("Hans"), phone.phone("0421 1"), DataRow(0, MimeTypes.NOTE, mapOf(1 to note)), account = account)

    /** Father and son have the same name and number, and each is linked with a business of his own. The ids in the order of [family]. */
    private fun family(): List<Long> {
        val all = listOf(hans("Vater"), phone.add(phone.name("Werkstatt"), phone.phone("0421 2")), hans("Sohn"), phone.add(phone.name("Praxis"), phone.phone("0421 3")))
        phone.join(all[0], all[1])
        phone.join(all[2], all[3])
        phone.keepApart(all[0], all[2])
        phone.takeCopy()
        return all
    }

    /** Who is linked with whom, by the note or else the name. */
    private fun links(): Set<Set<String>> = phone.raws.values.groupBy { phone.contactOf.getValue(it.id) }.values.map { raws ->
        raws.map { raw -> listOf(MimeTypes.NOTE, MimeTypes.NAME).firstNotNullOf { kind -> raw.rows.firstOrNull { it.mimeType == kind }?.values?.get(1) } }.toSet()
    }.toSet()

    private val asInCopy = setOf(setOf("Vater", "Werkstatt"), setOf("Sohn", "Praxis"))

    @Test
    fun `a namesake is separated from the restored contact, which is linked with its own part`() = runTest {
        phone.raws -= family()[0]

        assertEquals(BulkResult(1, emptyList()), restore(preview().offered).getOrThrow())

        assertEquals(asInCopy, links())
    }

    @Test
    fun `a namesake is separated also if none of the own parts is left`() = runTest {
        phone.raws -= family().take(2).toSet()

        assertEquals(BulkResult(2, emptyList()), restore(preview().offered).getOrThrow())

        assertEquals(asInCopy, links())
    }

    @Test
    fun `namesakes are separated also if both were created again`() = runTest {
        phone.raws -= family().toSet()

        assertEquals(BulkResult(4, emptyList()), restore(preview().offered).getOrThrow())

        assertEquals(asInCopy, links())
    }

    @Test
    fun `a contact without a link is not linked with its namesake`() = runTest {
        val father = hans("Vater")
        phone.keepApart(father, hans("Sohn"))
        phone.takeCopy()
        phone.raws -= father

        assertEquals(BulkResult(1, emptyList()), restore(preview().offered).getOrThrow())

        assertEquals(setOf(setOf("Vater"), setOf("Sohn")), links())
    }

    @Test
    fun `whoever the copy does not know stays linked, and is named`() = runTest {
        val father = hans("Vater")
        phone.join(father, phone.add(phone.name("Werkstatt"), phone.phone("0421 2")))
        phone.takeCopy()
        phone.raws -= father
        hans("Neu in der Cloud", account = phone.cloud)

        val result = restore(preview().offered).getOrThrow()

        assertEquals(BulkResult(1, emptyList(), linkedToo = listOf("Hans")), result)
        assertFalse("no lasting mark", "separate" in phone.log)
        assertEquals(setOf(setOf("Vater", "Werkstatt", "Neu in der Cloud")), links())
    }

    @Test
    fun `an unclear part of the same contact stays linked, and is named`() = runTest {
        val father = hans("Vater")
        val twin = hans("a", account = phone.cloud)
        phone.join(father, twin)
        phone.takeCopy()
        phone.raws -= setOf(father, twin)
        // Two that the card in the cloud could be.
        val others = listOf("b", "c").map { hans(it, account = phone.cloud) }
        phone.keepApart(others[0], others[1])
        val preview = preview()
        assertEquals(1, preview.diff.unclear.size)

        val result = restore(preview.offered).getOrThrow()

        assertEquals(BulkResult(1, emptyList(), linkedToo = listOf("Hans")), result)
        assertFalse("separate" in phone.log)
        assertTrue(phone.linkedWith(others[0]).size == 2)
    }

    @Test
    fun `whoever the user has linked with a part is neither separated from it nor concealed`() = runTest {
        val (father, work, son) = family()
        phone.raws -= father
        val chosen = preview().offered
        phone.join(work, son)

        // Android has linked the new contact with all of them already.
        assertEquals(BulkResult(1, emptyList(), linkedToo = listOf("Hans")), restore(chosen).getOrThrow())

        assertEquals(phone.contactOf[work], phone.contactOf[son])
        assertFalse("separate" in phone.log)
    }

    @Test
    fun `whoever the user has linked with a part is not pulled in without having been named`() = runTest {
        val (father, work) = family()
        phone.raws -= father
        val chosen = preview().offered
        phone.join(work, phone.add(phone.name("Neu")))

        assertEquals(BulkResult(1, emptyList(), withoutLink = listOf("Hans")), restore(chosen).getOrThrow())

        assertTrue(setOf("Vater") in links())
        assertTrue(setOf("Werkstatt", "Neu") in links())
        assertEquals("only from the namesake", 1, phone.log.count { it == "separate" })
    }

    @Test
    fun `if separating fails the result says that the namesake may still be linked`() = runTest {
        val (father, work) = family()
        phone.raws -= father
        phone.separateResult = WriteResult.Failed(IOException("in the middle"))

        assertEquals(BulkResult(1, emptyList(), withoutLink = listOf("Hans"), maybeLinked = listOf("Hans")), restore(preview().offered).getOrThrow())

        assertEquals("the namesake is not pulled further in", setOf(work), phone.linkedWith(work))
    }

    @Test
    fun `of two namesakes linked at once only the one that the copy knows is separated`() = runTest {
        val father = hans("Vater")
        val son = hans("Sohn")
        phone.keepApart(father, son)
        phone.takeCopy()
        phone.raws -= father
        val new = hans("Neu in der Cloud", account = phone.cloud)

        val result = restore(preview().offered).getOrThrow()

        assertEquals(BulkResult(1, emptyList(), linkedToo = listOf("Hans")), result)
        assertEquals(setOf(setOf("Vater", "Neu in der Cloud"), setOf("Sohn")), links())
        assertEquals("the new one is not separated", 2, phone.linkedWith(new).size)
    }

    @Test
    fun `if separating fails halfway the result says so, and nobody else is linked`() = runTest {
        val father = hans("Vater")
        val sons = listOf("a", "b").map { hans(it) }
        phone.join(sons[0], sons[1])
        phone.keepApart(father, sons[0], sons[1])
        phone.takeCopy()
        phone.raws -= father
        phone.separationsUntilFailure = 1

        val result = restore(preview().offered).getOrThrow()

        assertEquals(BulkResult(1, emptyList(), maybeLinked = listOf("Hans")), result)
        assertEquals("one is separated, the other is not yet", setOf(setOf("Vater", "b"), setOf("a")), links())
    }

    @Test
    fun `whatever was deleted, afterwards everybody is linked as in the copy, in any order`() = runTest {
        val random = kotlin.random.Random(19)
        repeat(200) { round ->
            phone.raws.clear()
            phone.contactOf.clear()
            val groups = listOf(listOf("Vater", "Werkstatt"), listOf("Sohn", "Praxis"), listOf("Enkel"), listOf("Hans 4", "Hans 5"))
            val ids = groups.flatten().shuffled(random).associateWith { who ->
                if (who == "Werkstatt" || who == "Praxis") phone.add(phone.name(who), phone.phone("0421 2")) else hans(who)
            }
            groups.forEach { group -> phone.join(*group.map(ids::getValue).toLongArray()) }
            // Or Android would have linked those of the same name long ago.
            phone.keepApart(*ids.filterKeys { it != "Werkstatt" && it != "Praxis" }.values.toLongArray())
            phone.takeCopy()
            phone.raws -= ids.values.filter { random.nextInt(3) > 0 }.toSet()

            val chosen = preview().offered
            assertEquals("round $round", BulkResult(chosen.size, emptyList()), restore(chosen).getOrThrow())

            assertEquals("round $round", groups.map { it.toSet() }.toSet(), links())
        }
    }

    @Test
    fun `whatever was deleted, nobody else is linked in another way than before, in any order`() = runTest {
        val random = kotlin.random.Random(23)
        repeat(500) { round ->
            phone.raws.clear()
            phone.contactOf.clear()
            val groups = listOf(listOf("Vater", "Werkstatt"), listOf("Sohn", "Praxis"), listOf("Enkel"), listOf("Hans 4", "Hans 5"))
            val ids = groups.flatten().shuffled(random).associateWith { who ->
                if (who == "Werkstatt" || who == "Praxis") phone.add(phone.name(who), phone.phone("0421 2")) else hans(who)
            }
            groups.forEach { group -> phone.join(*group.map(ids::getValue).toLongArray()) }
            if (random.nextBoolean()) phone.keepApart(*ids.filterKeys { it != "Werkstatt" && it != "Praxis" }.values.toLongArray())
            phone.takeCopy()
            phone.raws -= ids.values.filter { random.nextInt(3) > 0 }.toSet()
            // The copy knows none of them.
            val unknown = List(random.nextInt(4)) { hans("neu $it", account = phone.cloud) }
            if (unknown.size > 1 && random.nextBoolean()) phone.join(unknown[0], unknown[1])
            phone.separateResult = WriteResult.Failed(IOException()).takeIf { random.nextInt(5) == 0 }
            val left = phone.raws.keys.toList()
            val before = left.associateWith { phone.linkedWith(it) }
            val copied = groups.map { group -> group.map(ids::getValue).toSet() }

            val result = restore(preview().offered).getOrThrow()

            for (a in left) for (b in left) {
                val message = "round $round: $result, $a and $b"
                val isLinked = b in phone.linkedWith(a)
                if (b in before.getValue(a)) assertTrue(message, isLinked)
                else if (isLinked && copied.none { a in it && b in it }) {
                    // Only a part from the copy may get somebody new, who came along with the contact that was restored.
                    val isAccepted = (a in unknown) != (b in unknown) && result.linkedToo.isNotEmpty()
                    assertTrue(message, isAccepted || "Hans" in result.maybeLinked)
                }
            }
        }
    }

    @Test
    fun `two others whom Android has joined with each other through the restored one are separated again`() = runTest {
        val father = hans("Vater")
        phone.takeCopy()
        phone.raws -= father
        val others = listOf("b", "c").map { hans(it, account = phone.cloud) }

        // Who of them the restored one stays with is up to Android.
        assertEquals(BulkResult(1, emptyList(), linkedToo = listOf("Hans")), restore(preview().offered).getOrThrow())

        assertFalse(others[1] in phone.linkedWith(others[0]))
    }

    @Test
    fun `the second comparison is a step of its own`() = runTest {
        phone.setNumber(phone.add(phone.name("Anna"), phone.phone("0421 1")).also { phone.takeCopy() }, "0421 9")

        bulk.restore(preview().offered, phone.copy, null, onComparing = { phone.log += "comparing" }) { phone.log += "progress $it" }

        assertEquals(listOf("copy for RESTORE", "comparing", "progress 0", "update", "progress 1", "keeping copy"), phone.log)
    }
}
