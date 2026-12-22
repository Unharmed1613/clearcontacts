package eu.clearcontacts.app

import android.accounts.Account
import android.accounts.AccountManager
import android.content.ContentUris
import android.provider.ContactsContract
import android.provider.ContactsContract.RawContacts
import androidx.test.platform.app.InstrumentationRegistry
import eu.clearcontacts.app.core.AccountRef

/** Accounts of the tests' own types, which only exist while the test package is installed. No other account is touched. */
object TestAccounts {
    /** Sends changes on, or so its sync adapter claims. */
    val syncing = AccountRef("ZZ Test", "eu.clearcontacts.test.syncing")

    /** Has no sync adapter. */
    val silent = AccountRef("ZZ Test", "eu.clearcontacts.test.silent")

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val manager get() = AccountManager.get(context)
    private val AccountRef.android get() = Account(name!!, type!!)

    fun add() = listOf(syncing, silent).forEach { check(manager.addAccountExplicitly(it.android, null, null)) { "The test account cannot be added" } }

    /** Removes both, and first the contacts in them, of which all are the tests' own. */
    fun remove() = listOf(syncing, silent).forEach { ref ->
        val uri = RawContacts.CONTENT_URI.buildUpon().appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true").build()
        rawIds(ref, withDeleted = true).forEach { context.contentResolver.delete(ContentUris.withAppendedId(uri, it), null, null) }
        if (ref.android in manager.getAccountsByType(ref.type)) check(manager.removeAccountExplicitly(ref.android)) { "The test account cannot be removed" }
    }

    /** The Raw contacts in [ref], also those that wait for a sync to be deleted for good if [withDeleted]. */
    fun rawIds(ref: AccountRef, withDeleted: Boolean = false): List<Long> = context.contentResolver.query(
        RawContacts.CONTENT_URI,
        arrayOf(RawContacts._ID),
        "${RawContacts.ACCOUNT_NAME}=? AND ${RawContacts.ACCOUNT_TYPE}=?" + if (withDeleted) "" else " AND ${RawContacts.DELETED}=0",
        arrayOf(ref.name, ref.type),
        null,
    )!!.use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) } }
}
