package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DataRow
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val CARD = "BEGIN:VCARD\r\nVERSION:3.0\r\nN:;%1\$s;;;\r\nFN:%1\$s\r\nEND:VCARD\r\n"

class ImportsTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val folder by lazy { File(temporary.root, "import") }
    private val mark by lazy { File(temporary.root, "unfinished-import") }
    private val target = AccountRef(null, null)
    private val written = mutableListOf<List<DataRow>>()
    private var beforeCopy: suspend () -> Unit = {}
    private var freeSpace = Long.MAX_VALUE
    private var beforeWrite: suspend () -> Unit = {}

    private val bulk by lazy {
        BulkActions(
            makeCopy = { reason, _ ->
                beforeCopy()
                Result.success(SafetyCopy(File("copy"), Instant.EPOCH, reason, 1))
            },
            create = { _, rows, _ ->
                beforeWrite()
                written += rows
                WriteResult.Done(1)
            },
            takesNew = { true },
            phone = FakePhone(),
            merging = NoMerging, moving = FakePhone(),
            onProblem = { _, _ -> },
        )
    }

    private val imports by lazy {
        Imports(
            scope,
            folder,
            bulk,
            mark = mark,
            freeSpace = { freeSpace },
            onProblem = { _, _ -> },
        )
    }

    @After
    fun tearDown() = scope.cancel()

    private fun card(name: String) = CARD.format(name)
    private fun files() = folder.list().orEmpty().toList()
    private fun open(text: String): Boolean = imports.open { text.byteInputStream() }

    private suspend inline fun <reified T : ImportState> await(): T = withTimeout(10_000) { imports.state.first { it is T } as T }

    @Test
    fun `counts first and writes nothing until the user agrees`() = runBlocking {
        // The second one is cut off, the third holds nothing but a line that anyone can write.
        val meta = "BEGIN:VCARD\r\nVERSION:3.0\r\nX-CLEARCONTACTS-ACCOUNT:[null\\,null\\,null]\r\nX-CLEARCONTACTS-RAWID:5\r\nEND:VCARD\r\n"
        assertTrue(open(card("Anna") + "BEGIN:VCARD\r\nFN:Halb\r\n" + meta + card("Ben")))

        val preview = await<ImportState.Preview>()
        assertEquals(ImportCount(contacts = 2, broken = 2), preview.count)
        assertEquals(0, written.size)
        assertEquals(1, files().size)

        assertTrue(imports.start(preview, target))
        val finished = await<ImportState.Finished>()
        assertEquals(BulkResult(2, emptyList()), finished.result.getOrThrow())
        assertEquals(listOf("Anna", "Ben"), written.map { it.first().values[1] })
        assertEquals("the copy is gone", emptyList<String>(), files())
        imports.close(finished)
        assertEquals(ImportState.Idle, imports.state.value)
    }

    @Test
    fun `contacts of which something is left out are counted`() = runBlocking {
        open(card("Anna").replace("END:VCARD", "CATEGORIES:Verein\r\nEND:VCARD") + card("Ben"))

        assertEquals(ImportCount(contacts = 2, broken = 0, incomplete = 1), await<ImportState.Preview>().count)
    }

    @Test
    fun `wrong, empty and unreadable content is told apart and leaves no file`() = runBlocking {
        val broken = object : InputStream() {
            override fun read(): Int = throw IOException("gone")
        }
        val sources = listOf<Pair<() -> InputStream?, Int?>>(
            { "".byteInputStream() } to 0,
            { ByteArray(5_000) { it.toByte() }.inputStream() } to 0,
            { "BEGIN:VCARD\r\n".byteInputStream() } to 1,
            { null } to null,
            { broken } to null,
            { throw SecurityException("no access") } to null,
            { throw NullPointerException("any app can fail") } to null,
        )
        sources.forEach { (source, brokenCards) ->
            assertTrue(imports.open(source))
            val state = await<ImportState.Unusable>()
            assertEquals(brokenCards, state.broken)
            assertEquals(emptyList<String>(), files())
            imports.close(state)
        }
    }

    @Test
    fun `a second file takes the place of a preview, whose button does nothing any more`() = runBlocking {
        open(card("Anna"))
        val first = await<ImportState.Preview>()

        assertTrue(open(card("Ben") + card("Carl")))

        val second = withTimeout(10_000) { imports.state.first { it is ImportState.Preview && it !== first } as ImportState.Preview }
        assertEquals(2, second.count.contacts)
        assertEquals(1, files().size)
        assertFalse(imports.start(first, target))
        // The screen of the first one may only be left now.
        imports.close(first)
        assertEquals(second, imports.state.value)
        assertEquals(0, written.size)
    }

    @Test
    fun `a second file takes the place of one that is still being read`() = runBlocking {
        val reading = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        imports.open {
            reading.countDown()
            goOn.await()
            card("Anna").byteInputStream()
        }
        reading.await()

        open(card("Ben") + card("Carl"))
        val second = await<ImportState.Preview>()
        goOn.countDown()

        withTimeout(10_000) { while (files().size > 1) kotlinx.coroutines.delay(5) }
        assertEquals(second, imports.state.value)
        assertEquals(2, second.count.contacts)
    }

    @Test
    fun `leaving the preview deletes the file`() = runBlocking {
        open(card("Anna"))
        imports.close(await<ImportState.Preview>())

        assertEquals(ImportState.Idle, imports.state.value)
        assertEquals(emptyList<String>(), files())
    }

    @Test
    fun `while an import runs neither a second start nor another file is taken`() = runBlocking {
        val goOn = CompletableDeferred<Unit>()
        beforeCopy = { goOn.await() }
        open(card("Anna"))
        val preview = await<ImportState.Preview>()

        assertTrue(imports.start(preview, target))
        assertFalse(imports.start(preview, target))
        assertFalse(open(card("Ben")))
        val running = imports.state.value as ImportState.Running
        assertNull("still copying", running.tried)
        imports.close(running)
        assertTrue("leaving the screen changes nothing", imports.state.value is ImportState.Running)

        goOn.complete(Unit)
        val finished = await<ImportState.Finished>()
        assertEquals(1, written.size)
        assertFalse("the result has not been seen yet", open(card("Ben")))
        imports.close(finished)
        assertTrue(open(card("Ben")))
    }

    @Test
    fun `can be stopped and used again`() = runBlocking {
        val writing = CompletableDeferred<Unit>()
        val goOn = CompletableDeferred<Unit>()
        beforeWrite = {
            writing.complete(Unit)
            goOn.await()
        }
        open(card("Anna") + card("Ben") + card("Carl"))
        imports.start(await(), target)
        writing.await()

        imports.stop()
        assertTrue((imports.state.value as ImportState.Running).stopping)
        goOn.complete(Unit)

        val finished = await<ImportState.Finished>()
        assertEquals(BulkResult(1, emptyList(), end = BulkEnd.Stopped), finished.result.getOrThrow())
        imports.close(finished)

        open(card("Dora"))
        imports.start(await(), target)
        assertEquals(BulkEnd.Complete, await<ImportState.Finished>().result.getOrThrow().end)
    }

    @Test
    fun `what a killed process left behind is deleted`() {
        folder.mkdirs()
        File(folder, "import1.vcf").writeText(card("Anna"))

        imports

        assertEquals(emptyList<String>(), files())
    }

    @Test
    fun `a small file can be opened although little space is free`() = runBlocking {
        freeSpace = 1_000_000

        open(card("Anna"))

        assertEquals(1, await<ImportState.Preview>().count.contacts)
    }

    @Test
    fun `a large file leaves the reserve free`() = runBlocking {
        freeSpace = 150_000_000

        open(card("Anna") + "x".repeat(6_000_000))

        assertTrue(await<ImportState.Unusable>().isTooLarge)
    }

    @Test
    fun `a file that would fill the phone is not copied to the end`() = runBlocking {
        freeSpace = 0
        var isReadOn = false
        val endless = object : InputStream() {
            override fun read(): Int = 'x'.code
            override fun read(bytes: ByteArray, start: Int, length: Int): Int = length.also {
                if (isReadOn) throw AssertionError("still reading")
                isReadOn = true
            }
        }

        imports.open { endless }

        val state = await<ImportState.Unusable>()
        assertTrue(state.isTooLarge)
        assertEquals(emptyList<String>(), files())
    }

    /** With real threads, because the reader blocks its own. */
    @Test(timeout = 20_000)
    fun `whoever reads the cards can be cancelled`() = runBlocking(Dispatchers.Default) {
        val file = ImportFile(File(temporary.root, "cards.vcf"))
        file.fill((1..5).joinToString("") { card("Name $it") }.byteInputStream())
        val reading = launch { file.cards().collect { awaitCancellation() } }
        delay(300)

        reading.cancelAndJoin()
    }

    @Test
    fun `an import is marked while it writes, without anything about a contact`() = runBlocking {
        val states = mutableListOf<Boolean>()
        beforeCopy = { states += mark.exists() }
        beforeWrite = {
            states += mark.exists()
            assertEquals(0, mark.length())
        }

        open(card("Anna"))
        assertFalse("nobody has agreed yet", mark.exists())
        imports.start(await(), target)
        await<ImportState.Finished>()

        assertEquals(listOf(false, true), states)
        assertFalse(mark.exists())
        assertFalse(imports.wasCutOff.value)
    }

    @Test
    fun `an import that was cut off is told once`() {
        mark.createNewFile()

        assertTrue(imports.wasCutOff.value)
        imports.onCutOffTold()

        assertFalse(imports.wasCutOff.value)
        assertFalse("not at the next start either", mark.exists())
    }

    @Test
    fun `an import works without its mark`() = runBlocking {
        File(temporary.root, "no-folder").writeText("x")
        val imports = Imports(scope, folder, bulk, mark = File(temporary.root, "no-folder/mark"), freeSpace = { freeSpace }, onProblem = { _, _ -> })
        imports.open { card("Anna").byteInputStream() }

        imports.start(imports.state.first { it is ImportState.Preview } as ImportState.Preview, target)

        val finished = imports.state.first { it is ImportState.Finished } as ImportState.Finished
        assertEquals(BulkResult(1, emptyList()), finished.result.getOrThrow())
    }
}
