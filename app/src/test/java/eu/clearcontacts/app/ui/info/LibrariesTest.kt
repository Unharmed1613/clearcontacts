package eu.clearcontacts.app.ui.info

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrariesTest {
    /** Which modules each entry stands for, by how they begin; the first that fits counts. */
    private val entries = listOf(
        "androidx.datastore:datastore-preferences-external-protobuf" to "DataStore: Protocol Buffers",
        "androidx." to "AndroidX",
        "com.googlecode.ez-vcard:ez-vcard" to "ez-vcard",
        "com.github.mangstadt:vinnie" to "vinnie",
        "org.jetbrains.kotlin:" to "Kotlin",
        "org.jetbrains.kotlinx:" to "kotlinx.coroutines, kotlinx.serialization, AtomicFU",
        "org.jetbrains:annotations" to "JetBrains Java Annotations",
        "com.google.guava:listenablefuture" to "Guava ListenableFuture",
        "com.squareup.okio:" to "Okio",
        "org.jspecify:jspecify" to "JSpecify",
    )

    private fun entryOf(module: String) = entries.firstOrNull { module.startsWith(it.first) }?.second

    /** The dependencies of the release build, from build.gradle.kts. */
    private val modules = System.getProperty("releaseModules").orEmpty().split(",").filter { it.isNotEmpty() }

    private fun text(license: License) = File("src/main/assets/licenses", license.file).readText()

    @Test
    fun `everything in the release build has an entry`() {
        assertTrue("$modules", "com.googlecode.ez-vcard:ez-vcard" in modules && modules.size > 50)
        assertEquals(emptyList<String>(), modules.filter { entryOf(it) == null })
        val own = LIBRARIES.map { it.name } - setOf("ez-vcard: Apache Commons Codec", "vinnie: Apache Commons Codec", "Kotlin: ThreeTen")
        assertEquals(modules.mapNotNull(::entryOf).toSet(), own.toSet())
    }

    @Test
    fun `all license texts are there and used`() {
        assertEquals(License.entries.map { it.file }.toSet(), File("src/main/assets/licenses").list()!!.toSet())
        assertEquals(License.entries.toSet(), LIBRARIES.map { it.license }.toSet())
    }

    @Test
    fun `a paragraph is one text, and each item of a list has its own`() {
        val text = "\n   A title\n\n   1. First line\n      second line\n   2. Next\n\n   * One\n     more\n   * Two\n   (a) Three\n"
        assertEquals(listOf("A title", "1. First line second line", "2. Next", "* One more", "* Two", "(a) Three"), paragraphs(text))
    }

    @Test
    fun `no word of a license gets lost`() {
        val gaps = Regex("\\s+")
        for (license in License.entries) {
            val words = text(license).trim().split(gaps)
            assertTrue(license.name, words.size > 100)
            assertEquals(license.name, words, paragraphs(text(license)).flatMap { it.split(gaps) })
        }
    }
}
