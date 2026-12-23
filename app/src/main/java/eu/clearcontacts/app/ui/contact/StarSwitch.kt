package eu.clearcontacts.app.ui.contact

import eu.clearcontacts.app.data.WriteResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/**
 * What the user makes of the star of a Contact. [write] changes it, [read] tells what it is after that, or null if that is not
 * known, and [awaitShown] returns once the screen has read it like that itself.
 */
class StarSwitch(
    private val write: suspend (Boolean) -> WriteResult,
    private val read: suspend () -> Boolean?,
    private val awaitShown: suspend (Boolean) -> Unit,
) {
    private val mutableWish = MutableStateFlow<Boolean?>(null)

    /** What the star is to be; null as soon as the Contact itself tells. */
    val wish: StateFlow<Boolean?> = mutableWish.asStateFlow()

    /** The other way round from now on; the Contact has it as [current]. True if [run] has to be called for it, false if it goes on already. */
    fun tap(current: Boolean): Boolean = mutableWish.getAndUpdate { !(it ?: current) } == null

    /** Writes until the phone has what the last tap has asked for. False if it does not take it. */
    suspend fun run(): Boolean {
        while (true) {
            val star = mutableWish.value ?: return true
            val isWritten = write(star) is WriteResult.Done
            // Android ignores it for some Accounts, without a word.
            val isTaken = isWritten && read().let { it == null || it == star }
            if (mutableWish.value != star && isWritten) continue
            if (!isTaken) {
                mutableWish.value = null
                return false
            }
            awaitShown(star)
            if (mutableWish.compareAndSet(star, null)) return true
        }
    }
}
