package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.Card
import eu.clearcontacts.app.core.VCards
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * What an [ImportFile] holds: [contacts] that can be imported, and [broken] cards that cannot. [incomplete] of the contacts
 * have something that is left out, see [Card.hasSkipped].
 */
data class ImportCount(val contacts: Int, val broken: Int, val incomplete: Int = 0)

/** Copying ends while this much is still free, as Android and other apps need room too. */
private const val RESERVE_BYTES = 200L * 1024 * 1024

/** A file of up to this size is no danger to the others, so it may take the last space there is. */
private const val SMALL_BYTES = 5L * 1024 * 1024

/** The file to import does not fit on the phone. */
class NoSpaceException : IOException("Not enough free space")

/** Our own copy of a vCard file that is to be imported, so that it cannot change between the preview and the import. */
class ImportFile(private val file: File, private val freeSpace: (File) -> Long = File::getUsableSpace) {
    /** Copies all of [input] into it; throws a [NoSpaceException] if the phone would get too full. */
    suspend fun fill(input: InputStream) = withContext(Dispatchers.IO) {
        file.parentFile?.mkdirs()
        file.outputStream().use { out ->
            val buffer = ByteArray(1 shl 16)
            var copied = 0L
            while (true) {
                ensureActive()
                val size = input.read(buffer)
                if (size < 0) break
                copied += size
                if (freeSpace(file) < size + if (copied > SMALL_BYTES) RESERVE_BYTES else 0) throw NoSpaceException()
                out.write(buffer, 0, size)
            }
        }
    }

    /** Reads the whole file, but keeps nothing of it. */
    suspend fun count(): ImportCount = withContext(Dispatchers.IO) {
        var contacts = 0
        var empty = 0
        var incomplete = 0
        val broken = file.inputStream().use { input ->
            VCards.read(input) {
                ensureActive()
                if (it.isUsable) contacts++ else empty++
                if (it.isUsable && it.hasSkipped) incomplete++
            }
        }
        ImportCount(contacts, broken + empty, incomplete)
    }

    /** The cards that [count] counts as contacts, read one by one. Only one or two are in memory at a time. */
    fun cards(): Flow<Card> = channelFlow {
        file.inputStream().use { input ->
            VCards.read(input) { if (it.isUsable) sendFromReader(it) }
        }
    }.buffer(Channel.RENDEZVOUS).flowOn(Dispatchers.IO)

    fun delete() {
        file.delete()
    }
}

/** A card can also hold nothing but lines that only Safety copies have. */
private val Card.isUsable get() = rows.isNotEmpty()
