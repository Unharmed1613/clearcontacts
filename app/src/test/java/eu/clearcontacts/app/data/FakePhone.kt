package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.CallOptions
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.PhotoHash
import eu.clearcontacts.app.core.PictureSize
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.core.SafetyCard
import eu.clearcontacts.app.core.VCards
import eu.clearcontacts.app.core.matchCards
import eu.clearcontacts.app.core.photoHash
import eu.clearcontacts.app.core.restoreDiff
import eu.clearcontacts.app.core.shownPhoto
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow

/** A phone with contacts in memory, which behaves like Android as far as restoring and moving are concerned. */
class FakePhone : RestoreAccess, MoveAccess {
    val device = AccountRef(null, null)
    val cloud = AccountRef("me@example.org", "com.example")
    val readOnly = AccountRef("read", "com.readonly")
    val copy = SafetyCopy(File(Files.createTempDirectory("phone").toFile().also { it.deleteOnExit() }, "copy").also { it.createNewFile(); it.deleteOnExit() }, Instant.EPOCH, Reason.IMPORT, 1)

    var isLocked = false
    var separateResult: WriteResult? = null

    /** Whom [separate] works for; the others fail. */
    var separateOnly: (Long) -> Boolean = { true }

    /** How many Raw contacts [separate] manages before it fails, or null if it always works. */
    var separationsUntilFailure: Int? = null
    val unreadablePhotos = mutableSetOf<Long>()
    private val originsFile = File.createTempFile("origins", null).also { it.deleteOnExit() }
    private var origins = PhotoOrigins(originsFile)

    /** The app is started anew. */
    fun restartApp() {
        origins = PhotoOrigins(originsFile)
    }

    val log = mutableListOf<String>()

    /** Raw contacts, and which Contact each belongs to. */
    val raws = linkedMapOf<Long, RawContact>()
    val contactOf = mutableMapOf<Long, Long>()

    /** Pairs of Raw contacts with Android's mark "keep separate". */
    private val apart = mutableSetOf<Set<Long>>()
    private var nextId = 1L

    /** What the copy holds; see [takeCopy]. */
    var cards = emptyList<SafetyCard>()
    var photosInCopy = emptyMap<Int, ByteArray>()
    var photoFlow: ((Set<Int>) -> Flow<Pair<Int, ByteArray>>)? = null
    var compareProblem: Exception? = null
    var updateResult: (RawContact, List<RowChange>) -> WriteResult? = { _, _ -> null }
    var createResult: (List<DataRow>) -> WriteResult? = { null }
    var linkResult: WriteResult? = null

    // --- What can go wrong when moving ---

    /** What happens as soon as a Raw contact, which is given, was created. */
    var afterCreate: (Long) -> Unit = {}
    var readProblem: (Long) -> Exception? = { null }
    var existsProblem: Exception? = null
    var deleteResult: (RawContact) -> WriteResult? = { null }
    var removeResult: WriteResult? = null
    val hidden = mutableSetOf<Long>()
    val protected = mutableSetOf<Long>()
    val moved = mutableMapOf<Long, Long>()
    val gaps = mutableMapOf<Long, Gap>()
    val unfinished = UnfinishedMoves(File.createTempFile("moves", null).also { it.deleteOnExit() })

    var moreAccounts = emptyList<AccountInfo>()

    val accounts
        get() = listOf(
            AccountInfo(device, AccountKind.DEVICE, "Device", writable = true, acceptsNew = !isLocked),
            AccountInfo(cloud, AccountKind.SYNCED, "me", writable = true, acceptsNew = true),
            AccountInfo(readOnly, AccountKind.SYNCED, "read", writable = false, acceptsNew = false),
        ) + moreAccounts

    fun name(name: String) = DataRow(0, MimeTypes.NAME, mapOf(1 to name))
    fun phone(number: String) = DataRow(0, MimeTypes.PHONE, mapOf(1 to number, 2 to "2"))
    fun photo(seed: Int) = DataRow(0, MimeTypes.PHOTO, emptyMap(), blob = byteArrayOf(-1, -40, -1, -32) + ByteArray(50) { (it * seed).toByte() })

