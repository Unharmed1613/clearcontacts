package eu.clearcontacts.app.core

/** What another app can have chosen: a whole Contact, or one of its values, kept in rows of the kind [mimeType]. */
enum class PickKind(val mimeType: String?) { CONTACT(null), PHONE(MimeTypes.PHONE), EMAIL(MimeTypes.EMAIL), ADDRESS(MimeTypes.ADDRESS) }

/** What an ACTION_PICK for [type] asks for, such as vnd.android.cursor.dir/phone_v2; null if that is nothing we have. */
fun pickKind(type: String?): PickKind? = when (type?.lowercase()) {
    "vnd.android.cursor.dir/contact" -> PickKind.CONTACT
    "vnd.android.cursor.dir/phone_v2" -> PickKind.PHONE
    "vnd.android.cursor.dir/email_v2" -> PickKind.EMAIL
    "vnd.android.cursor.dir/postal-address_v2" -> PickKind.ADDRESS
    else -> null
}

/**
 * The rows of [contact] that the user can choose from: the primary one first, none without a value and the same value only once.
 * Empty for [PickKind.CONTACT]. [countryCode] is the one that a leading 0 in phone numbers stands for.
 */
fun pickRows(contact: Contact, kind: PickKind, countryCode: String): List<DataRow> {
    val mimeType = kind.mimeType ?: return emptyList()
    return contact.raws.flatMap { it.rows }.filter { it.mimeType == mimeType && !it.values[1].isNullOrBlank() }
        .sortedByDescending { it.isPrimary }.distinctBy { sameValueKey(mimeType, it.values.getValue(1), countryCode) }
}

/** Whether [contact] has what is asked for. */
fun isPickable(contact: Contact, kind: PickKind): Boolean =
    kind.mimeType == null || contact.raws.any { raw -> raw.rows.any { it.mimeType == kind.mimeType && !it.values[1].isNullOrBlank() } }

/** Equal for two texts of the kind [mimeType] that say the same, however they are written. */
internal fun sameValueKey(mimeType: String, text: String, countryCode: String): String = when (mimeType) {
    MimeTypes.PHONE -> phoneValue(text, countryCode)
    // The same address can be on one line or on several.
    MimeTypes.ADDRESS -> text.filter { it.isLetterOrDigit() }.lowercase()
    MimeTypes.WEBSITE -> text.trim().lowercase().removePrefix("https://").removePrefix("http://").removeSuffix("/")
    else -> text.trim().lowercase()
}
