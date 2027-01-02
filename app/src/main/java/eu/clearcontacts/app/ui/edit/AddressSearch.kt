package eu.clearcontacts.app.ui.edit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.clearcontacts.app.core.AddressParts
import eu.clearcontacts.app.core.FoundAddress
import eu.clearcontacts.app.core.query
import eu.clearcontacts.app.core.with
import eu.clearcontacts.app.data.AddressLookup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What there is to show below the street of one address. */
sealed interface AddressHelp {
    data object None : AddressHelp

    /** Whether the user wants to look for addresses online at all. */
    data object Ask : AddressHelp
    data object Offer : AddressHelp
    data object Searching : AddressHelp
    data class Found(val addresses: List<FoundAddress>) : AddressHelp
    data object NotFound : AddressHelp
    data object Failed : AddressHelp

    /** An address was taken over, and [before] is what was typed. */
    data class Taken(val before: AddressParts) : AddressHelp
}

/**
 * The search for addresses in the form of a contact. Nothing is sent before the user has agreed and taps on the button, and
 * then only the address. What came of a search counts only as long as the address is as it was: see [help].
 */
class AddressSearch(
    private val scope: CoroutineScope,
    private val lookup: AddressLookup,
    choice: Flow<Boolean?>,
    private val choose: (Boolean) -> Unit,
) {
    private val isAvailable = lookup.isAvailable

    /** Known once it is read; only then it can be told that there is no answer yet. */
    private var isRead by mutableStateOf(false)
    private var isAllowed by mutableStateOf<Boolean?>(null)

    /** The address in which the user has begun to type without having answered yet. */
    private var askingIn by mutableStateOf<Long?>(null)

    /** [help] for the address [rowId] as long as it is [parts]. */
    private data class Result(val rowId: Long, val parts: AddressParts, val help: AddressHelp)

    private var result by mutableStateOf<Result?>(null)
    private var search: Job? = null

    init {
        if (isAvailable) scope.launch {
            choice.collect {
                isAllowed = it
                isRead = true
            }
        }
    }

    /** What to show for the address [rowId], which is [parts] right now. */
    fun help(rowId: Long, parts: AddressParts): AddressHelp = when {
        !isAvailable || !isRead -> AddressHelp.None
        isAllowed == null -> if (askingIn == rowId) AddressHelp.Ask else AddressHelp.None
        isAllowed == false -> AddressHelp.None
        else -> result?.takeIf { it.rowId == rowId && it.parts == parts }?.help
            ?: if (parts.street.isBlank()) AddressHelp.None else AddressHelp.Offer
    }

    /** The user has typed in the address [rowId]. */
    fun typed(rowId: Long) {
        if (isAllowed == null) askingIn = rowId
    }

    fun answer(isWanted: Boolean) {
        isAllowed = isWanted
        choose(isWanted)
    }

    fun search(rowId: Long, parts: AddressParts) {
        if (isAllowed != true || parts.street.isBlank()) return
        search?.cancel()
        result = Result(rowId, parts, AddressHelp.Searching)
        search = scope.launch {
            val found = withTimeoutOrNull(TIMEOUT_MILLIS) { lookup.find(parts.query) }?.filter { it.text.isNotBlank() }?.distinctBy { parts.with(it) }
            result = Result(
                rowId, parts,
                when {
                    found == null -> AddressHelp.Failed
                    found.isEmpty() -> AddressHelp.NotFound
                    else -> AddressHelp.Found(found)
                },
            )
        }
    }

    /** [parts] of the address [rowId], completed by [found]. */
    fun take(rowId: Long, parts: AddressParts, found: FoundAddress): AddressParts =
        parts.with(found).also { result = Result(rowId, it, AddressHelp.Taken(parts)) }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
    }
}