    fun add(vararg rows: DataRow, account: AccountRef = device, starred: Boolean = false): Long {
        val id = nextId++
        raws[id] = RawContact(id, account, null, 1, starred, rows.map { it.copy(id = nextId++) })
        contactOf[id] = id
        return id
    }

    fun edit(id: Long, change: (RawContact) -> RawContact) {
        raws[id] = change(raws.getValue(id)).let { it.copy(version = it.version + 1) }
    }

    fun setNumber(id: Long, number: String) =
        edit(id) { raw -> raw.copy(rows = raw.rows.map { if (it.mimeType == MimeTypes.PHONE) it.copy(values = it.values + (1 to number)) else it }) }

    fun join(vararg ids: Long) = ids.forEach { contactOf[it] = contactOf.getValue(ids.first()) }

    /** Marks those of [ids] that belong to different Contacts, as separating them does. */
    fun keepApart(vararg ids: Long) {
        for (a in ids) for (b in ids) if (contactOf[a] != contactOf[b]) apart += setOf(a, b)
    }

    fun number(id: Long) = raws.getValue(id).rows.firstOrNull { it.mimeType == MimeTypes.PHONE }?.values?.get(1)
    fun names() = raws.values.map { raw -> raw.rows.first { it.mimeType == MimeTypes.NAME }.values.getValue(1) }

    fun contacts() = raws.values.groupBy { contactOf.getValue(it.id) }.map { (id, raws) -> Contact(id, "", null, null, null, raws) }
    private suspend fun photoOf(raw: RawContact) = if (raw.shownPhoto == null) emptyMap() else mapOf(raw.id to photo(raw))

    /**
     * What Android does with the default marks of several contacts that become one, as far as known: two for the same kind
     * cancel each other out, which counts as an edit.
     */
    private fun clearDefaults(rawIds: Collection<Long>) {
        val marked = rawIds.flatMap { id -> raws.getValue(id).rows.filter { it.isSuperPrimary }.map { id to it.mimeType } }
        val conflicts = marked.groupBy({ it.second }, { it.first }).filterValues { it.toSet().size > 1 }
        for ((mimeType, ids) in conflicts) for (id in ids.toSet()) unmark(id, mimeType)
    }

    private fun unmark(id: Long, mimeType: String) =
        edit(id) { raw -> raw.copy(rows = raw.rows.map { if (it.mimeType == mimeType) it.copy(isSuperPrimary = false) else it }) }

    /** Android never stores the bytes it gets, and no app can lock a row. */
    private fun stored(row: DataRow) = (if (row.blob == null) row else row.copy(blob = row.blob + 7)).copy(isReadOnly = false)

    /** Remembers all contacts as they are now. */
    fun takeCopy() {
        val out = ByteArrayOutputStream()
        contacts().forEach { contact -> VCards.write(contact.raws, out, withMeta = true, linkGroup = { if (contact.raws.size > 1) "${contact.id}" else null }) }
        val read = VCards.read(out.toByteArray().inputStream()).cards
        val photos = read.map { card -> card.rows.firstOrNull { it.mimeType == MimeTypes.PHOTO }?.blob }
        cards = read.mapIndexed { index, card -> SafetyCard(card.copy(rows = card.rows.filter { it.mimeType != MimeTypes.PHOTO }), photos[index]?.photoHash()) }
        photosInCopy = photos.withIndex().filter { it.value != null }.associate { it.index to it.value!! }
    }

    override suspend fun compare(copy: SafetyCopy, withPhotos: Boolean): Comparison {
        compareProblem?.let { throw it }
        val contacts = contacts()
        val photos = raws.values.fold(emptyMap<Long, PhotoHash?>()) { all, raw -> all + photoOf(raw).mapValues { if (withPhotos) it.value else null } }
        return Comparison(cards, 0, restoreDiff(cards, contacts, matchCards(cards, raws.values.toList(), "49"), photos), accounts, contacts.map { contact -> contact.raws.map { it.id }.toSet() })
    }

    /** The connection to Android's contacts is down, except for writing. */
    var deadProblem: Exception? = null

    private fun <T> alive(value: T): T = deadProblem?.let { throw it } ?: value

