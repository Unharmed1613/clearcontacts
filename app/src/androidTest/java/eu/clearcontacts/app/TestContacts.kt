package eu.clearcontacts.app

import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.os.Build
import android.provider.ContactsContract
import android.provider.ContactsContract.AggregationExceptions
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import androidx.test.platform.app.InstrumentationRegistry
import eu.clearcontacts.app.core.DataRow
import java.io.File

/**
 * Device contacts for tests, named "ZZ Test…". The emulator can hold other people's contacts, so this writes to the
 * Device account only, and deletes and counts there only what came into being since the tests began, by the ids. Call
 * [deleteAll] before the first change: whatever carries that name by then is left alone.
 */
object TestContacts {
    private const val PREFIX = "ZZ Test"
    private val resolver get() = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver

    /** The ids of those that were there before the first test. */
    private val foreign: Set<Long> by lazy { named().toSet() }

    /** Whether the Raw contact [rawId], one that is named like a test contact, was created by the tests. */
    fun isOwn(rawId: Long) = rawId !in foreign

    /** Inserts a Device contact with [name] and [rows] and returns its contact id. */
    fun create(name: String, vararg rows: DataRow): Long =
        resolver.query(ContentUris.withAppendedId(RawContacts.CONTENT_URI, createRaw(name, *rows)), arrayOf(RawContacts.CONTACT_ID), null, null, null)!!.use {
            check(it.moveToFirst())
            it.getLong(0)
        }

    /** The same, but returns the id of its Raw contact, which stays even if Android links it with another one. */
    fun createRaw(name: String, vararg rows: DataRow): Long {
        // Found out now at the latest, or this one would count as foreign.
        foreign
        require(name.startsWith(PREFIX)) { "Test contacts are named $PREFIX…" }
        val operations = arrayListOf(
            ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
                // Explicitly the Device account; without this Android picks its default account.
                .withValue(RawContacts.ACCOUNT_NAME, null)
                .withValue(RawContacts.ACCOUNT_TYPE, null)
                .build(),
            insertData(ContentValues().apply {
                put(Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
                put(StructuredName.DISPLAY_NAME, name)
            }),
        )
        rows.forEach { row ->
            operations += insertData(ContentValues().apply {
                put(Data.MIMETYPE, row.mimeType)
                put(Data.IS_PRIMARY, if (row.isPrimary) 1 else 0)
                if (row.isSuperPrimary) put(Data.IS_SUPER_PRIMARY, 1)
                row.preferredSim?.let {
                    // Android 8 does not have these columns.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        put(Data.PREFERRED_PHONE_ACCOUNT_COMPONENT_NAME, it.component)
                        put(Data.PREFERRED_PHONE_ACCOUNT_ID, it.id)
                    }
                }
                row.values.forEach { (column, value) -> put("data$column", value) }
                row.blob?.let { put(Data.DATA15, it) }
            })
        }
        return ContentUris.parseId(resolver.applyBatch(ContactsContract.AUTHORITY, operations).first().uri!!)
    }

    /** Links the test contacts [first] and [second], each with one Raw contact, into one. */
    fun link(first: Long, second: Long) {
        val values = ContentValues().apply {
            put(AggregationExceptions.TYPE, AggregationExceptions.TYPE_KEEP_TOGETHER)
            put(AggregationExceptions.RAW_CONTACT_ID1, rawId(first))
            put(AggregationExceptions.RAW_CONTACT_ID2, rawId(second))
        }
        resolver.update(AggregationExceptions.CONTENT_URI, values, null, null)
    }

    private fun rawId(contactId: Long): Long =
        resolver.query(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID), "${RawContacts.CONTACT_ID}=$contactId", null, null)!!.use {
            check(it.moveToFirst())
            it.getLong(0)
        }

    /** Makes the test contact [id] a Favorite. */
    fun star(id: Long) {
        val values = ContentValues().apply { put(Contacts.STARRED, 1) }
        resolver.update(ContentUris.withAppendedId(Contacts.CONTENT_URI, id), values, null, null)
    }

    /** Makes the row [rowId] of a test contact the default one of its whole Contact. */
    fun makeDefault(rowId: Long) {
        val values = ContentValues().apply { put(Data.IS_SUPER_PRIMARY, 1) }
        check(resolver.update(ContentUris.withAppendedId(Data.CONTENT_URI, rowId), values, null, null) == 1)
    }

    /** The values in column 1 of the rows of kind [mimeType] that are the default one of the whole Contact. */
    fun defaults(rawId: Long, mimeType: String): List<String> = resolver.query(
        Data.CONTENT_URI,
        arrayOf(Data.DATA1),
        "${Data.RAW_CONTACT_ID}=? AND ${Data.MIMETYPE}=? AND ${Data.IS_SUPER_PRIMARY}=1",
        arrayOf(rawId.toString(), mimeType),
        null,
    )!!.use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    /** Removes every test contact that was created since the tests began. */
    fun deleteAll() = delete(ids())

    /** Writes down in [file] which ones there are, for [deleteKept] in a later run. */
    fun keep(file: File) = file.writeText(ids().joinToString("\n"))

    /** Removes those that an earlier run has written down in [file]. */
    fun deleteKept(file: File) {
        if (!file.exists()) return
        val kept = file.readLines().mapNotNull { it.toLongOrNull() }.toSet()
        delete(named().filter { it in kept })
        file.delete()
    }

    private fun delete(rawIds: List<Long>) {
        val uri = RawContacts.CONTENT_URI.buildUpon()
            .appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true")
            .build()
        rawIds.forEach { resolver.delete(ContentUris.withAppendedId(uri, it), null, null) }
    }

    /** How many test contacts there are that were created since the tests began. */
    fun count(): Int = ids().size

    /** The ids of the Raw contacts of all test contacts that were created since the tests began. */
    fun ids(): List<Long> {
        val before = foreign
        return named().filter { it !in before }
    }

    /** All Device contacts whose name starts with "ZZ Test". */
    private fun named(): List<Long> = resolver.query(
        RawContacts.CONTENT_URI,
        arrayOf(RawContacts._ID),
        "${RawContacts.ACCOUNT_NAME} IS NULL AND ${RawContacts.ACCOUNT_TYPE} IS NULL AND " +
            "${RawContacts.DISPLAY_NAME_PRIMARY} LIKE ?",
        arrayOf("$PREFIX%"),
        null,
    )!!.use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) } }

    private fun insertData(values: ContentValues): ContentProviderOperation =
        ContentProviderOperation.newInsert(Data.CONTENT_URI)
            .withValueBackReference(Data.RAW_CONTACT_ID, 0)
            .withValues(values)
            .build()
}
