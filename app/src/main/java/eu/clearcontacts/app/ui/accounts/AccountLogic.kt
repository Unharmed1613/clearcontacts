package eu.clearcontacts.app.ui.accounts

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.AccountKind

/** Why an Account takes no new Contacts. */
enum class Refusal {
    /** Android takes new Contacts only in its default Account right now. */
    LOCKED,
    READ_ONLY,

    /** Nobody can check what the card has really saved, so the original must not be deleted for it. */
    SIM,
}

/** Where a new Contact goes: the [chosen] Account, else Android's [default] one; null if the user has to be asked. */
fun accountForNew(chosen: AccountRef?, default: AccountRef?, accounts: List<AccountInfo>): AccountInfo? =
    listOfNotNull(chosen, default).firstNotNullOfOrNull { ref -> accounts.firstOrNull { it.ref == ref && it.acceptsNew } }

/** Whether [used] stands in for the Account [chosen] by the user, who has to be told. */
fun standsIn(used: AccountRef?, chosen: AccountRef?): Boolean = used != null && chosen != null && used != chosen

/** Why [account], one of [accounts], takes no new Contacts, or none that are moved there if this [isMove]; null if it does. */
fun refusal(account: AccountInfo, accounts: List<AccountInfo>, isMove: Boolean = false): Refusal? = when {
    isMove && account.kind == AccountKind.SIM -> Refusal.SIM
    account.acceptsNew -> null
    account.kind != AccountKind.SYNCED && accounts.none { it.kind == AccountKind.DEVICE && it.acceptsNew } -> Refusal.LOCKED
    else -> Refusal.READ_ONLY
}

/** The parts of a Contact that can be edited. */
fun writableParts(raws: List<RawContact>, accounts: List<AccountInfo>): List<RawContact> =
    raws.filter { raw -> accounts.any { it.ref == raw.account && it.writable } }

/** What an Account is called on the screen that lists them; [detail] tells apart several of one app. */
data class AccountLines(val title: String, val detail: String?)

fun accountLines(account: AccountInfo): AccountLines {
    val title = account.app?.takeIf { it.isNotBlank() } ?: account.label
    return AccountLines(title, account.label.takeIf { it != title })
}

/** [places] keep Contacts, [apps] only add their own entries to them. */
data class AccountGroups(val places: List<AccountInfo>, val apps: List<AccountInfo>)

fun accountGroups(accounts: List<AccountInfo>): AccountGroups =
    accounts.partition { it.isPlace }.let { (places, apps) -> AccountGroups(places, apps) }