    override suspend fun heads() = alive(raws.keys.associateWith { Head(contactOf.getValue(it), titleOf(it)) })
    override suspend fun load(rawId: Long) = alive(raws[rawId])
    override suspend fun photo(raw: RawContact): PhotoHash? = raw.shownPhoto?.blob?.takeIf { raw.id !in unreadablePhotos }?.photoHash()?.let { PhotoHash(it, origins.of(it)) }
    override suspend fun linkedWith(rawId: Long): Set<Long> = alive(contactOf[rawId]?.let { own -> raws.keys.filter { contactOf[it] == own }.toSet() }.orEmpty())
    override fun photos(copy: SafetyCopy, indexes: Set<Int>) = photoFlow?.invoke(indexes) ?: photosInCopy.filterKeys { it in indexes }.toList().sortedBy { it.first }.asFlow()

    /**
     * Links the new Raw contact [id] with everybody of the same name and number, whatever the Account, as Android does by
     * itself. That links those with each other, too, unless one of them is marked to be kept separate from another.
     */
    private fun linkWithNamesakes(id: Long) {
        fun values(raw: RawContact, mimeType: String) = raw.rows.filter { it.mimeType == mimeType }.mapNotNull { it.values[1] }
        val own = raws.getValue(id)
        val namesakes = raws.values.filter { other ->
            other.id != id && listOf(MimeTypes.NAME, MimeTypes.PHONE).all { kind -> values(other, kind).any { it in values(own, kind) } }
        }
        for (namesake in namesakes) {
            val present = contacts().first { contact -> contact.raws.any { it.id == id } }.raws.map { it.id }
            val joining = contactOf.filterValues { it == contactOf[namesake.id] }.keys.filter { it in raws }
            if (present.none { a -> joining.any { b -> setOf(a, b) in apart } }) {
                joining.forEach { contactOf[it] = contactOf.getValue(id) }
                clearDefaults((present + joining).toSet())
            }
        }
    }

    fun create(account: AccountRef, rows: List<DataRow>, starred: Boolean): WriteResult {
        log += "create"
        createResult(rows)?.let { return it }
        if (account == device && isLocked) return WriteResult.DeviceLocked
        val id = add(*rows.map(::stored).toTypedArray(), account = account, starred = starred)
        linkWithNamesakes(id)
        return WriteResult.Done(id)
    }

    override suspend fun update(raw: RawContact, changes: List<RowChange>, starred: Boolean?): WriteResult {
        log += "update"
        updateResult(raw, changes)?.let { return it }
        if (raws[raw.id]?.version != raw.version) return WriteResult.Conflict
        edit(raw.id) { now ->
            val rows = changes.fold(now.rows) { rows, change ->
                when (change) {
                    is RowChange.Insert -> rows + stored(change.row).copy(id = nextId++)
                    is RowChange.Update -> rows.map { if (it.id == change.row.id) (if (it.blob.contentEquals(change.row.blob)) change.row else stored(change.row)) else it }
                    is RowChange.Delete -> rows.filter { it.id != change.rowId }
                }
            }
            now.copy(rows = rows, starred = starred ?: now.starred)
        }
        // There is only one default in a contact.
        for (row in changes.mapNotNull { (it as? RowChange.Update)?.row }.filter { it.isSuperPrimary }) {
            linkedWith(raw.id).filter { id -> id != raw.id && raws.getValue(id).rows.any { it.mimeType == row.mimeType && it.isSuperPrimary } }.forEach { unmark(it, row.mimeType) }
        }
        return WriteResult.Done(raw.id)
    }

    override suspend fun link(rawIds: List<Long>): WriteResult {
        log += "link"
        linkResult?.let { return it }
        // Whoever is linked with one of them already comes along.
        val contacts = rawIds.map { contactOf.getValue(it) }.toSet()
        apart.removeAll { rawIds.containsAll(it) }
        contactOf.filterValues { it in contacts }.keys.forEach { contactOf[it] = contacts.first() }
        return WriteResult.Done(rawIds.first())
    }

