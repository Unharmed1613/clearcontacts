package eu.clearcontacts.app.data

import android.accounts.AccountManager
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import android.provider.ContactsContract
import android.provider.ContactsContract.RawContacts
import android.provider.ContactsContract.RawContacts.DefaultAccount
import android.provider.ContactsContract.RawContacts.DefaultAccount.DefaultAccountAndState
import android.provider.ContactsContract.SimContacts
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.AccountRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser

enum class AccountKind { DEVICE, SIM, SYNCED }

/**
 * An Account as the user sees it. [writable] is false if changes to its Contacts would be lost,
 * [acceptsNew] if no new ones can be stored there right now. [app] is the name of the app behind it, null if unknown.
 * [isPlace] is false if that app only adds its own entries to Contacts instead of keeping them.
 */
data class AccountInfo(
    val ref: AccountRef,
    val kind: AccountKind,
    val label: String,
    val writable: Boolean,
    val acceptsNew: Boolean,
    val app: String? = null,
    val isPlace: Boolean = true,
)

/** Google and Exchange keep Contacts without declaring what can be edited; Android's own contacts app knows them by type, too. */
private fun isKnownPlace(type: String) = type == "com.google" || type.endsWith(".exchange")

/**
 * Whether Accounts of this [type] keep Contacts. That one [uploads] changes is not enough: messengers claim it as well,
 * but have no edit schema, which tells contacts apps what can be edited.
 */
internal fun isContactPlace(type: String, uploads: Boolean, hasEditSchema: Boolean): Boolean =
    uploads && (hasEditSchema || isKnownPlace(type))

/** An Account of an [app] that syncs or holds Contacts; new ones only go where they are kept. */
internal fun syncedAccount(ref: AccountRef, app: String?, uploads: Boolean, hasEditSchema: Boolean, isSignedIn: Boolean): AccountInfo {
    val isPlace = isContactPlace(ref.type.orEmpty(), uploads, hasEditSchema)
    return AccountInfo(ref, AccountKind.SYNCED, ref.name ?: ref.type.orEmpty(), writable = uploads, acceptsNew = isPlace && isSignedIn, app, isPlace)
}

/** The Accounts that Contacts can be stored in. What may not be read counts as not there. */
class Accounts(context: Context) {
    private val context = context.applicationContext
    private val resolver = this.context.contentResolver
    private val manager = AccountManager.get(this.context)

    /** The Device account first, then SIM cards, then everything that syncs or holds Contacts. */
    suspend fun all(): List<AccountInfo> = withContext(Dispatchers.IO) {
        val device = deviceAccount()
        val sims = simAccounts()
        val synced = systemAccounts()
        val uploads = contactSyncTypes()
        val locked = deviceLocked()
        val authenticators = manager.authenticatorTypes.associateBy { it.type }
        val refs = linkedSetOf(device) + sims.keys + synced.filter { it.type in uploads } + accountsWithContacts()
        refs.map { ref ->
            when {
                ref in sims -> AccountInfo(ref, AccountKind.SIM, simLabel(sims, ref), writable = true, acceptsNew = !locked)
                ref == device || isLocal(ref) -> AccountInfo(
                    ref,
                    AccountKind.DEVICE,
                    context.getString(R.string.account_device),
                    writable = true,
                    acceptsNew = ref == device && !locked,
                )
                else -> {
                    val sendsOn = uploads[ref.type] == true
                    val authenticator = authenticators[ref.type]
                    syncedAccount(
                        ref,
                        app = authenticator?.let { readOr(null) { context.packageManager.getText(it.packageName, it.labelId, null)?.toString() } },
                        uploads = sendsOn,
                        hasEditSchema = sendsOn && authenticator != null && hasEditSchema(authenticator.packageName),
                        isSignedIn = ref in synced,
                    )
                }
            }
        }
    }

    /** The icons of the apps behind the Accounts of these [types]; one that cannot be read is left out. */
    suspend fun icons(types: Set<String>): Map<String, Drawable> = withContext(Dispatchers.IO) {
        manager.authenticatorTypes.filter { it.type in types }.mapNotNull { app ->
            readOr(null) { context.packageManager.getDrawable(app.packageName, app.iconId, null) }?.let { app.type to it }
        }.toMap()
    }

