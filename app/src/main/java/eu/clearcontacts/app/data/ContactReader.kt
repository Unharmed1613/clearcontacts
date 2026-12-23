package eu.clearcontacts.app.data

import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import android.provider.ContactsContract.RawContactsEntity
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.CallOptions
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.PreferredSim
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.photos
import eu.clearcontacts.app.core.shownPhoto
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What is known about the phone's contacts right now. */
sealed interface ContactsState {
    /** Not read yet, or being read again after a failure. */
    data object Loading : ContactsState

    /** Reading failed, and nothing has been read before. */
    data object Unreadable : ContactsState
    data object NoPermission : ContactsState
    data class Ready(val contacts: List<Contact>) : ContactsState
}

/** What is known if reading fails now: contacts that were read stay; otherwise nothing, not even that access is missing. */
internal fun ContactsState.afterFailure(): ContactsState = if (this is ContactsState.Ready) this else ContactsState.Unreadable

/** What is known once the user wants to try again. */
internal fun ContactsState.beforeRetry(): ContactsState = if (this == ContactsState.Unreadable) ContactsState.Loading else this

/** Outside changes arrive in bursts, for example during a sync. */
private const val RELOAD_DELAY_MS = 300L

private val CONTACT_COLUMNS = arrayOf(
    Contacts._ID,
    Contacts.LOOKUP_KEY,
    Contacts.DISPLAY_NAME_PRIMARY,
    Contacts.DISPLAY_NAME_ALTERNATIVE,
    Contacts.PHOTO_URI,
    Contacts.NAME_RAW_CONTACT_ID,
)

/** data1..data14; data15 holds blobs such as the photo and is only read for a single Contact. */
private val VALUE_COLUMNS = (1..14).associateWith { "data$it" }

/** Which SIM card calls a number; Android 8 does not know that. */
private val SIM_COLUMNS =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) arrayOf(Data.PREFERRED_PHONE_ACCOUNT_COMPONENT_NAME, Data.PREFERRED_PHONE_ACCOUNT_ID) else emptyArray()

private val RAW_COLUMNS = arrayOf(
    RawContacts.CONTACT_ID,
    RawContacts._ID,
    RawContacts.ACCOUNT_NAME,
    RawContacts.ACCOUNT_TYPE,
    RawContacts.DATA_SET,
    RawContacts.SOURCE_ID,
    RawContacts.VERSION,
    RawContacts.STARRED,
    RawContacts.Entity.DATA_ID,
    Data.MIMETYPE,
    Data.IS_PRIMARY,
    Data.IS_SUPER_PRIMARY,
) + SIM_COLUMNS + VALUE_COLUMNS.values

/**
 * What [query] gives, or null if Android refuses that itself: a column that it has but gives to nobody may not be asked by
 * everywhere. Any other problem, such as a dead provider, is none of the query.
 */
internal inline fun <T : Any> unlessRefused(query: () -> T): T? = try {
    query()
} catch (_: IllegalArgumentException) {
    null
} catch (_: SQLiteException) {
    null
}

/** Reads Android's contacts and keeps [state] up to date until [scope] ends. */
class ContactReader(context: Context, scope: CoroutineScope) {
    private val resolver = context.applicationContext.contentResolver

    private val mutableState = MutableStateFlow<ContactsState>(ContactsState.Loading)
    val state: StateFlow<ContactsState> = mutableState.asStateFlow()

    // Conflated: whatever is asked for during a read is answered by one further read.
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val changes = Channel<Unit>(Channel.CONFLATED)

