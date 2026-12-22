package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.photoHash
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhotoOriginsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file by lazy { File(folder.root, "photo-origins") }

    private fun hash(number: Int) = byteArrayOf(number.toByte(), (number shr 8).toByte()).photoHash()

    @Test
    fun `remembers after a restart, step by step`() {
        PhotoOrigins(file).apply {
            remember(hash(2), hash(1))
            remember(hash(3), hash(2))
        }

        val origins = PhotoOrigins(file)

        assertEquals(setOf(hash(1), hash(2)), origins.of(hash(3)))
        assertEquals(emptySet<String>(), origins.of(hash(1)))
        assertTrue("hashes and nothing else", file.readText().matches(Regex("([0-9a-f]{64} [0-9a-f]{64}\\n)*")))
    }

    @Test
    fun `a circle has an end`() {
        val origins = PhotoOrigins(file)
        origins.remember(hash(1), hash(2))
        origins.remember(hash(2), hash(1))

        assertEquals(setOf(hash(2)), origins.of(hash(1)))
    }

    @Test
    fun `forgets the oldest when there are too many`() {
        val origins = PhotoOrigins(file, limit = 10)
        repeat(100) { origins.remember(hash(1_000 + it), hash(it)) }

        listOf(origins, PhotoOrigins(file, limit = 10)).forEach {
            assertEquals(setOf(hash(99)), it.of(hash(1_099)))
            assertEquals(emptySet<String>(), it.of(hash(1_000)))
        }
        assertTrue("the file does not grow for ever", file.readLines().size <= 20)
    }

    @Test
    fun `a damaged file counts as empty and is replaced`() {
        file.writeText("${hash(2)} ${hash(1)}\nkaputt")

        val origins = PhotoOrigins(file)
        assertEquals(emptySet<String>(), origins.of(hash(2)))
        origins.remember(hash(4), hash(3))

        assertEquals(setOf(hash(3)), PhotoOrigins(file).of(hash(4)))
    }

    @Test
    fun `a file that cannot be written only costs the memory after a restart`() {
        file.mkdirs()

        val origins = PhotoOrigins(file, onProblem = { _, _ -> })
        origins.remember(hash(2), hash(1))

        assertEquals(setOf(hash(1)), origins.of(hash(2)))
    }
}
