package eu.clearcontacts.app.ui.contact

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.phoneValue
import java.net.URLEncoder

/** A one-tap way to reach a Contact. */
enum class QuickAction { CALL, MESSAGE, EMAIL, ROUTE }

/**
 * What each Quick action can reach, as written in the Contact: the primary value first and
 * duplicates only once. Actions without a target are missing. [countryCode] is the one that a
 * leading 0 in phone numbers stands for.
 */
fun quickTargets(contact: Contact, countryCode: String): Map<QuickAction, List<String>> {
    val numbers = targets(contact.phones) { phoneValue(it, countryCode) }
    return mapOf(
        QuickAction.CALL to numbers,
        QuickAction.MESSAGE to numbers,
        QuickAction.EMAIL to targets(contact.emails) { it.trim().lowercase() },
        QuickAction.ROUTE to targets(contact.addresses) { oneLine(it).lowercase() },
    ).filterValues { it.isNotEmpty() }
}

private fun targets(rows: List<DataRow>, key: (String) -> String): List<String> =
    rows.sortedByDescending { it.isPrimary }.mapNotNull { it.values[1] }.filter { it.isNotBlank() }.distinctBy(key)

/** Postal addresses are stored with line breaks. */
private fun oneLine(address: String): String =
    address.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ")

/** The address under which other apps open [target]. */
fun intentUri(action: QuickAction, target: String): String = when (action) {
    QuickAction.CALL -> "tel:" + encoded(target, keep = '+')
    QuickAction.MESSAGE -> "smsto:" + encoded(target, keep = '+')
    QuickAction.EMAIL -> "mailto:" + encoded(target, keep = '@')
    QuickAction.ROUTE -> "geo:0,0?q=" + encoded(oneLine(target))
}

/** Percent-encoded; [keep] is a character that has its plain meaning in the address. */
private fun encoded(text: String, keep: Char? = null): String {
    // URLEncoder is made for forms, where a space becomes "+".
    val encoded = URLEncoder.encode(text.trim(), "UTF-8").replace("+", "%20")
    return if (keep == null) encoded else encoded.replace("%%%02X".format(keep.code), keep.toString())
}

/** Opens [target] in the phone's app for [action]; false if there is none. */
fun openQuickAction(context: Context, action: QuickAction, target: String): Boolean {
    val intentAction = when (action) {
        // Only shows the number; the user places the call.
        QuickAction.CALL -> Intent.ACTION_DIAL
        QuickAction.MESSAGE, QuickAction.EMAIL -> Intent.ACTION_SENDTO
        QuickAction.ROUTE -> Intent.ACTION_VIEW
    }
    return context.open(Intent(intentAction, intentUri(action, target).toUri()))
}

/** Starts [intent] in another app; false if there is none for it. */
fun Context.open(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    // The app that would answer does not let others in.
    false
}
