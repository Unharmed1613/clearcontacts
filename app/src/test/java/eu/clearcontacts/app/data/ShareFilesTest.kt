package eu.clearcontacts.app.data

import java.io.File
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val HOUR = 60 * 60 * 1_000L

class ShareFilesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val dir by lazy { File(folder.root, "shared") }
    private var time = System.currentTimeMillis()
    private val files by lazy { ShareFiles(dir) { time } }

    @Test
    fun `a file stays long enough for the other app and is removed later`() = runTest {
        val first = files.create("a.vcf") { it.write(1) }

        time += 23 * HOUR
        files.create("b.vcf") { it.write(2) }
        assertEquals("still being sent, perhaps", true, first.exists())

        time += 2 * HOUR
        files.removeOld()
        assertEquals(false, first.exists())
    }

    @Test
    fun `sharing the same again replaces the file as a whole`() = runTest {
        files.create("a.vcf") { it.write("first".toByteArray()) }

        val again = files.create("a.vcf") {
            assertEquals("first", File(dir, "a.vcf").readText())
            it.write("second".toByteArray())
        }

        assertEquals("second", again.readText())
        assertEquals(listOf("a.vcf"), dir.list()!!.toList())
    }

    @Test
    fun `a failure leaves nothing behind`() = runTest {
        val result = runCatching {
            files.create("a.vcf") {
                it.write(1)
                throw IOException("full")
            }
        }

        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `a clock that was set back does not keep files for good`() = runTest {
        val file = files.create("a.vcf") { it.write(1) }
        time -= 30_000
        files.removeOld()
        assertEquals("clocks are corrected by seconds all the time", true, file.exists())

        time -= HOUR
        files.removeOld()

        assertEquals(false, file.exists())
    }
}
