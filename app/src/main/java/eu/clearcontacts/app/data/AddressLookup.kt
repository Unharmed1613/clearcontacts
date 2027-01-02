package eu.clearcontacts.app.data

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import eu.clearcontacts.app.core.FoundAddress
import eu.clearcontacts.app.core.townBefore
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** At most this many addresses are offered. */
const val MAX_FOUND = 5

/** Looks for addresses online. Only to be asked if the user has agreed and taps on the button. */
interface AddressLookup {
    /** Whether the phone has a service for it at all. */
    val isAvailable: Boolean

    /** The addresses that fit [query]; null if it could not be asked, such as without a connection. */
    suspend fun find(query: String): List<FoundAddress>?
}

/** Asks the address service of the phone, which is Google's on most of them. Never logs what is looked for. */
class AndroidAddressLookup(private val context: Context) : AddressLookup {
    override val isAvailable: Boolean get() = Geocoder.isPresent()

    override suspend fun find(query: String): List<FoundAddress>? = suspendCancellableCoroutine { waiting ->
        val geocoder = Geocoder(context, context.resources.configuration.locales[0])
        fun answer(found: List<Address>?) {
            if (waiting.isActive) waiting.resume(found?.map { it.toFound() })
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                geocoder.getFromLocationName(query, MAX_FOUND, object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: List<Address>) = answer(addresses)
                    override fun onError(errorMessage: String?) = answer(null)
                })
            } catch (_: Exception) {
                answer(null)
            }
        } else {
            // On a thread of its own, because it cannot be cut off once it waits for the service.
            thread {
                @Suppress("DEPRECATION")
                answer(try { geocoder.getFromLocationName(query, MAX_FOUND).orEmpty() } catch (_: Exception) { null })
            }
        }
    }
}

private fun Address.toFound(): FoundAddress {
    val text = (0..maxAddressLineIndex).mapNotNull { getAddressLine(it) }.joinToString("\n")
    return FoundAddress(
        street = thoroughfare.orEmpty().trim(),
        houseNumber = subThoroughfare.orEmpty().trim(),
        postcode = postalCode.orEmpty().trim(),
        city = (locality ?: townBefore(postalCode.orEmpty().trim(), text) ?: subAdminArea).orEmpty().trim(),
        region = adminArea.orEmpty().trim(),
        country = countryName.orEmpty().trim(),
        text = text,
    )
}
