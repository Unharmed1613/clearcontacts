package eu.clearcontacts.app.core

/**
 * The Contacts with only those Raw contacts whose Account is not in [hidden] ([AccountRef.key]).
 * A Contact without any left is not in the result.
 */
fun List<Contact>.withoutAccounts(hidden: Set<String>): List<Contact> {
    if (hidden.isEmpty()) return this
    // The same few Accounts repeat on every Raw contact.
    val isHidden = HashMap<AccountRef, Boolean>()
    return mapNotNull { contact ->
        val raws = contact.raws.filterNot { raw -> isHidden.getOrPut(raw.account) { raw.account.key in hidden } }
        when (raws.size) {
            0 -> null
            contact.raws.size -> contact
            else -> contact.withOnly(raws)
        }
    }
}

/** Android takes name and photo from any of the Raw contacts, so they may stem from one not in [raws]. */
private fun Contact.withOnly(raws: List<RawContact>): Contact {
    val rows = raws.flatMap { it.rows }
    val names = rows.filter { it.mimeType == MimeTypes.NAME && !it.values[1].isNullOrBlank() }
    val visible = copy(raws = raws, photoUri = photoUri.takeIf { rows.any { it.mimeType == MimeTypes.PHOTO } })
    if (names.any { it.values[1] == displayName }) return visible
    val name = names.firstOrNull()
    return visible.copy(displayName = name?.values?.get(1), displayNameAlt = name?.let(::lastNameFirst))
}

/** "Muster, Anna Maria", or the name as it is without a last name. */
private fun lastNameFirst(name: DataRow): String? {
    val last = name.values[3]?.takeIf { it.isNotBlank() } ?: return name.values[1]
    val first = listOfNotNull(name.values[2], name.values[5]).filter { it.isNotBlank() }.joinToString(" ")
    return if (first.isEmpty()) last else "$last, $first"
}
