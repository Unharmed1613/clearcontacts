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

/**
 * [move] has left a Contact there twice; not [isSure] if the second one was only recognized by what it holds. If the two
 * [areLinked], deleting what the app shows as one Contact would delete both. If they are not, but one of them
 * [isLinkedElsewhere], deleting that one would delete the Contact it is linked with as well.
 */
data class FoundTwice(val move: UnfinishedMove, val isSure: Boolean, val areLinked: Boolean, val isLinkedElsewhere: Boolean)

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
    suspend fun findTwice(load: suspend () -> List<Contact>): FoundTwice? {
        val moves = all().ifEmpty { return null }
        val contacts = load()
        return moves.firstNotNullOfOrNull { move -> contacts.findTwice(move).also { if (it == null) forget(move) } }
    }

    private fun List<Contact>.findTwice(move: UnfinishedMove): FoundTwice? {
        val contact = firstOrNull { contact -> contact.raws.any { it.id == move.from } } ?: return null
        val original = contact.raws.first { it.id == move.from }
        fun found(isSure: Boolean, new: List<RawContact>): FoundTwice {
            val areLinked = new.any { it in contact.raws }
            val both = filter { it == contact || it.raws.any(new::contains) }
            return FoundTwice(move, isSure, areLinked, isLinkedElsewhere = !areLinked && both.any { it.raws.size > 1 })
        }
        val raws = flatMap { it.raws }
        // The app can have been killed before it knew the id, and a sync can have given it another one.
        raws.firstOrNull { it.id == move.to }?.let { return found(isSure = true, listOf(it)) }
        val alike = raws.filter { it.account != original.account && it.account.type == move.targetType && original.hasSameTexts(it) }
        return if (alike.isEmpty()) null else found(isSure = false, alike)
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
