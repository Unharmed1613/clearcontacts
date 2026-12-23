package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.rowsToMove
import eu.clearcontacts.app.core.titleOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Why a part of a Contact is not moved along. */
enum class Staying {
    /** It is where the others go. */
    THERE_ALREADY,
    READ_ONLY,

    /** It holds nothing but what stays behind; see [eu.clearcontacts.app.core.notCarried]. */
    NOTHING_TO_MOVE,
    PHOTO_UNREADABLE,
    UNREADABLE,
}

/** Which parts of a Contact move, and why the others do not. */
data class MovePlan(val going: List<RawContact>, val staying: List<Pair<RawContact, Staying>>)

/** What moving the Contact with [parts] to [target] means; without a target yet, which parts could be moved at all. */
fun movePlan(parts: List<RawContact>, target: AccountRef?, accounts: List<AccountInfo>, gaps: Map<Long, Gap> = emptyMap()): MovePlan {
    fun reason(raw: RawContact) = when {
        raw.account == target -> Staying.THERE_ALREADY
        accounts.none { it.ref == raw.account && it.writable } -> Staying.READ_ONLY
        raw.rowsToMove.isEmpty() -> Staying.NOTHING_TO_MOVE
        raw.id in gaps -> if (gaps[raw.id] == Gap.PHOTO) Staying.PHOTO_UNREADABLE else Staying.UNREADABLE
        else -> null
    }
    val (going, staying) = parts.map { it to reason(it) }.partition { it.second == null }
    return MovePlan(going.map { it.first }, staying.mapNotNull { (raw, reason) -> reason?.let { raw to it } })
}

/** Those of [accounts] that something of the Contact with [parts] could move to, also if they take no new Contacts right now or are a SIM card, which has to be said. */
fun moveTargets(parts: List<RawContact>, accounts: List<AccountInfo>, gaps: Map<Long, Gap> = emptyMap()): List<AccountInfo> =
    accounts.filter { movePlan(parts, it.ref, accounts, gaps).going.isNotEmpty() }

/** Where a move stands. Those that are no data class are compared by reference: each preview is its own. */
sealed interface MoveState {
    data object Idle : MoveState

    /** The Contact is being read. */
    class Reading(internal val job: Job) : MoveState

    /** The Contact [isGone], or it cannot be read right now. */
    class Unusable(val isGone: Boolean) : MoveState

    /** Waits for the user to choose an Account for the Contact with these [parts], of which those in [gaps] cannot be read as a whole. [title] is what the one is called that it was opened for. */
    class Preview(val title: String, val parts: List<RawContact>, val accounts: List<AccountInfo>, val gaps: Map<Long, Gap> = emptyMap()) : MoveState

    /** [total] parts of the Contact called [title] are being moved; [tried] is null while the Safety copy is being made. */
    data class Running(val title: String, val total: Int, val tried: Int? = null, val stopping: Boolean = false) : MoveState

    /** Stays until the user has seen it. A failure has the meaning that it has for [BulkActions.move]. */
    class Finished(val title: String, val total: Int, val result: Result<BulkResult>) : MoveState
}

/** The one move there can be at a time, from the preview to the result. It outlives the screens in [scope]. */
class Moves(
    private val scope: CoroutineScope,
    private val phone: MoveAccess,
    private val bulk: BulkActions,
    private val onProblem: (String, Exception) -> Unit = ::logProblem,
) {
    private val mutableState = MutableStateFlow<MoveState>(MoveState.Idle)
    val state: StateFlow<MoveState> = mutableState.asStateFlow()

    private val stop = MutableStateFlow(false)

    /** Reads the Contact that the Raw contact [rawId] belongs to. False if a move is running or its result has not been [close]d. */
    fun open(rawId: Long): Boolean {
        lateinit var reading: MoveState.Reading
        reading = MoveState.Reading(scope.launch(start = CoroutineStart.LAZY) { mutableState.compareAndSet(reading, read(rawId)) })
        val before = mutableState.getAndUpdate { if (it.isReplaceable) reading else it }
        if (!before.isReplaceable) {
            reading.job.cancel()
            return false
        }
        (before as? MoveState.Reading)?.job?.cancel()
        reading.job.start()
        return true
    }

    private val MoveState.isReplaceable get() = this !is MoveState.Running && this !is MoveState.Finished

    private suspend fun read(rawId: Long): MoveState = try {
        val parts = phone.parts(rawId)
        // Without that one the others may be somebody else.
        val opened = parts?.raws?.firstOrNull { it.id == rawId }
        if (opened == null) MoveState.Unusable(isGone = true) else MoveState.Preview(titleOf(opened.rows).orEmpty(), parts.raws, phone.accounts(), parts.gaps)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onProblem("Reading a contact to move failed", e)
        MoveState.Unusable(isGone = false)
    }

    /** Moves the Contact of [preview] to [target]. False if that is not possible or not what is waiting any more, such as after a second tap. */
    fun start(preview: MoveState.Preview, target: AccountRef): Boolean {
        if (preview.accounts.none { it.ref == target && it.acceptsNew && it.kind != AccountKind.SIM }) return false
        val going = movePlan(preview.parts, target, preview.accounts, preview.gaps).going
        if (going.isEmpty() || !mutableState.compareAndSet(preview, MoveState.Running(preview.title, going.size))) return false
        stop.value = false
        scope.launch {
            val result = bulk.move(going, target, stop) { tried -> updateRunning { it.copy(tried = tried) } }
            mutableState.value = MoveState.Finished(preview.title, going.size, result)
        }
        return true
    }

    /** Ends a running move before the next part. */
    fun stop() {
        updateRunning { it.copy(stopping = true) }
        if (mutableState.value is MoveState.Running) stop.value = true
    }

    private fun updateRunning(change: (MoveState.Running) -> MoveState.Running) = mutableState.update { if (it is MoveState.Running) change(it) else it }

    /** The user is done with [seen]. A running move goes on. */
    fun close(seen: MoveState) {
        if (seen !is MoveState.Running && mutableState.compareAndSet(seen, MoveState.Idle)) (seen as? MoveState.Reading)?.job?.cancel()
    }
}
