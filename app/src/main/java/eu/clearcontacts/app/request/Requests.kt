package eu.clearcontacts.app.request

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.PickKind
import eu.clearcontacts.app.core.pickKind
import eu.clearcontacts.app.data.logProblem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What another app wants from clearcontacts. */
sealed interface Request {
    /** The user is to choose a Contact, or one of its values. */
    data class Pick(val kind: PickKind) : Request
}

/** What [intent] asks for; null if it is nothing that clearcontacts answers. */
fun Context.requestOf(intent: Intent): Request? {
    // Many apps only give an address, such as Phone.CONTENT_URI, and leave it to Android to find out the type.
    val type = intent.resolveType(contentResolver)
    return when (intent.action) {
        Intent.ACTION_PICK -> pickKind(type)?.let(Request::Pick)
        else -> null
    }
}

/**
 * The answer to a [Request.Pick]: [contact], or only the value in [row]. The other app may read exactly that, even if it has no
 * access to the contacts. Null if it does not exist any more.
 */
suspend fun Context.pickResult(contact: Contact, row: DataRow?): Intent? = withContext(Dispatchers.IO) {
    try {
        if (row == null) lookupUri(contact.id) else ContentUris.withAppendedId(Data.CONTENT_URI, row.id).takeIf(::exists)
    } catch (e: RuntimeException) {
        logProblem("Finding what was picked failed", e)
        null
    }?.let { Intent().setData(it).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
}

/** The address that stays the one of this Contact even if Android gives it another id. */
private fun Context.lookupUri(contactId: Long): Uri? =
    Contacts.getLookupUri(contentResolver, ContentUris.withAppendedId(Contacts.CONTENT_URI, contactId))

private fun Context.exists(uri: Uri): Boolean = contentResolver.query(uri, arrayOf(Data._ID), null, null, null)?.use { it.moveToFirst() } == true
