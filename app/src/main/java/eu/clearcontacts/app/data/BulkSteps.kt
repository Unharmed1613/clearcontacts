package eu.clearcontacts.app.data

import kotlinx.coroutines.CancellationException

/** How writing one Contact ended, and what it had to do without. */
internal data class Written(
    val result: WriteResult,
    val hasLostPhoto: Boolean = false,
    val hasLostLink: Boolean = false,
    val hasNewPhoto: Boolean = false,
    val isLinkedToo: Boolean = false,
    val isMaybeLinked: Boolean = false,
    val hasLostDefault: Boolean = false,
    val isTwice: Boolean = false,
    val isMaybeTwice: Boolean = false,
    /** The titles of the namesakes and linked parts that have lost a default mark. */
    val othersWithoutDefault: List<String> = emptyList(),
)

/** What several kinds of Bulk changes have in common when they write one Contact. */
internal class BulkSteps(private val phone: RestoreAccess, private val onProblem: (String, Exception) -> Unit) {
    suspend fun attempt(write: suspend () -> WriteResult): WriteResult = try {
        write()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        WriteResult.Failed(e)
    }

    /** What [block] gives, or null after a problem that is not worth more than being logged as [problem]. */
    suspend fun <T : Any> carefully(problem: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onProblem(problem, e)
        null
    }

    /**
     * Android links a new Raw contact by itself with one of the same name and number, who can be somebody else. Separates
     * [own] from those that [pick] chooses among all it is linked with. True if one of them may still be linked with it.
     */
    suspend fun separateFromNamesakes(own: Long, pick: suspend (with: Set<Long>) -> Set<Long>): Boolean {
        var isLinked = false
        val result = attempt {
            val apart = pick(phone.linkedWith(own) - own)
            isLinked = apart.isNotEmpty()
            if (!isLinked) return@attempt WriteResult.Done(own)
            val separated = phone.separate(own, apart)
            if (separated is WriteResult.Done && phone.linkedWith(own).none { it in apart }) isLinked = false
            separated
        }
        if (result is WriteResult.Failed) onProblem("Separating a contact from a namesake failed", result.cause)
        // Without an answer, nobody knows.
        return isLinked || result !is WriteResult.Done
    }

    /** The photo of the Raw contact [rawId] was made from the one with [hash]. */
    suspend fun remember(rawId: Long, hash: String) {
        carefully("Reading a photo that was just written failed") { phone.photoWritten(rawId, hash) }
    }
}
