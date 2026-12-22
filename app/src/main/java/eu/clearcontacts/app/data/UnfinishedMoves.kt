package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.copiedTo
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** The Raw contact [from] was being created again in an Account of the type [targetType]; [to] is the new one, once it is known. */
data class UnfinishedMove(val from: Long, val to: Long?, val targetType: String?)

private val LINE = Regex("(\\d{1,18}) (\\d{1,18}|-) (.*)")

/**
 * Notes which Raw contact is being moved, so that a Contact who is there twice because the app was killed in the middle is
 * told of at the next start. [file] holds two ids and the type of an Account in each line, and nothing about a person.
 * Everything throws an [java.io.IOException] if the file cannot be used.
 */
class UnfinishedMoves(private val file: File) {
    /** A line that is damaged is left out. */
    @Synchronized
    fun all(): List<UnfinishedMove> = if (!file.exists()) emptyList() else file.readLines().mapNotNull { line ->
        LINE.matchEntire(line)?.destructured?.let { (from, to, type) -> UnfinishedMove(from.toLong(), to.toLongOrNull(), type.ifEmpty { null }) }
    }

    /** Has to come before anything is created. */
    @Synchronized
    fun begin(from: Long, targetType: String?) = write(all() + UnfinishedMove(from, null, targetType))

    @Synchronized
    fun onCreated(from: Long, to: Long) = replaceLast(from) { it.copy(to = to) }

    /** However it ended, the user is told by the result. */
    @Synchronized
    fun end(from: Long) = replaceLast(from) { null }

    /** The user knows of [move], or there is nothing to tell. */
    @Synchronized
    fun forget(move: UnfinishedMove) = write(all() - move)

    /**
     * The first one that has left a Contact there twice, which stays noted until [forget]. All before it that have not are
     * forgotten. [load] gives all Contacts, and is only asked if there is something to look for.
     */
    suspend fun findTwice(load: suspend () -> List<Contact>): UnfinishedMove? {
        val moves = all().ifEmpty { return null }
        val raws = load().flatMap { it.raws }
        return moves.firstOrNull { move -> raws.hasTwice(move).also { if (!it) forget(move) } }
    }

    private fun List<RawContact>.hasTwice(move: UnfinishedMove): Boolean {
        val original = firstOrNull { it.id == move.from } ?: return false
        // The app can have been killed before it knew the id, and a sync can have given it another one.
        return any { it.id == move.to } || any { it.account != original.account && it.account.type == move.targetType && original.hasSameTexts(it) }
    }

    /** Photos and what applies to calls are not read for all. */
    private fun RawContact.hasSameTexts(other: RawContact): Boolean {
        fun texts(raw: RawContact) = raw.copy(rows = raw.rows.filter { it.mimeType != MimeTypes.PHOTO })
        return texts(this).copiedTo(texts(other)) { null } != null
    }

    private fun replaceLast(from: Long, change: (UnfinishedMove) -> UnfinishedMove?) {
        val moves = all()
        val index = moves.indexOfLast { it.from == from }
        if (index >= 0) write(moves.take(index) + listOfNotNull(change(moves[index])) + moves.drop(index + 1))
    }

    /** Completely or not at all, whenever the app is killed. */
    private fun write(moves: List<UnfinishedMove>) {
        val new = File(file.path + ".new")
        FileOutputStream(new).use { out ->
            out.write(moves.joinToString("") { "${it.from} ${it.to ?: "-"} ${it.targetType.orEmpty()}\n" }.toByteArray())
            out.fd.sync()
        }
        Files.move(new.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
