package eu.clearcontacts.app.data

import java.io.File
import java.io.IOException

private val HASH_PAIR = Regex("([0-9a-f]{64}) ([0-9a-f]{64})")

/**
 * Remembers which photos on the phone were made from which ones in a copy. Android stores each photo anew, so afterwards
 * it has other bytes, and without this it would count as different right after it was restored. [file] holds nothing but
 * hashes, one pair in each line; the newest [limit] count. If it is damaged, it counts as empty.
 */
class PhotoOrigins(private val file: File, private val limit: Int = 5_000, private val onProblem: (String, Exception) -> Unit = ::logProblem) {
    private val origins: LinkedHashMap<String, String> by lazy(::read)

    /** How many lines the file has; more than [origins] once some are out of date. */
    private var lines = 0

    /** The photo with the hash [stored] was made from the one with the hash [origin]. */
    @Synchronized
    fun remember(stored: String, origin: String) {
        if (stored == origin || origins[stored] == origin) return
        put(origins, stored, origin)
        try {
            if (lines >= limit * 2 || lines == 0) {
                file.writeText(origins.entries.joinToString("") { (stored, origin) -> line(stored, origin) })
                lines = origins.size
            } else {
                file.appendText(line(stored, origin))
                lines++
            }
        } catch (e: IOException) {
            onProblem("Remembering a restored photo failed", e)
        }
    }

    /** What the photo with the hash [stored] was made from, step by step if it was restored more than once. */
    @Synchronized
    fun of(stored: String): Set<String> {
        val found = linkedSetOf(stored)
        var next = origins[stored]
        while (next != null && found.add(next)) next = origins[next]
        return found - stored
    }

    private fun line(stored: String, origin: String) = "$stored $origin\n"

    private fun put(origins: LinkedHashMap<String, String>, stored: String, origin: String) {
        // To the end, because it is the newest now.
        origins -= stored
        origins[stored] = origin
        if (origins.size > limit) origins -= origins.keys.first()
    }

    private fun read(): LinkedHashMap<String, String> {
        val read = LinkedHashMap<String, String>()
        val text = try {
            if (file.exists()) file.readText() else ""
        } catch (_: IOException) {
            ""
        }
        val all = text.removeSuffix("\n").lines().filter { text.isNotEmpty() }.map { HASH_PAIR.matchEntire(it)?.destructured }
        if (!text.endsWith("\n") || null in all) return read
        all.filterNotNull().forEach { (stored, origin) -> put(read, stored, origin) }
        lines = all.size
        return read
    }
}
