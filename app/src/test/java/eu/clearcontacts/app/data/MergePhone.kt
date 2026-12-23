package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.CallOptions
import eu.clearcontacts.app.core.Card
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MergePlan
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.mergedCalls
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.flowOf

/** A phone with contacts in memory that can be merged, and with real Safety copies in [dir]. */
class MergePhone(dir: File, scope: CoroutineScope) : MergeAccess {
    val account = AccountRef("me", "com.google")
    val raws = sortedMapOf<Long, RawContact>()

    /** Linked Raw contacts have the same Contact; the others have one of their own. */
    private val contactOf = mutableMapOf<Long, Long>()
    private var nextId = 1L
    val log = mutableListOf<String>()
    val kept = mutableListOf<List<SafetyCopy>>()

    /** Steps in which something can happen elsewhere. */
    var afterReadForCopy: suspend () -> Unit = {}
    var afterCopy: suspend () -> Unit = {}
    var beforeWrite: suspend () -> Unit = {}
    var afterWrite: suspend () -> Unit = {}

    var isFull = false

    /** The name of the copy that a restore was cut off with. */
    var cutOffCopy: String? = null

    /** Every row is locked, which is only seen by whoever reads for merging. */
    var locksRows = false
    var knowsLocks = true
    var isUnreadable = false
    var writeResult: WriteResult? = null
    var hiddenAccounts = emptySet<String>()

    /** Accounts can be called something else in another language. */
    var accountLabel = "me"

    val pendingDelete = PendingDelete(scope) { ids ->
        log += "delete $ids"
        raws -= ids.toSet()
        WriteResult.Done(ids.first())
    }
    val copies = SafetyCopies(
        dir,
        load = {
            if (isFull) throw IOException("full")
            contacts().also { afterReadForCopy() }
        },
        withThumbnails = { it }, fullPhoto = { null }, onProblem = { _, _ -> },
    )
    val pairs = Pairs(
        load = { id ->
            when {
                isUnreadable -> ContactRead.Failed
                else -> contacts().firstOrNull { contact -> contact.raws.any { it.id == id } }?.let(ContactRead::Found) ?: ContactRead.Gone
            }
        },
        forMerging = { raw -> if (locksRows) raw.copy(rows = raw.rows.map { it.copy(isReadOnly = true) }) else raw.copy(knowsLocks = knowsLocks) },
        accounts = { listOf(AccountInfo(account, AccountKind.SYNCED, accountLabel, writable = true, acceptsNew = true)) },
        hidden = { pendingDelete.hidden.value },
        countryCode = { "49" },
        hiddenAccounts = { hiddenAccounts },
        onProblem = { _, _ -> },
    )
    val bulk = BulkActions(
        makeCopy = { reason, onRead ->
            copies.add(reason, onRead).also {
                log += if (it.isSuccess) "copy" else "no copy"
                afterCopy()
            }
        },
        create = { _, _, _ -> WriteResult.Done(0) },
        takesNew = { true },
        phone = FakePhone(),
        merging = this, moving = FakePhone(),
        onProblem = { _, _ -> },
        tidyUp = { unneeded, keep ->
            kept += keep.toList()
            copies.tidyUp(unneeded, keep)
        },
        cutOffCopy = { copies.named(cutOffCopy) },
    )

    /** Another Bulk change, of which nothing is seen but its Safety copy. */
    suspend fun importOne() = bulk.import(flowOf(Card(listOf(name("Neu")), null)), account) {}.getOrThrow()

    fun row(mimeType: String, vararg values: Pair<Int, String>) = DataRow(nextId++, mimeType, mapOf(*values))
    fun name(name: String) = row(MimeTypes.NAME, 1 to name)
    fun phone(number: String) = row(MimeTypes.PHONE, 1 to number)

    fun add(vararg rows: DataRow, calls: CallOptions = CallOptions()): Long {
        val id = nextId++
        raws[id] = RawContact(id, account, null, 1, false, rows.toList(), calls)
        contactOf[id] = id
        return id
    }

    /** What another app or a sync does. */
    fun edit(id: Long, change: (RawContact) -> RawContact) {
        raws[id] = change(raws.getValue(id)).let { it.copy(version = it.version + 1) }
    }

    /** What possibly does not raise the version. */
    fun editSilently(id: Long, change: (RawContact) -> RawContact) {
        raws[id] = change(raws.getValue(id))
    }

    fun link(a: Long, b: Long) {
        contactOf[a] = contactOf.getValue(b)
    }

    private fun contacts() = raws.values.groupBy { contactOf.getValue(it.id) }.map { (id, raws) -> Contact(id, "", null, null, null, raws) }

    suspend fun plan(a: Long, b: Long): MergePlan = (pairs.read(a, b) as PairRead.Found).plan!!
    suspend fun mergeTwo(a: Long, b: Long, session: CleanupSession) = bulk.merge(plan(a, b), emptyMap(), session)

    override suspend fun check(plan: MergePlan) = pairs.check(plan)
    override suspend fun read(rawId: Long) = pairs.raw(rawId)
    override suspend fun protect(rawIds: Set<Long>, block: suspend () -> WriteResult) = pendingDelete.protect(rawIds, block)

    override suspend fun merge(keep: RawContact, changes: List<RowChange>, remove: RawContact): WriteResult {
        beforeWrite()
        writeResult?.let { return it }
        if (listOf(keep, remove).any { raws[it.id]?.version != it.version }) return WriteResult.Conflict
        log += "merge ${remove.id} into ${keep.id}"
        val rows = changes.fold(raws.getValue(keep.id).rows) { rows, change ->
            when (change) {
                // As Android adds the international form to a number.
                is RowChange.Insert -> rows + change.row.copy(id = nextId++).let { if (it.mimeType == MimeTypes.PHONE) it.copy(values = it.values + (4 to "+49")) else it }
                is RowChange.Update -> rows.map { if (it.id == change.row.id) change.row else it }
                is RowChange.Delete -> rows.filter { it.id != change.rowId }
            }
        }
        raws[keep.id] = keep.copy(rows = rows, starred = keep.starred || remove.starred, calls = mergedCalls(keep, remove), version = keep.version + 2)
        raws -= remove.id
        afterWrite()
        return WriteResult.Done(keep.id)
    }
}
