package eu.clearcontacts.app.core

private const val TYPE_PREFIX = "vnd.android.cursor.item/"
private const val PHONE = "${TYPE_PREFIX}phone_v2"
private const val EMAIL = "${TYPE_PREFIX}email_v2"
private const val ADDRESS = "${TYPE_PREFIX}postal-address_v2"
private const val ORGANIZATION = "${TYPE_PREFIX}organization"
private const val WEBSITE = "${TYPE_PREFIX}website"
private const val NOTE = "${TYPE_PREFIX}note"
private const val EVENT = "${TYPE_PREFIX}contact_event"

/** Value of data2 that marks an event row as a birthday. */
private const val EVENT_TYPE_BIRTHDAY = "3"

/** The Account a Raw contact belongs to; name and type are null for the Device account on most phones. */
data class AccountRef(val name: String?, val type: String?, val dataSet: String? = null)

/** One row of ContactsContract.Data; values holds data1..data14 that are not null. */
data class DataRow(
    val id: Long,
    val mimeType: String,
    val values: Map<Int, String>,
    val isPrimary: Boolean = false,
    val blob: ByteArray? = null,
) {
    // Written out because a data class compares arrays by reference.
    override fun equals(other: Any?): Boolean = this === other ||
        other is DataRow && id == other.id && mimeType == other.mimeType && values == other.values &&
        isPrimary == other.isPrimary && blob.contentEquals(other.blob)

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + values.hashCode()
        result = 31 * result + isPrimary.hashCode()
        return 31 * result + blob.contentHashCode()
    }
}

data class RawContact(
    val id: Long,
    val account: AccountRef,
    val sourceId: String?,
    val version: Int,
    val starred: Boolean,
    val rows: List<DataRow>,
)

data class Contact(
    val id: Long,
    val lookupKey: String,
    val displayName: String?,
    val displayNameAlt: String?,
    val photoUri: String?,
    val raws: List<RawContact>,
) {
    val phones: List<DataRow> get() = rows(PHONE)
    val emails: List<DataRow> get() = rows(EMAIL)
    val addresses: List<DataRow> get() = rows(ADDRESS)
    val organizations: List<DataRow> get() = rows(ORGANIZATION)
    val websites: List<DataRow> get() = rows(WEBSITE)
    val notes: List<DataRow> get() = rows(NOTE)
    val birthday: DataRow? get() = rows(EVENT).firstOrNull { it.values[2] == EVENT_TYPE_BIRTHDAY }
    val isStarred: Boolean get() = raws.any { it.starred }

    private fun rows(mimeType: String): List<DataRow> = raws.flatMap { raw -> raw.rows.filter { it.mimeType == mimeType } }
}
