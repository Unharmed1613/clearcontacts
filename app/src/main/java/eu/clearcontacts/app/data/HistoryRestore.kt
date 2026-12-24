package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.Difference
import eu.clearcontacts.app.core.PhotoHashes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.SafetyCard
import eu.clearcontacts.app.core.allows
import eu.clearcontacts.app.core.changedFrom
import eu.clearcontacts.app.core.isResultOf
import eu.clearcontacts.app.core.photoWrite
import eu.clearcontacts.app.core.photos
import eu.clearcontacts.app.core.shownPhoto
import eu.clearcontacts.app.core.withFullPhoto
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.firstOrNull

/** A Raw contact as it was. [change] is what bringing that back would do to it as it is now; never empty and never about the Favorite. */
data class Version(val kept: Kept, val change: Difference.Changed)

/** What came of bringing back a [Version]. */
sealed interface VersionResult {
    /**
     * [before] and [after] are for undoing; both are null if one of them could not be read, or if there was nothing left to do.
     * [isKept] is false if the state before is not in the history.
     */
    data class Done(val before: RawContact?, val after: RawContact?, val hasLostPhoto: Boolean, val isKept: Boolean = true) : VersionResult
    data class NotDone(val reason: WriteResult) : VersionResult
}

/** Brings Raw contacts back to what they were, as [store] has kept it. Rows that a card has no place for stay as they are. */
class HistoryRestore(
    private val store: CardStore,
    private val phone: RestoreAccess,
    private val pendingDelete: PendingDelete,
    private val history: History,
    private val onProblem: (String, Exception) -> Unit = ::logProblem,
) {
    /** The states of the Raw contacts [rawIds] that differ from now, the newest first. Throws if the phone's contacts cannot be read. */
    suspend fun versions(rawIds: List<Long>): List<Version> {
        store.tidyUp()
        val all = store.list().filter { it.key in rawIds }
        val now = all.map { it.key }.distinct().mapNotNull { rawId -> phone.load(rawId)?.let { rawId to present(it) } }.toMap()
        return all.mapNotNull { kept ->
            val present = now[kept.key] ?: return@mapNotNull null
            card(kept)?.takeIf { it.belongsTo(kept, present.raw) }?.let { present.changeTo(it) }?.let { Version(kept, it) }
        }
    }

    /** Writes what [version] shows and nothing else, and keeps what is there now. */
    suspend fun putBack(version: Version): VersionResult {
        val rawId = version.change.current.id
        var result: VersionResult = VersionResult.NotDone(WriteResult.Conflict)
        try {
            pendingDelete.protect(setOf(rawId)) { if (rawId !in pendingDelete.hidden.value) result = write(version) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onProblem("Bringing back a version failed", e)
            return VersionResult.NotDone(WriteResult.Failed(e))
        }
        return result
    }

    private suspend fun write(version: Version): VersionResult {
        val card = card(version.kept) ?: throw IOException("The version is gone or damaged")
        val raw = phone.load(version.change.current.id) ?: return VersionResult.NotDone(WriteResult.Conflict)
        val present = present(raw)
        val change = present.changeTo(card)
        if (change != null && !version.change.allows(change)) return VersionResult.NotDone(WriteResult.Conflict)
        // Without knowing what is there now, the photo is left alone.
        val isLeftAlone = version.change.photo != null && present.isPhotoUnreadable
        if (change == null) return if (isLeftAlone) throw IOException("The photo cannot be read") else VersionResult.Done(null, null, hasLostPhoto = false)

        val then = change.photo?.then
        val photo = if (then == null) null else store.files.photos(version.kept.file, setOf(0)).firstOrNull()?.second
        val photoChanges = when {
            change.photo == null -> emptyList()
            then == null -> raw.photos.map { RowChange.Delete(it.id) }
            else -> listOfNotNull(photo?.let(raw::photoWrite))
        }
        var written = change.changes + photoChanges
        if (written.isEmpty()) throw IOException("Only a photo, which cannot be read")
        var kept: Kept? = null
        suspend fun update(): WriteResult {
            kept = null
            return history.keeping(Cause.RESTORE, raw, onKept = { kept = it }) { phone.update(raw, written, starred = null) }
        }
        var result = update()
        var hasLostPhoto = isLeftAlone || then != null && photo == null
        if (photo != null && change.changes.isNotEmpty() && result.canBeDueToPhoto()) {
            written = change.changes
            hasLostPhoto = true
            result = update()
        }
        if (result !is WriteResult.Done) return VersionResult.NotDone(result)

        val hasNewPhoto = then != null && !hasLostPhoto
        return try {
            if (hasNewPhoto) phone.photoWritten(raw.id, then)
            val before = if (written.any { it in photoChanges }) withKeptPhoto(raw, kept) else raw
            val after = phone.load(raw.id)?.takeIf { isResultOf(raw, written, it) }
            val canUndo = before != null && after != null
            VersionResult.Done(before.takeIf { canUndo }, after.takeIf { canUndo }, hasLostPhoto, isKept = kept != null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onProblem("Reading a contact after bringing back a version failed", e)
            VersionResult.Done(null, null, hasLostPhoto, isKept = kept != null)
        }
    }

    /** [raw] with its whole photo, which is only in [kept] by now; null if it is not there either. */
    private suspend fun withKeptPhoto(raw: RawContact, kept: Kept?): RawContact? {
        if (raw.shownPhoto == null) return raw.withFullPhoto(null)
        if (kept == null || card(kept)?.card?.meta?.photoIncomplete != false) return null
        return raw.withFullPhoto(store.files.photos(kept.file, setOf(0)).firstOrNull()?.second)
    }

    /** What [kept] holds, or null if that is damaged or gone. */
    private suspend fun card(kept: Kept): SafetyCard? = try {
        val content = store.files.read(kept.file)
        content.cards.singleOrNull()?.takeIf { content.broken == 0 && it.isWhole }
    } catch (e: IOException) {
        onProblem("Reading a version failed", e)
        null
    }

    /** Android may have numbered the contacts anew, and [raw] be somebody else. After a move or a restore it can be in another Account. */
    private fun SafetyCard.belongsTo(kept: Kept, raw: RawContact) = card.meta?.rawId != kept.key || card.meta.account == raw.account

    private suspend fun present(raw: RawContact) = Present(raw, if (raw.shownPhoto == null) emptyMap() else mapOf(raw.id to phone.photo(raw)))

    /** [raw] as it is now, with the hash of its photo. */
    private class Present(val raw: RawContact, private val photos: PhotoHashes) {
        val isPhotoUnreadable get() = photos.containsValue(null)

        fun changeTo(card: SafetyCard): Difference.Changed? =
            changedFrom(0, card, raw, photos)?.copy(starred = null)?.takeIf { it.changes.isNotEmpty() || it.photo != null }
    }
}