    /** Android's default Account for new Contacts; null if none is set or Android does not tell. */
    suspend fun defaultForNew(): AccountRef? = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return@withContext null
        val default = readOr(null) { DefaultAccount.getDefaultAccountForNewContacts(resolver) }
        when (default?.state) {
            DefaultAccountAndState.DEFAULT_ACCOUNT_STATE_LOCAL -> deviceAccount()
            DefaultAccountAndState.DEFAULT_ACCOUNT_STATE_CLOUD, DefaultAccountAndState.DEFAULT_ACCOUNT_STATE_SIM ->
                default.account?.let { AccountRef(it.name, it.type) }
            else -> null
        }
    }

    /** True while Android refuses new Contacts on the device and SIM cards. Asks the provider, so not for the main thread. */
    fun deviceLocked(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && readOr(false) {
        DefaultAccount.getDefaultAccountForNewContacts(resolver).state == DefaultAccountAndState.DEFAULT_ACCOUNT_STATE_CLOUD
    }

    /** What kind of Account [ref] is; null if this phone has no such Account. */
    internal fun kindOf(ref: AccountRef): AccountKind? = when (ref) {
        // Android takes a missing name and type for the device, whatever its account is called.
        AccountRef(null, null), deviceAccount() -> AccountKind.DEVICE
        in simAccounts() -> AccountKind.SIM
        in systemAccounts().map { it.copy(dataSet = ref.dataSet) } -> AccountKind.SYNCED
        else -> null
    }

    /** True if the synced Account [ref] keeps Contacts and sends them back to where it syncs from. */
    internal fun keeps(ref: AccountRef): Boolean {
        val uploads = contactSyncTypes()[ref.type] == true
        return uploads && isContactPlace(ref.type.orEmpty(), uploads, manager.authenticatorTypes.any { it.type == ref.type && hasEditSchema(it.packageName) })
    }

    private fun deviceAccount(): AccountRef =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            AccountRef(RawContacts.getLocalAccountName(context), RawContacts.getLocalAccountType(context))
        } else {
            AccountRef(null, null)
        }

    /** Before Android 11 a phone could not tell the name of its Device account; no app stands behind its type. */
    private fun isLocal(ref: AccountRef): Boolean = ref.type == null ||
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R && manager.authenticatorTypes.none { it.type == ref.type }

    /** SIM accounts with their slot. */
    private fun simAccounts(): Map<AccountRef, Int> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return emptyMap()
        return readOr(emptyList()) { SimContacts.getSimAccounts(resolver) }
            .associate { AccountRef(it.accountName, it.accountType) to it.simSlotIndex }
    }

    private fun simLabel(sims: Map<AccountRef, Int>, ref: AccountRef): String =
        if (sims.size == 1) context.getString(R.string.account_sim) else context.getString(R.string.account_sim_slot, sims.getValue(ref) + 1)

    /** Everything the user is signed in to; Android shows Accounts with Contacts to whoever may read those. */
    private fun systemAccounts(): Set<AccountRef> = manager.accounts.mapTo(linkedSetOf()) { AccountRef(it.name, it.type) }

    /** Account types that sync Contacts, and whether they send changes back. */
    private fun contactSyncTypes(): Map<String, Boolean> = ContentResolver.getSyncAdapterTypes()
        .filter { it.authority == ContactsContract.AUTHORITY }
        .groupBy({ it.accountType }, { it.supportsUploading() })
        .mapValues { (_, uploads) -> uploads.any { it } }

    /** Whether a sync adapter of the app [packageName] tells contacts apps what can be edited. */
    private fun hasEditSchema(packageName: String): Boolean = readOr(false) {
        val packages = context.packageManager
        packages.queryIntentServices(Intent("android.content.SyncAdapter").setPackage(packageName), PackageManager.GET_META_DATA).any { service ->
            service.serviceInfo.loadXmlMetaData(packages, "android.provider.CONTACTS_STRUCTURE")?.use { xml ->
                generateSequence { xml.next() }.takeWhile { it != XmlPullParser.END_DOCUMENT }
                    .any { it == XmlPullParser.START_TAG && xml.name == "EditSchema" }
            } == true
        }
    }

    private fun accountsWithContacts(): Set<AccountRef> = readOr(emptySet()) {
        val columns = arrayOf(RawContacts.ACCOUNT_NAME, RawContacts.ACCOUNT_TYPE, RawContacts.DATA_SET)
        resolver.query(RawContacts.CONTENT_URI, columns, "${RawContacts.DELETED}=0", null, null)?.use { cursor ->
            buildSet { while (cursor.moveToNext()) add(AccountRef(cursor.getString(0), cursor.getString(1), cursor.getString(2))) }
        }.orEmpty()
    }

    /** [read], or [fallback] if the permission is missing or the contacts provider fails. */
    private inline fun <T> readOr(fallback: T, read: () -> T): T = try {
        read()
    } catch (_: RuntimeException) {
        fallback
    }
}
