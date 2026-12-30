package eu.clearcontacts.app.info

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrariesTest {
    /** Which modules each entry stands for, by how they begin; the first that fits counts. */
    private val entries = listOf(
        "androidx.datastore:datastore-preferences-external-protobuf" to "Protocol Buffers (AndroidX DataStore)",
        "androidx.compose" to "Jetpack Compose, Material 3",
        "androidx." to ANDROIDX,
        "com.googlecode.ez-vcard:ez-vcard" to "ez-vcard",
        "com.github.mangstadt:vinnie" to "vinnie",
        "org.jetbrains.kotlin:" to "Kotlin Standard Library",
        "org.jetbrains.kotlinx:" to "kotlinx.atomicfu, kotlinx.coroutines, kotlinx.serialization",
        "org.jetbrains:annotations" to "JetBrains Annotations",
        "com.google.guava:listenablefuture" to "Guava ListenableFuture",
        "com.squareup.okio:" to "Okio",
        "org.jspecify:jspecify" to "JSpecify",
    )

    private fun entryOf(module: String) = entries.firstOrNull { module.startsWith(it.first) }?.second

    /** The dependencies of the release build, from build.gradle.kts. */
    private val modules = System.getProperty("releaseModules").orEmpty().split(",").filter { it.isNotEmpty() }

    /** What others have taken over from others is no module of its own. */
    private val names = ThisApp.libraries.map { it.name }.filterNot { "(in " in it }

    @Test
    fun `everything in the release build has an entry`() {
        assertTrue("$modules", "com.googlecode.ez-vcard:ez-vcard" in modules && modules.size > 50)
        assertEquals(emptyList<String>(), modules.filter { entryOf(it) == null })
        assertEquals(modules.mapNotNull(::entryOf).toSet(), names.map { if (it.startsWith(ANDROIDX)) ANDROIDX else it }.toSet())
    }

    @Test
    fun `the parts of AndroidX are those of the release build`() {
        val built = modules.filter { entryOf(it) == ANDROIDX }.map { it.substringBefore(':').removePrefix("androidx.").replace(".", "") }
        val named = names.single { it.startsWith(ANDROIDX) }.removePrefix(ANDROIDX).split(", ").map { it.trim().replace(" ", "").lowercase() }
        assertEquals(built.toSortedSet(), named.toSortedSet())
    }

    @Test
    fun `no word of a license gets lost`() {
        val gaps = Regex("\\s+")
        val files = File("src/main/res/raw").listFiles()!!
        assertEquals(ThisApp.libraries.map { it.license.text }.toSet().size, files.size)
        for (file in files) {
            val words = file.readText().trim().split(gaps)
            assertTrue(file.name, words.size > 100)
            assertEquals(file.name, words, licenseParagraphs(file.readText()).flatMap { it.split(gaps) })
        }
    }

    private companion object {
        const val ANDROIDX = "AndroidX"
    }
}
