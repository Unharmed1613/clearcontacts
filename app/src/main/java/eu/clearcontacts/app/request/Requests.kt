package eu.clearcontacts.app.request

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.Directory
import android.provider.ContactsContract.RawContacts
import androidx.annotation.StringRes
import eu.clearcontacts.app.ClearContactsApp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.PickKind
import eu.clearcontacts.app.core.Prefill
import eu.clearcontacts.app.core.pickKind
import eu.clearcontacts.app.data.ContactRead
import eu.clearcontacts.app.data.logProblem
import eu.clearcontacts.app.ui.edit.SaveOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What another app wants from clearcontacts. */
sealed interface Request {
    /** The user is to choose a Contact, or one of its values. */
    data class Pick(val kind: PickKind) : Request

    /** The user is to save a new contact. */
    data class Create(val prefill: Prefill) : Request

    /** The user is to choose where to add something: to a Contact that is there or to a new one. */
    data class AddTo(val prefill: Prefill) : Request

    /** The user is to edit the Contact at [uri]. */
    data class Edit(val uri: Uri, val prefill: Prefill) : Request
}

/** What [intent] asks for; null if it is nothing that clearcontacts answers. */
fun Context.requestOf(intent: Intent): Request? {
    // Many apps only give an address, such as Phone.CONTENT_URI, and leave it to Android to find out the type.
    val type = intent.resolveType(contentResolver)
    return when (intent.action) {
        Intent.ACTION_PICK -> pickKind(type)?.let(Request::Pick)
        Intent.ACTION_INSERT -> if (type in LIST_TYPES) Request.Create(prefillOf(intent.extras)) else null
        Intent.ACTION_INSERT_OR_EDIT -> if (type in ITEM_TYPES) Request.AddTo(prefillOf(intent.extras)) else null
        Intent.ACTION_EDIT -> contactUriOf(intent)?.let { Request.Edit(it, prefillOf(intent.extras)) }
        else -> null
    }
}

private val LIST_TYPES = setOf(Contacts.CONTENT_TYPE, RawContacts.CONTENT_TYPE)
private val ITEM_TYPES = setOf(Contacts.CONTENT_ITEM_TYPE, RawContacts.CONTENT_ITEM_TYPE)

/** A Contact at [uri] that another app wants to have shown. If it [isOnly] that, our app was started for nothing else. */
data class Shown(val uri: Uri, val isOnly: Boolean)

/** The address in [intent] if that is said to be one Contact or Raw contact, and not its vCard for example. Whether it is one, [resolve] finds out. */
fun Context.contactUriOf(intent: Intent): Uri? = intent.data?.takeIf { intent.resolveType(contentResolver) in ITEM_TYPES }

/** Whether [uri] is made like that of one Contact or Raw contact on this phone. The type does not tell, because the other app can name any. */
private fun isContactAddress(uri: Uri): Boolean {
    // Exactly this authority: "0@com.android.contacts" would be the contacts of another user of the phone.
    if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority != ContactsContract.AUTHORITY) return false
    // Any other directory is that of a company, whose contacts are not on the phone.
    if (uri.getQueryParameter(ContactsContract.DIRECTORY_PARAM_KEY).let { it != null && it != Directory.DEFAULT.toString() }) return false
    val path = uri.pathSegments
    return when (path.size) {
        2 -> path[0] in setOf("contacts", "raw_contacts") && path[1].toLongOrNull() != null
        // "encoded" has the contact in the address itself.
        3, 4 -> path[0] == "contacts" && path[1] == "lookup" && path[2] != "encoded" && (path.size == 3 || path[3].toLongOrNull() != null)
        else -> false
    }
}

/** What an address of another app leads to. */
sealed interface Resolved {
    /** [rawId] is set if the address was that of this part of [contact]. */
    data class Found(val contact: Contact, val rawId: Long?) : Resolved
    data object Unknown : Resolved
}

/** Finds the Contact at [uri], even if Android has given it another id since. */
suspend fun ClearContactsApp.resolve(uri: Uri): Resolved = withContext(Dispatchers.IO) {
    try {
        if (!isContactAddress(uri)) return@withContext Resolved.Unknown
        val rawId = if (uri.pathSegments[0] == "raw_contacts") ContentUris.parseId(uri) else null
        val read = if (rawId != null) reader.loadByRaw(rawId) else Contacts.lookupContact(contentResolver, uri)?.let { reader.load(ContentUris.parseId(it)) }
        (read as? ContactRead.Found)?.let { Resolved.Found(it.contact, rawId) } ?: Resolved.Unknown
    } catch (e: RuntimeException) {
        logProblem("Finding the contact for another app failed", e)
        Resolved.Unknown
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

/**
 * The answer once the Raw contact [rawId] was saved: only which Contact that is, without the right to read it, because the user
 * did not choose it for the other app. Null if it cannot be found.
 */
suspend fun Context.savedResult(rawId: Long): Intent? = withContext(Dispatchers.IO) {
    try {
        RawContacts.getContactLookupUri(contentResolver, ContentUris.withAppendedId(RawContacts.CONTENT_URI, rawId))
    } catch (e: RuntimeException) {
        logProblem("Finding what was saved failed", e)
        null
    }?.let { Intent().setData(it) }
}

/** What to tell the user about [outcome] when there is no place to undo it any more; null if nothing was changed. */
@StringRes
fun savedText(outcome: SaveOutcome): Int? = when (outcome) {
    is SaveOutcome.Created -> if (outcome.hasLighterPhoto) R.string.saved_lighter_photo else R.string.saved
    SaveOutcome.Unchanged -> null
    is SaveOutcome.Changed -> when {
        !outcome.isKept -> R.string.saved_not_kept
        outcome.hasLighterPhoto -> R.string.saved_in_history_lighter_photo
        else -> R.string.saved_in_history
    }
}

/** The address that stays the one of this Contact even if Android gives it another id. */
private fun Context.lookupUri(contactId: Long): Uri? =
    Contacts.getLookupUri(contentResolver, ContentUris.withAppendedId(Contacts.CONTENT_URI, contactId))

private fun Context.exists(uri: Uri): Boolean = contentResolver.query(uri, arrayOf(Data._ID), null, null, null)?.use { it.moveToFirst() } == true
