package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.isNamedLike

/** What came of reading one Contact. */
sealed interface ContactRead {
    data class Found(val contact: Contact) : ContactRead

    /** There is no such Contact any more. */
    data object Gone : ContactRead

    /** It could not be read, so nothing is known about it, least of all that it is gone. */
    data object Failed : ContactRead
}

/**
 * What [load] finds for the Raw contacts [known], of which the first is the one that this is about. If that is gone, another one
 * stands in for it, but only in a Contact of the same name as [shown], which had them all: they may have been separated unseen,
 * and the others may be somebody else.
 */
suspend fun firstOf(known: List<Long>, shown: Contact?, load: suspend (Long) -> ContactRead): ContactRead {
    for (rawId in known) {
        val read = load(rawId)
        val isMeant = when (read) {
            is ContactRead.Found -> rawId == known.first() || shown != null && read.contact.isNamedLike(shown)
            ContactRead.Gone -> false
            ContactRead.Failed -> true
        }
        if (isMeant) return read
    }
    return ContactRead.Gone
}
