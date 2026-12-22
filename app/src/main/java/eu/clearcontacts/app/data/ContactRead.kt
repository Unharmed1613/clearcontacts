package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.Contact

/** What came of reading one Contact. */
sealed interface ContactRead {
    data class Found(val contact: Contact) : ContactRead

    /** There is no such Contact any more. */
    data object Gone : ContactRead

    /** It could not be read, so nothing is known about it, least of all that it is gone. */
    data object Failed : ContactRead
}
