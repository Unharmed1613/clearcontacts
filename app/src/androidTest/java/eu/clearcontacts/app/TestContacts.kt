package eu.clearcontacts.app

import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.provider.ContactsContract
import android.provider.ContactsContract.AggregationExceptions
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import androidx.test.platform.app.InstrumentationRegistry
import eu.clearcontacts.app.core.DataRow

/**
 * Device contacts for tests, named "ZZ Test…". The emulator holds other people's contacts, so this
 * writes to the Device account only and deletes only what carries that name there.
 */
object TestContacts {
    private const val PREFIX = "ZZ Test"
    private val resolver get() = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver

    /** Inserts a Device contact with [name] and [rows] and returns its contact id. */
    fun create(name: String, vararg rows: DataRow): Long {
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
                row.values.forEach { (column, value) -> put("data$column", value) }
                row.blob?.let { put(Data.DATA15, it) }
            })
        }
        val raw = resolver.applyBatch(ContactsContract.AUTHORITY, operations).first().uri!!
        return resolver.query(raw, arrayOf(RawContacts.CONTACT_ID), null, null, null)!!.use {
            check(it.moveToFirst())
            it.getLong(0)
        }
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

    /** Removes every Device contact whose name starts with "ZZ Test". */
    fun deleteAll() {
        val uri = RawContacts.CONTENT_URI.buildUpon()
            .appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true")
            .build()
        ids().forEach { resolver.delete(ContentUris.withAppendedId(uri, it), null, null) }
    }

    /** How many Device contacts have a name that starts with "ZZ Test". */
    fun count(): Int = ids().size

    private fun ids(): List<Long> = resolver.query(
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
