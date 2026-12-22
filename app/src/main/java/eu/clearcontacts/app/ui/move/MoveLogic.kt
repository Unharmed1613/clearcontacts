package eu.clearcontacts.app.ui.move

import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.lostLocks
import eu.clearcontacts.app.core.notCarried
import eu.clearcontacts.app.core.rowsToMove

/**
 * What stays behind when a part is moved, sorted by how the user knows it: [groups] and entries of [otherApps] by their
 * number, whether there is more to its photos than the picture shown, and rows [withExtras] whose text goes along but not
 * what another app keeps with it, and rows [withoutLock] that everybody can change then.
 */
data class LeftBehind(val groups: Int, val otherApps: Int, val hasMorePhotos: Boolean, val withExtras: List<DataRow>, val withoutLock: List<DataRow> = emptyList()) {
    val isEmpty get() = groups == 0 && otherApps == 0 && !hasMorePhotos && withExtras.isEmpty() && withoutLock.isEmpty()
}

/** Everything that [notCarried] or [lostLocks] names is in one of the five. */
fun leftBehind(raw: RawContact): LeftBehind {
    val kinds = notCarried(raw)
    val withExtras = raw.rowsToMove.filter { it.isPartial && it.mimeType != MimeTypes.PHOTO }
    val groups = kinds.count { it == MimeTypes.GROUP }
    val photos = kinds.count { it == MimeTypes.PHOTO }
    return LeftBehind(groups, kinds.size - groups - photos - withExtras.size, photos > 0, withExtras, raw.lostLocks)
}
