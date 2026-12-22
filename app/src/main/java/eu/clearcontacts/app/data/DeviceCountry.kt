package eu.clearcontacts.app.data

import android.content.Context
import android.telephony.TelephonyManager
import eu.clearcontacts.app.core.countryCodeOf
import eu.clearcontacts.app.core.homeRegion
import java.util.Locale

/**
 * The country code that a leading 0 stands for in the phone's own numbers. Not from the network,
 * which is a foreign one when roaming.
 */
fun deviceCountryCode(context: Context): String {
    val simRegion = try {
        context.getSystemService(TelephonyManager::class.java)?.simCountryIso
    } catch (_: UnsupportedOperationException) {
        // Newer Android versions refuse on devices without a SIM slot.
        null
    }
    return countryCodeOf(homeRegion(simRegion, Locale.getDefault().country))
}