    override suspend fun separate(rawId: Long, others: Set<Long>): WriteResult {
        log += "separate"
        separateResult?.let { return it }
        if (!separateOnly(rawId)) return WriteResult.Failed(IOException("not this one"))
        // One by one like the real one. They stay together, and so does everybody else with rawId.
        val contact = nextId++
        others.forEachIndexed { index, other ->
            if (index == separationsUntilFailure) return WriteResult.Failed(IOException("in the middle"))
            apart += setOf(rawId, other)
            if (contactOf[other] == contactOf[rawId]) contactOf[other] = contact
        }
        return WriteResult.Done(rawId)
    }

    // --- Moving ---

    /** A sync gives the Raw contact [id] another id. */
    fun replaceId(id: Long): Long {
        val new = nextId++
        raws[new] = checkNotNull(raws.remove(id)).copy(id = new)
        contactOf[new] = contactOf.getValue(id)
        return new
    }

    fun clearDefaultsOf(id: Long) = clearDefaults(contactOf.filterValues { it == contactOf[id] }.keys)
    fun titleOf(id: Long) = raws.getValue(id).rows.firstOrNull { it.mimeType == MimeTypes.NAME }?.values?.get(1).orEmpty()
    fun defaultsOf(id: Long) = raws.getValue(id).rows.filter { it.isSuperPrimary }.map { it.values[1] }

    override suspend fun defaults() = alive(raws.mapValues { (_, raw) -> raw.rows.filter { it.isSuperPrimary } }.filterValues { it.isNotEmpty() })
    override suspend fun begin(from: Long, target: AccountRef) = unfinished.begin(from, target.type)
    override suspend fun onCreated(from: Long, to: Long) = unfinished.onCreated(from, to)
    override suspend fun end(from: Long) = unfinished.end(from)

    override suspend fun parts(rawId: Long): Parts? {
        readProblem(rawId)?.let { throw it }
        return linkedWith(rawId).filter { it !in hidden }.map(raws::getValue).ifEmpty { null }?.let { Parts(it, gaps) }
    }

    override suspend fun read(rawId: Long): RawContact? {
        readProblem(rawId)?.let { throw it }
        gaps[rawId]?.let { throw if (it == Gap.PHOTO) UnreadablePhotoException() else UnreadableContactException() }
        return raws[rawId]?.takeIf { rawId !in hidden }
    }

    override suspend fun exists(rawId: Long): Boolean = existsProblem?.let { throw it } ?: (rawId in raws)
    override suspend fun accounts(): List<AccountInfo> = accounts

    /** [photo] has its seed in here, which stands for the size. */
    override fun sizeOf(photo: ByteArray) = PictureSize(photo[5].toInt(), 1)

    override suspend fun create(account: AccountRef, rows: List<DataRow>, starred: Boolean, calls: CallOptions): WriteResult {
        val result = create(account, rows, starred)
        if (result !is WriteResult.Done) return result
        val new = raws.getValue(result.rawId)
        // Android adds the international form of a number, and some accounts put everybody into a group.
        val derived = new.rows.map { if (it.mimeType == MimeTypes.PHONE) it.copy(values = it.values + (4 to "+49")) else it }
        raws[new.id] = new.copy(rows = derived + DataRow(nextId++, MimeTypes.GROUP, mapOf(1 to "1")), calls = calls)
        afterCreate(new.id)
        return result
    }

    override suspend fun deleteIfUnchanged(raw: RawContact): WriteResult {
        log += "delete"
        deleteResult(raw)?.let { return it }
        if (raws[raw.id]?.version != raw.version) return WriteResult.Conflict
        raws -= raw.id
        return WriteResult.Done(raw.id)
    }

    override suspend fun remove(rawId: Long): WriteResult {
        log += "remove"
        removeResult?.let { return it }
        raws -= rawId
        return WriteResult.Done(rawId)
    }

    override suspend fun link(rawId: Long, others: Set<Long>): WriteResult = link(listOf(rawId) + others)

    override suspend fun onMoved(from: Long, to: Long) {
        moved[from] = to
    }

    override suspend fun <T> protect(rawIds: Set<Long>, block: suspend () -> T): T {
        protected += rawIds
        try {
            return block()
        } finally {
            protected -= rawIds
        }
    }

    override suspend fun photoWritten(rawId: Long, hash: String) {
        log += "photo written"
        origins.remember(raws.getValue(rawId).shownPhoto!!.blob!!.photoHash(), hash)
    }
}