    private val observer = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) {
            changes.trySend(Unit)
        }
    }
    private var observing = false
    private val reads = SerialRead(onFailure = ::keepWhatIsKnown) { mutableState.value = readState() }

    init {
        scope.launch(Dispatchers.IO) {
            for (request in requests) reads.tryOnce()
        }
        scope.launch {
            for (change in changes) {
                delay(RELOAD_DELAY_MS)
                changes.tryReceive()
                refresh()
            }
        }
        scope.coroutineContext[Job]?.invokeOnCompletion { resolver.unregisterContentObserver(observer) }
    }

    /** Reads all contacts again. */
    fun refresh() {
        requests.trySend(Unit)
    }

    /** Reads all contacts again because the user has asked for it. */
    fun retry() {
        mutableState.update { it.beforeRetry() }
        refresh()
    }

    /**
     * Reads all contacts again and returns once [state] shows everything that was written before the call.
     * If reading fails, that is after the next change or app start for which it works.
     */
    suspend fun reload() = withContext(Dispatchers.IO) { reads.untilRead() }

    /**
     * The Contacts of all Accounts for a Safety copy: only their ids and their Raw contacts, without blobs. This is
     * one query, so that none gets lost if it is linked at the same moment. Throws if they cannot all be read.
     * Raw contacts that belong to no Contact, which no app shows, are left out and counted in the log.
     */
    suspend fun loadAll(): List<Contact> = withContext(Dispatchers.IO) {
        readRaws(contactId = null) { if (it > 0) logNote("Raw contacts without a contact: $it") }.map { (id, raws) ->
            Contact(id, lookupKey = "", displayName = null, displayNameAlt = null, photoUri = null, raws = raws)
        }
    }

    /** The Contacts of all Accounts as [state] has them, but read just now. Throws if that is not possible, also without access. */
    suspend fun loadNow(): List<Contact> = withContext(Dispatchers.IO) { read(contactId = null) }

    /** [contact] with the blobs of its photo rows, which are only thumbnails if there is a file. Throws if they cannot all be read. */
    suspend fun withThumbnails(contact: Contact): Contact = withContext(Dispatchers.IO) {
        val ids = contact.raws.flatMap { it.photos }.map { it.id }
        if (ids.isEmpty()) return@withContext contact
        val blobs = query(Data.CONTENT_URI, arrayOf(Data._ID, Data.DATA15), Data._ID, id = null, "${Data._ID} IN (${ids.joinToString()})") { cursor ->
            // Somebody has just replaced or deleted a photo, which would be missing without a word.
            if (cursor.count != ids.size) throw ContactsChangedException()
            buildMap {
                while (cursor.moveToNext()) if (cursor.getType(1) == Cursor.FIELD_TYPE_BLOB) put(cursor.getLong(0), cursor.getBlob(1))
                cursor.checkComplete()
            }
        }
        contact.copy(raws = contact.raws.map { raw -> raw.copy(rows = raw.rows.map { row -> blobs[row.id]?.let { row.copy(blob = it) } ?: row }) })
    }

    /** One Contact including its blobs. */
    suspend fun load(contactId: Long): ContactRead = readOne { read(contactId).firstOrNull() }

    /** The Contact that the Raw contact [rawId] belongs to, including its blobs. */
    suspend fun loadByRaw(rawId: Long): ContactRead = readOne {
        val contactId = query(RawContacts.CONTENT_URI, arrayOf(RawContacts.CONTACT_ID), RawContacts._ID, rawId, "${RawContacts.DELETED}=0") {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
        }
        contactId?.let { read(it).firstOrNull() }
    }

    /** The Contact that the first of the Raw contacts [rawIds] belongs to that Android still has, including its blobs. */
    suspend fun loadByFirst(rawIds: List<Long>): ContactRead {
        for (rawId in rawIds) loadByRaw(rawId).let { if (it != ContactRead.Gone) return it }
        return ContactRead.Gone
    }

    /** Whether Android still has the Raw contact [rawId]. Throws if that cannot be found out. */
    suspend fun exists(rawId: Long): Boolean = withContext(Dispatchers.IO) {
        query(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID), RawContacts._ID, rawId, "${RawContacts.DELETED}=0") { it.moveToFirst() }
    }

    private suspend fun readOne(block: () -> Contact?): ContactRead = withContext(Dispatchers.IO) {
        try {
            block()?.let(ContactRead::Found) ?: ContactRead.Gone
        } catch (e: Exception) {
            logProblem("Reading a contact failed", e)
            ContactRead.Failed
        }
    }

    /** The photo of [raw] as large as Android has it; null if there is none or it cannot be read. */
    suspend fun fullPhoto(raw: RawContact): ByteArray? = withContext(Dispatchers.IO) {
        val photo = raw.shownPhoto ?: return@withContext null
        // Small ones have no file; their row holds all there is.
        if (photo.values[14] == null) return@withContext photo.blob
        val uri = Uri.withAppendedPath(ContentUris.withAppendedId(RawContacts.CONTENT_URI, raw.id), RawContacts.DisplayPhoto.CONTENT_DIRECTORY)
        try {
            resolver.openInputStream(uri)?.use { it.readBytes() }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    /** All rows with a default mark, without blobs, by the Raw contact they belong to. Throws if they cannot all be read. */
    suspend fun loadDefaults(): Map<Long, List<DataRow>> = withContext(Dispatchers.IO) {
        readRaws(contactId = null, rows = "${Data.IS_SUPER_PRIMARY}=1").values.flatten().associate { it.id to it.rows }
    }

    /** Which Contact each Raw contact belongs to, and what it is called. Throws if they cannot all be read. */
    suspend fun loadHeads(): Map<Long, Head> = withContext(Dispatchers.IO) {
        val columns = arrayOf(RawContacts._ID, RawContacts.CONTACT_ID, RawContacts.DISPLAY_NAME_PRIMARY)
        query(RawContacts.CONTENT_URI, columns, RawContacts._ID, id = null, "${RawContacts.DELETED}=0") { cursor ->
            buildMap {
                while (cursor.moveToNext()) if (!cursor.isNull(1)) put(cursor.getLong(0), Head(cursor.getLong(1), cursor.getString(2).orEmpty()))
                cursor.checkComplete()
            }
        }
    }

    /** What [complete] gives, or null if some of it cannot be read. */
    suspend fun forMerging(raw: RawContact): RawContact? = try {
        complete(raw)
    } catch (_: UnreadableContactException) {
        null
    }

    /**
     * [raw], which was read with its blobs, with all that merging and moving have to carry over: the whole photo instead of
     * the thumbnail, what applies to its calls, and which rows are locked, if Android tells; see [RawContact.knowsLocks].
     * Throws an [UnreadableContactException] if some of it cannot be read, which is an [UnreadablePhotoException] if that is
     * the photo.
     */
    suspend fun complete(raw: RawContact): RawContact = withContext(Dispatchers.IO) {
        val shown = raw.shownPhoto
        val full = fullPhoto(raw)
        if (shown != null && full == null) throw UnreadablePhotoException()
        val calls = try {
            query(RawContacts.CONTENT_URI, arrayOf(RawContacts.CUSTOM_RINGTONE, RawContacts.SEND_TO_VOICEMAIL), RawContacts._ID, raw.id) {
                if (it.moveToFirst()) CallOptions(it.getString(0), it.getInt(1) != 0) else null
            }
        } catch (e: RuntimeException) {
            logProblem("Reading the options for calls failed", e)
            null
        } ?: throw UnreadableContactException()
        val locked = try {
            // Without an answer nothing can be said about locks, but everything else still works.
            unlessRefused { lockedRows(raw.id) }
        } catch (e: RuntimeException) {
            logProblem("Reading which rows are locked failed", e)
            throw UnreadableContactException()
        }
        raw.copy(
            rows = raw.rows.map { row -> (if (row.id == shown?.id) row.copy(blob = full) else row).copy(isReadOnly = row.id in locked.orEmpty()) },
            calls = calls,
            knowsLocks = locked != null,
        )
    }

    /** The ids of the rows of [rawId] that only a sync may change. Android gives that column to nobody, and some versions refuse to be asked by it. */
    private fun lockedRows(rawId: Long): Set<Long> = query(Data.CONTENT_URI, arrayOf(Data._ID), Data.RAW_CONTACT_ID, rawId, "${Data.IS_READ_ONLY}!=0") { cursor ->
        buildSet {
            while (cursor.moveToNext()) add(cursor.getLong(0))
            cursor.checkComplete()
        }
    }

    /**
     * The Contact that had [contactId] and [lookupKey] at some time, including its blobs. Its id may
     * be another one by now, for example after linking.
     */
    suspend fun find(contactId: Long, lookupKey: String): ContactRead = readOne {
        Contacts.lookupContact(resolver, Contacts.getLookupUri(contactId, lookupKey))?.let { read(ContentUris.parseId(it)).firstOrNull() }
    }

    private fun keepWhatIsKnown(problem: Exception) {
        logProblem("Reading the contacts failed", problem)
        mutableState.update { it.afterFailure() }
    }

    private fun readState(): ContactsState = try {
        // Registered before reading, so that no change falls between the two.
        if (!observing) {
            resolver.registerContentObserver(ContactsContract.AUTHORITY_URI, true, observer)
            observing = true
        }
        ContactsState.Ready(read(contactId = null))
    } catch (_: SecurityException) {
        ContactsState.NoPermission
    }

    /** All Contacts, or only [contactId] with its blobs. */
    private fun read(contactId: Long?): List<Contact> {
        val raws = readRaws(contactId)
        return query(Contacts.CONTENT_URI, CONTACT_COLUMNS, Contacts._ID, contactId) { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    add(
                        Contact(
                            id = id,
                            lookupKey = cursor.getString(1),
                            displayName = cursor.getString(2),
                            displayNameAlt = cursor.getString(3),
                            photoUri = cursor.getString(4),
                            // A Contact that appeared between the two queries comes with the next read.
                            raws = raws[id] ?: continue,
                            nameRawId = cursor.getLong(5),
                        ),
                    )
                }
                cursor.checkComplete()
            }
        }
    }

    /** Raw contacts and their rows, or only those that match [rows], in one pass, by contact id. [onSkipped] gets the number of those without one. */
    private fun readRaws(contactId: Long?, rows: String? = null, onSkipped: (Int) -> Unit = {}): Map<Long, List<RawContact>> {
        val columns = if (contactId == null) RAW_COLUMNS else RAW_COLUMNS + Data.DATA15
        return query(
            RawContactsEntity.CONTENT_URI,
            columns,
            RawContacts.CONTACT_ID,
            contactId,
            selection = listOfNotNull("${RawContacts.DELETED}=0", rows).joinToString(" AND "),
            sortOrder = "${RawContacts._ID}, ${RawContacts.Entity.DATA_ID}",
        ) { cursor ->
            val contactColumn = cursor.getColumnIndexOrThrow(RawContacts.CONTACT_ID)
            val rawColumn = cursor.getColumnIndexOrThrow(RawContacts._ID)
            val heads = LinkedHashMap<Long, Pair<Long, RawContact>>()
            val found = HashMap<Long, MutableList<DataRow>>()
            val skipped = mutableSetOf<Long>()
            while (cursor.moveToNext()) {
                val rawId = cursor.getLong(rawColumn)
                if (cursor.isNull(contactColumn)) {
                    skipped += rawId
                    continue
                }
                heads.getOrPut(rawId) { cursor.getLong(contactColumn) to rawContact(cursor, rawId) }
                dataRow(cursor)?.let { found.getOrPut(rawId) { mutableListOf() } += it }
            }
            cursor.checkComplete()
            onSkipped(skipped.size)
            heads.values.groupBy({ it.first }, { (_, raw) -> raw.copy(rows = found[raw.id].orEmpty()) })
        }
    }

    private fun rawContact(cursor: Cursor, id: Long) = RawContact(
        id = id,
        account = AccountRef(
            cursor.string(RawContacts.ACCOUNT_NAME),
            cursor.string(RawContacts.ACCOUNT_TYPE),
            cursor.string(RawContacts.DATA_SET),
        ),
        sourceId = cursor.string(RawContacts.SOURCE_ID),
        version = cursor.getInt(cursor.getColumnIndexOrThrow(RawContacts.VERSION)),
        starred = cursor.getInt(cursor.getColumnIndexOrThrow(RawContacts.STARRED)) != 0,
        rows = emptyList(),
    )

    /** The Data row at the cursor; null for a Raw contact without rows. */
    private fun dataRow(cursor: Cursor): DataRow? {
        val idColumn = cursor.getColumnIndexOrThrow(RawContacts.Entity.DATA_ID)
        if (cursor.isNull(idColumn)) return null
        var isPartial = false
        val values = buildMap {
            VALUE_COLUMNS.forEach { (number, name) ->
                val column = cursor.getColumnIndexOrThrow(name)
                // Other apps may keep blobs in any column of their own rows; they are not text.
                val type = cursor.getType(column)
                if (type == Cursor.FIELD_TYPE_BLOB) isPartial = true else if (type != Cursor.FIELD_TYPE_NULL) put(number, cursor.getString(column))
            }
        }
        val blobColumn = cursor.getColumnIndex(Data.DATA15)
        return DataRow(
            id = cursor.getLong(idColumn),
            mimeType = cursor.string(Data.MIMETYPE).orEmpty(),
            values = values,
            isPrimary = cursor.getInt(cursor.getColumnIndexOrThrow(Data.IS_PRIMARY)) != 0,
            blob = if (blobColumn >= 0 && cursor.getType(blobColumn) == Cursor.FIELD_TYPE_BLOB) cursor.getBlob(blobColumn) else null,
            isSuperPrimary = cursor.getInt(cursor.getColumnIndexOrThrow(Data.IS_SUPER_PRIMARY)) != 0,
            isPartial = isPartial,
            preferredSim = SIM_COLUMNS.map { cursor.string(it) }.takeIf { sim -> sim.any { !it.isNullOrEmpty() } }?.let { (component, id) -> PreferredSim(component, id) },
        )
    }

    /** A cursor also stops, without a word, if the contacts provider dies in the middle. */
    private fun Cursor.checkComplete() = check(isAfterLast) { "Not all rows could be read" }

    private fun Cursor.string(column: String): String? = getString(getColumnIndexOrThrow(column))

    /** Queries [uri], narrowed to [id] in [idColumn] if one is given. */
    private fun <T> query(
        uri: Uri,
        columns: Array<String>,
        idColumn: String,
        id: Long?,
        selection: String? = null,
        sortOrder: String? = null,
        block: (Cursor) -> T,
    ): T {
        val byId = id?.let { "$idColumn=$it" }
        val where = listOfNotNull(selection, byId).joinToString(" AND ").ifEmpty { null }
        // Null only if the contacts provider is unavailable; there is nothing sensible to show then.
        return checkNotNull(resolver.query(uri, columns, where, null, sortOrder)).use(block)
    }
}
